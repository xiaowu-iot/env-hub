package io.github.xiaowuiot.env.access.registry;

import org.junit.jupiter.api.Test;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;

class DeviceRegistryTest {

    /**
     * 换着 MN 一直发：待审核列表到上限后不再增长，已在列表里的照常计数
     */
    @Test
    void pendingListIsCapped() {
        DeviceRegistry r = new DeviceRegistry(Clock.systemUTC());
        for (int i = 0; i < DeviceRegistry.MAX_PENDING + 50; i++) {
            r.seenUnknown("MN" + i, "1.2.3.4:5", "PENDING");
        }
        assertThat(r.pending()).hasSize(DeviceRegistry.MAX_PENDING);
        assertThat(r.acceptsUnknown("MN-new")).isFalse();
        assertThat(r.seenUnknown("MN-new", null, "PENDING")).isFalse();

        assertThat(r.acceptsUnknown("MN0")).isTrue();
        r.seenUnknown("MN0", null, "PENDING");
        assertThat(r.pending()).filteredOn(p -> p.mn().equals("MN0")).singleElement()
                .extracting(PendingDevice::frameCount).isEqualTo(2L);
    }
}
