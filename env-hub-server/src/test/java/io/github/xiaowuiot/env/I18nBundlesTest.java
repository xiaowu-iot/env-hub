package io.github.xiaowuiot.env;

import io.github.xiaowuiot.env.core.i18n.Messages;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 各模块的中英文资源文件键要一一对应：只加了中文没加英文（或反过来）在这里就失败，
 * 不会等到用户切换语言时才看到一串键名。
 */
class I18nBundlesTest {

    @Test
    void everyModuleHasMatchingChineseAndEnglishKeys() throws IOException {
        List<String> problems = new ArrayList<>();
        for (String basename : Messages.BASENAMES) {
            Properties en = load(basename + ".properties");
            Properties zh = load(basename + "_zh.properties");
            Set<String> onlyZh = new TreeSet<>(zh.stringPropertyNames());
            onlyZh.removeAll(en.stringPropertyNames());
            Set<String> onlyEn = new TreeSet<>(en.stringPropertyNames());
            onlyEn.removeAll(zh.stringPropertyNames());
            if (!onlyZh.isEmpty()) {
                problems.add(basename + " 缺英文：" + onlyZh);
            }
            if (!onlyEn.isEmpty()) {
                problems.add(basename + " 缺中文：" + onlyEn);
            }
            for (String key : en.stringPropertyNames()) {
                if (en.getProperty(key).codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)) {
                    problems.add(basename + ".properties 的 " + key + " 里有中文");
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    private static Properties load(String resource) throws IOException {
        Properties p = new Properties();
        try (InputStream in = I18nBundlesTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return p;
    }
}
