package io.github.xiaowuiot.env.access.raw;

import io.github.xiaowuiot.env.core.device.FrameMonitor.Frame;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 报文监视的内存有总量上限：超了按最久没有报文的整台淘汰；单帧截短；每台帧数不超过 1000
 */
class RecentFramesLimitTest {

    private static Frame frame(int chars) {
        return new Frame(Instant.now(), "UP", "#".repeat(chars), true, false, false, "2011", true);
    }

    @Test
    void totalBytesAreCappedOldestDeviceGoesFirst() {
        // 每帧 1000 字符约 2 KB，上限 100 KB：大约 50 帧
        RecentFrames r = new RecentFrames(200, 100_000, 1000);
        for (int d = 0; d < 20; d++) {
            for (int i = 0; i < 10; i++) {
                r.add("MN" + d, frame(5000));
            }
        }
        assertThat(r.bytes()).isLessThanOrEqualTo(100_000);
        // 单帧截成 1000 个字符
        assertThat(r.recent("MN19", 1).get(0).frame()).hasSize(1000);
        // 最近写的还在，最早的被淘汰
        assertThat(r.recent("MN19", 100)).hasSize(10);
        assertThat(r.recent("MN0", 100)).isEmpty();
        // 删除档案后计数跟着减
        long before = r.bytes();
        r.forget("MN19");
        assertThat(r.bytes()).isLessThan(before);
    }

    @Test
    void perDeviceFramesAreCapped() {
        RecentFrames r = new RecentFrames(100_000, 0, 10);
        assertThat(r.perDevice()).isEqualTo(RecentFrames.MAX_PER_DEVICE);
        for (int i = 0; i < 1500; i++) {
            r.add("MN", frame(5));
        }
        assertThat(r.recent("MN", 5000)).hasSize(RecentFrames.MAX_PER_DEVICE);
        // 环形缓冲挤掉旧帧时字节数也跟着减，不会只增不减
        assertThat(r.bytes()).isEqualTo(RecentFrames.MAX_PER_DEVICE * (5L * 2 + RecentFrames.FRAME_OVERHEAD));
    }
}
