package io.github.xiaowuiot.env.access.raw;

import io.github.xiaowuiot.env.core.device.FrameMonitor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 每台数采仪在内存里保留最近 {@code eh.hj212.recent-frames} 帧收发的报文（core {@link FrameMonitor} 的实现）。
 * 只记登记过的数采仪（由 {@link FrameTap} 判断），最多 {@value #MAX_DEVICES} 台，超了淘汰最久没有报文的。
 * <p>
 * 内存有总量上限（{@code eh.hj212.recent-frames-max-bytes}，按每个字符 2 字节估算），超了按最久没有报文的整台淘汰；
 * 单帧只存前 {@code eh.hj212.recent-frame-max-chars} 个字符（报文监视界面本来就截断显示，完整原文由临时抓包落库）。
 * <p>
 * 没通过密码校验的连接冒用某台的 MN 发来的帧不进这台的最近报文，单独放一小块（每台最多
 * {@value #UNTRUSTED_PER_DEVICE} 帧、每帧最多 {@value #UNTRUSTED_MAX_CHARS} 个字符、最多 {@value #UNTRUSTED_DEVICES} 台），
 * 查询时一起给出、标 authenticated=false：排查密码错误时看得到，又不会被人用来把真设备的报文挤掉或撑爆内存。
 */
public final class RecentFrames implements FrameMonitor {

    static final int MAX_DEVICES = 20_000;
    /** 单帧最多保存多少字符（数据段上限 9999 字节），超了截断 */
    static final int MAX_CHARS = 10_100;
    /** 每台保留帧数的上限（配置超了按这个算） */
    public static final int MAX_PER_DEVICE = 1000;
    static final int UNTRUSTED_PER_DEVICE = 10;
    static final int UNTRUSTED_MAX_CHARS = 1024;
    static final int UNTRUSTED_DEVICES = 1000;
    /** 每帧除了文本之外的大致开销（对象头、时间、方向这些） */
    static final int FRAME_OVERHEAD = 96;

    /** 一台的环形缓冲和它占的字节数（估算）。 */
    private static final class Ring {
        final Deque<Frame> frames = new ArrayDeque<>();
        long bytes;
    }

    private final int perDevice;
    private final int maxChars;
    private final long maxBytes;
    private final AtomicLong totalBytes = new AtomicLong();
    private final Map<String, Ring> byMn;
    private final Map<String, Ring> untrusted = lru(UNTRUSTED_DEVICES, null);

    /**
     * @param perDevice 每台保留多少帧，0 表示不保留
     */
    public RecentFrames(int perDevice) {
        this(perDevice, 0, MAX_CHARS);
    }

    /**
     * @param perDevice 每台保留多少帧，0 表示不保留，超过 {@value #MAX_PER_DEVICE} 按 {@value #MAX_PER_DEVICE}
     * @param maxBytes  全部设备合计最多占多少字节（估算），0 表示不限
     * @param maxChars  单帧最多存多少字符
     */
    public RecentFrames(int perDevice, long maxBytes, int maxChars) {
        this.perDevice = Math.max(0, Math.min(perDevice, MAX_PER_DEVICE));
        this.maxBytes = Math.max(0, maxBytes);
        this.maxChars = maxChars <= 0 ? MAX_CHARS : Math.min(maxChars, MAX_CHARS);
        this.byMn = lru(MAX_DEVICES, totalBytes);
    }

    private static Map<String, Ring> lru(int max, AtomicLong total) {
        return Collections.synchronizedMap(new LinkedHashMap<String, Ring>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Ring> eldest) {
                if (size() > max) {
                    if (total != null) {
                        synchronized (eldest.getValue()) {
                            total.addAndGet(-eldest.getValue().bytes);
                            eldest.getValue().bytes = 0;
                        }
                    }
                    return true;
                }
                return false;
            }
        });
    }

    public boolean enabled() {
        return perDevice > 0;
    }

    public int perDevice() {
        return perDevice;
    }

    /** 现在估算占了多少字节（不含冒用 MN 的那一小块）。 */
    public long bytes() {
        return totalBytes.get();
    }

    public void add(String mn, Frame frame) {
        if (perDevice == 0 || mn == null || mn.isEmpty()) {
            return;
        }
        push(byMn, mn, truncate(frame, maxChars, frame.authenticated()), perDevice, totalBytes);
        if (maxBytes > 0 && totalBytes.get() > maxBytes) {
            evict(mn);
        }
    }

    /** 没通过校验的连接上冒这个 MN 发来的一帧：截短后放进单独的小缓冲。 */
    public void addUntrusted(String mn, Frame frame) {
        if (perDevice == 0 || mn == null || mn.isEmpty()) {
            return;
        }
        push(untrusted, mn, truncate(frame, UNTRUSTED_MAX_CHARS, false), Math.min(perDevice, UNTRUSTED_PER_DEVICE),
                null);
    }

    private static Frame truncate(Frame frame, int max, boolean authenticated) {
        String text = frame.frame();
        if (text.length() <= max && frame.authenticated() == authenticated) {
            return frame;
        }
        return new Frame(frame.time(), frame.direction(), text.length() <= max ? text : text.substring(0, max),
                frame.crcOk(), frame.decrypted(), frame.decryptFailed(), frame.cn(), authenticated);
    }

    private static long cost(Frame f) {
        return (long) f.frame().length() * 2 + FRAME_OVERHEAD;
    }

    private static void push(Map<String, Ring> map, String mn, Frame frame, int max, AtomicLong total) {
        Ring ring = map.computeIfAbsent(mn, k -> new Ring());
        long delta;
        synchronized (ring) {
            delta = cost(frame);
            while (ring.frames.size() >= max) {
                delta -= cost(ring.frames.pollFirst());
            }
            ring.frames.addLast(frame);
            ring.bytes += delta;
        }
        if (total != null) {
            total.addAndGet(delta);
            if (map.get(mn) != ring) {
                // 写入的同时这台被淘汰了：这份不再算数
                synchronized (ring) {
                    total.addAndGet(-ring.bytes);
                    ring.bytes = 0;
                }
            }
        }
    }

    /** 总量超了：从最久没有报文的那台开始整台淘汰（刚写入的这台留着），直到降到上限以下。 */
    private void evict(String keep) {
        synchronized (byMn) {
            Iterator<Map.Entry<String, Ring>> it = byMn.entrySet().iterator();
            while (totalBytes.get() > maxBytes && it.hasNext()) {
                Map.Entry<String, Ring> e = it.next();
                if (e.getKey().equals(keep)) {
                    continue;
                }
                Ring r = e.getValue();
                synchronized (r) {
                    totalBytes.addAndGet(-r.bytes);
                    r.bytes = 0;
                    r.frames.clear();
                }
                it.remove();
            }
        }
    }

    @Override
    public List<Frame> recent(String mn, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        List<Frame> out = new ArrayList<>();
        take(byMn.get(mn), limit, out);
        int trusted = out.size();
        take(untrusted.get(mn), limit, out);
        if (out.size() > trusted) {
            // 两边按时间合在一起，新的在前（稳定排序：同一时刻的保持各自的先后）
            out.sort(Comparator.comparing(Frame::time).reversed());
        }
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    private static void take(Ring ring, int limit, List<Frame> out) {
        if (ring == null) {
            return;
        }
        synchronized (ring) {
            Iterator<Frame> it = ring.frames.descendingIterator();
            int n = 0;
            while (it.hasNext() && n++ < limit) {
                out.add(it.next());
            }
        }
    }

    /** 档案删除后清掉。 */
    public void forget(String mn) {
        Ring r = byMn.remove(mn);
        if (r != null) {
            synchronized (r) {
                totalBytes.addAndGet(-r.bytes);
                r.bytes = 0;
                r.frames.clear();
            }
        }
        untrusted.remove(mn);
    }
}
