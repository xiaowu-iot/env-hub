package io.github.xiaowuiot.env.access;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 接入配置的每一项都要有地方读取：定义了、写了注释、代码里却没用的配置项，改了不起作用，会误导部署的人。
 * 按字段名找 getter（{@code getXxx()} / {@code isXxx()}）在接入模块源码里有没有被调用（配置类自己不算）。
 */
class AccessPropertiesUsageTest {

    @Test
    void everyPropertyIsRead() throws IOException {
        StringBuilder sources = new StringBuilder();
        Path root = Path.of("src/main/java");
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (!f.getFileName().toString().equals("AccessProperties.java")) {
                    sources.append(Files.readString(f, StandardCharsets.UTF_8)).append('\n');
                }
            }
        }
        String code = sources.toString();
        List<String> unused = new ArrayList<>();
        check(AccessProperties.class, "", code, unused);
        check(AccessProperties.Key.class, "key.", code, unused);
        check(AccessProperties.Device.class, "devices[].", code, unused);
        assertThat(unused).as("这些配置项没有地方读取").isEmpty();
    }

    private static void check(Class<?> type, String prefix, String code, List<String> unused) {
        for (Field f : type.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            String name = Character.toUpperCase(f.getName().charAt(0)) + f.getName().substring(1);
            String getter = (f.getType() == boolean.class ? "is" : "get") + name + "()";
            if (!code.contains(getter)) {
                unused.add(prefix + f.getName());
            }
        }
    }
}
