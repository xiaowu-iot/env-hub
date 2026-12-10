package io.github.xiaowuiot.env.integration.push.deliver;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.integration.push.PushMessage;
import io.github.xiaowuiot.env.integration.push.PushTargetConfig;
import io.github.xiaowuiot.env.integration.support.OutboundGuard;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Webhook 投递：POST JSON。单条模式一次一条；批量模式一次一个 JSON 数组，整批成功或整批失败。
 * <p>
 * 结果判断：2xx 成功；408、429、5xx、超时、连不上值得重试；其余 4xx 说明对方明确不收（地址错、验签失败、格式不认），
 * 重试也没用，直接进死信等人处理。
 */
public final class WebhookDeliverer implements Deliverer {

    /** 这些头由 HttpClient 自己管，用户配了也不能覆盖。 */
    private static final Set<String> RESTRICTED = Set.of("connection", "content-length", "expect", "host", "upgrade",
            "content-type", "x-eh-timestamp", "x-eh-signature", "x-eh-message-id", "x-eh-batch-size");

    /** 应答体只读这么多（失败时摘要进错误信息），对端回一个巨大的应答不能把内存撑爆。 */
    static final int MAX_RESPONSE_BYTES = 4096;

    private final PushTargetConfig.Webhook config;
    private final HttpClient http;
    private final Clock clock;
    private final OutboundGuard guard;
    private final URI uri;
    private final int maxBatch;

    public WebhookDeliverer(PushTargetConfig.Webhook config, HttpClient http, Clock clock, int maxBatchLimit,
                            OutboundGuard guard) {
        this.config = config;
        this.http = http;
        this.clock = clock;
        this.guard = guard;
        this.uri = URI.create(config.url().trim());
        this.maxBatch = config.batch() ? Math.clamp(config.batchSize(), 1, Math.max(1, maxBatchLimit)) : 1;
    }

    @Override
    public int maxBatch() {
        return maxBatch;
    }

    @Override
    public boolean atomicBatch() {
        return config.batch();
    }

    @Override
    public Result deliver(List<PushMessage> batch) {
        long start = System.nanoTime();
        String body = config.batch()
                ? batch.stream().map(PushMessage::payload).collect(Collectors.joining(",", "[", "]"))
                : batch.getFirst().payload();
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(config.timeoutMs()))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("User-Agent", "env-hub");
        if (config.batch()) {
            request.header(WebhookSigner.HEADER_BATCH_SIZE, String.valueOf(batch.size()));
        } else {
            request.header(WebhookSigner.HEADER_MESSAGE_ID, String.valueOf(batch.getFirst().id()));
        }
        if (config.secret() != null && !config.secret().isEmpty()) {
            long ts = clock.instant().getEpochSecond();
            request.header(WebhookSigner.HEADER_TIMESTAMP, String.valueOf(ts));
            request.header(WebhookSigner.HEADER_SIGNATURE, WebhookSigner.sign(config.secret(), ts, body));
        }
        config.headers().forEach((k, v) -> {
            if (!RESTRICTED.contains(k.toLowerCase(Locale.ROOT))) {
                request.header(k, v);
            }
        });
        int expected = config.batch() ? batch.size() : 1;
        try {
            guard.requireAllowed(uri.getHost());
            HttpResponse<InputStream> response = http.send(
                    request.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            String responseHead = readHead(response.body());
            Duration latency = Duration.ofNanos(System.nanoTime() - start);
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return Result.success(expected, latency);
            }
            boolean retryable = status == 408 || status == 429 || status >= 500;
            return Result.failure(0, "HTTP " + status + abbreviate(responseHead), retryable, latency);
        } catch (BizException e) {
            // 地址被出站规则拒绝：配置问题，重试没有意义
            return Result.failure(0, e.getMessage(), false, Duration.ofNanos(System.nanoTime() - start));
        } catch (UncheckedIOException e) {
            return Result.failure(0, Messages.get("push.deliver.webhookConnect", String.valueOf(e.getMessage())), true, Duration.ofNanos(System.nanoTime() - start));
        } catch (HttpTimeoutException e) {
            return Result.failure(0, Messages.get("push.deliver.webhookTimeout", String.valueOf(config.timeoutMs())), true, Duration.ofNanos(System.nanoTime() - start));
        } catch (IOException e) {
            return Result.failure(0, Messages.get("push.deliver.webhookConnect", String.valueOf(e)), true, Duration.ofNanos(System.nanoTime() - start));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failure(0, Messages.get("push.deliver.interrupted"), true, Duration.ofNanos(System.nanoTime() - start));
        } catch (IllegalArgumentException e) {
            // 用户配的请求头不合法（含换行等）：配置问题，不重试
            return Result.failure(0, Messages.get("push.deliver.webhookBadRequest", String.valueOf(e.getMessage())), false, Duration.ofNanos(System.nanoTime() - start));
        }
    }

    /** 读应答体的开头，其余丢弃（关闭流时 HttpClient 会断开这条连接，不会把剩下的读完）。 */
    static String readHead(InputStream in) throws IOException {
        try (in) {
            return new String(in.readNBytes(MAX_RESPONSE_BYTES), StandardCharsets.UTF_8);
        }
    }

    private static String abbreviate(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String s = body.strip().replaceAll("\\s+", " ");
        return Messages.get("push.deliver.bodyPrefix", s.length() > 200 ? s.substring(0, 200) + "…" : s);
    }
}
