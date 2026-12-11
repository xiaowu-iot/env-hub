package io.github.xiaowuiot.env.core.crypto;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KeyLimitsTest {

    @Test
    void validDaysWithinOneToTenYears() {
        assertThat(KeyLimits.validDays(1)).isEqualTo(1);
        assertThat(KeyLimits.validDays(90)).isEqualTo(90);
        assertThat(KeyLimits.validDays(3650)).isEqualTo(3650);
        // 为了"不过期"配成几万天：到期时间超出时间列范围，直接启动失败
        assertThatThrownBy(() -> KeyLimits.validDays(36500)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("eh.hj212.key.valid-days").hasMessageContaining("1~3650");
        assertThatThrownBy(() -> KeyLimits.validDays(0)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void graceHoursWithinOneToThirtyDays() {
        assertThat(KeyLimits.graceHours(1)).isEqualTo(1);
        assertThat(KeyLimits.graceHours(720)).isEqualTo(720);
        assertThatThrownBy(() -> KeyLimits.graceHours(0)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("previous-key-grace-hours");
        assertThatThrownBy(() -> KeyLimits.graceHours(721)).isInstanceOf(IllegalStateException.class);
    }
}
