package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.integration.forward.ForwardTypes.DataType;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.Mode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 上级 1014 换钥只认「重组 + 目标 2025 + 用当前上级密钥加密」；上级提取、补发的时间段上限。
 * （用当前密钥加密的 1014 能换钥，见 {@code ForwardIntegrationTest}）
 */
class KeyRotationRuleTest {

    private static final byte[] KEY = "Ab3dEf7hJk9mNp2q".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] OLD = "Zx8cVb6nM4lK2jH0".getBytes(StandardCharsets.US_ASCII);

    @Test
    void onlyEncryptedRotationWithTheCurrentKeyOnRebuild2025() {
        assertThat(TargetRuntime.trustedKeyRotation(Mode.REBUILD, "2025", true, KEY, KEY)).isTrue();
        // 明文 1014（中间人能伪造）
        assertThat(TargetRuntime.trustedKeyRotation(Mode.REBUILD, "2025", false, null, KEY)).isFalse();
        // 用别的密钥加密
        assertThat(TargetRuntime.trustedKeyRotation(Mode.REBUILD, "2025", true, OLD, KEY)).isFalse();
        // 2017 目标、原样透传没有上级密钥
        assertThat(TargetRuntime.trustedKeyRotation(Mode.REBUILD, "2017", true, KEY, KEY)).isFalse();
        assertThat(TargetRuntime.trustedKeyRotation(Mode.RAW, "AUTO", true, KEY, KEY)).isFalse();
        assertThat(TargetRuntime.trustedKeyRotation(Mode.REBUILD, "2025", true, KEY, null)).isFalse();
    }

    @Test
    void spanLimitsPerDataType() {
        assertThat(DataType.MINUTE.maxSpan()).isEqualTo(Duration.ofDays(31));
        assertThat(DataType.RTD.maxSpan()).isEqualTo(Duration.ofDays(31));
        assertThat(DataType.HOUR.maxSpan()).isEqualTo(Duration.ofDays(366));
        assertThat(DataType.DAY.maxSpan()).isEqualTo(Duration.ofDays(5 * 366));
    }
}
