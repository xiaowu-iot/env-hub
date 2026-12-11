package io.github.xiaowuiot.env.integration.openapi;

import io.github.xiaowuiot.env.IntegrationTestApplication;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 开放接口令牌：创建只返回一次明文、令牌能力不超过创建人、开放接口按令牌校验；推送数据类型目录。
 */
@SpringBootTest(classes = IntegrationTestApplication.class)
@AutoConfigureMockMvc
class OpenTokenIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JsonMapper json;

    private final String s = Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));

    @Test
    void tokenManagerCannotMintCommandTokens() throws Exception {
        String admin = login("admin", "Admin12345");
        long role = id(call(HttpMethod.POST, "/api/v1/roles", admin,
                Map.of("code", "tokens" + s, "name", "tokens" + s, "permissions", List.of("openapi:manage")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "tok" + s, "displayName", "tok",
                "password", "Passw0rd1", "orgId", 1, "roleIds", List.of(role)), 200);
        String tok = login("tok" + s, "Passw0rd1");

        Map<String, Object> form = Map.of("name", "第三方" + s, "orgId", 1, "scope", "COMMAND");
        // 没有下发命令权限的人建出能下发命令的令牌，就是变相提权
        call(HttpMethod.POST, "/api/v1/open-tokens", tok, form, 403);
        JsonNode created = call(HttpMethod.POST, "/api/v1/open-tokens", tok,
                Map.of("name", "只读" + s, "orgId", 1, "scope", "READ_ONLY"), 200);
        assertThat(created.at("/data/token").asString()).startsWith("eho_");
        assertThat(created.at("/data/info/tokenPrefix").asString()).doesNotContain(created.at("/data/token").asString());
        long commandToken = call(HttpMethod.POST, "/api/v1/open-tokens", admin, form, 200).at("/data/info/id").asLong();
        // 重新生成就拿到了新明文：没有下发命令权限的人同样不行
        call(HttpMethod.POST, "/api/v1/open-tokens/" + commandToken + "/regenerate", tok, null, 403);
        call(HttpMethod.POST, "/api/v1/open-tokens/" + created.at("/data/info/id").asString() + "/regenerate", tok,
                null, 200);
        assertThat(call(HttpMethod.POST, "/api/v1/open-tokens/" + commandToken + "/regenerate", admin, null, 200)
                .at("/data/token").asString()).startsWith("eho_");
    }

    @Test
    void openApiRequiresValidToken() throws Exception {
        assertThat(call(HttpMethod.GET, "/open/v1/anything", null, null, 401).at("/code").asInt()).isEqualTo(40201);
        assertThat(call(HttpMethod.GET, "/open/v1/anything", "eho_not-a-real-token", null, 401).at("/code").asInt())
                .isEqualTo(40202);
    }

    @Test
    void pushDataTypesAreListed() throws Exception {
        String admin = login("admin", "Admin12345");
        JsonNode types = call(HttpMethod.GET, "/api/v1/push/data-types", admin, null, 200).get("data");
        // 编码就是事件类型；统计数据的周期在订阅里单独选
        assertThat(types.findValuesAsString("code")).contains("data.rtd", "data.stat", "data.other", "site.info",
                "session.online", "session.offline", "alarm.raised", "key", "raw");
        assertThat(types.get(0).has("sampleData")).isTrue();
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
}
