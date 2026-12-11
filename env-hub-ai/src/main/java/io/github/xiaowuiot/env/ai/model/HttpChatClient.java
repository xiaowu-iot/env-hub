package io.github.xiaowuiot.env.ai.model;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.platform.common.OutboundAddressPolicy;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * 用 JDK {@link HttpClient} 直连模型接口（不引入各家 SDK：协议就两种，自己掌控超时、重试和日志更踏实）。
 * <ul>
 *   <li>重试：只对网络错误、超时、408/409/429/5xx 重试，指数退避加抖动，尊重 Retry-After；
 *       流式响应一旦已经往外推过文字就不再重试，避免用户看到重复内容</li>
 *   <li>超时：档案里的超时是整个调用的上限。流式读取时 HttpClient 自带的超时只管到响应头，
 *       所以另有看门狗到点关掉响应流，防止对端卡住不发数据时线程一直挂着</li>
 *   <li>并发上限由上层 {@code ModelGateway} 控制</li>
 * </ul>
 */
@Slf4j
public class HttpChatClient implements ChatClient, AutoCloseable {

    private final AiProperties.Model config;
    private final OutboundAddressPolicy outbound;
    private final JsonMapper json;
    private final HttpClient http;
    private final Map<ChatProtocol, ProtocolAdapter> adapters = new EnumMap<>(ChatProtocol.class);
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("eh-ai-watchdog").factory());

    public HttpChatClient(AiProperties.Model config, OutboundAddressPolicy outbound, JsonMapper json) {
        this.config = config;
        this.outbound = outbound;
        this.json = json;
        this.http = HttpClient.newBuilder()
                .connectTimeout(config.getConnectTimeout())
                // 不跟随重定向：跳转目标绕过了出站地址检查，而且请求头里带着 key
                .followRedirects(HttpClient.Redirect.NEVER)
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
        adapters.put(ChatProtocol.OPENAI, new OpenAiAdapter(json));
        adapters.put(ChatProtocol.CLAUDE, new AnthropicAdapter(json));
    }

    public ProtocolAdapter adapter(ChatProtocol protocol) {
        return adapters.get(protocol);
    }

    @Override
    public ChatResponse chat(ModelProfile profile, ChatRequest request, StreamListener listener) {
        ProtocolAdapter adapter = adapter(profile.protocol());
        URI uri = adapter.endpoint(profile);
        // 每次调用都查：地址由管理员填写，DNS 结果也会变；内网模型（本机 Ollama）在 eh.ai.outbound 里放行
        outbound.violation(uri.toString()).ifPresent(problem -> {
            throw new ModelCallException(ModelCallException.Kind.NETWORK, 0, false, problem, null, null);
        });
        String body = json.writeValueAsString(adapter.requestBody(profile, request, listener != null));
        int maxAttempts = Math.max(1, config.getMaxAttempts());
        for (int attempt = 1; ; attempt++) {
            AtomicBoolean emitted = new AtomicBoolean();
            try {
                return listener == null ? once(adapter, profile, uri, body)
                        : streamed(adapter, profile, uri, body, listener, emitted);
            } catch (ModelCallException e) {
                if (!e.isRetryable() || emitted.get() || attempt >= maxAttempts) {
                    throw e;
                }
                Duration wait = backoff(attempt, e.getRetryAfter());
                log.info("模型 {}（{}）调用失败，{} 毫秒后第 {} 次重试：{}", profile.name(), profile.model(),
                        wait.toMillis(), attempt + 1, e.getMessage());
                sleep(wait);
            }
        }
    }

    private ChatResponse once(ProtocolAdapter adapter, ModelProfile profile, URI uri, String body) {
        HttpResponse<String> resp = send(request(adapter, profile, uri, body), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() / 100 != 2) {
            throw httpError(adapter, resp.statusCode(), resp.body(), resp.headers().firstValue("retry-after").orElse(null));
        }
        try {
            return adapter.parseResponse(json.readTree(resp.body()));
        } catch (JacksonException e) {
            throw ModelCallException.protocol(Messages.get("ai.http.badJson"), e);
        }
    }

    private ChatResponse streamed(ProtocolAdapter adapter, ModelProfile profile, URI uri, String body,
                                  StreamListener listener, AtomicBoolean emitted) {
        HttpResponse<Stream<String>> resp = send(request(adapter, profile, uri, body), HttpResponse.BodyHandlers.ofLines());
        try (Stream<String> lines = resp.body()) {
            if (resp.statusCode() / 100 != 2) {
                String text = String.join("\n", lines.limit(200).toList());
                throw httpError(adapter, resp.statusCode(), text, resp.headers().firstValue("retry-after").orElse(null));
            }
            ProtocolAdapter.StreamAccumulator acc = adapter.newStream(listener);
            SseParser parser = new SseParser(acc::onEvent);
            AtomicBoolean timedOut = new AtomicBoolean();
            ScheduledFuture<?> guard = watchdog.schedule(() -> {
                timedOut.set(true);
                lines.close();
            }, profile.timeout().toMillis(), TimeUnit.MILLISECONDS);
            try {
                lines.forEach(line -> {
                    parser.line(line);
                    emitted.set(acc.emitted());
                });
                parser.finish();
            } catch (UncheckedIOException | IllegalStateException e) {
                if (timedOut.get()) {
                    throw new ModelCallException(ModelCallException.Kind.TIMEOUT, 0, true,
                            Messages.get("ai.http.streamTimeout", String.valueOf(profile.timeout().toSeconds())), null, e);
                }
                throw new ModelCallException(ModelCallException.Kind.NETWORK, 0, true, Messages.get("ai.http.streamBroken", String.valueOf(e.getMessage())),
                        null, e);
            } finally {
                guard.cancel(false);
                emitted.set(acc.emitted());
            }
            if (timedOut.get() && !acc.completed()) {
                throw new ModelCallException(ModelCallException.Kind.TIMEOUT, 0, true,
                        Messages.get("ai.http.streamTimeout", String.valueOf(profile.timeout().toSeconds())), null, null);
            }
            return acc.result();
        }
    }

    private HttpRequest request(ProtocolAdapter adapter, ModelProfile profile, URI uri, String body) {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                .timeout(profile.timeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        adapter.headers(profile).forEach(b::header);
        return b.build();
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return http.send(request, handler);
        } catch (HttpConnectTimeoutException e) {
            throw new ModelCallException(ModelCallException.Kind.NETWORK, 0, true, Messages.get("ai.http.connectTimeout"), null, e);
        } catch (HttpTimeoutException e) {
            throw new ModelCallException(ModelCallException.Kind.TIMEOUT, 0, true, Messages.get("ai.http.timeout"), null, e);
        } catch (ConnectException e) {
            throw new ModelCallException(ModelCallException.Kind.NETWORK, 0, true, Messages.get("ai.http.unreachable", request.uri().getHost()),
                    null, e);
        } catch (IOException e) {
            throw new ModelCallException(ModelCallException.Kind.NETWORK, 0, true, Messages.get("ai.http.error", String.valueOf(e.getMessage())), null, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelCallException(ModelCallException.Kind.NETWORK, 0, false, Messages.get("ai.http.interrupted"), null, e);
        }
    }

    private static ModelCallException httpError(ProtocolAdapter adapter, int status, String body, String retryAfter) {
        return ModelCallException.http(status, Messages.get("ai.http.status", String.valueOf(status), adapter.errorMessage(body)), parseRetryAfter(retryAfter));
    }

    static Duration parseRetryAfter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Duration.ofSeconds(Math.clamp(Long.parseLong(value.strip()), 0, 120));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Duration backoff(int attempt, Duration retryAfter) {
        if (retryAfter != null) {
            return retryAfter.compareTo(config.getMaxRetryBackoff()) > 0 ? config.getMaxRetryBackoff() : retryAfter;
        }
        long base = Math.min(config.getRetryBackoff().toMillis() << Math.min(attempt - 1, 10),
                config.getMaxRetryBackoff().toMillis());
        // ±20% 抖动：多个调用同时失败时别在同一时刻一起重试
        long jitter = (long) (base * 0.2 * (ThreadLocalRandom.current().nextDouble() * 2 - 1));
        return Duration.ofMillis(Math.max(0, base + jitter));
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelCallException(ModelCallException.Kind.NETWORK, 0, false, Messages.get("ai.http.retryInterrupted"), null, e);
        }
    }

    @Override
    public void close() {
        watchdog.shutdownNow();
        http.close();
    }
}
