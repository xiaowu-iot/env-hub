package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.AiTestApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * AI 总开关关着（默认）：AI 接口回「未启用」，状态接口照常，MCP 不可用，平台其他接口不受影响。
 */
@SpringBootTest(classes = AiTestApplication.class, properties = "eh.ai.enabled=false")
@AutoConfigureMockMvc
class AiDisabledTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JsonMapper json;

    private String admin() throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("username", "admin", "password", "Admin12345")))).andReturn();
        return json.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .at("/data/tokens/accessToken").asString();
    }

    private MvcResult get(String url, String token) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).accept(MediaType.APPLICATION_JSON)).andReturn();
    }

    @Test
    void aiEndpointsSayDisabled() throws Exception {
        String token = admin();
        MvcResult status = get("/api/v1/ai/status", token);
        assertThat(status.getResponse().getStatus()).isEqualTo(200);
        JsonNode data = json.readTree(status.getResponse().getContentAsString(StandardCharsets.UTF_8)).get("data");
        assertThat(data.get("enabled").asBoolean()).isFalse();
        assertThat(data.get("modelConfigured").asBoolean()).isFalse();
        assertThat(data.get("mcpEnabled").asBoolean()).isFalse();

        for (String url : new String[]{"/api/v1/ai/models", "/api/v1/ai/conversations", "/api/v1/ai/actions",
                "/api/v1/ai/mcp-keys", "/api/v1/ai/tool-logs"}) {
            MvcResult r = get(url, token);
            assertThat(r.getResponse().getStatus()).as(url).isEqualTo(503);
            assertThat(r.getResponse().getContentAsString(StandardCharsets.UTF_8)).as(url).contains("50001");
        }
        MvcResult mcp = mvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer ehm_whatever")
                .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}")).andReturn();
        assertThat(mcp.getResponse().getStatus()).isEqualTo(503);

        // 平台其他功能照常
        assertThat(get("/api/v1/sites", token).getResponse().getStatus()).isEqualTo(200);
    }
}
