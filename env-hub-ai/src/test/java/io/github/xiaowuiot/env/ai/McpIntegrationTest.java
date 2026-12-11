package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.core.ops.LinkStatus;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * MCP Server：密钥（只显示一次、绑定组织、只读 / 可写）、initialize / tools/list / tools/call、数据范围、写工具的审计。
 */
class McpIntegrationTest extends AiIntegrationTestSupport {

    private int rpcId;

    private JsonNode mcp(String key, Object body, int status) throws Exception {
        var req = post("/mcp").contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON,
                MediaType.TEXT_EVENT_STREAM).content(json.writeValueAsString(body));
        if (key != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + key);
        }
        MvcResult r = mvc.perform(req).andReturn();
        String text = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(r.getResponse().getStatus()).as(text).isEqualTo(status);
        return text.isEmpty() ? json.createObjectNode() : json.readTree(text);
    }

    private JsonNode tool(String key, String name, Map<String, Object> args) throws Exception {
        return mcp(key, Map.of("jsonrpc", "2.0", "id", ++rpcId, "method", "tools/call",
                "params", Map.of("name", name, "arguments", args)), 200);
    }

    private static List<String> toolNames(JsonNode list) {
        List<String> names = new ArrayList<>();
        list.at("/result/tools").forEach(t -> names.add(t.get("name").asString()));
        return names;
    }

    private String createKey(String token, Long orgId, boolean allowWrite) throws Exception {
        Map<String, Object> form = new HashMap<>(Map.of("name", "外部 Agent " + suffix(), "allowWrite", allowWrite));
        if (orgId != null) {
            form.put("orgId", orgId);
        }
        JsonNode created = call(HttpMethod.POST, "/api/v1/ai/mcp-keys", token, form, 200).get("data");
        String key = created.get("key").asString();
        assertThat(key).startsWith("ehm_");
        assertThat(key).startsWith(created.at("/info/prefix").asString());
        return key;
    }

    @Test
    void readOnlyKeyBoundToOrg() throws Exception {
        String admin = admin();
        Unit mine = unit(admin, "M");
        Unit other = unit(admin, "N");
        String key = createKey(admin, mine.org(), false);

        JsonNode keys = call(HttpMethod.GET, "/api/v1/ai/mcp-keys", admin, null, 200).get("data");
        assertThat(keys.toString()).doesNotContain(key);
        JsonNode view = null;
        for (JsonNode k : keys) {
            if (key.startsWith(k.get("prefix").asString()) && k.get("orgId").asLong() == mine.org()) {
                view = k;
            }
        }
        assertThat(view).isNotNull();
        assertThat(view.get("orgName").asString()).startsWith("M组织");
        assertThat(view.get("allowWrite").asBoolean()).isFalse();
        assertThat(view.get("createdBy").asString()).isEqualTo("admin");

        // 认证
        mcp(null, Map.of("jsonrpc", "2.0", "id", 1, "method", "ping"), 401);
        mcp("ehm_wrong", Map.of("jsonrpc", "2.0", "id", 1, "method", "ping"), 401);

        // initialize：回会话 ID 和协商的版本
        MvcResult init = mvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                .content(json.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize",
                        "params", Map.of("protocolVersion", "2025-06-18", "clientInfo", Map.of("name", "test")))))).andReturn();
        assertThat(init.getResponse().getStatus()).isEqualTo(200);
        assertThat(init.getResponse().getHeader("Mcp-Session-Id")).isNotBlank();
        JsonNode initBody = json.readTree(init.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(initBody.at("/result/protocolVersion").asString()).isEqualTo("2025-06-18");
        assertThat(initBody.at("/result/serverInfo/name").asString()).isEqualTo("env-hub");
        mcp(key, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"), 202);

        // 只读密钥：没有写工具
        List<String> names = toolNames(mcp(key, Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/list"), 200));
        assertThat(names).contains("search_sites", "site_latest", "query_history", "query_alarms", "device_status",
                "recent_frames", "data_validity", "forward_links", "command_records")
                .doesNotContain("send_command", "handle_alarm");

        // 数据范围：只看得到绑定组织的
        JsonNode sites = tool(key, "search_sites", Map.of());
        assertThat(sites.at("/result/isError").asBoolean()).isFalse();
        assertThat(sites.at("/result/structuredContent").toString()).contains(mine.siteName())
                .doesNotContain(other.siteName());
        assertThat(tool(key, "device_status", Map.of("dauId", other.dau())).at("/result/isError").asBoolean()).isTrue();
        JsonNode mineStatus = tool(key, "device_status", Map.of("dauId", mine.dau()));
        assertThat(mineStatus.at("/result/isError").asBoolean()).as(mineStatus.toString()).isFalse();
        JsonNode write = tool(key, "send_command", Map.of("dauId", mine.dau(), "cn", "2011"));
        assertThat(write.at("/error/code").asInt()).isEqualTo(-32602);

        // 其他只读工具都能跑通
        long alarm = openAlarm(mine);
        openAlarm(other);
        JsonNode alarms = tool(key, "query_alarms", Map.of("status", "OPEN"));
        assertThat(alarms.at("/result/structuredContent/total").asInt()).isEqualTo(1);
        assertThat(alarms.at("/result/structuredContent/alarms/0/id").asLong()).isEqualTo(alarm);
        assertThat(tool(key, "site_latest", Map.of("siteId", mine.site())).at("/result/structuredContent/matched").asInt())
                .isEqualTo(1);
        assertThat(tool(key, "site_latest", Map.of("siteId", other.site())).at("/result/structuredContent/matched").asInt())
                .isZero();
        assertThat(tool(key, "query_history", Map.of("siteId", mine.site(), "factorCode", "w01018", "period", "HOUR"))
                .at("/result/isError").asBoolean()).isFalse();
        assertThat(tool(key, "data_validity", Map.of("siteId", mine.site())).at("/result/isError").asBoolean()).isFalse();
        assertThat(tool(key, "data_validity", Map.of("siteId", other.site())).at("/result/isError").asBoolean()).isTrue();
        assertThat(tool(key, "command_records", Map.of()).at("/result/isError").asBoolean()).isFalse();
        assertThat(tool(key, "recent_frames", Map.of("mn", mine.mn())).at("/result/isError").asBoolean()).isFalse();
        links.links.clear();
        links.links.add(new LinkStatus("forward", "1", "省平台", LinkStatus.State.DOWN, "连接被拒绝", Instant.now()));
        links.links.add(new LinkStatus("push", "2", "Webhook", LinkStatus.State.UP, null, Instant.now()));
        JsonNode fwd = tool(key, "forward_links", Map.of());
        assertThat(fwd.at("/result/structuredContent/total").asInt()).isEqualTo(1);
        assertThat(fwd.at("/result/structuredContent/down").asInt()).isEqualTo(1);
        // 参数不对：工具报错，不是协议错误
        assertThat(tool(key, "query_alarms", Map.of("status", "WHATEVER")).at("/result/isError").asBoolean()).isTrue();

        // 协议层面的错误
        assertThat(mcp(key, Map.of("jsonrpc", "2.0", "id", 9, "method", "resources/list"), 200).at("/error/code").asInt())
                .isEqualTo(-32601);
        mcp(key, List.of(Map.of("jsonrpc", "2.0", "id", 10, "method", "ping")), 400);
        assertThat(mvc.perform(get("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + key)).andReturn()
                .getResponse().getStatus()).isEqualTo(405);

        // 删掉就不能用了
        long id = view.get("id").asLong();
        call(HttpMethod.DELETE, "/api/v1/ai/mcp-keys/" + id, admin, null, 200);
        mcp(key, Map.of("jsonrpc", "2.0", "id", 11, "method", "ping"), 401);
    }

    @Test
    void writeKeyOnlyCreatesPendingActionsWithAudit() throws Exception {
        String admin = admin();
        Unit u = unit(admin, "W");
        sessions.online.add(u.mn());
        String key = createKey(admin, u.org(), true);
        assertThat(toolNames(mcp(key, Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list"), 200)))
                .contains("send_command", "handle_alarm");

        JsonNode r = tool(key, "send_command", Map.of("dauId", u.dau(), "cn", "2011"));
        assertThat(r.at("/result/isError").asBoolean()).as(r.toString()).isFalse();
        assertThat(gateway.sent).as("MCP 写工具也只生成待确认动作").isEmpty();
        Map<String, Object> action = jdbc.queryForMap("select id, source, user_id, status from eh_ai_pending_action "
                + "where tool = 'send_command' order by created_at desc limit 1");
        assertThat(action.get("source")).isEqualTo("MCP");
        assertThat(action.get("status")).isEqualTo("PENDING");
        await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.queryForObject(
                "select count(*) from eh_audit_log where module = 'ai' and action = 'MCP 生成待确认动作' and success = true",
                Integer.class) > 0);
        await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.queryForObject(
                "select count(*) from eh_ai_tool_log where source = 'MCP' and tool = 'send_command'", Integer.class) > 0);

        // 回到平台里由创建人确认后才下发
        long actionId = ((Number) action.get("id")).longValue();
        call(HttpMethod.POST, "/api/v1/ai/actions/" + actionId + "/confirm", admin, null, 200);
        assertThat(gateway.sent).singleElement().satisfies(s -> assertThat(s.cn()).isEqualTo("2011"));
    }

    @Test
    void keysCannotExceedCreatorScope() throws Exception {
        String admin = admin();
        Unit mine = unit(admin, "K");
        Unit other = unit(admin, "L");
        String manager = user(admin, mine.org(), List.of("mcp:manage", "site:view", "ai:use"));
        call(HttpMethod.POST, "/api/v1/ai/mcp-keys", manager, Map.of("name", "越权", "orgId", other.org()), 403);
        call(HttpMethod.POST, "/api/v1/ai/mcp-keys", manager, Map.of("name", "全部"), 403);
        String key = createKey(manager, mine.org(), true);
        // 创建人没有下发命令的权限：密钥允许写也用不了下发命令
        assertThat(toolNames(mcp(key, Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list"), 200)))
                .containsExactly("search_sites");
        // 列表只看得到自己范围内的密钥
        JsonNode list = call(HttpMethod.GET, "/api/v1/ai/mcp-keys", manager, null, 200).get("data");
        list.forEach(k -> assertThat(k.get("orgId").asLong()).isEqualTo(mine.org()));
        // 组织下还有密钥时不能删组织
        long empty = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "空组织" + suffix(),
                "parentId", 1), 200));
        createKey(admin, empty, false);
        JsonNode refused = call(HttpMethod.DELETE, "/api/v1/orgs/" + empty, admin, null, 409);
        assertThat(refused.get("message").asString()).contains("MCP");
    }

    @Test
    void keyFollowsCreatorsCurrentPermissionAndStatus() throws Exception {
        String admin = admin();
        Unit mine = unit(admin, "P");
        String s = suffix();
        List<String> perms = List.of("mcp:manage", "site:view", "ai:use");
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "mcp" + s,
                "name", "MCP" + s, "permissions", perms), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "mcp" + s, "displayName", "MCP 用户" + s,
                "password", "Passw0rd1", "orgId", mine.org(), "roleIds", List.of(role)), 200);
        long userId = jdbc.queryForObject("select id from eh_user where username = ?", Long.class, "mcp" + s);
        String key = createKey(login("mcp" + s, "Passw0rd1"), mine.org(), false);
        Map<String, Object> ping = Map.of("jsonrpc", "2.0", "id", 1, "method", "ping");
        mcp(key, ping, 200);

        // 角色里去掉 ai:use：密钥还在，但用不了
        call(HttpMethod.PUT, "/api/v1/roles/" + role, admin, Map.of("code", "mcp" + s, "name", "MCP" + s,
                "permissions", List.of("mcp:manage", "site:view")), 200);
        JsonNode denied = mcp(key, ping, 403);
        assertThat(denied.at("/error/message").asString()).contains("ai:use");
        // 加回来又能用
        call(HttpMethod.PUT, "/api/v1/roles/" + role, admin, Map.of("code", "mcp" + s, "name", "MCP" + s,
                "permissions", perms), 200);
        mcp(key, ping, 200);
        // 创建人停用：密钥无效
        call(HttpMethod.PUT, "/api/v1/users/" + userId + "/enabled", admin, Map.of("enabled", false), 200);
        mcp(key, ping, 401);
    }

    @Test
    void assistToolsAvailableAndScoped() throws Exception {
        String admin = admin();
        Unit mine = unit(admin, "D");
        Unit other = unit(admin, "E");
        String key = createKey(admin, mine.org(), false);
        List<String> names = toolNames(mcp(key, Map.of("jsonrpc", "2.0", "id", ++rpcId, "method", "tools/list"), 200));
        assertThat(names).contains("diagnose_access", "explain_frame", "analyze_anomaly");
        // 接入诊断：自己组织的能诊断（从没上过线），别的组织的拒绝
        JsonNode diag = tool(key, "diagnose_access", Map.of("dauId", mine.dau()));
        assertThat(diag.at("/result/isError").asBoolean()).as(diag.toString()).isFalse();
        assertThat(diag.at("/result/structuredContent/causes").toString()).contains("NEVER_SEEN");
        assertThat(tool(key, "diagnose_access", Map.of("dauId", other.dau())).at("/result/isError").asBoolean())
                .isTrue();
        // 报文解读：不收密钥，照样给出结构和校验
        JsonNode frame = tool(key, "explain_frame", Map.of("frame",
                "##0101QN=20160801085857223;ST=32;CN=1062;PW=100000;MN=010000A8900016F000169DC0;Flag=5;CP=&&RtdInterval=30&&1C80\r\n"));
        assertThat(frame.at("/result/isError").asBoolean()).as(frame.toString()).isFalse();
        assertThat(frame.at("/result/structuredContent/checks").size()).isGreaterThan(0);
    }
}
