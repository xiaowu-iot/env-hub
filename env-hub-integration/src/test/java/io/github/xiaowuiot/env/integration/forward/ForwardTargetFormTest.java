package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.IntegrationTestApplication;
import io.github.xiaowuiot.env.integration.IntegrationProperties;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 上级平台表单：心跳间隔按目标版本给默认值（2017 没有 9015，默认不发）；原样透传改地址要确认；
 * 上级请求的并发上限来自配置。
 */
@SpringBootTest(classes = IntegrationTestApplication.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:eh-forward-form-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;"
                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "eh.integration.forward.max-upstream-requests=3"
})
@AutoConfigureMockMvc
class ForwardTargetFormTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JsonMapper json;
    @Autowired
    private IntegrationProperties props;

    private final String s = Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));

    @Test
    void heartbeatDefaultsFollowTargetVersion() throws Exception {
        String admin = login();
        assertThat(create(admin, form("a" + s, "REBUILD", "2017")).get("heartbeatSec").asInt()).isZero();
        assertThat(create(admin, form("b" + s, "REBUILD", "2025")).get("heartbeatSec").asInt()).isEqualTo(60);
        assertThat(create(admin, form("c" + s, "RAW", null)).get("heartbeatSec").asInt()).isEqualTo(60);
        Map<String, Object> explicit = form("d" + s, "REBUILD", "2017");
        explicit.put("heartbeatSec", 30);
        assertThat(create(admin, explicit).get("heartbeatSec").asInt()).isEqualTo(30);
    }

    @Test
    void rawTargetRedirectNeedsConfirmation() throws Exception {
        String admin = login();
        long site = id(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1, "name", "透传站" + s,
                "siteType", "WASTEWATER"), 200));
        String mn = ("RAW" + s + "000000000000000000").substring(0, 24);
        long dau = id(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2017", "password", "123456"), 200));

        // 没有绑定：改地址不用确认
        Map<String, Object> empty = form("空" + s, "RAW", null);
        long emptyId = create(admin, empty).get("id").asLong();
        empty.put("host", "198.51.100.8");
        call(HttpMethod.PUT, "/api/v1/forward/targets/" + emptyId, admin, empty, 200);

        Map<String, Object> raw = form("透传" + s, "RAW", null);
        long target = create(admin, raw).get("id").asLong();
        call(HttpMethod.POST, "/api/v1/forward/bindings", admin, Map.of("targetId", target, "dauId", dau), 200);

        // 改别的不用确认
        raw.put("heartbeatSec", 120);
        call(HttpMethod.PUT, "/api/v1/forward/targets/" + target, admin, raw, 200);
        // 改主机：不确认 400，说明设备密码会随报文发到新地址
        raw.put("host", "198.51.100.7");
        JsonNode refused = call(HttpMethod.PUT, "/api/v1/forward/targets/" + target, admin, raw, 400);
        assertThat(refused.get("message").asString()).contains("confirmRawRedirect");
        assertThat(call(HttpMethod.GET, "/api/v1/forward/targets/" + target, admin, null, 200)
                .at("/data/host").asString()).isEqualTo("203.0.113.10");
        // 改端口同样要确认
        raw.put("host", "203.0.113.10");
        raw.put("port", 9001);
        call(HttpMethod.PUT, "/api/v1/forward/targets/" + target, admin, raw, 400);
        raw.put("confirmRawRedirect", true);
        call(HttpMethod.PUT, "/api/v1/forward/targets/" + target, admin, raw, 200);
        assertThat(call(HttpMethod.GET, "/api/v1/forward/targets/" + target, admin, null, 200)
                .at("/data/port").asInt()).isEqualTo(9001);
    }

    @Test
    void upstreamRequestLimitComesFromConfiguration() {
        assertThat(props.getForward().getMaxUpstreamRequests()).isEqualTo(3);
        ForwardContext ctx = new ForwardContext(props.getForward(), null, null, null, null, null, null, null, null,
                null, null, null);
        TargetRuntime runtime = new TargetRuntime(new ForwardTarget(), ctx);
        assertThat(runtime.tryStartRequest()).isTrue();
        assertThat(runtime.tryStartRequest()).isTrue();
        assertThat(runtime.tryStartRequest()).isTrue();
        assertThat(runtime.tryStartRequest()).as("第 4 个超过上限").isFalse();
        runtime.finishRequest();
        assertThat(runtime.tryStartRequest()).isTrue();

        IntegrationProperties.Forward zero = new IntegrationProperties.Forward();
        zero.setMaxUpstreamRequests(0);
        TargetRuntime atLeastOne = new TargetRuntime(new ForwardTarget(), new ForwardContext(zero, null, null, null,
                null, null, null, null, null, null, null, null));
        assertThat(atLeastOne.tryStartRequest()).isTrue();
        assertThat(atLeastOne.tryStartRequest()).isFalse();
        assertThat(new IntegrationProperties.Forward().getMaxUpstreamRequests()).isEqualTo(8);
    }

    private Map<String, Object> form(String name, String mode, String version) {
        Map<String, Object> f = new HashMap<>(Map.of("name", name, "host", "203.0.113.10", "port", 9000,
                "mode", mode, "dataTypes", List.of("RTD"), "enabled", false));
        if (version != null) {
            f.put("targetVersion", version);
        }
        return f;
    }

    private JsonNode create(String token, Map<String, Object> form) throws Exception {
        return call(HttpMethod.POST, "/api/v1/forward/targets", token, form, 200).get("data");
    }

    private String login() throws Exception {
        return call(HttpMethod.POST, "/api/v1/auth/login", null, Map.of("username", "admin", "password",
                "Admin12345"), 200).at("/data/tokens/accessToken").asString();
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
