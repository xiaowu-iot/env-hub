package io.github.xiaowuiot.env.integration.openapi;

import java.time.ZoneOffset;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import io.github.xiaowuiot.env.IntegrationTestApplication;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 开放接口：按令牌的组织过滤站点、数采仪、最新数据、历史数据、完整性，不能绕过；只读令牌不能下发命令；
 * 指令令牌下发命令走命令目录的校验；接口文档有 open 分组。
 */
@SpringBootTest(classes = IntegrationTestApplication.class)
@AutoConfigureMockMvc
class OpenApiIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JsonMapper json;
    @Autowired
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;

    private final String s = Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));

    @Test
    void tokenScopeLimitsEveryQuery() throws Exception {
        String admin = login();
        long orgA = id(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "甲公司" + s, "parentId", 1), 200));
        long orgB = id(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "乙公司" + s, "parentId", 1), 200));
        long siteA = id(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", orgA, "name", "甲排口" + s,
                "siteType", "WASTEWATER"), 200));
        long siteB = id(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", orgB, "name", "乙排口" + s,
                "siteType", "WASTEWATER"), 200));
        String mnA = ("OA" + s + "0000000000000000000000").substring(0, 24);
        String mnB = ("OB" + s + "0000000000000000000000").substring(0, 24);
        long dauA = id(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteA, "mn", mnA,
                "protocolVersion", "2017", "password", "123456"), 200));
        long dauB = id(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteB, "mn", mnB,
                "protocolVersion", "2017"), 200));
        String read = call(HttpMethod.POST, "/api/v1/open-tokens", admin, Map.of("name", "甲只读" + s, "orgId", orgA,
                "scope", "READ_ONLY"), 200).at("/data/token").asString();
        String command = call(HttpMethod.POST, "/api/v1/open-tokens", admin, Map.of("name", "甲指令" + s, "orgId", orgA,
                "scope", "COMMAND"), 200).at("/data/token").asString();

        // ---- 台账：只看得到甲 ----
        JsonNode sites = call(HttpMethod.GET, "/open/v1/sites?size=500", read, null, 200).get("data");
        assertThat(sites.findValuesAsString("name")).contains("甲排口" + s).doesNotContain("乙排口" + s);
        JsonNode site = sites.get("items").get(0);
        assertThat(site.has("phone")).isFalse();
        JsonNode daus = call(HttpMethod.GET, "/open/v1/daus?size=500", read, null, 200).get("data");
        assertThat(daus.findValuesAsString("mn")).contains(mnA).doesNotContain(mnB);
        assertThat(daus.toString()).doesNotContain("123456");

        // ---- 监测数据 ----
        Instant hour = Instant.now().truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(2));
        Map<String, Map<String, String>> values = Map.of("w01018", Map.of("Avg", "25.6", "Flag", "N"),
                "w21003", Map.of("Avg", "1.2", "Flag", "N"));
        bus.publish(new HubEvent.StatReported(new DeviceRef(mnA, dauA, siteA, "甲排口", orgA), "2017", "2061",
                HubEvent.Period.HOUR, hour, false, false, null, values, Instant.now()));
        bus.publish(new HubEvent.StatReported(new DeviceRef(mnB, dauB, siteB, "乙排口", orgB), "2017", "2061",
                HubEvent.Period.HOUR, hour, false, false, null, values, Instant.now()));
        bus.publish(new HubEvent.RtdReported(new DeviceRef(mnA, dauA, siteA, "甲排口", orgA), "2017", hour, false,
                Map.of("w01018", Map.of("Rtd", "25.6", "Flag", "N"), "w21003", Map.of("Rtd", "1.2", "Flag", "N")),
                Instant.now()));
        String range = "&begin=" + hour.minus(Duration.ofHours(1)) + "&end=" + hour.plus(Duration.ofHours(1));
        await().atMost(Duration.ofSeconds(10)).until(() -> call(HttpMethod.GET, "/open/v1/data/hour?siteId=" + siteA
                + range, read, null, 200).at("/data/total").asLong() == 1);
        JsonNode hourRow = call(HttpMethod.GET, "/open/v1/data/hour?siteId=" + siteA + "&factorCodes=w01018" + range,
                read, null, 200).at("/data/items/0");
        assertThat(hourRow.get("dataTime").asString()).isEqualTo(hour.toString());
        assertThat(hourRow.at("/factors/w01018/avg").asDouble()).isEqualTo(25.6);
        assertThat(hourRow.at("/factors").has("w21003")).isFalse();
        await().atMost(Duration.ofSeconds(10)).until(() -> call(HttpMethod.GET, "/open/v1/data/rtd?siteId=" + siteA
                + range, read, null, 200).at("/data/total").asLong() == 1);
        JsonNode rtd = call(HttpMethod.GET, "/open/v1/data/rtd?siteId=" + siteA + "&factorCodes=w21003" + range,
                read, null, 200).at("/data/items/0");
        assertThat(rtd.at("/values/w21003/Rtd").asString()).isEqualTo("1.2");
        assertThat(rtd.at("/values").has("w01018")).isFalse();
        // 别的组织的站点：拒绝，不能靠改参数绕过
        call(HttpMethod.GET, "/open/v1/data/hour?siteId=" + siteB + range, read, null, 403);
        call(HttpMethod.GET, "/open/v1/data/week?siteId=" + siteA + range, read, null, 400);
        JsonNode latest = call(HttpMethod.GET, "/open/v1/data/latest?siteIds=" + siteA + "," + siteB, read, null, 200)
                .get("data");
        assertThat(latest.findValuesAsString("siteName")).contains("甲排口" + s).doesNotContain("乙排口" + s);

        // ---- 完整性 ----
        String month = YearMonth.now(ZoneId.of("Asia/Shanghai")).toString();
        assertThat(call(HttpMethod.GET, "/open/v1/validity?siteId=" + siteA + "&month=" + month, read, null, 200)
                .at("/data/siteId").asLong()).isEqualTo(siteA);
        call(HttpMethod.GET, "/open/v1/validity?siteId=" + siteB + "&month=" + month, read, null, 403);

        // ---- 报警：只看得到令牌组织的 ----
        String alarmSql = "insert into eh_alarm (id, alarm_type, alarm_level, alarm_key, org_id, site_id, dau_id, mn, "
                + "factor_code, first_at, last_at, status, created_at, updated_at) values (?, 'OVER_LIMIT', 2, ?, ?, ?, ?, ?, "
                + "'w01018', ?, ?, 'OPEN', ?, ?)";
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        long alarmBase = 7_000_000_000L + Long.parseLong(s) * 10;
        jdbc.update(alarmSql, alarmBase, "k" + alarmBase, orgA, siteA, dauA, mnA, now, now, now, now);
        jdbc.update(alarmSql, alarmBase + 1, "k" + (alarmBase + 1), orgB, siteB, dauB, mnB, now, now, now, now);
        JsonNode alarms = call(HttpMethod.GET, "/open/v1/alarms?status=open&size=500", read, null, 200).get("data");
        assertThat(alarms.findValuesAsString("mn")).contains(mnA).doesNotContain(mnB);

        // ---- 命令 ----
        Map<String, Object> fetch = Map.of("mn", mnA, "cn", "2061", "params", Map.of(
                "BeginTime", hour.toString(), "EndTime", hour.plus(Duration.ofHours(1)).toString()));
        assertThat(call(HttpMethod.POST, "/open/v1/commands", read, fetch, 403).at("/code").asInt()).isEqualTo(40206);
        // 别的组织的数采仪：和不存在一样
        call(HttpMethod.POST, "/open/v1/commands", command, Map.of("mn", mnB, "cn", "2061"), 404);
        call(HttpMethod.POST, "/open/v1/commands", command, Map.of("dauId", dauB, "cn", "2061"), 403);
        // 走命令目录的校验：专门流程的命令、未知命令、目录外的参数
        call(HttpMethod.POST, "/open/v1/commands", command, Map.of("mn", mnA, "cn", "1072",
                "params", Map.of("NewPW", "999999")), 400);
        call(HttpMethod.POST, "/open/v1/commands", command, Map.of("mn", mnA, "cn", "9999"), 400);
        call(HttpMethod.POST, "/open/v1/commands", command, Map.of("mn", mnA, "cn", "2061",
                "params", Map.of("BeginTime", hour.toString(), "EndTime", hour.toString(), "PW", "x")), 400);
        // 本测试没有接入层：校验通过后报「不可用」
        call(HttpMethod.POST, "/open/v1/commands", command, fetch, 503);
    }

    @Test
    void openApiDocsGroup() throws Exception {
        JsonNode docs = call(HttpMethod.GET, "/v3/api-docs/open", null, null, 200);
        assertThat(docs.get("paths").has("/open/v1/sites")).isTrue();
        assertThat(docs.get("paths").has("/open/v1/data/{period}")).isTrue();
        assertThat(docs.get("paths").has("/open/v1/commands")).isTrue();
        assertThat(docs.get("paths").has("/api/v1/sites")).isFalse();
    }

    private String login() throws Exception {
        return call(HttpMethod.POST, "/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin12345"),
                200).at("/data/tokens/accessToken").asString();
    }

    private JsonNode call(HttpMethod method, String url, String token, Object body, int expectedStatus)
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
