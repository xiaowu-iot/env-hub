package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.AiTestApplication;
import org.junit.jupiter.api.BeforeEach;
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
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * AI 接口级测试的公共部分：平台 + AI 装配在一起（H2 内存库），模型接口是本地假服务
 * （{@link FakeModelServer}，随机端口），第一次用到时通过接口配一个指向它的默认模型。
 */
@SpringBootTest(classes = AiTestApplication.class)
@AutoConfigureMockMvc
public abstract class AiIntegrationTestSupport {

    protected static final String ADMIN_PASSWORD = "Admin12345";
    protected static final String MODEL_KEY = "sk-test-secret-0123456789";

    protected static final FakeModelServer MODEL = start();
    private static volatile boolean modelConfigured;

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected JsonMapper json;
    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected AiTestApplication.FakeGateway gateway;
    @Autowired
    protected AiTestApplication.FakeSessions sessions;
    @Autowired
    protected AiTestApplication.FakeFrames frames;
    @Autowired
    protected AiTestApplication.FakeLinks links;
    @Autowired
    protected AiTestApplication.MutableClock clock;

    private static FakeModelServer start() {
        try {
            return new FakeModelServer();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @BeforeEach
    void resetFakes() throws Exception {
        MODEL.reset();
        gateway.sent.clear();
        // 时钟回到跟真实时间走，需要定住的测试自己再设
        clock.set(null);
        if (!modelConfigured) {
            synchronized (AiIntegrationTestSupport.class) {
                if (!modelConfigured) {
                    if (call(HttpMethod.GET, "/api/v1/ai/models", admin(), null, 200).get("data").isEmpty()) {
                        call(HttpMethod.POST, "/api/v1/ai/models", admin(), Map.of("name", "本地假模型",
                                "provider", "OPENAI", "baseUrl", MODEL.baseUrl(), "apiKey", MODEL_KEY,
                                "model", "fake-model"), 200);
                    }
                    modelConfigured = true;
                }
            }
        }
    }

    protected static String suffix() {
        return Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));
    }

    protected String login(String username, String password) throws Exception {
        return call(HttpMethod.POST, "/api/v1/auth/login", null, Map.of("username", username, "password", password), 200)
                .at("/data/tokens/accessToken").asString();
    }

    protected String admin() throws Exception {
        return login("admin", ADMIN_PASSWORD);
    }

    protected JsonNode call(HttpMethod method, String url, String token, Object body, int expectedStatus)
            throws Exception {
        MockHttpServletRequestBuilder req = request(method, url).accept(MediaType.APPLICATION_JSON);
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(body instanceof String s ? s : json.writeValueAsString(body));
        }
        MvcResult result = mvc.perform(req).andReturn();
        String text = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(result.getResponse().getStatus()).as("%s %s -> %s", method, url, text).isEqualTo(expectedStatus);
        return text.isEmpty() ? json.createObjectNode() : json.readTree(text);
    }

    protected long createdId(JsonNode response) {
        return Long.parseLong(response.get("data").asString());
    }

    /** 一个 SSE 事件。 */
    protected record Sse(String name, JsonNode data) {
    }

    /** 发一轮对话，等它跑完，返回全部 SSE 事件。 */
    protected List<Sse> chat(String token, Long conversationId, String message) throws Exception {
        Map<String, Object> body = conversationId == null ? Map.of("message", message)
                : Map.of("conversationId", conversationId, "message", message);
        MvcResult result = mvc.perform(post("/api/v1/ai/chat").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                .content(json.writeValueAsString(body))).andReturn();
        result.getAsyncResult(30_000);
        String text = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<Sse> events = new ArrayList<>();
        String name = null;
        for (String line : text.split("\n")) {
            if (line.startsWith("event:")) {
                name = line.substring(6).strip();
            } else if (line.startsWith("data:")) {
                events.add(new Sse(name, json.readTree(line.substring(5))));
                name = null;
            }
        }
        return events;
    }

    protected static List<String> names(List<Sse> events) {
        return events.stream().map(Sse::name).toList();
    }

    protected static Sse first(List<Sse> events, String name) {
        return events.stream().filter(e -> name.equals(e.name())).findFirst().orElseThrow(
                () -> new AssertionError("没有 " + name + " 事件：" + events));
    }

    // ---------------- 造数据 ----------------

    /** 一个组织、一个站点、一台数采仪。 */
    protected record Unit(long org, long site, String siteName, long dau, String mn) {
    }

    protected Unit unit(String admin, String prefix) throws Exception {
        String s = suffix();
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", prefix + "组织" + s,
                "parentId", 1), 200));
        String name = prefix + "站" + s;
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", org, "name", name,
                "siteType", "WASTEWATER"), 200));
        String mn = ("AI" + s + "0000000000000000000000").substring(0, 24);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2017", "password", "123456"), 200));
        return new Unit(org, site, name, dau, mn);
    }

    /** 一个只在某组织、只有给定权限的用户，返回登录令牌。 */
    protected String user(String admin, long org, List<String> permissions) throws Exception {
        String s = suffix();
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "ai" + s,
                "name", "AI" + s, "permissions", permissions), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "ai" + s, "displayName", "AI 用户" + s,
                "password", "Passw0rd1", "orgId", org, "roleIds", List.of(role)), 200);
        return login("ai" + s, "Passw0rd1");
    }

    /** 直接插一条未处理的超标报警，返回 ID。 */
    protected long openAlarm(Unit u) {
        long id = io.github.xiaowuiot.env.core.common.Ids.next();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbc.update("insert into eh_alarm (id, alarm_type, alarm_level, alarm_key, org_id, site_id, dau_id, mn, "
                        + "factor_code, alarm_value, limit_value, first_at, last_at, hits, status, created_at, updated_at) "
                        + "values (?, 'OVER_LIMIT', 1, ?, ?, ?, ?, ?, 'w01018', '99', '50', ?, ?, 1, 'OPEN', ?, ?)",
                id, "test:" + id, u.org(), u.site(), u.dau(), u.mn(), now, now, now, now);
        return id;
    }
}
