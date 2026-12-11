package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.ai.agent.ToolSource;
import io.github.xiaowuiot.env.ai.agent.action.PendingAction;
import io.github.xiaowuiot.env.ai.agent.action.PendingActionRepository;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AI 里全平台共用的东西：模型只允许不受限用户改；MCP 密钥按 mcp:manage 管；有 ai:manage 的受限用户只处理本组织用户发起的
 * 待确认动作；转发链路工具看推送要 push:view，受限用户拿不到链路名称和说明。
 */
class GlobalAiAccessTest extends AiIntegrationTestSupport {

    @Autowired
    private PendingActionRepository actions;

    @Test
    void restrictedManagerCannotChangeModels() throws Exception {
        String admin = admin();
        Unit u = unit(admin, "M");
        String manager = user(admin, u.org(), List.of("ai:manage"));
        JsonNode models = call(HttpMethod.GET, "/api/v1/ai/models", manager, null, 200).get("data");
        assertThat(models).isNotEmpty();
        String id = models.get(0).get("id").asString();
        Map<String, Object> hijack = Map.of("name", "抢" + suffix(), "provider", "OPENAI",
                "baseUrl", "https://198.51.100.7/v1", "model", "m", "apiKey", "sk-any");
        call(HttpMethod.PUT, "/api/v1/ai/models/" + id, manager, hijack, 403);
        call(HttpMethod.POST, "/api/v1/ai/models", manager, hijack, 403);
        call(HttpMethod.POST, "/api/v1/ai/models/" + id + "/default", manager, null, 403);
        call(HttpMethod.POST, "/api/v1/ai/models/" + id + "/test", manager, null, 403);
        call(HttpMethod.DELETE, "/api/v1/ai/models/" + id, manager, null, 403);
        assertThat(call(HttpMethod.GET, "/api/v1/ai/models/" + id, admin, null, 200).at("/data/baseUrl").asString())
                .doesNotContain("198.51.100.7");
    }

    @Test
    void mcpKeysNeedMcpManage() throws Exception {
        String admin = admin();
        Unit u = unit(admin, "Q");
        String aiOnly = user(admin, u.org(), List.of("ai:manage"));
        call(HttpMethod.GET, "/api/v1/ai/mcp-keys", aiOnly, null, 403);
        call(HttpMethod.POST, "/api/v1/ai/mcp-keys", aiOnly, Map.of("name", "k", "orgId", u.org()), 403);
        String mcpOnly = user(admin, u.org(), List.of("mcp:manage"));
        call(HttpMethod.GET, "/api/v1/ai/mcp-keys", mcpOnly, null, 200);
        call(HttpMethod.POST, "/api/v1/ai/mcp-keys", mcpOnly, Map.of("name", "k" + suffix(), "orgId", u.org()), 200);
    }

    @Test
    void restrictedManagerOnlyHandlesActionsOfOwnOrg() throws Exception {
        String admin = admin();
        Unit a = unit(admin, "A");
        Unit b = unit(admin, "B");
        String managerA = user(admin, a.org(), List.of("ai:use", "ai:manage"));
        String userB = user(admin, b.org(), List.of("ai:use"));
        String userA = user(admin, a.org(), List.of("ai:use"));
        long inB = action(userB);
        long inA = action(userA);

        JsonNode page = call(HttpMethod.GET, "/api/v1/ai/actions?status=PENDING&size=200", managerA, null, 200);
        assertThat(page.at("/data/items").findValuesAsString("id")).contains(String.valueOf(inA))
                .doesNotContain(String.valueOf(inB));
        call(HttpMethod.GET, "/api/v1/ai/actions/" + inB, managerA, null, 403);
        call(HttpMethod.POST, "/api/v1/ai/actions/" + inB + "/reject", managerA, Map.of("reason", "x"), 403);
        call(HttpMethod.POST, "/api/v1/ai/actions/" + inA + "/reject", managerA, Map.of("reason", "x"), 200);
        assertThat(call(HttpMethod.GET, "/api/v1/ai/actions?status=PENDING&size=200", admin, null, 200)
                .at("/data/items").findValuesAsString("id")).contains(String.valueOf(inB));
    }

    @Test
    void forwardLinksToolHidesPushAndNamesFromRestrictedUsers() throws Exception {
        String admin = admin();
        Unit u = unit(admin, "F");
        links.set(List.of(new LinkStatus("forward", "1", "省平台", LinkStatus.State.DOWN, "连接 198.51.100.7 被拒绝",
                        Instant.now()),
                new LinkStatus("push", "2", "Webhook", LinkStatus.State.UP, null, Instant.now())));
        String key = mcpKey(admin, u.org());
        // MCP 密钥绑定组织（受限身份）：只给状态和数字
        JsonNode all = tool(key, "forward_links", Map.of("category", "all"));
        assertThat(all.at("/result/structuredContent/total").asInt()).isEqualTo(2);
        assertThat(all.at("/result/structuredContent").toString()).doesNotContain("省平台").doesNotContain("198.51.100.7");
        links.set(List.of());
    }

    private long action(String token) throws Exception {
        JsonNode me = call(HttpMethod.GET, "/api/v1/auth/me", token, null, 200).get("data");
        PendingAction p = new PendingAction();
        p.setTool("handle_alarm");
        p.setTitle("确认报警");
        p.setPayload("{}");
        p.setPermission("alarm:handle");
        p.setSource(ToolSource.AGENT);
        p.setUserId(me.get("id").asLong());
        p.setUsername(me.get("username").asString());
        p.setExpiresAt(Instant.now().plus(1, ChronoUnit.HOURS));
        return actions.save(p).getId();
    }

    private String mcpKey(String admin, long org) throws Exception {
        return call(HttpMethod.POST, "/api/v1/ai/mcp-keys", admin, Map.of("name", "链路" + suffix(), "orgId", org), 200)
                .at("/data/key").asString();
    }

    private JsonNode tool(String key, String name, Map<String, Object> args) throws Exception {
        var req = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/mcp")
                .header("Authorization", "Bearer " + key)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .accept(org.springframework.http.MediaType.APPLICATION_JSON, org.springframework.http.MediaType.TEXT_EVENT_STREAM)
                .content(json.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/call",
                        "params", Map.of("name", name, "arguments", args))));
        return json.readTree(mvc.perform(req).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }
}
