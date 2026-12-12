package io.github.xiaowuiot.env.integration.push;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaowuiot.env.IntegrationTestApplication;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 应用上下文停止后又启动：推送中心的 outbox 写入线程重新打开，对端失败的消息照样落库，对端恢复后补送。
 */
@SpringBootTest(classes = IntegrationTestApplication.class, properties = {
        "eh.integration.outbound.allow-loopback=true",
        "eh.integration.push.backoff-initial=PT0.05S",
        "eh.integration.push.backoff-max=PT0.2S",
        "eh.integration.push.inline-retries=1",
        "eh.integration.push.outbox-poll-interval=PT0.2S",
        "eh.integration.push.breaker-failure-threshold=100"
})
@AutoConfigureMockMvc
class PushRestartTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JsonMapper json;
    @Autowired
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ConfigurableApplicationContext context;
    @Autowired
    PushDispatcher dispatcher;

    @Test
    void failedMessagesGoToOutboxAfterStopAndStart() throws Exception {
        context.stop();
        assertThat(dispatcher.isRunning()).isFalse();
        context.start();
        assertThat(dispatcher.isRunning()).isTrue();

        String s = Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));
        List<String> received = new CopyOnWriteArrayList<>();
        AtomicInteger status = new AtomicInteger(500);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", ex -> {
            byte[] body = ex.getRequestBody().readAllBytes();
            int code = status.get();
            if (code == 200) {
                received.add(new String(body, StandardCharsets.UTF_8));
            }
            ex.sendResponseHeaders(code, 2);
            try (OutputStream out = ex.getResponseBody()) {
                out.write("ok".getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // 对端已关
            }
        });
        server.start();
        try {
            String admin = login();
            long siteId = id(call(admin, HttpMethod.POST, "/api/v1/sites", Map.of("orgId", 1, "name", "重启推送" + s,
                    "siteType", "WASTEWATER")));
            String mn = ("RP" + s + "000000000000000000000000").substring(0, 24);
            long dauId = id(call(admin, HttpMethod.POST, "/api/v1/daus", Map.of("siteId", siteId, "mn", mn,
                    "protocolVersion", "2017")));
            long targetId = call(admin, HttpMethod.POST, "/api/v1/push/targets", Map.of("name", "重启接收端" + s,
                    "config", Map.of("type", "webhook", "url", "http://127.0.0.1:" + server.getAddress().getPort()
                            + "/hook"), "maxAttempts", 50)).at("/data/id").asLong();
            call(admin, HttpMethod.POST, "/api/v1/push/subscriptions", Map.of("name", "重启实时" + s,
                    "targetId", targetId, "eventTypes", List.of("data.rtd"),
                    "scope", Map.of("type", "SITE", "ids", List.of(siteId))));

            DeviceRef device = new DeviceRef(mn, dauId, siteId, "重启推送" + s, 1L);
            bus.publish(new HubEvent.RtdReported(device, "2017", Instant.now(), false,
                    Map.of("w01018", Map.of("Rtd", "25.6", "Flag", "N")), Instant.now()));

            // 对端失败：消息经 outbox 写入线程落库（重启前这一步会被丢掉）
            await().atMost(Duration.ofSeconds(15)).until(() -> jdbc.queryForObject(
                    "select count(*) from eh_push_outbox where mn = ?", Long.class, mn) >= 1);

            // 对端恢复：从 outbox 补送
            status.set(200);
            await().atMost(Duration.ofSeconds(20)).until(() -> received.stream().anyMatch(b -> b.contains(mn)));
        } finally {
            server.stop(0);
        }
    }

    private String login() throws Exception {
        return call(null, HttpMethod.POST, "/api/v1/auth/login", Map.of("username", "admin",
                "password", "Admin12345")).at("/data/tokens/accessToken").asString();
    }

    private JsonNode call(String token, HttpMethod method, String url, Object body) throws Exception {
        var req = request(method, url).accept(MediaType.APPLICATION_JSON);
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        MvcResult r = mvc.perform(req).andReturn();
        String text = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(r.getResponse().getStatus()).as("%s %s -> %s", method, url, text).isEqualTo(200);
        return json.readTree(text);
    }

    private static long id(JsonNode response) {
        return Long.parseLong(response.get("data").asString());
    }
}
