package io.github.xiaowuiot.env.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 本地假模型接口：同时模拟 OpenAI 兼容（{@code /v1/chat/completions}）和 Claude（{@code /v1/messages}），
 * 流式和非流式都支持。按脚本回答（文字或工具调用），脚本用完后回答「好的」；收到的每个请求原样记下，测试据此检查
 * 发给模型的内容里有没有密码、密钥。不连任何真实接口。
 */
public final class FakeModelServer implements AutoCloseable {

    /** 一次回答：文字，或者一个工具调用。 */
    public sealed interface Reply {
    }

    public record Text(String text) implements Reply {
    }

    public record Tool(String id, String name, String argsJson) implements Reply {
    }

    /** 收到的请求。 */
    public record Received(String path, String authorization, String apiKey, String body) {
    }

    public final Deque<Reply> script = new ConcurrentLinkedDeque<>();
    public final List<Received> requests = new CopyOnWriteArrayList<>();

    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpServer server;

    public FakeModelServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    public void reset() {
        script.clear();
        requests.clear();
    }

    /** 所有请求体拼在一起，检查有没有不该出现的内容。 */
    public String allBodies() {
        StringBuilder sb = new StringBuilder();
        requests.forEach(r -> sb.append(r.body()).append('\n'));
        return sb.toString();
    }

    public JsonNode body(int i) {
        return json.readTree(requests.get(i).body());
    }

    private void handle(HttpExchange ex) throws IOException {
        try (ex) {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new Received(ex.getRequestURI().getPath(), ex.getRequestHeaders().getFirst("Authorization"),
                    ex.getRequestHeaders().getFirst("x-api-key"), body));
            JsonNode req = json.readTree(body);
            boolean stream = req.path("stream").asBoolean(false);
            Reply reply = script.poll();
            if (reply == null) {
                reply = new Text("好的");
            }
            boolean claude = ex.getRequestURI().getPath().endsWith("/messages");
            if (stream) {
                send(ex, "text/event-stream", claude ? claudeStream(reply) : openAiStream(reply));
            } else {
                send(ex, "application/json", claude ? claudeJson(reply) : openAiJson(reply));
            }
        }
    }

    private static void send(HttpExchange ex, String type, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", type);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private String openAiJson(Reply reply) {
        ObjectNode root = json.createObjectNode().put("model", "fake-model");
        ObjectNode choice = root.putArray("choices").addObject();
        ObjectNode message = choice.putObject("message").put("role", "assistant");
        switch (reply) {
            case Text t -> {
                message.put("content", t.text());
                choice.put("finish_reason", "stop");
            }
            case Tool t -> {
                message.putNull("content");
                message.putArray("tool_calls").addObject().put("id", t.id()).put("type", "function")
                        .putObject("function").put("name", t.name()).put("arguments", t.argsJson());
                choice.put("finish_reason", "tool_calls");
            }
        }
        root.putObject("usage").put("prompt_tokens", 30).put("completion_tokens", 5);
        return root.toString();
    }

    private String openAiStream(Reply reply) {
        StringBuilder sb = new StringBuilder();
        switch (reply) {
            case Text t -> {
                // 拆成两段，验证增量能拼回
                int half = t.text().length() / 2;
                sb.append(chunk(json.createObjectNode().put("content", t.text().substring(0, half)), null));
                sb.append(chunk(json.createObjectNode().put("content", t.text().substring(half)), null));
                sb.append(chunk(json.createObjectNode(), "stop"));
            }
            case Tool t -> {
                ObjectNode delta = json.createObjectNode();
                delta.putArray("tool_calls").addObject().put("index", 0).put("id", t.id()).put("type", "function")
                        .putObject("function").put("name", t.name()).put("arguments", t.argsJson());
                sb.append(chunk(delta, null));
                sb.append(chunk(json.createObjectNode(), "tool_calls"));
            }
        }
        ObjectNode usage = json.createObjectNode().put("model", "fake-model");
        usage.putArray("choices");
        usage.putObject("usage").put("prompt_tokens", 30).put("completion_tokens", 5);
        sb.append("data: ").append(usage).append("\n\n");
        sb.append("data: [DONE]\n\n");
        return sb.toString();
    }

    private String chunk(ObjectNode delta, String finish) {
        ObjectNode c = json.createObjectNode().put("model", "fake-model");
        ObjectNode choice = c.putArray("choices").addObject().put("index", 0);
        choice.set("delta", delta);
        if (finish != null) {
            choice.put("finish_reason", finish);
        }
        return "data: " + c + "\n\n";
    }

    private String claudeJson(Reply reply) {
        ObjectNode root = json.createObjectNode().put("model", "fake-claude").put("type", "message");
        var content = root.putArray("content");
        switch (reply) {
            case Text t -> {
                content.addObject().put("type", "text").put("text", t.text());
                root.put("stop_reason", "end_turn");
            }
            case Tool t -> {
                content.addObject().put("type", "tool_use").put("id", t.id()).put("name", t.name())
                        .set("input", json.readTree(t.argsJson()));
                root.put("stop_reason", "tool_use");
            }
        }
        root.putObject("usage").put("input_tokens", 30).put("output_tokens", 5);
        return root.toString();
    }

    private String claudeStream(Reply reply) {
        StringBuilder sb = new StringBuilder();
        event(sb, "message_start", "{\"type\":\"message_start\",\"message\":{\"model\":\"fake-claude\",\"usage\":{\"input_tokens\":30}}}");
        String stop;
        switch (reply) {
            case Text t -> {
                event(sb, "content_block_start", "{\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}");
                ObjectNode delta = json.createObjectNode().put("type", "content_block_delta").put("index", 0);
                delta.putObject("delta").put("type", "text_delta").put("text", t.text());
                event(sb, "content_block_delta", delta.toString());
                stop = "end_turn";
            }
            case Tool t -> {
                ObjectNode start = json.createObjectNode().put("type", "content_block_start").put("index", 0);
                start.putObject("content_block").put("type", "tool_use").put("id", t.id()).put("name", t.name())
                        .putObject("input");
                event(sb, "content_block_start", start.toString());
                ObjectNode delta = json.createObjectNode().put("type", "content_block_delta").put("index", 0);
                delta.putObject("delta").put("type", "input_json_delta").put("partial_json", t.argsJson());
                event(sb, "content_block_delta", delta.toString());
                stop = "tool_use";
            }
        }
        event(sb, "content_block_stop", "{\"type\":\"content_block_stop\",\"index\":0}");
        event(sb, "message_delta", "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"" + stop
                + "\"},\"usage\":{\"output_tokens\":5}}");
        event(sb, "message_stop", "{\"type\":\"message_stop\"}");
        return sb.toString();
    }

    private static void event(StringBuilder sb, String name, String data) {
        sb.append("event: ").append(name).append('\n').append("data: ").append(data).append("\n\n");
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
