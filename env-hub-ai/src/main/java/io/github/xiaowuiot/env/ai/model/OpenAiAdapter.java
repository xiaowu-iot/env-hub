package io.github.xiaowuiot.env.ai.model;

import io.github.xiaowuiot.env.core.i18n.Messages;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * OpenAI Chat Completions 兼容协议。国内各家和 Ollama / vLLM 都实现了这个接口，但细节参差：
 * 这里只用公认的字段（messages / tools / tool_calls / max_tokens / stream_options），不用各家扩展。
 */
public final class OpenAiAdapter implements ProtocolAdapter {

    private final JsonMapper json;

    public OpenAiAdapter(JsonMapper json) {
        this.json = json;
    }

    @Override
    public ChatProtocol protocol() {
        return ChatProtocol.OPENAI;
    }

    /** 地址填到 {@code /v1}（各家文档里的 base_url）；已经写到 /chat/completions 的原样用。 */
    @Override
    public URI endpoint(ModelProfile profile) {
        String base = profile.baseUrl() == null ? "" : profile.baseUrl().strip();
        if (base.isEmpty()) {
            throw ModelCallException.protocol(Messages.get("ai.adapter.urlRequired"), null);
        }
        base = base.replaceAll("/+$", "");
        return URI.create(base.endsWith("/chat/completions") ? base : base + "/chat/completions");
    }

    /** 本地 Ollama 不需要 key，没填就不带认证头。 */
    @Override
    public Map<String, String> headers(ModelProfile profile) {
        return profile.hasKey() ? Map.of("Authorization", "Bearer " + profile.apiKey().strip()) : Map.of();
    }

    @Override
    public ObjectNode requestBody(ModelProfile profile, ChatRequest request, boolean stream) {
        ObjectNode body = json.createObjectNode();
        body.put("model", profile.model());
        ArrayNode messages = body.putArray("messages");
        String system = system(request);
        if (!system.isBlank()) {
            messages.addObject().put("role", "system").put("content", system);
        }
        for (ChatMessage m : request.messages()) {
            switch (m) {
                case ChatMessage.User u -> user(messages.addObject(), u);
                case ChatMessage.Assistant a -> assistant(messages.addObject(), a);
                case ChatMessage.ToolResult t -> messages.addObject().put("role", "tool")
                        .put("tool_call_id", t.callId()).put("content", t.content());
            }
        }
        if (!request.tools().isEmpty()) {
            ArrayNode tools = body.putArray("tools");
            for (ToolSpec t : request.tools()) {
                ObjectNode fn = tools.addObject().put("type", "function").putObject("function");
                fn.put("name", t.name()).put("description", t.description());
                fn.set("parameters", t.inputSchema());
            }
        }
        if (profile.temperature() != null) {
            body.put("temperature", profile.temperature());
        }
        body.put("max_tokens", request.maxTokens() != null ? request.maxTokens() : profile.maxTokens());
        if (request.jsonOutput() && request.tools().isEmpty()) {
            body.putObject("response_format").put("type", "json_object");
        }
        if (stream) {
            body.put("stream", true);
            // 不加这个，流式响应里没有 token 用量
            body.putObject("stream_options").put("include_usage", true);
        }
        return body;
    }

    private static String system(ChatRequest request) {
        String s = request.system() == null ? "" : request.system();
        return request.jsonOutput() ? (s.isBlank() ? JsonOutputs.INSTRUCTION : s + "\n\n" + JsonOutputs.INSTRUCTION) : s;
    }

    private static void user(ObjectNode node, ChatMessage.User u) {
        node.put("role", "user");
        if (u.parts().size() == 1 && u.parts().getFirst() instanceof ContentPart.Text t) {
            node.put("content", t.text());
            return;
        }
        ArrayNode parts = node.putArray("content");
        for (ContentPart p : u.parts()) {
            switch (p) {
                case ContentPart.Text t -> parts.addObject().put("type", "text").put("text", t.text());
                case ContentPart.Image i -> parts.addObject().put("type", "image_url").putObject("image_url")
                        .put("url", "data:" + i.mediaType() + ";base64," + i.base64());
            }
        }
    }

    private void assistant(ObjectNode node, ChatMessage.Assistant a) {
        node.put("role", "assistant");
        if (a.text().isEmpty() && !a.toolCalls().isEmpty()) {
            node.putNull("content");
        } else {
            node.put("content", a.text());
        }
        if (!a.toolCalls().isEmpty()) {
            ArrayNode calls = node.putArray("tool_calls");
            for (ToolCall c : a.toolCalls()) {
                calls.addObject().put("id", c.id()).put("type", "function").putObject("function")
                        .put("name", c.name()).put("arguments", json.writeValueAsString(c.arguments()));
            }
        }
    }

    @Override
    public ChatResponse parseResponse(JsonNode body) {
        JsonNode choices = body.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            throw ModelCallException.protocol(Messages.get("ai.adapter.noChoices", Json.abbreviate(errorMessage(body.toString()), 200)), null);
        }
        JsonNode choice = choices.get(0);
        JsonNode message = choice.path("message");
        List<ToolCall> calls = new ArrayList<>();
        for (JsonNode c : message.path("tool_calls")) {
            JsonNode fn = c.path("function");
            calls.add(Json.toolCall(json, Json.text(c.path("id")), Json.text(fn.path("name")), Json.text(fn.path("arguments"))));
        }
        return new ChatResponse(Json.text(message.path("content")), calls,
                stopReason(Json.text(choice.path("finish_reason")), !calls.isEmpty()), usage(body.path("usage")),
                Json.text(body.path("model")), null);
    }

    static StopReason stopReason(String finish, boolean hasCalls) {
        if (hasCalls) {
            return StopReason.TOOL_CALLS;
        }
        return switch (finish) {
            case "stop", "" -> StopReason.END;
            case "tool_calls", "function_call" -> StopReason.TOOL_CALLS;
            case "length" -> StopReason.MAX_TOKENS;
            case "content_filter" -> StopReason.REFUSAL;
            default -> StopReason.OTHER;
        };
    }

    private static TokenUsage usage(JsonNode u) {
        return u.isObject() ? new TokenUsage(u.path("prompt_tokens").asInt(0), u.path("completion_tokens").asInt(0))
                : TokenUsage.ZERO;
    }

    @Override
    public String errorMessage(String body) {
        try {
            JsonNode node = json.readTree(body);
            JsonNode error = node.path("error");
            if (error.isObject()) {
                return Json.text(error.path("message"));
            }
            if (error.isString()) {
                return error.stringValue();
            }
        } catch (JacksonException ignored) {
            // 不是 JSON（网关的 HTML 错误页之类）
        }
        return Json.abbreviate(body == null ? "" : body.strip(), 300);
    }

    @Override
    public StreamAccumulator newStream(StreamListener listener) {
        return new Stream(listener);
    }

    /** 流式响应：{@code data: {...}} 一行一个 chunk，{@code data: [DONE]} 结束；工具参数按 index 分片到达。 */
    private final class Stream implements StreamAccumulator {

        private final StreamListener listener;
        private final StringBuilder text = new StringBuilder();
        private final Map<Integer, PartialCall> calls = new TreeMap<>();
        private String finish = "";
        private TokenUsage usage = TokenUsage.ZERO;
        private String model = "";
        private boolean done;
        private boolean emitted;

        Stream(StreamListener listener) {
            this.listener = listener;
        }

        @Override
        public void onEvent(SseParser.SseEvent event) {
            String data = event.data().strip();
            if ("[DONE]".equals(data)) {
                done = true;
                return;
            }
            JsonNode chunk;
            try {
                chunk = json.readTree(data);
            } catch (JacksonException e) {
                throw ModelCallException.protocol(Messages.get("ai.adapter.badStream", Json.abbreviate(data, 120)), e);
            }
            if (chunk.path("error").isObject()) {
                throw new ModelCallException(ModelCallException.Kind.STREAM_ERROR, 0, false,
                        Json.text(chunk.path("error").path("message")), null, null);
            }
            if (chunk.hasNonNull("model")) {
                model = Json.text(chunk.path("model"));
            }
            if (chunk.path("usage").isObject()) {
                usage = usage(chunk.path("usage"));
            }
            JsonNode choice = chunk.path("choices").path(0);
            if (choice.isMissingNode()) {
                return;
            }
            JsonNode delta = choice.path("delta");
            String piece = Json.text(delta.path("content"));
            if (!piece.isEmpty()) {
                text.append(piece);
                emitted = true;
                if (listener != null) {
                    listener.onTextDelta(piece);
                }
            }
            for (JsonNode c : delta.path("tool_calls")) {
                PartialCall p = calls.computeIfAbsent(c.path("index").asInt(0), i -> new PartialCall());
                if (c.hasNonNull("id")) {
                    p.id = Json.text(c.path("id"));
                }
                JsonNode fn = c.path("function");
                if (fn.hasNonNull("name")) {
                    p.name = Json.text(fn.path("name"));
                }
                p.arguments.append(Json.text(fn.path("arguments")));
            }
            if (choice.hasNonNull("finish_reason")) {
                finish = Json.text(choice.path("finish_reason"));
            }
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
            List<ToolCall> list = calls.values().stream()
                    .map(p -> Json.toolCall(json, p.id, p.name, p.arguments.toString())).toList();
            return new ChatResponse(text.toString(), list, stopReason(finish, !list.isEmpty()), usage, model, null);
        }
    }

    private static final class PartialCall {
        String id = "";
        String name = "";
        final StringBuilder arguments = new StringBuilder();
    }
}
