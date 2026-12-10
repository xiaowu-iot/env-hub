package io.github.xiaowuiot.env.access.crypto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class LocalKeyVaultTest {

    @TempDir
    Path dir;

    @Test
    void rotateKeepsPreviousKeyDuringGracePeriod() throws Exception {
        Path master = dir.resolve("keys/master.key");
        Instant t0 = Instant.parse("2026-12-10T00:00:00Z");
        LocalKeyVault vault = new LocalKeyVault(master, Clock.fixed(t0, ZoneOffset.UTC), Duration.ofDays(90),
                Duration.ofHours(24));
        assertThat(master).exists();
        // 主密钥文件里没有设备密钥
        assertThat(Files.readString(master)).doesNotContain("1234567890abcdef");

        vault.put("MN1", "1234567890abcdef", null);
        assertThat(vault.keys("MN1")).singleElement()
                .satisfies(k -> assertThat(new String(k, StandardCharsets.US_ASCII)).isEqualTo("1234567890abcdef"));
        assertThat(vault.info("MN1")).hasValueSatisfying(i -> {
            // SHA-256 前 8 位十六进制，不露密钥字符
            assertThat(i.fingerprint()).isEqualTo("8E9916C5");
            assertThat(i.expiresAt()).isEqualTo(t0.plus(Duration.ofDays(90)));
        });

        vault.rotate("MN1", "abcdefghijklmnop", "20261210080000000");
        assertThat(vault.keys("MN1")).extracting(k -> new String(k, StandardCharsets.US_ASCII))
                .containsExactly("abcdefghijklmnop", "1234567890abcdef");

        // 同一个主密钥文件，新实例照样能用；过渡期过后只剩新密钥
        LocalKeyVault later = new LocalKeyVault(master, Clock.fixed(t0.plus(Duration.ofHours(25)), ZoneOffset.UTC),
                Duration.ofDays(90), Duration.ofHours(24));
        later.rotate("MN2", "abcdefghijklmnop", null);
        assertThat(later.keys("MN2")).hasSize(1);
        assertThat(vault.keys("NONE")).isEmpty();
    }
}
