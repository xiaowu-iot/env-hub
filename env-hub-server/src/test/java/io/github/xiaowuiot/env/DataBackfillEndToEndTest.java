package io.github.xiaowuiot.env;

import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.simulator.SimulatedDevice;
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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 端到端（数据）：模拟器上报 → 入库 → 最新值、概览；补采小时数据（2061）→ 回包归属到命令、入库；
 * 删掉几小时的数据 → 完整性标缺数 → 按站点补采 → 数据和完整性恢复。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eh.hj212.port=0",
        "eh.media.port=0",
        "eh.backfill.avoid-minutes=",
        "eh.platform.security.bootstrap-admin-password=" + DataBackfillEndToEndTest.ADMIN_PASSWORD,
        "logging.file.name="
})
class DataBackfillEndToEndTest {

    static final String ADMIN_PASSWORD = "E2e-Data-12345";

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
    void ingestQueryBackfillAndValidity() throws Exception {
        token = login();
        long siteId = id(ok("POST", "/api/v1/sites", Map.of("orgId", 1, "name", "2 号排口", "siteType", "WASTEWATER",
                "lng", 113.95, "lat", 22.53)));
        ok("PUT", "/api/v1/sites/" + siteId + "/factors", List.of(Map.of("factorCode", "w01018", "upperLimit", 1000),
                Map.of("factorCode", "w21003")));
        long dauId = id(ok("POST", "/api/v1/daus", Map.of("siteId", siteId, "mn", "555555500000000000000001",
                "protocolVersion", "2017", "password", "123456")));
        // 当作一天前就登记了，前面几个小时都要算完整性
        jdbc.update("update eh_dau set created_at = ? where id = ?", LocalDateTime.now(ZoneOffset.UTC).minusDays(1),
                dauId);

        Simulator sim = new Simulator(new SimulatorOptions().port(access.port()).version(2017).mnPrefix("5555555")
                .rtdIntervalSeconds(1).minuteIntervalSeconds(1));
        simulators.add(sim);
        sim.start();
        SimulatedDevice device = sim.devices().getFirst();

        // 实时数据入库 → 最新值
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            JsonNode site = ok("GET", "/api/v1/data/latest?siteIds=" + siteId, null).at("/data/0");
            return site.get("online").asBoolean() && site.get("factors").size() >= 2;
        });
        JsonNode overview = ok("GET", "/api/v1/dashboard/overview", null).get("data");
        assertThat(overview.get("onlineCount").asInt()).isEqualTo(1);
        assertThat(overview.at("/sites/0/id").asString()).isEqualTo(String.valueOf(siteId));

        // 补采前 6 个小时的小时数据
        Instant now = Instant.now();
        Instant last = now.truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(1));
        Instant firstHour = last.minus(Duration.ofHours(5));
        List<String> hours = new ArrayList<>();
        for (Instant h = firstHour; !h.isAfter(last); h = h.plus(Duration.ofHours(1))) {
            hours.add(h.toString());
        }
        List<Long> tasks = ids(ok("POST", "/api/v1/backfill", Map.of("dauId", dauId, "period", "HOUR",
                "hours", hours)));
        assertThat(tasks).hasSize(1);
        JsonNode task = awaitTask(tasks.getFirst(), "SUCCESS");
        long commandId = Long.parseLong(task.get("commandId").asString());
        assertThat(task.get("dataCount").asInt()).isEqualTo(6);
        assertThat(device.commands()).isGreaterThanOrEqualTo(1);
        String range = "&begin=" + firstHour + "&end=" + last;
        await().atMost(Duration.ofSeconds(20)).until(() -> ok("GET", "/api/v1/data/hour?siteId=" + siteId + range,
                null).at("/data/total").asLong() == 6);
        JsonNode row = ok("GET", "/api/v1/data/hour?siteId=" + siteId + range, null).at("/data/items/0");
        assertThat(row.at("/factors/w01018/source").asString()).isEqualTo("FETCH");
        String hourTable = "eh_stat_hour_" + firstHour.atZone(ZoneOffset.UTC).getYear();
        assertThat(jdbc.queryForObject("select count(*) from " + hourTable + " where dau_id = ? and command_id = ?",
                Long.class, dauId, commandId)).isGreaterThan(0);

        // 完整性：这几个小时都有效
        await().atMost(Duration.ofSeconds(30)).until(() -> statuses(dauId, firstHour, last).stream()
                .allMatch("VALID"::equals) && statuses(dauId, firstHour, last).size() == 12);

        // 删掉两个小时的数据 → 重算后缺数
        Instant gone1 = firstHour.plus(Duration.ofHours(2));
        Instant gone2 = firstHour.plus(Duration.ofHours(3));
        jdbc.update("delete from " + hourTable + " where dau_id = ? and data_time in (?, ?)", dauId,
                LocalDateTime.ofInstant(gone1, ZoneOffset.UTC), LocalDateTime.ofInstant(gone2, ZoneOffset.UTC));
        ok("POST", "/api/v1/validity/recalc", Map.of("siteId", siteId, "begin", firstHour.toString(),
                "end", last.toString()));
        assertThat(statuses(dauId, gone1, gone2)).containsOnly("MISSING").hasSize(4);
        String month = java.time.YearMonth.from(gone1.atZone(java.time.ZoneId.of("Asia/Shanghai"))).toString();
        JsonNode summary = ok("GET", "/api/v1/validity/summary?month=" + month, null).at("/data/0");
        assertThat(summary.get("siteId").asString()).isEqualTo(String.valueOf(siteId));
        // 后台补算可能已经把登记以来更早的小时也标了缺数，这里只确认删掉的小时算进去了
        assertThat(summary.get("missingHours").asInt()).isGreaterThanOrEqualTo(1);

        // 按站点补采缺数的小时 → 数据和完整性恢复
        List<Long> again = ids(ok("POST", "/api/v1/backfill", Map.of("siteId", siteId, "period", "HOUR",
                "hours", List.of(gone1.toString(), gone2.toString()))));
        assertThat(again).hasSize(1);
        awaitTask(again.getFirst(), "SUCCESS");
        await().atMost(Duration.ofSeconds(30)).until(() -> statuses(dauId, gone1, gone2).stream()
                .allMatch("VALID"::equals));
        assertThat(ok("GET", "/api/v1/data/hour?siteId=" + siteId + range, null).at("/data/total").asLong())
                .isEqualTo(6);
        JsonNode tasksPage = ok("GET", "/api/v1/backfill/tasks?siteId=" + siteId, null).get("data");
        assertThat(tasksPage.get("total").asLong()).isEqualTo(2);
        assertThat(ok("GET", "/api/v1/dashboard/overview", null).toString()).contains("\"cn\":\"2061\"");
    }

    private List<String> statuses(long dauId, Instant from, Instant to) {
        return jdbc.queryForList("select status from eh_validity_hour where dau_id = ? and hour_at >= ? and hour_at <= ?",
                String.class, dauId, LocalDateTime.ofInstant(from, ZoneOffset.UTC),
                LocalDateTime.ofInstant(to, ZoneOffset.UTC));
    }

    private JsonNode awaitTask(long id, String status) {
        JsonNode[] found = new JsonNode[1];
        await().atMost(Duration.ofSeconds(60)).until(() -> {
            for (JsonNode t : ok("GET", "/api/v1/backfill/tasks", null).at("/data/items")) {
                if (t.get("id").asString().equals(String.valueOf(id))) {
                    found[0] = t;
                    return status.equals(t.get("status").asString());
                }
            }
            return false;
        });
        return found[0];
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

    private static List<Long> ids(JsonNode response) {
        List<Long> out = new ArrayList<>();
        response.get("data").forEach(n -> out.add(Long.parseLong(n.asString())));
        return out;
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
