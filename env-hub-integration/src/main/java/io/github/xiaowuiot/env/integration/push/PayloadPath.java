package io.github.xiaowuiot.env.integration.push;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 报文 Map 上的点分路径读写：{@code data.values.w01018.Avg}。路径在编译订阅时切好，运行时只做 Map 查找。
 */
final class PayloadPath {

    private static final Pattern DOT = Pattern.compile("\\.");

    private PayloadPath() {
    }

    static String[] split(String path) {
        return DOT.split(path.trim());
    }

    static Object get(Map<String, Object> root, String[] path) {
        Object current = root;
        for (String key : path) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(key);
        }
        return current;
    }

    /** 按路径写入，中间层不存在时建 LinkedHashMap（保持字段顺序，接收方看着顺眼）。 */
    @SuppressWarnings("unchecked")
    static void put(Map<String, Object> root, String[] path, Object value) {
        Map<String, Object> current = root;
        for (int i = 0; i < path.length - 1; i++) {
            Object next = current.get(path[i]);
            if (!(next instanceof Map<?, ?>)) {
                next = new LinkedHashMap<String, Object>();
                current.put(path[i], next);
            }
            current = (Map<String, Object>) next;
        }
        current.put(path[path.length - 1], value);
    }
}
