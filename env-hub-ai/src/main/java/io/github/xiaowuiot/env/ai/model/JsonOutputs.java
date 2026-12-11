package io.github.xiaowuiot.env.ai.model;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;

/**
 * 从模型回答里取 JSON。即使要求了「只输出 JSON」，模型仍可能包一层代码块或在前后加一句话，这里都容忍。
 */
public final class JsonOutputs {

    /** 告诉模型只输出 JSON 的固定说明（OpenAI 的 json_object 模式也要求提示词里出现 JSON 字样）。 */
    public static final String INSTRUCTION = "只输出一个 JSON 对象，不要输出 JSON 以外的任何文字，也不要用代码块包起来。";

    private JsonOutputs() {
    }

    public static String stripFences(String text) {
        String s = text == null ? "" : text.strip();
        if (s.startsWith("```")) {
            s = s.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "");
        }
        return s.strip();
    }

    /** 取回答里的第一个 JSON 对象，取不到返回空。 */
    public static Optional<JsonNode> object(JsonMapper json, String text) {
        String s = stripFences(text);
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return Optional.empty();
        }
        try {
            JsonNode node = json.readTree(s.substring(start, end + 1));
            return node.isObject() ? Optional.of(node) : Optional.empty();
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }
}
