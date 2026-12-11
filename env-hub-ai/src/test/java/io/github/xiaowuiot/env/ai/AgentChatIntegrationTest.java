package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 平台助手：多轮对话和工具调用（SSE）、数据范围、写操作的确认卡片和拒绝、发给模型的内容不带密码密钥。
 * 模型是本地假服务，按脚本回答。
 */
class AgentChatIntegrationTest extends AiIntegrationTestSupport {

    private static List<String> toolNames(JsonNode request) {
        List<String> names = new ArrayList<>();
        request.path("tools").forEach(t -> names.add(t.at("/function/name").asString()));
        return names;
    }

    @Test
    void multiTurnChatWithToolCall() throws Exception {
        String admin = admin();
        Unit u = unit(admin, "助手");
        MODEL.script.add(new FakeModelServer.Tool("call_1", "search_sites",
                "{\"keyword\":\"" + u.siteName() + "\"}"));
        MODEL.script.add(new FakeModelServer.Text("找到 1 个站点。"));

        List<Sse> events = chat(admin, null, "有没有叫" + u.siteName() + "的站点？");

        assertThat(names(events)).startsWith("start", "tool_call", "tool_result").endsWith("done").contains("text")
                .doesNotContain("error", "confirm");
        long conversationId = first(events, "start").data().get("conversationId").asLong();
        assertThat(first(events, "tool_call").data().get("tool").asString()).isEqualTo("search_sites");
        assertThat(first(events, "tool_result").data().get("outcome").asString()).isEqualTo("DATA");
        JsonNode done = first(events, "done").data();
        assertThat(done.get("conversationId").asLong()).isEqualTo(conversationId);
        assertThat(done.get("stop").asString()).isEqualTo("FINISHED");
        assertThat(done.get("text").asString()).isEqualTo("找到 1 个站点。");
        String streamed = events.stream().filter(e -> "text".equals(e.name())).map(e -> e.data().get("text").asString())
                .reduce("", String::concat);
        assertThat(streamed).isEqualTo("找到 1 个站点。");

        // 第一次请求：流式、带工具定义（管理员能用写工具）；第二次带上工具结果
        JsonNode req1 = MODEL.body(0);
        assertThat(req1.get("stream").asBoolean()).isTrue();
        assertThat(toolNames(req1)).contains("search_sites", "site_latest", "query_history", "query_alarms",
                "device_status", "recent_frames", "data_validity", "forward_links", "command_records", "send_command",
                "handle_alarm");
        JsonNode req2 = MODEL.body(1);
        assertThat(req2.get("messages").toString()).contains("call_1", u.siteName());

        // 第二轮：历史带上去
        MODEL.script.add(new FakeModelServer.Text("还是这个站点。"));
        List<Sse> second = chat(admin, conversationId, "再确认一下");
        assertThat(first(second, "done").data().get("conversationId").asLong()).isEqualTo(conversationId);
        JsonNode req3 = MODEL.body(2);
        // system + 第一轮（用户、助手调工具、工具结果、助手回答）+ 这一轮的用户消息
        assertThat(req3.get("messages")).hasSize(6);
        assertThat(req3.get("messages").toString()).contains("有没有叫" + u.siteName());

        JsonNode history = call(HttpMethod.GET, "/api/v1/ai/conversations/" + conversationId, admin, null, 200);
        assertThat(history.get("data")).extracting(n -> n.get("role").asString())
                .containsExactly("USER", "ASSISTANT", "TOOL", "ASSISTANT", "USER", "ASSISTANT");
        assertThat(history.at("/data/0/content").asString()).isEqualTo("有没有叫" + u.siteName() + "的站点？");
        assertThat(history.at("/data/1/toolCalls/0/name").asString()).isEqualTo("search_sites");
        JsonNode list = call(HttpMethod.GET, "/api/v1/ai/conversations", admin, null, 200);
        assertThat(list.at("/data/total").asLong()).isGreaterThanOrEqualTo(1);

        // 别人看不到、删了就没了
        String other = user(admin, 1, List.of("ai:use"));
        call(HttpMethod.GET, "/api/v1/ai/conversations/" + conversationId, other, null, 404);
        call(HttpMethod.DELETE, "/api/v1/ai/conversations/" + conversationId, admin, null, 200);
        call(HttpMethod.GET, "/api/v1/ai/conversations/" + conversationId, admin, null, 404);
    }

    @Test
    void restrictedUserSeesOnlyOwnOrgAndOwnTools() throws Exception {
        String admin = admin();
        Unit mine = unit(admin, "甲");
        Unit other = unit(admin, "乙");
        String token = user(admin, mine.org(), List.of("ai:use", "site:view", "monitor:view"));
        MODEL.script.add(new FakeModelServer.Tool("c1", "search_sites", "{}"));
        MODEL.script.add(new FakeModelServer.Tool("c2", "send_command",
                "{\"dauId\":" + other.dau() + ",\"cn\":\"2011\"}"));
        MODEL.script.add(new FakeModelServer.Text("只有一个站点。"));

        List<Sse> events = chat(token, null, "我能看到哪些站点？");

        assertThat(toolNames(MODEL.body(0))).contains("search_sites", "site_latest")
                .doesNotContain("send_command", "handle_alarm", "query_alarms", "recent_frames");
        String toolResult = MODEL.body(1).get("messages").toString();
        assertThat(toolResult).contains(mine.siteName()).doesNotContain(other.siteName());
        // 模型硬要调没权限的写工具：报错交还模型，不生成动作、不下发
        List<Sse> results = events.stream().filter(e -> "tool_result".equals(e.name())).toList();
        assertThat(results.get(1).data().get("outcome").asString()).isEqualTo("ERROR");
        assertThat(names(events)).doesNotContain("confirm");
        assertThat(gateway.sent).isEmpty();
    }

    @Test
    void writeToolsNeedConfirmation() throws Exception {
        String admin = admin();
        Unit u = unit(admin, "写");
        sessions.online.add(u.mn());
        MODEL.script.add(new FakeModelServer.Tool("w1", "send_command", "{\"dauId\":" + u.dau() + ",\"cn\":\"2011\"}"));
        MODEL.script.add(new FakeModelServer.Text("已生成下发命令的待确认动作，请在卡片上确认。"));

        List<Sse> events = chat(admin, null, "让这台数采仪报一下实时数据");

        JsonNode confirm = first(events, "confirm").data();
        long actionId = confirm.at("/action/id").asLong();
        assertThat(confirm.at("/action/status").asString()).isEqualTo("PENDING");
        assertThat(confirm.at("/action/tool").asString()).isEqualTo("send_command");
        assertThat(confirm.at("/action/payload/cn").asString()).isEqualTo("2011");
        assertThat(first(events, "tool_result").data().get("actionId").asLong()).isEqualTo(actionId);
        assertThat(gateway.sent).as("确认前不下发").isEmpty();
        long conversationId = first(events, "start").data().get("conversationId").asLong();

        JsonNode pending = call(HttpMethod.GET, "/api/v1/ai/actions?status=PENDING", admin, null, 200);
        assertThat(pending.at("/data/items").toString()).contains("\"id\":\"" + actionId + "\"");
        JsonNode done = call(HttpMethod.POST, "/api/v1/ai/actions/" + actionId + "/confirm", admin, null, 200).get("data");
        assertThat(done.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(gateway.sent).singleElement().satisfies(s -> {
            assertThat(s.mn()).isEqualTo(u.mn());
            assertThat(s.cn()).isEqualTo("2011");
            assertThat(s.origin().source()).isEqualTo(CommandGateway.Source.AI);
            assertThat(s.origin().operator()).isEqualTo("admin");
        });
        call(HttpMethod.POST, "/api/v1/ai/actions/" + actionId + "/confirm", admin, null, 409);

        // 历史里的工具结果带着动作的当前状态，打开会话能还原卡片
        JsonNode history = call(HttpMethod.GET, "/api/v1/ai/conversations/" + conversationId, admin, null, 200);
        JsonNode tool = null;
        for (JsonNode m : history.get("data")) {
            if ("TOOL".equals(m.get("role").asString())) {
                tool = m;
            }
        }
        assertThat(tool).isNotNull();
        assertThat(tool.get("actionId").asLong()).isEqualTo(actionId);
        assertThat(tool.at("/action/status").asString()).isEqualTo("SUCCEEDED");

        // 报警：先拒绝，报警不动；再来一次确认，报警变成已确认
        long alarm = openAlarm(u);
        MODEL.script.add(new FakeModelServer.Tool("a1", "handle_alarm",
                "{\"alarmId\":" + alarm + ",\"action\":\"ACK\",\"remark\":\"现场已处理\"}"));
        MODEL.script.add(new FakeModelServer.Text("请确认。"));
        long rejectId = first(chat(admin, null, "确认这条报警"), "confirm").data().at("/action/id").asLong();
        JsonNode rejected = call(HttpMethod.POST, "/api/v1/ai/actions/" + rejectId + "/reject", admin,
                Map.of("reason", "先不处理"), 200).get("data");
        assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");
        assertThat(alarmStatus(alarm)).isEqualTo("OPEN");
        call(HttpMethod.POST, "/api/v1/ai/actions/" + rejectId + "/confirm", admin, null, 409);

        MODEL.script.add(new FakeModelServer.Tool("a2", "handle_alarm",
                "{\"alarmId\":" + alarm + ",\"action\":\"ACK\",\"remark\":\"现场已处理\"}"));
        MODEL.script.add(new FakeModelServer.Text("请确认。"));
        long ackId = first(chat(admin, null, "确认这条报警"), "confirm").data().at("/action/id").asLong();
        call(HttpMethod.POST, "/api/v1/ai/actions/" + ackId + "/confirm", admin,
                Map.of("overrides", Map.of("remark", "已通知运维")), 200);
        assertThat(alarmStatus(alarm)).isEqualTo("ACKED");
        assertThat(jdbc.queryForObject("select ack_remark from eh_alarm where id = ?", String.class, alarm))
                .isEqualTo("已通知运维");

        // 赋码、换钥、改密码这类专门流程的命令不开放
        MODEL.script.add(new FakeModelServer.Tool("d1", "send_command", "{\"dauId\":" + u.dau() + ",\"cn\":\"1072\"}"));
        MODEL.script.add(new FakeModelServer.Text("这个要去台账里改。"));
        List<Sse> dedicated = chat(admin, null, "把访问密码改了");
        assertThat(first(dedicated, "tool_result").data().get("outcome").asString()).isEqualTo("ERROR");
        assertThat(names(dedicated)).doesNotContain("confirm");
        assertThat(gateway.sent).hasSize(1);
    }

    @Test
    void secretsNeverReachTheModel() throws Exception {
        String admin = admin();
        Unit u = unit(admin, "密");
        frames.frames.put(u.mn(), List.of(
                new FrameMonitor.Frame(Instant.now(), "DOWN", "##0120QN=20261211120000000;ST=32;CN=1072;PW=123456;MN="
                        + u.mn() + ";Flag=5;CP=&&NewPW=777777&&1C80", true, false, false, "1072", true),
                new FrameMonitor.Frame(Instant.now(), "UP", "##0100QN=20261211120000000;ST=32;CN=1014;PW=123456;MN="
                        + u.mn() + ";Flag=5;CP=&&NewSK=ABCDEFABCDEF1234&&2D91", true, true, false, "1014", true)));
        MODEL.script.add(new FakeModelServer.Tool("f1", "recent_frames", "{\"dauId\":\"" + u.dau() + "\"}"));
        MODEL.script.add(new FakeModelServer.Tool("f2", "device_status", "{\"mn\":\"" + u.mn() + "\"}"));
        MODEL.script.add(new FakeModelServer.Text("看完了，访问密码已打码。"));

        List<Sse> events = chat(admin, null, "帮我看看这台的报文，现场说密码是 PW=654321");

        String sent = MODEL.allBodies();
        assertThat(MODEL.requests).hasSize(3);
        assertThat(sent).doesNotContain("123456", "777777", "ABCDEFABCDEF1234", "654321", MODEL_KEY)
                .contains("PW=******", "NewPW=******", "NewSK=******");
        assertThat(events.toString()).doesNotContain("123456", "654321");

        await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.queryForObject(
                "select count(*) from eh_ai_tool_log where tool = 'recent_frames'", Integer.class) > 0);
        List<String> logs = jdbc.queryForList("select concat(coalesce(arguments, ''), '|', coalesce(summary, '')) "
                + "from eh_ai_tool_log", String.class);
        assertThat(String.join("\n", logs)).doesNotContain("123456", "654321");
        List<String> stored = jdbc.queryForList("select coalesce(content, '') from eh_ai_message", String.class);
        assertThat(String.join("\n", stored)).doesNotContain("123456", "654321", "777777");
    }

    @Test
    void chatNeedsAiUseAndAModel() throws Exception {
        String admin = admin();
        String noAi = user(admin, 1, List.of("site:view"));
        call(HttpMethod.GET, "/api/v1/ai/conversations", noAi, null, 403);
        call(HttpMethod.GET, "/api/v1/ai/actions", noAi, null, 403);
        // 不存在的会话：开流之前就返回 JSON 错误
        var missing = mvc.perform(post("/api/v1/ai/chat").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("conversationId", 1, "message", "继续")))).andReturn();
        assertThat(missing.getResponse().getStatus()).isEqualTo(404);
        assertThat(missing.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains(String.valueOf(AiError.CONVERSATION_NOT_FOUND.code()));
    }

    @Test
    void claudeStreamingToolLoop() throws Exception {
        String admin = admin();
        Unit u = unit(admin, "C");
        long openAi = -1;
        for (JsonNode m : call(HttpMethod.GET, "/api/v1/ai/models", admin, null, 200).get("data")) {
            if (m.get("isDefault").asBoolean()) {
                openAi = m.get("id").asLong();
            }
        }
        String s = suffix();
        long claude = call(HttpMethod.POST, "/api/v1/ai/models", admin, Map.of("name", "Claude 对话" + s,
                "provider", "CLAUDE", "baseUrl", MODEL.baseUrl(), "apiKey", "sk-ant-chat-" + s, "model", "claude-test",
                "isDefault", true), 200).at("/data/id").asLong();
        try {
            MODEL.script.add(new FakeModelServer.Tool("toolu_1", "search_sites", "{\"keyword\":\"" + u.siteName() + "\"}"));
            MODEL.script.add(new FakeModelServer.Text("Claude 找到了这个站点。"));
            List<Sse> events = chat(admin, null, "找一下" + u.siteName());
            assertThat(first(events, "done").data().get("text").asString()).isEqualTo("Claude 找到了这个站点。");
            assertThat(MODEL.requests).hasSize(2).allSatisfy(r -> assertThat(r.path()).isEqualTo("/v1/messages"));
            JsonNode second = MODEL.body(1);
            assertThat(second.get("stream").asBoolean()).isTrue();
            // 工具结果放在 user 消息里，紧跟助手的 tool_use
            assertThat(second.at("/messages/1/content/0/type").asString()).isEqualTo("tool_use");
            assertThat(second.at("/messages/2/content/0/type").asString()).isEqualTo("tool_result");
            assertThat(second.at("/messages/2/content/0/content").asString()).contains(u.siteName());
            assertThat(MODEL.allBodies()).doesNotContain("sk-ant-chat-" + s);
        } finally {
            call(HttpMethod.POST, "/api/v1/ai/models/" + openAi + "/default", admin, null, 200);
            call(HttpMethod.DELETE, "/api/v1/ai/models/" + claude, admin, null, 200);
        }
    }

    private String alarmStatus(long id) {
        return jdbc.queryForObject("select status from eh_alarm where id = ?", String.class, id);
    }
}
