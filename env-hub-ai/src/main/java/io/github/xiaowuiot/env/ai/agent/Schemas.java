package io.github.xiaowuiot.env.ai.agent;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 工具参数 JSON Schema 的小构造器，工具定义写起来像声明而不是拼 Map。
 */
public final class Schemas {

    private static final JsonNodeFactory F = JsonNodeFactory.instance;

    private Schemas() {
    }

    public static Builder object() {
        return new Builder();
    }

    public static final class Builder {
        private final ObjectNode root = F.objectNode().put("type", "object");
        private final ObjectNode props = root.putObject("properties");
        private final ArrayNode required = F.arrayNode();

        public Builder string(String name, String description) {
            props.putObject(name).put("type", "string").put("description", description);
            return this;
        }

        public Builder string(String name, String description, int maxLength) {
            props.putObject(name).put("type", "string").put("description", description).put("maxLength", maxLength);
            return this;
        }

        public Builder enumeration(String name, String description, String... values) {
            ObjectNode p = props.putObject(name).put("type", "string").put("description", description);
            ArrayNode e = p.putArray("enum");
            for (String v : values) {
                e.add(v);
            }
            return this;
        }

        public Builder integer(String name, String description, long min, long max) {
            props.putObject(name).put("type", "integer").put("description", description).put("minimum", min)
                    .put("maximum", max);
            return this;
        }

        /** 记录 ID：正整数，不设上限。 */
        public Builder id(String name, String description) {
            props.putObject(name).put("type", "integer").put("description", description).put("minimum", 1);
            return this;
        }

        public Builder bool(String name, String description) {
            props.putObject(name).put("type", "boolean").put("description", description);
            return this;
        }

        public Builder array(String name, String description, JsonNode items) {
            ObjectNode p = props.putObject(name).put("type", "array").put("description", description);
            p.set("items", items);
            return this;
        }

        public Builder object(String name, String description, JsonNode schema) {
            ObjectNode p = (ObjectNode) schema.deepCopy();
            p.put("description", description);
            props.set(name, p);
            return this;
        }

        public Builder require(String... names) {
            for (String n : names) {
                required.add(n);
            }
            return this;
        }

        public ObjectNode build() {
            if (!required.isEmpty()) {
                root.set("required", required);
            }
            return root;
        }
    }

    public static ObjectNode stringItems() {
        return F.objectNode().put("type", "string");
    }

    public static ObjectNode anyObject() {
        return F.objectNode().put("type", "object");
    }
}
