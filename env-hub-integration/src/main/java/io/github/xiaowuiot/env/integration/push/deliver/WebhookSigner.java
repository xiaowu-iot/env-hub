package io.github.xiaowuiot.env.integration.push.deliver;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Webhook 签名：
 * <pre>
 * X-EH-Timestamp: 1764837005                     （Unix 秒）
 * X-EH-Signature: sha256=十六进制小写(HMAC-SHA256(密钥, 时间戳 + "." + 请求体原文))
 * </pre>
 * 签名带上时间戳，接收方再检查时间戳在 ±5 分钟内，就能挡住重放。验签一定要用请求体<b>原始字节</b>，
 * 不要先解析 JSON 再序列化（字段顺序、空格变了签名就对不上）。
 */
public final class WebhookSigner {

    public static final String HEADER_TIMESTAMP = "X-EH-Timestamp";
    public static final String HEADER_SIGNATURE = "X-EH-Signature";
    public static final String HEADER_MESSAGE_ID = "X-EH-Message-Id";
    public static final String HEADER_BATCH_SIZE = "X-EH-Batch-Size";
    private static final String PREFIX = "sha256=";

    private WebhookSigner() {
    }

    public static String sign(String secret, long timestampSeconds, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestampSeconds + "." + body).getBytes(StandardCharsets.UTF_8));
            return PREFIX + HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 不可用", e);
        }
    }

    /**
     * 接收方验签（给对接方参考，也用于测试）。
     *
     * @param tolerance 允许的时间偏差
     */
    public static boolean verify(String secret, String timestampHeader, String signatureHeader, String body,
                                 Instant now, Duration tolerance) {
        if (timestampHeader == null || signatureHeader == null) {
            return false;
        }
        long ts;
        try {
            ts = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        if (Math.abs(now.getEpochSecond() - ts) > tolerance.toSeconds()) {
            return false;
        }
        byte[] expected = sign(secret, ts, body).getBytes(StandardCharsets.US_ASCII);
        // 定长比较，防止按字节逐个猜签名
        return MessageDigest.isEqual(expected, signatureHeader.trim().getBytes(StandardCharsets.US_ASCII));
    }
}
