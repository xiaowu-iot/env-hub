package io.github.xiaowuiot.env.access.raw;

import io.github.xiaowuiot.env.core.device.FrameMonitor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 每台数采仪在内存里保留最近 {@code eh.hj212.recent-frames} 帧收发的报文（core {@link FrameMonitor} 的实现）。
 * 只记登记过的数采仪（由 {@link FrameTap} 判断），最多 {@value #MAX_DEVICES} 台，超了淘汰最久没有报文的。
 */
public final class RecentFrames implements FrameMonitor {

    static final int MAX_DEVICES = 20_000;
    /** 单帧最多保存多少字符（数据段上限 9999 字节），超了截断 */
    static final int MAX_CHARS = 10_100;

    private final int perDevice;
    private final Map<String, Deque<Frame>> byMn = Collections.synchronizedMap(
            new LinkedHashMap<String, Deque<Frame>>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Deque<Frame>> eldest) {
                    return size() > MAX_DEVICES;
                }
            });

    /**
     * @param perDevice 每台保留多少帧，0 表示不保留
     */
    public RecentFrames(int perDevice) {
        this.perDevice = Math.max(0, perDevice);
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
        Deque<Frame> ring = byMn.computeIfAbsent(mn, k -> new ArrayDeque<>());
        synchronized (ring) {
            if (ring.size() >= perDevice) {
                ring.pollFirst();
            }
            ring.addLast(frame);
        }
    }

    @Override
    public List<Frame> recent(String mn, int limit) {
        Deque<Frame> ring = byMn.get(mn);
        if (ring == null || limit <= 0) {
            return List.of();
        }
        List<Frame> out = new ArrayList<>(Math.min(limit, perDevice));
        synchronized (ring) {
            Iterator<Frame> it = ring.descendingIterator();
            while (it.hasNext() && out.size() < limit) {
                out.add(it.next());
            }
        }
        return out;
    }

    /** 档案删除后清掉。 */
    public void forget(String mn) {
        byMn.remove(mn);
    }
}
