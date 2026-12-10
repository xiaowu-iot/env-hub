package io.github.xiaowuiot.env.integration.push.deliver;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaowuiot.env.integration.IntegrationProperties;
import io.github.xiaowuiot.env.integration.push.PushMessage;
import io.github.xiaowuiot.env.integration.push.PushTargetConfig;
import io.github.xiaowuiot.env.integration.support.OutboundGuard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class WebhookDelivererTest {

    private final AtomicInteger requests = new AtomicInteger();
    private HttpServer server;
    private DelivererFactory factory;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", ex -> {
            requests.incrementAndGet();
            ex.getRequestBody().readAllBytes();
            // 对端故障时回一个 8MB 的错误页
            ex.sendResponseHeaders(500, 0);
            try (OutputStream out = ex.getResponseBody()) {
                byte[] chunk = "内网管理页面".repeat(1000).getBytes();
                for (int written = 0; written < 8 * 1024 * 1024; written += chunk.length) {
                    out.write(chunk);
                }
            } catch (IOException e) {
                // 客户端只读开头就断开，写不进去是预期的
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        if (factory != null) {
            factory.destroy();
        }
        server.stop(0);
    }

    private PushTargetConfig.Webhook config() {
        return new PushTargetConfig.Webhook("http://127.0.0.1:" + server.getAddress().getPort() + "/hook", Map.of(),
                null, 3000, false, null);
    }

    private static PushMessage message() {
        return new PushMessage(1, 1, 1L, "rtd", "88888880000001", null, Instant.now(), "{\"id\":\"1\"}", 0);
    }

    @Test
    void loopbackTargetIsRefusedBeforeAnyRequestAndNotRetried() {
        factory = new DelivererFactory(new IntegrationProperties(), Clock.systemUTC(),
                new OutboundGuard(new IntegrationProperties.Outbound()));

        Deliverer.Result r = factory.create(config(), "t").deliver(List.of(message()));

        assertThat(r.success()).isFalse();
        assertThat(r.retryable()).isFalse();
        assertThat(r.error()).contains("127.0.0.1").contains("allow-loopback");
        assertThat(requests.get()).isZero();
    }

    @Test
    void hugeErrorResponseIsReadOnlyPartially() {
        factory = new DelivererFactory(new IntegrationProperties(), Clock.systemUTC(), OutboundGuard.permitAll());

        Deliverer.Result r = factory.create(config(), "t").deliver(List.of(message()));

        assertThat(r.success()).isFalse();
        assertThat(r.retryable()).isTrue();
        assertThat(r.error()).startsWith("HTTP 500").hasSizeLessThan(300);
    }

    @Test
    void readHeadStopsAtTheLimit() throws IOException {
        byte[] big = new byte[WebhookDeliverer.MAX_RESPONSE_BYTES * 10];
        assertThat(WebhookDeliverer.readHead(new ByteArrayInputStream(big)))
                .hasSize(WebhookDeliverer.MAX_RESPONSE_BYTES);
    }
}
