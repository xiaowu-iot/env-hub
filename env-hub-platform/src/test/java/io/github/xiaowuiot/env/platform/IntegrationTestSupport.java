package io.github.xiaowuiot.env.platform;

import io.github.xiaowuiot.env.TestApplication;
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
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 接口级测试的公共部分：同一个 Spring 上下文（H2 内存库），登录、发请求、取 JSON。
 * 各测试共用数据库，用随机后缀避免数据互相干扰。
 */
@SpringBootTest(classes = TestApplication.class)
@AutoConfigureMockMvc
public abstract class IntegrationTestSupport {

    protected static final String ADMIN_PASSWORD = "Admin12345";

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected JsonMapper json;
    @Autowired
    protected TestApplication.MutableClock clock;

    protected static String suffix() {
        return Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));
    }

    protected JsonNode loginResult(String username, String password) throws Exception {
        return call(HttpMethod.POST, "/api/v1/auth/login", null, Map.of("username", username, "password", password), 200);
    }

    protected String login(String username, String password) throws Exception {
        return loginResult(username, password).get("data").get("tokens").get("accessToken").asString();
    }

    protected String admin() throws Exception {
        return login("admin", ADMIN_PASSWORD);
    }

    /** 发请求并断言 HTTP 状态，返回响应 JSON。 */
    protected JsonNode call(HttpMethod method, String url, String token, Object body, int expectedStatus)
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

    protected long createdId(JsonNode response) {
        return Long.parseLong(response.get("data").asString());
    }
}
