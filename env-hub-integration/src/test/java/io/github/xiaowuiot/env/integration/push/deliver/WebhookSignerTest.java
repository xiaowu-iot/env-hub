package io.github.xiaowuiot.env.integration.push.deliver;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

class WebhookSignerTest {

    private static final String SECRET = "whsec_test";
    private static final String BODY = "{\"id\":\"1\",\"type\":\"rtd\"}";

    @Test
    void signatureIsHmacSha256OfTimestampDotBody() throws Exception {
        long ts = 1_764_835_200L;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expected = "sha256=" + HexFormat.of().formatHex(mac.doFinal((ts + "." + BODY).getBytes(StandardCharsets.UTF_8)));
        assertThat(WebhookSigner.sign(SECRET, ts, BODY)).isEqualTo(expected).hasSize(7 + 64);
    }

    @Test
    void verifyChecksBodyTimestampAndSecret() {
        Instant now = Instant.parse("2026-12-04T08:00:00Z");
        long ts = now.getEpochSecond();
        String sig = WebhookSigner.sign(SECRET, ts, BODY);
        Duration tolerance = Duration.ofMinutes(5);
        assertThat(WebhookSigner.verify(SECRET, String.valueOf(ts), sig, BODY, now, tolerance)).isTrue();
        // 篡改请求体
        assertThat(WebhookSigner.verify(SECRET, String.valueOf(ts), sig, BODY.replace("1", "2"), now, tolerance)).isFalse();
        // 密钥不对
        assertThat(WebhookSigner.verify("other", String.valueOf(ts), sig, BODY, now, tolerance)).isFalse();
        // 重放：时间戳过期
        assertThat(WebhookSigner.verify(SECRET, String.valueOf(ts), sig, BODY, now.plusSeconds(301), tolerance)).isFalse();
        assertThat(WebhookSigner.verify(SECRET, null, sig, BODY, now, tolerance)).isFalse();
        assertThat(WebhookSigner.verify(SECRET, "abc", sig, BODY, now, tolerance)).isFalse();
    }
}
