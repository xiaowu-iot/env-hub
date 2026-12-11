package io.github.xiaowuiot.env.ai.agent;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaValidatorTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final JsonNode schema = Schemas.object()
            .string("text", "文本", 5)
            .integer("channel", "通道", 1, 64)
            .enumeration("kind", "类型", "AUTO", "DRIFT")
            .bool("tts", "播读")
            .require("text")
            .build();

    @Test
    void acceptsValidArguments() {
        assertThat(SchemaValidator.validate(schema, json.readTree("{\"text\":\"你好\",\"channel\":2,\"kind\":\"AUTO\",\"tts\":true}")))
                .isEmpty();
    }

    @Test
    void reportsEveryProblem() {
        assertThat(SchemaValidator.validate(schema, json.readTree("{\"channel\":\"two\",\"kind\":\"X\",\"tts\":1}")))
                .containsExactlyInAnyOrder("缺少参数 text", "参数 channel 应为 integer", "参数 kind 只能是 [\"AUTO\",\"DRIFT\"]",
                        "参数 tts 应为 boolean");
        assertThat(SchemaValidator.validate(schema, json.readTree("{\"text\":\"太长了太长了\",\"channel\":\"99\"}")))
                .containsExactlyInAnyOrder("参数 text 最长 5 个字", "参数 channel 不能大于 64");
        assertThat(SchemaValidator.validate(schema, json.readTree("[]"))).containsExactly("参数必须是 JSON 对象");
        // 写成字符串的整数（平台输出的 ID 是字符串）也认
        assertThat(SchemaValidator.validate(schema, json.readTree("{\"text\":\"好\",\"channel\":\"12\"}"))).isEmpty();
    }
}
