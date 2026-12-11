package io.github.xiaowuiot.env;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.platform.alarm.AlarmEngine;
import io.github.xiaowuiot.env.simulator.Simulator;
import io.github.xiaowuiot.env.simulator.SimulatorOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 端到端（报警）：模拟器超标场景 → 内置超标规则报警 → 通知发到 Webhook、记进发送记录 → 页面确认、关闭；
 * 离线场景 → 离线报警 → 重新上线自动恢复。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eh.hj212.port=0",
        "eh.media.port=0",
        "eh.platform.notify.outbound.allowed-hosts=127.0.0.1",
        "eh.platform.security.bootstrap-admin-password=" + AlarmEndToEndTest.ADMIN_PASSWORD,
        "logging.file.name="
})
class AlarmEndToEndTest {

    static final String ADMIN_PASSWORD = "E2e-Alarm-12345";

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void dataDir(DynamicPropertyRegistry registry) {
        registry.add("eh.data-dir", () -> dataDir.toString());
    }

    @Value("${local.server.port}")
    int httpPort;
    @Autowired
    Hj212AccessService access;
    @Autowired
    AlarmEngine engine;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JsonMapper json;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<Simulator> simulators = new CopyOnWriteArrayList<>();
    private String token;

    @AfterEach
    void tearDown() {
        simulators.forEach(Simulator::close);
    }

    @Test
    void overLimitNotifyAndOffline() throws Exception {
        token = login();
        List<String> received = new CopyOnWriteArrayList<>();
        HttpServer hook = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hook.createContext("/alarm", ex -> {
            received.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        hook.start();
        try {
            long siteId = id(ok("POST", "/api/v1/sites", Map.of("orgId", 1, "name", "3 号排口", "siteType",
                    "WASTEWATER")));
            ok("PUT", "/api/v1/sites/" + siteId + "/factors", List.of(Map.of("factorCode", "w01018",
                    "upperLimit", 100)));
            long overDau = id(ok("POST", "/api/v1/daus", Map.of("siteId", siteId, "mn", "666666600000000000000001",
                    "protocolVersion", "2017", "password", "123456")));
            long offDau = id(ok("POST", "/api/v1/daus", Map.of("siteId", siteId, "mn", "777777700000000000000001",
                    "protocolVersion", "2017", "password", "123456")));
            engine.invalidateLimits();
            long channel = id(ok("POST", "/api/v1/notify/channels", Map.of("name", "值班群", "config",
                    Map.of("type", "WEBHOOK", "url", "http://127.0.0.1:" + hook.getAddress().getPort() + "/alarm"))));
            ok("POST", "/api/v1/notify/policies", Map.of("name", "全部报警", "channelIds", List.of(channel),
                    "throttleMinutes", 0));

            // 超标：模拟器每 5 个实时值里有一个超过限值 → 内置的实时超标规则
            Simulator over = new Simulator(new SimulatorOptions().port(access.port()).version(2017)
                    .mnPrefix("6666666").rtdIntervalSeconds(1).scenario(SimulatorOptions.Scenario.OVER_LIMIT));
            simulators.add(over);
            over.start();
            await().atMost(Duration.ofSeconds(40)).until(() -> ok("GET", "/api/v1/alarms?dauId=" + overDau
                    + "&type=OVER_LIMIT", null).at("/data/total").asInt() >= 1);
            JsonNode alarm = ok("GET", "/api/v1/alarms?dauId=" + overDau + "&type=OVER_LIMIT", null)
                    .at("/data/items/0");
            long alarmId = Long.parseLong(alarm.get("id").asString());
            assertThat(alarm.get("factorCode").asString()).isEqualTo("w01018");
            assertThat(Double.parseDouble(alarm.get("value").asString())).isGreaterThan(100);
            assertThat(alarm.get("limitValue").asString()).isEqualTo("100");
            assertThat(alarm.get("siteName").asString()).isEqualTo("3 号排口");
            // 下一个正常值：恢复，但还开着等人处理
            await().atMost(Duration.ofSeconds(20)).until(() -> !ok("GET", "/api/v1/alarms/" + alarmId, null)
                    .at("/data/recoveredAt").isNull());
            assertThat(ok("GET", "/api/v1/alarms/" + alarmId, null).at("/data/status").asString()).isEqualTo("OPEN");
            // 通知发出去了，记进发送记录
            await().atMost(Duration.ofSeconds(20)).until(() -> received.stream().anyMatch(b -> b.contains("3 号排口")));
            await().atMost(Duration.ofSeconds(20)).until(() -> ok("GET", "/api/v1/notify/records?alarmId=" + alarmId,
                    null).at("/data/items/0/status").asString().equals("SUCCESS"));
            // 首页
            JsonNode overview = ok("GET", "/api/v1/dashboard/overview", null).get("data");
            assertThat(overview.get("openAlarmCount").asInt()).isGreaterThanOrEqualTo(1);
            assertThat(overview.get("recentAlarms").toString()).contains(String.valueOf(alarmId));
            // 确认、关闭
            ok("POST", "/api/v1/alarms/" + alarmId + "/ack", Map.of("remark", "现场核实"));
            ok("POST", "/api/v1/alarms/" + alarmId + "/close", Map.of("remark", "仪表已校准"));
            assertThat(ok("GET", "/api/v1/alarms/" + alarmId, null).at("/data/status").asString())
                    .isEqualTo("CLOSED");
            simulators.remove(over);
            over.close();

            // 离线：模拟器连上几秒后断开；把最后通信时间拨到 40 分钟前，内置的离线 30 分钟规则报警
            Simulator off = new Simulator(new SimulatorOptions().port(access.port()).version(2017)
                    .mnPrefix("7777777").rtdIntervalSeconds(1).scenario(SimulatorOptions.Scenario.OFFLINE)
                    .offlineAfterSeconds(2).offlineSeconds(6));
            simulators.add(off);
            off.start();
            await().atMost(Duration.ofSeconds(20)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject(
                    "select count(*) > 0 from eh_device_state where dau_id = ? and online = true", Boolean.class,
                    offDau)));
            await().atMost(Duration.ofSeconds(20)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject(
                    "select count(*) > 0 from eh_device_state where dau_id = ? and online = false", Boolean.class,
                    offDau)));
            jdbc.update("update eh_device_state set last_seen = ? where dau_id = ?",
                    LocalDateTime.now(ZoneOffset.UTC).minusMinutes(40), offDau);
            engine.tick();
            await().atMost(Duration.ofSeconds(10)).until(() -> ok("GET", "/api/v1/alarms?dauId=" + offDau
                    + "&type=OFFLINE", null).at("/data/total").asInt() == 1);
            JsonNode offline = ok("GET", "/api/v1/alarms?dauId=" + offDau + "&type=OFFLINE", null).at("/data/items/0");
            assertThat(offline.get("ruleId").asString()).isEqualTo("120002");
            // 重新上线（模拟器断开几秒后自己重连）→ 自动恢复
            await().atMost(Duration.ofSeconds(30)).until(() -> !ok("GET", "/api/v1/alarms?dauId=" + offDau
                    + "&type=OFFLINE", null).at("/data/items/0/recoveredAt").isNull());
            await().atMost(Duration.ofSeconds(20)).until(() -> ok("GET", "/api/v1/notify/records?alarmId="
                    + offline.get("id").asString(), null).at("/data/total").asInt() >= 1);
        } finally {
            hook.stop(0);
        }
    }

    private String login() throws Exception {
        HttpResponse<String> r = send("POST", "/api/v1/auth/login",
                Map.of("username", "admin", "password", ADMIN_PASSWORD));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return json.readTree(r.body()).get("data").get("tokens").get("accessToken").asString();
    }

    private static long id(JsonNode response) {
        return Long.parseLong(response.get("data").asString());
    }

    private JsonNode ok(String method, String path, Object body) throws Exception {
        HttpResponse<String> r = send(method, path, body);
        assertThat(r.statusCode()).as(method + " " + path + " -> " + r.body()).isEqualTo(200);
        return json.readTree(r.body());
    }

    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort
                        + path.replace(" ", "%20")))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
