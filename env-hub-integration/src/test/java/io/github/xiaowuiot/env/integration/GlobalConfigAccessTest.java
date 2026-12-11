package io.github.xiaowuiot.env.integration;

import io.github.xiaowuiot.env.IntegrationTestApplication;
import io.github.xiaowuiot.env.core.common.Ids;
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

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 推送目标、订阅、转发上级平台和绑定是全平台共用的配置：拿到全部权限点、但受组织范围限制的管理员不能改，
 * 读的时候只看本组织站点相关的，看不到链路名称和错误。
 */
@SpringBootTest(classes = IntegrationTestApplication.class)
@AutoConfigureMockMvc
class GlobalConfigAccessTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JsonMapper json;
    @Autowired
    private JdbcTemplate jdbc;

    private final String s = Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));
    private String admin;
    private String orgAdmin;
    private long orgA;
    private long siteA;
    private long siteB;

    @BeforeEach
    void setUp() throws Exception {
        admin = login("admin", "Admin12345");
        orgA = id(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "甲" + s, "parentId", 1), 200));
        long orgB = id(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "乙" + s, "parentId", 1), 200));
        siteA = id(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", orgA, "name", "甲站" + s,
                "siteType", "WASTEWATER"), 200));
        siteB = id(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", orgB, "name", "乙站" + s,
                "siteType", "WASTEWATER"), 200));
        long role = id(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "g" + s, "name", "互联" + s,
                "permissions", List.of("push:view", "push:manage", "forward:view", "forward:manage")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "g" + s, "displayName", "g",
                "password", "Passw0rd1", "orgId", orgA, "roleIds", List.of(role)), 200);
        orgAdmin = login("g" + s, "Passw0rd1");
    }

    @Test
    void restrictedAdminCannotChangePushConfig() throws Exception {
        JsonNode target = call(HttpMethod.POST, "/api/v1/push/targets", admin, Map.of("name", "全局" + s,
                "config", Map.of("type", "webhook", "url", "https://203.0.113.10/hook", "secret", "s3cret")), 200);
        long targetId = target.at("/data/id").asLong();
        long all = id2(call(HttpMethod.POST, "/api/v1/push/subscriptions", admin, Map.of("name", "全部" + s,
                "targetId", targetId, "eventTypes", List.of("data.rtd"), "scope", Map.of("type", "ALL")), 200));
        long onlyB = id2(call(HttpMethod.POST, "/api/v1/push/subscriptions", admin, Map.of("name", "乙" + s,
                "targetId", targetId, "eventTypes", List.of("data.rtd"),
                "scope", Map.of("type", "SITE", "ids", List.of(siteB))), 200));
        long onlyA = id2(call(HttpMethod.POST, "/api/v1/push/subscriptions", admin, Map.of("name", "甲" + s,
                "targetId", targetId, "eventTypes", List.of("data.rtd"),
                "scope", Map.of("type", "SITE", "ids", List.of(siteA))), 200));

        // 改地址、删除、启停、测试、补推、改订阅一律 403
        Map<String, Object> hijack = Map.of("name", "全局" + s,
                "config", Map.of("type", "webhook", "url", "https://198.51.100.7/steal", "secret", "******"));
        call(HttpMethod.PUT, "/api/v1/push/targets/" + targetId, orgAdmin, hijack, 403);
        call(HttpMethod.DELETE, "/api/v1/push/targets/" + targetId, orgAdmin, null, 403);
        call(HttpMethod.POST, "/api/v1/push/targets/" + targetId + "/disable", orgAdmin, null, 403);
        call(HttpMethod.POST, "/api/v1/push/targets/" + targetId + "/test", orgAdmin, null, 403);
        call(HttpMethod.POST, "/api/v1/push/targets/test?baseId=" + targetId, orgAdmin, hijack.get("config"), 403);
        call(HttpMethod.POST, "/api/v1/push/targets", orgAdmin, Map.of("name", "自建" + s,
                "config", Map.of("type", "webhook", "url", "https://198.51.100.7/x")), 403);
        call(HttpMethod.POST, "/api/v1/push/replay", orgAdmin, Map.of("subscriptionId", all,
                "begin", "2026-01-01T00:00:00Z", "end", "2026-01-02T00:00:00Z"), 403);
        call(HttpMethod.PUT, "/api/v1/push/subscriptions/" + onlyA, orgAdmin, Map.of("name", "甲" + s,
                "targetId", targetId, "eventTypes", List.of("data.rtd"),
                "scope", Map.of("type", "SITE", "ids", List.of(siteA))), 403);
        call(HttpMethod.DELETE, "/api/v1/push/subscriptions/" + onlyB, orgAdmin, null, 403);
        call(HttpMethod.POST, "/api/v1/push/subscriptions/" + onlyB + "/disable", orgAdmin, null, 403);
        call(HttpMethod.POST, "/api/v1/push/dead-letters/redeliver", orgAdmin, Map.of("from",
                "2026-01-01T00:00:00Z", "to", "2026-01-02T00:00:00Z"), 403);
        assertThat(call(HttpMethod.GET, "/api/v1/push/targets/" + targetId, admin, null, 200)
                .at("/data/config/url").asString()).isEqualTo("https://203.0.113.10/hook");

        // 读：目标、统计看不到；订阅只看和本组织相关的，不带目标名称
        assertThat(call(HttpMethod.GET, "/api/v1/push/targets", orgAdmin, null, 200).get("data")).isEmpty();
        call(HttpMethod.GET, "/api/v1/push/targets/" + targetId, orgAdmin, null, 403);
        call(HttpMethod.GET, "/api/v1/push/stats", orgAdmin, null, 403);
        call(HttpMethod.GET, "/api/v1/push/targets/" + targetId + "/failures", orgAdmin, null, 403);
        JsonNode subs = call(HttpMethod.GET, "/api/v1/push/subscriptions?targetId=" + targetId, orgAdmin, null, 200)
                .get("data");
        assertThat(subs.findValuesAsString("id")).containsExactlyInAnyOrder(String.valueOf(all),
                String.valueOf(onlyA));
        assertThat(subs.get(0).get("targetName").isNull()).isTrue();
        call(HttpMethod.GET, "/api/v1/push/subscriptions/" + onlyB, orgAdmin, null, 403);
        assertThat(call(HttpMethod.GET, "/api/v1/push/subscriptions?targetId=" + targetId, admin, null, 200)
                .get("data")).hasSize(3);

        // 投递日志、死信：只看本组织站点的，不带错误
        long inA = outbox(targetId, siteA, "DEAD");
        outbox(targetId, siteB, "DEAD");
        outbox(targetId, null, "DEAD");
        JsonNode page = call(HttpMethod.GET, "/api/v1/push/outbox?targetId=" + targetId, orgAdmin, null, 200)
                .get("data");
        assertThat(page.get("total").asLong()).isEqualTo(1);
        assertThat(page.at("/items/0/id").asString()).isEqualTo(String.valueOf(inA));
        assertThat(page.at("/items/0/lastError").isNull()).isTrue();
        JsonNode dead = call(HttpMethod.GET, "/api/v1/push/dead-letters?targetId=" + targetId, orgAdmin, null, 200)
                .get("data");
        assertThat(dead.get("total").asLong()).isEqualTo(1);
        assertThat(dead.toString()).doesNotContain("connect refused 198.51.100.7");
        call(HttpMethod.POST, "/api/v1/push/outbox/" + inA + "/retry", orgAdmin, null, 403);
        JsonNode full = call(HttpMethod.GET, "/api/v1/push/outbox?targetId=" + targetId, admin, null, 200).get("data");
        assertThat(full.get("total").asLong()).isEqualTo(3);
        assertThat(full.at("/items/0/lastError").asString()).contains("198.51.100.7");
    }

    @Test
    void restrictedAdminCannotChangeForwardConfig() throws Exception {
        long target = id2(call(HttpMethod.POST, "/api/v1/forward/targets", admin, Map.of("name", "省平台" + s,
                "host", "203.0.113.10", "port", 9000, "mode", "REBUILD", "targetVersion", "2017",
                "dataTypes", List.of("RTD"), "enabled", false), 200));
        Map<String, Object> hijack = Map.of("name", "省平台" + s, "host", "198.51.100.7", "port", 9000,
                "mode", "REBUILD", "targetVersion", "2017", "dataTypes", List.of("RTD"));
        call(HttpMethod.PUT, "/api/v1/forward/targets/" + target, orgAdmin, hijack, 403);
        call(HttpMethod.DELETE, "/api/v1/forward/targets/" + target, orgAdmin, null, 403);
        call(HttpMethod.POST, "/api/v1/forward/targets/" + target + "/test", orgAdmin, null, 403);
        call(HttpMethod.POST, "/api/v1/forward/targets", orgAdmin, hijack, 403);
        call(HttpMethod.POST, "/api/v1/forward/targets/" + target + "/replay", orgAdmin, Map.of("dataTypes",
                List.of("RTD"), "begin", "2026-01-01T00:00:00Z", "end", "2026-01-02T00:00:00Z"), 403);
        call(HttpMethod.POST, "/api/v1/forward/bindings", orgAdmin, Map.of("targetId", target, "dauId", 1,
                "upstreamMn", "X1", "upstreamPassword", "p"), 403);

        assertThat(call(HttpMethod.GET, "/api/v1/forward/targets", orgAdmin, null, 200).get("data")).isEmpty();
        assertThat(call(HttpMethod.GET, "/api/v1/forward/summary", orgAdmin, null, 200).get("data")).isEmpty();
        call(HttpMethod.GET, "/api/v1/forward/targets/" + target, orgAdmin, null, 403);
        assertThat(call(HttpMethod.GET, "/api/v1/forward/targets/" + target, admin, null, 200)
                .at("/data/host").asString()).isEqualTo("203.0.113.10");
        assertThat(call(HttpMethod.GET, "/api/v1/forward/targets", admin, null, 200).get("data").toString())
                .contains("省平台" + s);
    }

    /** 直接往推送 outbox 里放一条（模拟投递失败落库）。 */
    private long outbox(long targetId, Long siteId, String status) {
        long id = Ids.next();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        jdbc.update("insert into eh_push_outbox (id, target_id, subscription_id, event_type, mn, site_id, occurred_at, "
                        + "payload, status, attempts, next_attempt_at, last_error, created_at, updated_at, version) "
                        + "values (?, ?, null, 'data.rtd', ?, ?, ?, '{}', ?, 3, ?, ?, ?, ?, 0)", id, targetId,
                "MN" + s, siteId, now, status, now, "connect refused 198.51.100.7", now, now);
        return id;
    }

    private String login(String username, String password) throws Exception {
        return call(HttpMethod.POST, "/api/v1/auth/login", null, Map.of("username", username, "password", password), 200)
                .at("/data/tokens/accessToken").asString();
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

    private static long id2(JsonNode response) {
        return response.at("/data/id").asLong();
    }
}
