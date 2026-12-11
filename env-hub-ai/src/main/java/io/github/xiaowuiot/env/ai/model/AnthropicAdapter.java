package io.github.xiaowuiot.env.ai.model;

import io.github.xiaowuiot.env.core.i18n.Messages;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Anthropic Messages API（Claude），按 API 版本 {@value #API_VERSION} 实现。和 OpenAI 格式的主要差别：
 * <ul>
 *   <li>system 是顶层字段；工具结果放在 user 消息里；相邻同角色消息要合并（必须一问一答交替）</li>
 *   <li>不发送 temperature：这个版本的接口不再接受采样参数</li>
 *   <li>助手消息原样带回（含思考块和签名）：本轮工具循环里的思考块必须一字不改地回传，否则请求被拒；
 *       更早轮次的思考块统一去掉，这样历史怎么截取都不会触发「历史被改动」的校验，且每次发出的字节一致</li>
 * </ul>
 */
public final class AnthropicAdapter implements ProtocolAdapter {

    public static final String API_VERSION = "2026-10-21";
    public static final String DEFAULT_BASE_URL = "https://api.anthropic.com";
    private static final Set<String> THINKING = Set.of("thinking", "redacted_thinking");
    private static final Set<String> RETRYABLE_STREAM_ERRORS = Set.of("overloaded_error", "api_error", "rate_limit_error");

    private final JsonMapper json;

    public AnthropicAdapter(JsonMapper json) {
        this.json = json;
    }

    @Override
    public ChatProtocol protocol() {
        return ChatProtocol.CLAUDE;
    }

    /** 留空用官方地址；兼容「填到 /v1」和「填完整路径」两种写法。 */
    @Override
    public URI endpoint(ModelProfile profile) {
        String base = profile.baseUrl() == null || profile.baseUrl().isBlank() ? DEFAULT_BASE_URL : profile.baseUrl().strip();
        base = base.replaceAll("/+$", "");
        if (base.endsWith("/messages")) {
            return URI.create(base);
        }
        return URI.create(base.endsWith("/v1") ? base + "/messages" : base + "/v1/messages");
    }

    @Override
    public Map<String, String> headers(ModelProfile profile) {
        Map<String, String> h = new HashMap<>();
        h.put("anthropic-version", API_VERSION);
        if (profile.hasKey()) {
            h.put("x-api-key", profile.apiKey().strip());
        }
        return h;
    }

    @Override
    public ObjectNode requestBody(ModelProfile profile, ChatRequest request, boolean stream) {
        ObjectNode body = json.createObjectNode();
        body.put("model", profile.model());
        body.put("max_tokens", request.maxTokens() != null ? request.maxTokens() : profile.maxTokens());
        String system = request.system() == null ? "" : request.system();
        if (request.jsonOutput()) {
            system = system.isBlank() ? JsonOutputs.INSTRUCTION : system + "\n\n" + JsonOutputs.INSTRUCTION;
        }
        if (!system.isBlank()) {
            body.put("system", system);
        }
        body.set("messages", messages(request.messages()));
        if (!request.tools().isEmpty()) {
            ArrayNode tools = body.putArray("tools");
            for (ToolSpec t : request.tools()) {
                ObjectNode tool = tools.addObject().put("name", t.name()).put("description", t.description());
                tool.set("input_schema", t.inputSchema());
            }
        }
        if (stream) {
            body.put("stream", true);
        }
        return body;
    }

    private ArrayNode messages(List<ChatMessage> list) {
        int lastUser = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) instanceof ChatMessage.User) {
                lastUser = i;
            }
        }
        ArrayNode out = json.createArrayNode();
        String role = null;
        ArrayNode content = null;
        for (int i = 0; i < list.size(); i++) {
            ChatMessage m = list.get(i);
            String r = m instanceof ChatMessage.Assistant ? "assistant" : "user";
            ArrayNode blocks = switch (m) {
                case ChatMessage.User u -> userBlocks(u);
                case ChatMessage.Assistant a -> assistantBlocks(a, i > lastUser);
                case ChatMessage.ToolResult t -> {
                    ArrayNode a = json.createArrayNode();
                    ObjectNode b = a.addObject().put("type", "tool_result").put("tool_use_id", t.callId())
                            .put("content", t.content().isEmpty() ? Messages.get("ai.adapter.emptyContent") : t.content());
                    if (t.error()) {
                        b.put("is_error", true);
                    }
                    yield a;
                }
            };
            if (blocks.isEmpty()) {
                continue;
            }
            if (r.equals(role)) {
                content.addAll(blocks);
            } else {
                role = r;
                content = blocks;
                out.addObject().put("role", r).set("content", content);
            }
        }
        return out;
    }

    private ArrayNode userBlocks(ChatMessage.User u) {
        ArrayNode a = json.createArrayNode();
        for (ContentPart p : u.parts()) {
            switch (p) {
                case ContentPart.Text t -> {
                    if (!t.text().isBlank()) {
                        a.addObject().put("type", "text").put("text", t.text());
                    }
                }
                case ContentPart.Image i -> a.addObject().put("type", "image").putObject("source")
                        .put("type", "base64").put("media_type", i.mediaType()).put("data", i.base64());
            }
        }
        return a;
    }

    /**
     * @param currentTurn 是不是最后一条用户消息之后的（本轮工具循环）
     */
    private ArrayNode assistantBlocks(ChatMessage.Assistant a, boolean currentTurn) {
        ArrayNode out = json.createArrayNode();
        NativeContent nc = a.nativeContent();
        if (nc != null && nc.protocol() == ChatProtocol.CLAUDE && nc.content() != null && nc.content().isArray()) {
            for (JsonNode block : nc.content()) {
                if (currentTurn || !THINKING.contains(Json.text(block.path("type")))) {
                    out.add(block.deepCopy());
                }
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        if (!a.text().isBlank()) {
            out.addObject().put("type", "text").put("text", a.text());
        }
        for (ToolCall c : a.toolCalls()) {
            out.addObject().put("type", "tool_use").put("id", c.id()).put("name", c.name()).set("input", c.arguments());
        }
        return out;
    }

    @Override
    public ChatResponse parseResponse(JsonNode body) {
        JsonNode content = body.path("content");
        if (!content.isArray()) {
            throw ModelCallException.protocol(Messages.get("ai.adapter.noContent", errorMessage(body.toString())), null);
        }
        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        for (JsonNode b : content) {
            switch (Json.text(b.path("type"))) {
                case "text" -> text.append(Json.text(b.path("text")));
                case "tool_use" -> calls.add(new ToolCall(Json.text(b.path("id")), Json.text(b.path("name")),
                        b.path("input").isObject() ? b.path("input") : json.createObjectNode(), null));
                default -> {
                    // 思考块等只在原样回传时用
                }
            }
        }
        return new ChatResponse(text.toString(), calls, stopReason(Json.text(body.path("stop_reason")), !calls.isEmpty()),
                usage(body.path("usage"), TokenUsage.ZERO), Json.text(body.path("model")),
                new NativeContent(ChatProtocol.CLAUDE, content));
    }

    static StopReason stopReason(String reason, boolean hasCalls) {
        return switch (reason) {
            case "end_turn", "stop_sequence", "" -> hasCalls ? StopReason.TOOL_CALLS : StopReason.END;
            case "tool_use" -> StopReason.TOOL_CALLS;
            case "max_tokens", "model_context_window_exceeded" -> StopReason.MAX_TOKENS;
            case "refusal" -> StopReason.REFUSAL;
            default -> StopReason.OTHER;
        };
    }

    /** 输入 token 含缓存读写部分，预算按实际处理量算。 */
    private static TokenUsage usage(JsonNode u, TokenUsage base) {
        if (!u.isObject()) {
            return base;
        }
        int input = u.has("input_tokens") || u.has("cache_read_input_tokens")
                ? u.path("input_tokens").asInt(0) + u.path("cache_read_input_tokens").asInt(0)
                + u.path("cache_creation_input_tokens").asInt(0)
                : base.input();
        int output = u.has("output_tokens") ? u.path("output_tokens").asInt(0) : base.output();
        return new TokenUsage(input, output);
    }

    @Override
    public String errorMessage(String body) {
        try {
            JsonNode node = json.readTree(body);
            JsonNode error = node.path("error");
            if (error.isObject()) {
                String type = Json.text(error.path("type"));
                String message = Json.text(error.path("message"));
                return type.isEmpty() ? message : type + ": " + message;
            }
        } catch (JacksonException ignored) {
            // 不是 JSON
        }
        return Json.abbreviate(body == null ? "" : body.strip(), 300);
    }

    @Override
    public StreamAccumulator newStream(StreamListener listener) {
        return new Stream(listener);
    }

    /**
     * 流式响应：message_start → (content_block_start → content_block_delta* → content_block_stop)* → message_delta → message_stop。
     * 文字、思考、工具参数按块下标分别累积，结束时拼回和非流式一样的 content 数组。
     */
    private final class Stream implements StreamAccumulator {

        private final StreamListener listener;
        private final Map<Integer, ObjectNode> blocks = new TreeMap<>();
        private final Map<Integer, StringBuilder> texts = new HashMap<>();
        private final Map<Integer, StringBuilder> thinking = new HashMap<>();
        private final Map<Integer, StringBuilder> inputs = new HashMap<>();
        private TokenUsage usage = TokenUsage.ZERO;
        private String model = "";
        private String stopReason = "";
        private boolean done;
        private boolean emitted;

        Stream(StreamListener listener) {
            this.listener = listener;
        }

        @Override
        public void onEvent(SseParser.SseEvent event) {
            JsonNode data;
            try {
                data = json.readTree(event.data());
            } catch (JacksonException e) {
                throw ModelCallException.protocol(Messages.get("ai.adapter.badStream", Json.abbreviate(event.data(), 120)), e);
            }
            int index = data.path("index").asInt(0);
            switch (Json.text(data.path("type"))) {
                case "message_start" -> {
                    JsonNode message = data.path("message");
                    model = Json.text(message.path("model"));
                    usage = usage(message.path("usage"), usage);
                }
                case "content_block_start" -> {
                    JsonNode block = data.path("content_block");
                    blocks.put(index, block.isObject() ? (ObjectNode) block.deepCopy() : json.createObjectNode());
                }
                case "content_block_delta" -> delta(index, data.path("delta"));
                case "message_delta" -> {
                    String reason = Json.text(data.path("delta").path("stop_reason"));
                    if (!reason.isEmpty()) {
                        stopReason = reason;
                    }
                    usage = usage(data.path("usage"), usage);
                }
                case "message_stop" -> done = true;
                case "error" -> {
                    JsonNode error = data.path("error");
                    String type = Json.text(error.path("type"));
                    throw new ModelCallException(ModelCallException.Kind.STREAM_ERROR, 0,
                            RETRYABLE_STREAM_ERRORS.contains(type), type + ": " + Json.text(error.path("message")),
                            null, null);
                }
                default -> {
                    // ping、content_block_stop：块在结束时统一拼装
                }
            }
        }

        private void delta(int index, JsonNode delta) {
            switch (Json.text(delta.path("type"))) {
                case "text_delta" -> {
                    String piece = Json.text(delta.path("text"));
                    texts.computeIfAbsent(index, i -> new StringBuilder()).append(piece);
                    if (!piece.isEmpty()) {
                        emitted = true;
                        if (listener != null) {
                            listener.onTextDelta(piece);
                        }
                    }
                }
                case "input_json_delta" -> inputs.computeIfAbsent(index, i -> new StringBuilder())
                        .append(Json.text(delta.path("partial_json")));
                case "thinking_delta" -> thinking.computeIfAbsent(index, i -> new StringBuilder())
                        .append(Json.text(delta.path("thinking")));
                case "signature_delta" -> block(index).put("signature", Json.text(delta.path("signature")));
                case "citations_delta" -> {
                    ObjectNode b = block(index);
                    ArrayNode citations = b.has("citations") && b.get("citations").isArray()
                            ? (ArrayNode) b.get("citations") : b.putArray("citations");
                    citations.add(delta.path("citation"));
                }
                default -> {
                    // 未知增量类型：忽略，不影响已知内容
                }
            }
        }

        private ObjectNode block(int index) {
            return blocks.computeIfAbsent(index, i -> json.createObjectNode());
        }

        @Override
        public boolean completed() {
            return done;
        }

        @Override
        public boolean emitted() {
            return emitted;
        }

        @Override
        public ChatResponse result() {
            ArrayNode content = json.createArrayNode();
            StringBuilder text = new StringBuilder();
            List<ToolCall> calls = new ArrayList<>();
            for (var e : blocks.entrySet()) {
                int i = e.getKey();
                ObjectNode b = e.getValue();
                switch (Json.text(b.path("type"))) {
                    case "text" -> {
                        String t = texts.containsKey(i) ? texts.get(i).toString() : Json.text(b.path("text"));
                        b.put("text", t);
                        text.append(t);
                    }
                    case "thinking" -> {
                        if (thinking.containsKey(i)) {
                            b.put("thinking", thinking.get(i).toString());
                        }
                    }
                    case "tool_use" -> {
                        ToolCall call = inputs.containsKey(i)
                                ? Json.toolCall(json, Json.text(b.path("id")), Json.text(b.path("name")), inputs.get(i).toString())
                                : new ToolCall(Json.text(b.path("id")), Json.text(b.path("name")),
                                b.path("input").isObject() ? b.path("input") : json.createObjectNode(), null);
                        b.set("input", call.arguments());
                        calls.add(call);
                    }
                    default -> {
                        // 其他块原样保留
                    }
                }
                content.add(b);
            }
            return new ChatResponse(text.toString(), calls, stopReason(stopReason, !calls.isEmpty()), usage, model,
                    new NativeContent(ChatProtocol.CLAUDE, content));
        }
    }
}
