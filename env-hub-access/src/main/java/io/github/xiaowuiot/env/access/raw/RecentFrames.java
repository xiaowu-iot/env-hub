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

/**
 * 每台数采仪在内存里保留最近 {@code eh.hj212.recent-frames} 帧收发的报文（core {@link FrameMonitor} 的实现）。
 * 只记登记过的数采仪（由 {@link FrameTap} 判断），最多 {@value #MAX_DEVICES} 台，超了淘汰最久没有报文的。
 * <p>
 * 没通过密码校验的连接冒用某台的 MN 发来的帧不进这台的最近报文，单独放一小块（每台最多
 * {@value #UNTRUSTED_PER_DEVICE} 帧、每帧最多 {@value #UNTRUSTED_MAX_CHARS} 个字符、最多 {@value #UNTRUSTED_DEVICES} 台），
 * 查询时一起给出、标 authenticated=false：排查密码错误时看得到，又不会被人用来把真设备的报文挤掉或撑爆内存。
 */
public final class RecentFrames implements FrameMonitor {

    static final int MAX_DEVICES = 20_000;
    /** 单帧最多保存多少字符（数据段上限 9999 字节），超了截断 */
    static final int MAX_CHARS = 10_100;
    static final int UNTRUSTED_PER_DEVICE = 10;
    static final int UNTRUSTED_MAX_CHARS = 1024;
    static final int UNTRUSTED_DEVICES = 1000;

    private final int perDevice;
    private final Map<String, Deque<Frame>> byMn = lru(MAX_DEVICES);
    private final Map<String, Deque<Frame>> untrusted = lru(UNTRUSTED_DEVICES);

    /**
     * @param perDevice 每台保留多少帧，0 表示不保留
     */
    public RecentFrames(int perDevice) {
        this.perDevice = Math.max(0, perDevice);
    }

    private static Map<String, Deque<Frame>> lru(int max) {
        return Collections.synchronizedMap(new LinkedHashMap<String, Deque<Frame>>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Deque<Frame>> eldest) {
                return size() > max;
            }
        });
    }

    public boolean enabled() {
        return perDevice > 0;
    }

    public int perDevice() {
        return perDevice;
    }

    public void add(String mn, Frame frame) {
        if (perDevice == 0 || mn == null || mn.isEmpty()) {
            return;
        }
        push(byMn, mn, frame, perDevice);
    }

    /** 没通过校验的连接上冒这个 MN 发来的一帧：截短后放进单独的小缓冲。 */
    public void addUntrusted(String mn, Frame frame) {
        if (perDevice == 0 || mn == null || mn.isEmpty()) {
            return;
        }
        String text = frame.frame();
        Frame f = text.length() <= UNTRUSTED_MAX_CHARS && !frame.authenticated() ? frame
                : new Frame(frame.time(), frame.direction(), text.substring(0, Math.min(text.length(),
                UNTRUSTED_MAX_CHARS)), frame.crcOk(), frame.decrypted(), frame.decryptFailed(), frame.cn(), false);
        push(untrusted, mn, f, Math.min(perDevice, UNTRUSTED_PER_DEVICE));
    }

    private static void push(Map<String, Deque<Frame>> map, String mn, Frame frame, int max) {
        Deque<Frame> ring = map.computeIfAbsent(mn, k -> new ArrayDeque<>());
        synchronized (ring) {
            while (ring.size() >= max) {
                ring.pollFirst();
            }
            ring.addLast(frame);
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

    private static void take(Deque<Frame> ring, int limit, List<Frame> out) {
        if (ring == null) {
            return;
        }
        synchronized (ring) {
            Iterator<Frame> it = ring.descendingIterator();
            int n = 0;
            while (it.hasNext() && n++ < limit) {
                out.add(it.next());
            }
        }
    }

    /** 档案删除后清掉。 */
    public void forget(String mn) {
        byMn.remove(mn);
        untrusted.remove(mn);
    }
}
