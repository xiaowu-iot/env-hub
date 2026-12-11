package io.github.xiaowuiot.env.integration.push;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaowuiot.env.IntegrationTestApplication;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 推送中心端到端（H2、本机 Webhook 接收端）：
 * <ul>
 *   <li>订阅按数据类型、站点、周期、因子过滤，报文是标准格式、不带密码</li>
 *   <li>对端失败：就地重试后进死信，投递日志能查到；对端恢复后立即重试送达</li>
 *   <li>按时段补推：从库里读出入库的小时数据再推一遍，带 replay 标记</li>
 *   <li>预览、统计、平台监控的链路状态</li>
 * </ul>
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
class PushCenterIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JsonMapper json;
    @Autowired
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PushDispatcher dispatcher;

    private final String s = Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));
    private final List<JsonNode> received = new CopyOnWriteArrayList<>();
    private final AtomicInteger status = new AtomicInteger(200);
    private HttpServer server;
    private String admin;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", ex -> {
            byte[] body = ex.getRequestBody().readAllBytes();
            int code = status.get();
            if (code == 200) {
                received.add(json.readTree(new String(body, StandardCharsets.UTF_8)));
            }
            ex.sendResponseHeaders(code, 2);
            try (OutputStream out = ex.getResponseBody()) {
                out.write("ok".getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // 对端已关
            }
        });
        server.start();
        admin = login();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void subscriptionFiltersDeadLetterRetryAndReplay() throws Exception {
        long siteId = id(call(HttpMethod.POST, "/api/v1/sites", Map.of("orgId", 1, "name", "推送站点" + s,
                "siteType", "WASTEWATER"), 200));
        long otherSite = id(call(HttpMethod.POST, "/api/v1/sites", Map.of("orgId", 1, "name", "别的站点" + s,
                "siteType", "WASTEWATER"), 200));
        String mn = ("PUSH" + s + "000000000000000000").substring(0, 24);
        long dauId = id(call(HttpMethod.POST, "/api/v1/daus", Map.of("siteId", siteId, "mn", mn,
                "protocolVersion", "2017", "password", "123456"), 200));
        DeviceRef device = new DeviceRef(mn, dauId, siteId, "推送站点" + s, 1L);
        DeviceRef other = new DeviceRef("OTHER" + s, 99L, otherSite, "别的站点", 1L);

        JsonNode target = call(HttpMethod.POST, "/api/v1/push/targets", Map.of("name", "接收端" + s,
                "config", Map.of("type", "webhook", "url", "http://127.0.0.1:" + server.getAddress().getPort() + "/hook",
                        "secret", "hook-secret-1"), "maxAttempts", 2), 200).get("data");
        long targetId = target.get("id").asLong();
        // 秘密字段只写不读
        assertThat(target.at("/config/secret").asString()).isEqualTo("******");
        long subId = call(HttpMethod.POST, "/api/v1/push/subscriptions", Map.of("name", "小时 COD" + s,
                "targetId", targetId, "eventTypes", List.of("data.stat"),
                "scope", Map.of("type", "SITE", "ids", List.of(siteId)),
                "factorCodes", List.of("w01018"), "periods", List.of("HOUR")), 200).at("/data/id").asLong();
        JsonNode sub = call(HttpMethod.GET, "/api/v1/push/subscriptions/" + subId, null, 200).get("data");
        assertThat(sub.get("periods").get(0).asString()).isEqualTo("HOUR");
        assertThat(sub.get("factorCodes").get(0).asString()).isEqualTo("w01018");

        // ---- 过滤：周期、站点、因子 ----
        Instant hour = Instant.now().truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(2));
        Map<String, Map<String, String>> values = Map.of("w01018", Map.of("Avg", "25.6", "Flag", "N"),
                "w21003", Map.of("Avg", "1.2", "Flag", "N"));
        bus.publish(stat(device, HubEvent.Period.MINUTE, hour, values));
        bus.publish(stat(other, HubEvent.Period.HOUR, hour, values));
        bus.publish(new HubEvent.RtdReported(device, "2017", hour, false, values, Instant.now()));
        bus.publish(stat(device, HubEvent.Period.HOUR, hour, values));
        await().atMost(Duration.ofSeconds(10)).until(() -> received.size() >= 1);
        Thread.sleep(300);
        assertThat(received).hasSize(1);
        JsonNode msg = received.getFirst();
        assertThat(msg.get("type").asString()).isEqualTo("data.stat");
        assertThat(msg.at("/device/mn").asString()).isEqualTo(mn);
        assertThat(msg.at("/device/siteId").asString()).isEqualTo(String.valueOf(siteId));
        assertThat(msg.at("/data/period").asString()).isEqualTo("HOUR");
        assertThat(msg.at("/data/dataTime").asString()).isEqualTo(hour.toString());
        assertThat(msg.at("/data/values/w01018/Avg").asString()).isEqualTo("25.6");
        assertThat(msg.at("/data/values").has("w21003")).isFalse();
        assertThat(msg.toString()).doesNotContain("123456").doesNotContain("hook-secret-1");

        // ---- 对端失败 → 死信 → 恢复后立即重试 ----
        status.set(500);
        bus.publish(stat(device, HubEvent.Period.HOUR, hour.plus(Duration.ofHours(1)), values));
        await().atMost(Duration.ofSeconds(10)).until(() -> call(HttpMethod.GET,
                "/api/v1/push/outbox?targetId=" + targetId + "&status=DEAD", null, 200).at("/data/total").asLong() == 1);
        JsonNode dead = call(HttpMethod.GET, "/api/v1/push/outbox?targetId=" + targetId, null, 200)
                .at("/data/items/0");
        assertThat(dead.get("status").asString()).isEqualTo("DEAD");
        assertThat(dead.get("attempts").asInt()).isEqualTo(2);
        assertThat(dead.get("lastError").asString()).contains("500");
        assertThat(dead.get("eventType").asString()).isEqualTo("data.stat");
        assertThat(dead.get("mn").asString()).isEqualTo(mn);
        String deadId = dead.get("id").asString();
        status.set(200);
        call(HttpMethod.POST, "/api/v1/push/outbox/" + deadId + "/retry", null, 200);
        await().atMost(Duration.ofSeconds(10)).until(() -> received.size() >= 2);
        // 重发时消息 ID 不变，接收方据此幂等
        assertThat(received.get(1).get("id").asString()).isEqualTo(deadId);
        await().atMost(Duration.ofSeconds(5)).until(() -> call(HttpMethod.GET,
                "/api/v1/push/outbox?targetId=" + targetId, null, 200).at("/data/total").asLong() == 0);
        call(HttpMethod.POST, "/api/v1/push/outbox/123/retry", null, 404);

        // ---- 按时段补推：从库里读出入库的小时数据 ----
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            Long n = jdbc.queryForObject("select count(*) from eh_stat_hour_" + hour.toString().substring(0, 4)
                    + " where dau_id = ?", Long.class, dauId);
            return n != null && n >= 4;
        });
        int before = received.size();
        JsonNode replay = call(HttpMethod.POST, "/api/v1/push/replay", Map.of("subscriptionId", subId,
                "begin", hour.minus(Duration.ofHours(1)).toString(), "end", hour.plus(Duration.ofHours(3)).toString()),
                200).get("data");
        assertThat(replay.get("queued").asInt()).isEqualTo(2);
        assertThat(replay.get("truncated").asBoolean()).isFalse();
        await().atMost(Duration.ofSeconds(10)).until(() -> received.size() >= before + 2);
        JsonNode replayed = received.get(before);
        assertThat(replayed.at("/data/replay").asBoolean()).isTrue();
        assertThat(replayed.at("/data/values/w01018/Avg").asString()).isEqualTo("25.6");
        assertThat(replayed.at("/data/values").has("w21003")).isFalse();
        assertThat(replayed.at("/data/cn").asString()).isEqualTo("2061");
        // 只能补监测数据
        long rawSub = call(HttpMethod.POST, "/api/v1/push/subscriptions", Map.of("name", "上下线" + s,
                "targetId", targetId, "eventTypes", List.of("session.online"),
                "scope", Map.of("type", "ALL")), 200).at("/data/id").asLong();
        call(HttpMethod.POST, "/api/v1/push/replay", Map.of("subscriptionId", rawSub,
                "begin", hour.toString(), "end", hour.plus(Duration.ofHours(1)).toString()), 400);

        // ---- 统计、链路状态 ----
        dispatcher.flushStats();
        JsonNode stats = call(HttpMethod.GET, "/api/v1/push/stats?targetId=" + targetId + "&from="
                + Instant.now().minus(Duration.ofHours(1)) + "&to=" + Instant.now().plus(Duration.ofMinutes(2)),
                null, 200).get("data");
        assertThat(stats.get("success").asLong() + stats.get("failure").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(dispatcher.links()).anyMatch(l -> l.category().equals("push")
                && l.id().equals(String.valueOf(targetId)) && l.state() != LinkStatus.State.STOPPED);
        JsonNode targets = call(HttpMethod.GET, "/api/v1/push/targets", null, 200).get("data");
        assertThat(targets.findValuesAsString("name")).contains("接收端" + s);
    }

    @Test
    void previewAndValidation() throws Exception {
        JsonNode preview = call(HttpMethod.POST, "/api/v1/push/subscriptions/preview", Map.of(
                "eventType", "data.rtd", "factorCodes", List.of("w01018"),
                "filters", List.of(Map.of("field", "data.values.w01018.Rtd", "op", "GT", "value", 10)),
                "template", Map.of("fields", List.of(Map.of("source", "device.mn", "target", "mn"),
                        Map.of("source", "data.values.w01018.Rtd", "target", "cod")))), 200).get("data");
        assertThat(preview.get("matched").asBoolean()).isTrue();
        assertThat(preview.at("/standard/type").asString()).isEqualTo("data.rtd");
        assertThat(preview.at("/rendered/cod").asString()).isEqualTo("25.6");
        assertThat(preview.at("/rendered").has("id")).isTrue();
        // 原始报文的样例也不带密码
        JsonNode raw = call(HttpMethod.POST, "/api/v1/push/subscriptions/preview", Map.of("eventType", "raw"), 200)
                .get("data");
        assertThat(raw.at("/standard/data/frame").asString()).contains("PW=******").doesNotContain("123456");
        // 未知类型、未知周期、条件写错当场报错
        call(HttpMethod.POST, "/api/v1/push/subscriptions/preview", Map.of("eventType", "nope"), 400);
        long targetId = call(HttpMethod.POST, "/api/v1/push/targets", Map.of("name", "校验" + s,
                "config", Map.of("type", "webhook", "url", "http://127.0.0.1:" + server.getAddress().getPort()
                        + "/hook")), 200).at("/data/id").asLong();
        call(HttpMethod.POST, "/api/v1/push/subscriptions", Map.of("name", "坏周期" + s, "targetId", targetId,
                "eventTypes", List.of("data.stat"), "scope", Map.of("type", "ALL"), "periods", List.of("WEEK")), 400);
        call(HttpMethod.POST, "/api/v1/push/subscriptions", Map.of("name", "坏条件" + s, "targetId", targetId,
                "eventTypes", List.of("data.stat"), "scope", Map.of("type", "ALL"),
                "filters", List.of(Map.of("field", "data.values.w01018.Avg", "op", "GT", "value", "abc"))), 400);
        JsonNode test = call(HttpMethod.POST, "/api/v1/push/targets/" + targetId + "/test", null, 200).get("data");
        assertThat(test.get("success").asBoolean()).isTrue();
        assertThat(received).anyMatch(m -> "test".equals(m.get("type").asString()));
    }

    private static HubEvent stat(DeviceRef d, HubEvent.Period period, Instant at, Map<String, Map<String, String>> v) {
        String cn = switch (period) {
            case MINUTE -> "2051";
            case HOUR -> "2061";
            case DAY -> "2031";
        };
        return new HubEvent.StatReported(d, "2017", cn, period, at, false, false, null, v, Instant.now());
    }

    private String login() throws Exception {
        return call(HttpMethod.POST, "/api/v1/auth/login", Map.of("username", "admin", "password", "Admin12345"), 200,
                null).at("/data/tokens/accessToken").asString();
    }

    private JsonNode call(HttpMethod method, String url, Object body, int expectedStatus) throws Exception {
        return call(method, url, body, expectedStatus, admin);
    }

    private JsonNode call(HttpMethod method, String url, Object body, int expectedStatus, String token)
            throws Exception {
        MockHttpServletRequestBuilder req = request(method, url).accept(MediaType.APPLICATION_JSON);
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        MvcResult result = mvc.perform(req).andReturn();
        String text = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(result.getResponse().getStatus()).as("%s %s -> %s", method, url, text).isEqualTo(expectedStatus);
        return text.isEmpty() ? json.createObjectNode() : json.readTree(text);
    }

    private static long id(JsonNode response) {
        return Long.parseLong(response.get("data").asString());
    }
}
