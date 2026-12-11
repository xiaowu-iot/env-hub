package io.github.xiaowuiot.env.ai.model;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAiAdapterTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final OpenAiAdapter adapter = new OpenAiAdapter(json);
    private final ModelProfile profile = new ModelProfile(1, "测试", ChatProtocol.OPENAI, "http://127.0.0.1:11434/v1/",
            "sk-test", "qwen-plus", 0.3, Duration.ofSeconds(30), 2048);

    @Test
    void endpointAndHeaders() {
        assertThat(adapter.endpoint(profile).toString()).isEqualTo("http://127.0.0.1:11434/v1/chat/completions");
        assertThat(adapter.headers(profile)).containsEntry("Authorization", "Bearer sk-test");
        ModelProfile noKey = new ModelProfile(1, "本地", ChatProtocol.OPENAI, "http://x/v1/chat/completions", null, "m",
                null, null, 0);
        assertThat(adapter.endpoint(noKey).toString()).isEqualTo("http://x/v1/chat/completions");
        assertThat(adapter.headers(noKey)).isEmpty();
        assertThat(noKey.toString()).doesNotContain("sk-");
        assertThat(profile.toString()).doesNotContain("sk-test");
    }

    @Test
    void requestBodyWithToolsImagesAndToolResults() {
        ObjectNode schema = json.createObjectNode().put("type", "object");
        List<ChatMessage> messages = List.of(
                new ChatMessage.User(List.of(new ContentPart.Text("看看这张图"), new ContentPart.Image("image/jpeg", "QUJD"))),
                new ChatMessage.Assistant("", List.of(new ToolCall("call_1", "search_sites",
                        json.createObjectNode().put("keyword", "粤B"), null)), null),
                new ChatMessage.ToolResult("call_1", "search_sites", "{\"total\":3}", false));
        JsonNode body = adapter.requestBody(profile, new ChatRequest(CallPurpose.AGENT, "你是助手", messages,
                List.of(new ToolSpec("search_sites", "查站点", schema)), false, null), true);

        assertThat(body.get("model").asString()).isEqualTo("qwen-plus");
        assertThat(body.get("temperature").asDouble()).isEqualTo(0.3);
        assertThat(body.get("max_tokens").asInt()).isEqualTo(2048);
        assertThat(body.get("stream").asBoolean()).isTrue();
        assertThat(body.at("/stream_options/include_usage").asBoolean()).isTrue();
        JsonNode msgs = body.get("messages");
        assertThat(msgs.get(0).get("role").asString()).isEqualTo("system");
        assertThat(msgs.get(1).at("/content/1/image_url/url").asString()).isEqualTo("data:image/jpeg;base64,QUJD");
        assertThat(msgs.get(2).get("content").isNull()).isTrue();
        assertThat(msgs.get(2).at("/tool_calls/0/function/arguments").asString()).isEqualTo("{\"keyword\":\"粤B\"}");
        assertThat(msgs.get(3).get("role").asString()).isEqualTo("tool");
        assertThat(msgs.get(3).get("tool_call_id").asString()).isEqualTo("call_1");
        assertThat(body.at("/tools/0/function/name").asString()).isEqualTo("search_sites");
        assertThat(body.has("response_format")).isFalse();
    }

    @Test
    void jsonOutputUsesResponseFormatAndInstruction() {
        JsonNode body = adapter.requestBody(profile, ChatRequest.simple(CallPurpose.EXPLAIN, "写日报", "数据", true), false);
        assertThat(body.at("/response_format/type").asString()).isEqualTo("json_object");
        assertThat(body.at("/messages/0/content").asString()).contains("JSON");
        assertThat(body.has("stream")).isFalse();
    }

    @Test
    void parseNonStreamingResponse() {
        JsonNode body = json.readTree("""
                {"id":"x","model":"qwen-plus","choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant",
                "content":null,"tool_calls":[{"id":"call_9","type":"function","function":{"name":"online_stats","arguments":"{}"}},
                {"id":"call_10","type":"function","function":{"name":"x","arguments":"{bad"}}]}}],
                "usage":{"prompt_tokens":120,"completion_tokens":30}}
                """);
        ChatResponse r = adapter.parseResponse(body);
        assertThat(r.stopReason()).isEqualTo(StopReason.TOOL_CALLS);
        assertThat(r.text()).isEmpty();
        assertThat(r.toolCalls()).hasSize(2);
        assertThat(r.toolCalls().get(0).valid()).isTrue();
        assertThat(r.toolCalls().get(1).valid()).isFalse();
        assertThat(r.usage()).isEqualTo(new TokenUsage(120, 30));
        assertThat(r.model()).isEqualTo("qwen-plus");
    }

    @Test
    void parseRecordedStream() {
        String sse = """
                data: {"id":"1","model":"qwen-plus","choices":[{"index":0,"delta":{"role":"assistant","content":"先查"}}]}

                data: {"id":"1","choices":[{"index":0,"delta":{"content":"一下。"}}]}

                data: {"id":"1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"search_sites","arguments":""}}]}}]}

                data: {"id":"1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\\"keyword\\":"}}]}}]}

                data: {"id":"1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\\"粤B\\"}"}}]}}]}

                data: {"id":"1","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}

                data: {"id":"1","choices":[],"usage":{"prompt_tokens":50,"completion_tokens":12}}

                data: [DONE]

                """;
        List<String> deltas = new ArrayList<>();
        ProtocolAdapter.StreamAccumulator acc = adapter.newStream(deltas::add);
        SseParser parser = new SseParser(acc::onEvent);
        sse.lines().forEach(parser::line);
        parser.finish();

        assertThat(acc.completed()).isTrue();
        assertThat(acc.emitted()).isTrue();
        assertThat(deltas).containsExactly("先查", "一下。");
        ChatResponse r = acc.result();
        assertThat(r.text()).isEqualTo("先查一下。");
        assertThat(r.stopReason()).isEqualTo(StopReason.TOOL_CALLS);
        assertThat(r.toolCalls()).singleElement().satisfies(c -> {
            assertThat(c.id()).isEqualTo("call_1");
            assertThat(c.name()).isEqualTo("search_sites");
            assertThat(c.arguments().get("keyword").asString()).isEqualTo("粤B");
        });
        assertThat(r.usage()).isEqualTo(new TokenUsage(50, 12));
        assertThat(r.model()).isEqualTo("qwen-plus");
    }

    @Test
    void streamErrorChunkThrows() {
        ProtocolAdapter.StreamAccumulator acc = adapter.newStream(null);
        assertThatThrownBy(() -> acc.onEvent(new SseParser.SseEvent(null, "{\"error\":{\"message\":\"额度不足\"}}")))
                .isInstanceOf(ModelCallException.class).hasMessageContaining("额度不足");
    }

    @Test
    void errorMessageExtraction() {
        assertThat(adapter.errorMessage("{\"error\":{\"message\":\"Invalid API key\",\"type\":\"auth\"}}"))
                .isEqualTo("Invalid API key");
        assertThat(adapter.errorMessage("<html>502 Bad Gateway</html>")).contains("502");
    }
}
