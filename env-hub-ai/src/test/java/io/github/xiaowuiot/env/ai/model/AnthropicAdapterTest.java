package io.github.xiaowuiot.env.ai.model;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnthropicAdapterTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final AnthropicAdapter adapter = new AnthropicAdapter(json);
    private final ModelProfile profile = new ModelProfile(2, "Claude", ChatProtocol.CLAUDE, null, "sk-ant-test",
            "claude-opus-5-5", 0.5, Duration.ofSeconds(60), 4096);

    @Test
    void endpointAndHeaders() {
        assertThat(adapter.endpoint(profile).toString()).isEqualTo("https://api.anthropic.com/v1/messages");
        ModelProfile proxy = new ModelProfile(2, "代理", ChatProtocol.CLAUDE, "https://proxy.example.com/v1/", null,
                "m", null, null, 0);
        assertThat(adapter.endpoint(proxy).toString()).isEqualTo("https://proxy.example.com/v1/messages");
        assertThat(adapter.headers(profile)).containsEntry("x-api-key", "sk-ant-test")
                .containsEntry("anthropic-version", AnthropicAdapter.API_VERSION);
    }

    @Test
    void requestBodyMergesToolResultsAndOmitsTemperature() {
        List<ChatMessage> messages = List.of(
                new ChatMessage.User(List.of(new ContentPart.Text("这张图看得清吗"), new ContentPart.Image("image/png", "iVBO"))),
                new ChatMessage.Assistant("我查一下", List.of(
                        new ToolCall("toolu_1", "query_alarms", json.createObjectNode(), null),
                        new ToolCall("toolu_2", "online_stats", json.createObjectNode(), null)), null),
                new ChatMessage.ToolResult("toolu_1", "query_alarms", "{}", false),
                new ChatMessage.ToolResult("toolu_2", "online_stats", "错误：没有权限", true));
        JsonNode body = adapter.requestBody(profile, new ChatRequest(CallPurpose.AGENT, "系统提示", messages,
                List.of(new ToolSpec("query_alarms", "查报警", json.createObjectNode().put("type", "object"))), true, null), true);

        assertThat(body.has("temperature")).as("2026-10-21 版本接口不接受采样参数").isFalse();
        assertThat(body.get("max_tokens").asInt()).isEqualTo(4096);
        assertThat(body.get("system").asString()).startsWith("系统提示").contains("JSON");
        assertThat(body.at("/tools/0/input_schema/type").asString()).isEqualTo("object");
        JsonNode msgs = body.get("messages");
        assertThat(msgs).hasSize(3);
        assertThat(msgs.at("/0/content/1/type").asString()).isEqualTo("image");
        assertThat(msgs.at("/0/content/1/source/media_type").asString()).isEqualTo("image/png");
        assertThat(msgs.at("/1/role").asString()).isEqualTo("assistant");
        assertThat(msgs.at("/1/content/1/type").asString()).isEqualTo("tool_use");
        assertThat(msgs.at("/2/role").asString()).isEqualTo("user");
        assertThat(msgs.at("/2/content")).hasSize(2);
        assertThat(msgs.at("/2/content/1/is_error").asBoolean()).isTrue();
    }

    @Test
    void thinkingBlocksReplayedOnlyForCurrentTurn() {
        JsonNode nativeBlocks = json.readTree("""
                [{"type":"thinking","thinking":"","signature":"sig-1"},
                 {"type":"tool_use","id":"toolu_1","name":"online_stats","input":{}}]
                """);
        ChatMessage.Assistant withThinking = new ChatMessage.Assistant("", List.of(new ToolCall("toolu_1", "online_stats",
                json.createObjectNode(), null)), new NativeContent(ChatProtocol.CLAUDE, nativeBlocks));
        ChatMessage.ToolResult result = new ChatMessage.ToolResult("toolu_1", "online_stats", "{}", false);

        // 本轮工具循环：思考块原样带回（含签名）
        JsonNode current = adapter.requestBody(profile, new ChatRequest(CallPurpose.AGENT, null,
                List.of(ChatMessage.User.text("在线多少"), withThinking, result), List.of(), false, null), false);
        assertThat(current.at("/messages/1/content/0/type").asString()).isEqualTo("thinking");
        assertThat(current.at("/messages/1/content/0/signature").asString()).isEqualTo("sig-1");

        // 更早轮次：思考块去掉，工具调用保留
        JsonNode later = adapter.requestBody(profile, new ChatRequest(CallPurpose.AGENT, null,
                List.of(ChatMessage.User.text("在线多少"), withThinking, result, ChatMessage.Assistant.text("12 个"),
                        ChatMessage.User.text("离线呢")), List.of(), false, null), false);
        assertThat(later.at("/messages/1/content")).hasSize(1);
        assertThat(later.at("/messages/1/content/0/type").asString()).isEqualTo("tool_use");
    }

    @Test
    void parseRecordedStreamWithThinkingTextAndToolUse() {
        String sse = """
                event: message_start
                data: {"type":"message_start","message":{"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5","content":[],"usage":{"input_tokens":200,"cache_read_input_tokens":100,"output_tokens":1}}}

                event: content_block_start
                data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"用户问在线数"}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"EqQBCgIY"}}

                event: content_block_stop
                data: {"type":"content_block_stop","index":0}

                event: content_block_start
                data: {"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}

                event: ping
                data: {"type":"ping"}

                event: content_block_delta
                data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"我来"}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"查一下。"}}

                event: content_block_stop
                data: {"type":"content_block_stop","index":1}

                event: content_block_start
                data: {"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_01","name":"online_stats","input":{}}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\\"org"}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"Id\\": 7}"}}

                event: content_block_stop
                data: {"type":"content_block_stop","index":2}

                event: message_delta
                data: {"type":"message_delta","delta":{"stop_reason":"tool_use","stop_sequence":null},"usage":{"output_tokens":45}}

                event: message_stop
                data: {"type":"message_stop"}

                """;
        List<String> deltas = new ArrayList<>();
        ProtocolAdapter.StreamAccumulator acc = adapter.newStream(deltas::add);
        SseParser parser = new SseParser(acc::onEvent);
        sse.lines().forEach(parser::line);
        parser.finish();

        assertThat(acc.completed()).isTrue();
        assertThat(deltas).containsExactly("我来", "查一下。");
        ChatResponse r = acc.result();
        assertThat(r.text()).isEqualTo("我来查一下。");
        assertThat(r.stopReason()).isEqualTo(StopReason.TOOL_CALLS);
        assertThat(r.usage()).isEqualTo(new TokenUsage(300, 45));
        assertThat(r.toolCalls()).singleElement().satisfies(c -> {
            assertThat(c.id()).isEqualTo("toolu_01");
            assertThat(c.arguments().get("orgId").asInt()).isEqualTo(7);
        });
        JsonNode content = r.nativeContent().content();
        assertThat(content).hasSize(3);
        assertThat(content.at("/0/thinking").asString()).isEqualTo("用户问在线数");
        assertThat(content.at("/0/signature").asString()).isEqualTo("EqQBCgIY");
        assertThat(content.at("/2/input/orgId").asInt()).isEqualTo(7);
    }

    @Test
    void parseNonStreamingResponseAndRefusal() {
        ChatResponse r = adapter.parseResponse(json.readTree("""
                {"id":"msg_2","type":"message","role":"assistant","model":"claude-opus-5-5",
                 "content":[{"type":"text","text":"共 12 个站点在线。"}],"stop_reason":"end_turn",
                 "usage":{"input_tokens":10,"output_tokens":8}}
                """));
        assertThat(r.text()).isEqualTo("共 12 个站点在线。");
        assertThat(r.stopReason()).isEqualTo(StopReason.END);
        assertThat(AnthropicAdapter.stopReason("refusal", false)).isEqualTo(StopReason.REFUSAL);
        assertThat(AnthropicAdapter.stopReason("max_tokens", true)).isEqualTo(StopReason.MAX_TOKENS);
    }

    @Test
    void streamErrorEventIsRetryableWhenOverloaded() {
        ProtocolAdapter.StreamAccumulator acc = adapter.newStream(null);
        assertThatThrownBy(() -> acc.onEvent(new SseParser.SseEvent("error",
                "{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}")))
                .isInstanceOfSatisfying(ModelCallException.class, e -> assertThat(e.isRetryable()).isTrue());
    }
}
