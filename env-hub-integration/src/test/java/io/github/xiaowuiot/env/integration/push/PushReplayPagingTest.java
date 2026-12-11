package io.github.xiaowuiot.env.integration.push;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaowuiot.env.IntegrationTestApplication;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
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

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 按时段补推的条数上限在订阅范围过滤之后算：库里前面一大段是范围外的设备时，范围内的数据不能被截掉；
 * 分页读库时跨页的统计数据组照样拼完整。
 */
@SpringBootTest(classes = IntegrationTestApplication.class, properties = {
        "eh.integration.outbound.allow-loopback=true",
        "eh.integration.push.replay-max-messages=5"
})
@AutoConfigureMockMvc
class PushReplayPagingTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JsonMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    DataTables tables;
    @Autowired
    PushReplayService replay;

    private final String s = Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));
    private HttpServer server;
    private String admin;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", ex -> {
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, 2);
            try (OutputStream out = ex.getResponseBody()) {
                out.write("ok".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();
        admin = call(HttpMethod.POST, "/api/v1/auth/login", Map.of("username", "admin", "password", "Admin12345"),
                200).at("/data/tokens/accessToken").asString();
    }

    @AfterEach
    void tearDown() {
        replay.paging(2_000, 500);
        server.stop(0);
    }

    @Test
    void limitAppliesAfterScopeFilter() throws Exception {
        long siteA = id(call(HttpMethod.POST, "/api/v1/sites", Map.of("orgId", 1, "name", "补推甲" + s,
                "siteType", "WASTEWATER"), 200));
        long siteB = id(call(HttpMethod.POST, "/api/v1/sites", Map.of("orgId", 1, "name", "补推乙" + s,
                "siteType", "WASTEWATER"), 200));
        long dauA = dau(siteA, "RPA");
        long dauB = dau(siteB, "RPB");
        Instant hour = Instant.now().truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(3));

        // 实时数据：前面 1100 条是范围外的乙，后面 3 条是范围内的甲
        String rtd = tables.ensure(DataTables.Kind.RTD, hour);
        for (int i = 0; i < 1100; i++) {
            insertRtd(rtd, dauB, siteB, hour.plusMillis(i * 100L));
        }
        for (int i = 0; i < 3; i++) {
            insertRtd(rtd, dauA, siteA, hour.plusSeconds(200 + i));
        }
        // 分钟数据：甲 3 个时段 × 2 个因子，中间夹着乙
        String minute = tables.ensure(DataTables.Kind.MINUTE, hour);
        for (int m = 0; m < 3; m++) {
            Instant t = hour.plus(Duration.ofMinutes(m));
            for (String f : List.of("w01018", "w21003")) {
                insertStat(minute, dauA, siteA, f, t);
                insertStat(minute, dauB, siteB, f, t);
            }
        }

        long target = call(HttpMethod.POST, "/api/v1/push/targets", Map.of("name", "补推端" + s,
                "config", Map.of("type", "webhook", "url", "http://127.0.0.1:" + server.getAddress().getPort()
                        + "/hook")), 200).at("/data/id").asLong();
        long rtdSub = subscription(target, "data.rtd", Map.of("type", "SITE", "ids", List.of(siteA)), null);
        long statSub = subscription(target, "data.stat", Map.of("type", "SITE", "ids", List.of(siteA)), "MINUTE");
        long allSub = subscription(target, "data.rtd", Map.of("type", "ALL"), null);

        // 范围内的数采仪少：在 SQL 里筛
        assertReplay(rtdSub, hour, 3, false);
        assertReplay(statSub, hour, 3, false);

        // 范围内的数采仪多（这里把门槛压到 0 来模拟）：分页读出来在内存里筛，一页 7 行，统计数据组会跨页
        replay.paging(7, 0);
        assertReplay(rtdSub, hour, 3, false);
        assertReplay(statSub, hour, 3, false);

        // 全部范围：数据多于上限，截断并告知
        assertReplay(allSub, hour, 5, true);
    }

    private void assertReplay(long subscription, Instant hour, int queued, boolean truncated) throws Exception {
        JsonNode r = call(HttpMethod.POST, "/api/v1/push/replay", Map.of("subscriptionId", subscription,
                "begin", hour.toString(), "end", hour.plus(Duration.ofHours(1)).toString()), 200).get("data");
        assertThat(r.get("queued").asInt()).as(r.toString()).isEqualTo(queued);
        assertThat(r.get("truncated").asBoolean()).as(r.toString()).isEqualTo(truncated);
    }

    private long subscription(long target, String type, Map<String, Object> scope, String period) throws Exception {
        Map<String, Object> form = new java.util.HashMap<>(Map.of("name", type + scope.get("type") + Ids.next(),
                "targetId", target, "eventTypes", List.of(type), "scope", scope));
        if (period != null) {
            form.put("periods", List.of(period));
        }
        return call(HttpMethod.POST, "/api/v1/push/subscriptions", form, 200).at("/data/id").asLong();
    }

    private long dau(long site, String prefix) throws Exception {
        String mn = (prefix + s + "000000000000000000000").substring(0, 24);
        return id(call(HttpMethod.POST, "/api/v1/daus", Map.of("siteId", site, "mn", mn, "protocolVersion", "2017",
                "password", "123456"), 200));
    }

    private void insertRtd(String table, long dau, long site, Instant time) {
        LocalDateTime t = LocalDateTime.ofInstant(time, ZoneOffset.UTC);
        jdbc.update("insert into " + table + " (id, dau_id, site_id, data_time, received_at, refill, data_json) "
                        + "values (?, ?, ?, ?, ?, false, ?)", Ids.next(), dau, site, t, t,
                "{\"w01018\":{\"Rtd\":\"1.5\",\"Flag\":\"N\"}}");
    }

    private void insertStat(String table, long dau, long site, String factor, Instant time) {
        LocalDateTime t = LocalDateTime.ofInstant(time, ZoneOffset.UTC);
        jdbc.update("insert into " + table + " (dau_id, site_id, factor_code, data_time, v_avg, flag, refill, source, "
                + "received_at, updated_at) values (?, ?, ?, ?, 1.5, 'N', false, 'REPORT', ?, ?)", dau, site, factor, t,
                t, t);
    }

    private JsonNode call(HttpMethod method, String url, Object body, int expectedStatus) throws Exception {
        MockHttpServletRequestBuilder req = request(method, url).accept(MediaType.APPLICATION_JSON);
        if (admin != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + admin);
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
