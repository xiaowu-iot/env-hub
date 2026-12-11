package io.github.xiaowuiot.env.ai.model;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.platform.common.OutboundAddressPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 用本地 HTTP 服务模拟模型接口（不连真实接口）：重试、流式、错误映射。
 */
class HttpChatClientTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private HttpServer server;
    private HttpChatClient client;
    private final AtomicInteger calls = new AtomicInteger();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private volatile Responder responder;

    interface Responder {
        void respond(int call, com.sun.net.httpserver.HttpExchange ex) throws IOException;
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            responder.respond(calls.incrementAndGet(), ex);
            ex.close();
        });
        server.start();
        AiProperties.Model cfg = new AiProperties.Model();
        cfg.setRetryBackoff(Duration.ofMillis(10));
        cfg.setMaxRetryBackoff(Duration.ofMillis(50));
        cfg.setMaxAttempts(3);
        OutboundAddressPolicy.Settings outbound = new OutboundAddressPolicy.Settings();
        outbound.setAllowedHosts(List.of("127.0.0.1"));
        client = new HttpChatClient(cfg, new OutboundAddressPolicy(outbound), json);
    }

    @AfterEach
    void stop() {
        client.close();
        server.stop(0);
    }

    private ModelProfile profile(ChatProtocol protocol) {
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + (protocol == ChatProtocol.OPENAI ? "/v1" : "");
        return new ModelProfile(1, "本地", protocol, base, "sk-local", "test-model", null, Duration.ofSeconds(5), 512);
    }

    private static void send(com.sun.net.httpserver.HttpExchange ex, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", contentType);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Test
    void retriesOn429ThenStreamsAnthropicResponse() {
        responder = (call, ex) -> {
            if (call == 1) {
                ex.getResponseHeaders().add("retry-after", "0");
                send(ex, 429, "application/json", "{\"type\":\"error\",\"error\":{\"type\":\"rate_limit_error\",\"message\":\"slow down\"}}");
                return;
            }
            assertThat(ex.getRequestURI().getPath()).isEqualTo("/v1/messages");
            assertThat(ex.getRequestHeaders().getFirst("x-api-key")).isEqualTo("sk-local");
            send(ex, 200, "text/event-stream", """
                    event: message_start
                    data: {"type":"message_start","message":{"model":"test-model","usage":{"input_tokens":5}}}

                    event: content_block_start
                    data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}

                    event: content_block_delta
                    data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"正常"}}

                    event: message_delta
                    data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":2}}

                    event: message_stop
                    data: {"type":"message_stop"}

                    """);
        };
        List<String> deltas = new ArrayList<>();
        ChatResponse r = client.chat(profile(ChatProtocol.CLAUDE), ChatRequest.simple(CallPurpose.TEST, "s", "u", false),
                deltas::add);
        assertThat(calls.get()).isEqualTo(2);
        assertThat(r.text()).isEqualTo("正常");
        assertThat(deltas).containsExactly("正常");
        assertThat(r.usage()).isEqualTo(new TokenUsage(5, 2));
        assertThat(bodies.getLast()).contains("\"stream\":true").doesNotContain("temperature");
    }

    @Test
    void doesNotRetryClientErrors() {
        responder = (call, ex) -> send(ex, 401, "application/json", "{\"error\":{\"message\":\"Invalid API key\"}}");
        assertThatThrownBy(() -> client.chat(profile(ChatProtocol.OPENAI), ChatRequest.simple(CallPurpose.TEST, "s", "u", false), null))
                .isInstanceOfSatisfying(ModelCallException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(401);
                    assertThat(e.isRetryable()).isFalse();
                    assertThat(e.getMessage()).contains("Invalid API key").doesNotContain("sk-local");
                });
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void givesUpAfterMaxAttemptsOn5xx() {
        responder = (call, ex) -> send(ex, 503, "text/html", "<html>busy</html>");
        assertThatThrownBy(() -> client.chat(profile(ChatProtocol.OPENAI), ChatRequest.simple(CallPurpose.TEST, "s", "u", false), null))
                .isInstanceOf(ModelCallException.class);
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void nonStreamingOpenAi() {
        responder = (call, ex) -> {
            assertThat(ex.getRequestURI().getPath()).isEqualTo("/v1/chat/completions");
            assertThat(ex.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer sk-local");
            send(ex, 200, "application/json", """
                    {"model":"test-model","choices":[{"message":{"role":"assistant","content":"你好"},"finish_reason":"stop"}],
                     "usage":{"prompt_tokens":3,"completion_tokens":1}}""");
        };
        ChatResponse r = client.chat(profile(ChatProtocol.OPENAI), ChatRequest.simple(CallPurpose.TEST, "s", "u", false), null);
        assertThat(r.text()).isEqualTo("你好");
        assertThat(r.stopReason()).isEqualTo(StopReason.END);
    }
}
