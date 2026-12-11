package io.github.xiaowuiot.env.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 发给模型、写进 AI 日志之前的打码：数采仪访问密码、通信密钥、模型 key 这类东西一个字都不能出去。
 * <ul>
 *   <li>文字：HJ 212 报文和参数里的 {@code PW=}、{@code NewPW=}、{@code NewSK=}，以及 {@code key=}、{@code SK=} 写法，
 *       值换成 {@value #MASK}</li>
 *   <li>JSON：字段名是密码、密钥一类的（见 {@link #SECRET_NAMES}）整个值打码；其余字符串再按文字规则过一遍</li>
 * </ul>
 * 宁可多打：比如工具结果里恰好有个字段叫 {@code key}，也一并打码，模型拿不到也不影响回答。
 */
public final class Redactor {

    public static final String MASK = "******";

    /** 报文、参数里的写法：名字前面不能紧跟字母数字（避免误伤 XxxPW 这类别的字段），值到分隔符为止 */
    private static final Pattern FIELD = Pattern.compile(
            "(?<![0-9A-Za-z])(PW|NewPW|OldPW|NewSK|SK|key|Key|KEY|apiKey|api_key)=([^;&,\\s\"']*)");

    /** 小写比较的字段名：这些字段的值整个打码 */
    static final Set<String> SECRET_NAMES = Set.of("pw", "newpw", "oldpw", "newsk", "sk", "key", "password",
            "newpassword", "oldpassword", "initialkey", "apikey", "api_key", "secret", "token", "accesstoken",
            "refreshtoken", "authorization");

    private Redactor() {
    }

    /** 文字里的密码、密钥打码；null 原样返回。 */
    public static String text(String s) {
        if (s == null || s.indexOf('=') < 0) {
            return s;
        }
        return FIELD.matcher(s).replaceAll(m -> m.group(1) + "=" + (m.group(2).isEmpty() ? "" : MASK));
    }

    /** 字段名是不是密码、密钥一类。 */
    public static boolean secretName(String name) {
        if (name == null) {
            return false;
        }
        String n = name.toLowerCase(Locale.ROOT);
        return SECRET_NAMES.contains(n) || n.endsWith("password") || n.endsWith("secret") || n.endsWith("enc");
    }

    /** 复制一份打过码的 JSON；原对象不动。 */
    public static JsonNode tree(JsonNode node) {
        if (node == null) {
            return null;
        }
        return switch (node) {
            case ObjectNode o -> {
                ObjectNode out = JsonNodeFactory.instance.objectNode();
                for (Map.Entry<String, JsonNode> e : o.properties()) {
                    JsonNode v = e.getValue();
                    if (secretName(e.getKey()) && v != null && !v.isNull() && !v.isObject() && !v.isArray()
                            && !(v.isString() && v.stringValue().isEmpty())) {
                        out.put(e.getKey(), MASK);
                    } else {
                        out.set(e.getKey(), tree(v));
                    }
                }
                yield out;
            }
            case ArrayNode a -> {
                ArrayNode out = JsonNodeFactory.instance.arrayNode();
                a.forEach(item -> out.add(tree(item)));
                yield out;
            }
            default -> node.isString() ? JsonNodeFactory.instance.stringNode(text(node.stringValue())) : node;
        };
    }
}
