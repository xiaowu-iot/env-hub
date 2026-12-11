package io.github.xiaowuiot.env;

import io.github.xiaowuiot.env.ai.AiError;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.ErrorCode;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.platform.common.PlatformError;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * 后端多语言资源文件的一致性检查：只加了中文没加英文（或反过来）、空值、中英文参数对不上、
 * 单引号写法不对、错误码没有文案、代码里用了不存在的键，都在这里失败，
 * 不会等到用户切换语言时才看到一串键名或丢了参数的半句话。
 */
class I18nBundlesTest {

    /** 文案里的参数占位符：{0}、{1,number} 之类。 */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)[^}]*}");

    /** 代码里直接写死的键：Messages.get("键"、Messages.get(语言, "键"、BizException.i18n(错误码, "键"、message = "{键}"。 */
    private static final List<Pattern> KEY_REFERENCES = List.of(
            Pattern.compile("Messages\\.get\\(\\s*(?:[\\w.]+\\s*,\\s*)?\"([\\w.]+)\"\\s*[,)]"),
            Pattern.compile("BizException\\.i18n\\([^,()]+,\\s*\"([\\w.]+)\"\\s*[,)]"),
            Pattern.compile("message\\s*=\\s*\"\\{([\\w.]+)}\""));

    /** 从行首开始的块注释（含 Javadoc）和整行的行注释。不碰字符串里的 /*，比如 "/api/**"。 */
    private static final Pattern COMMENT = Pattern.compile("^[ \\t]*/\\*.*?\\*/|^[ \\t]*//[^\\n]*",
            Pattern.DOTALL | Pattern.MULTILINE);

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

    @Test
    void valuesAreNotBlankAndPlaceholdersMatch() throws IOException {
        List<String> problems = new ArrayList<>();
        for (String basename : Messages.BASENAMES) {
            Properties en = load(basename + ".properties");
            Properties zh = load(basename + "_zh.properties");
            checkValues(basename + ".properties", en, problems);
            checkValues(basename + "_zh.properties", zh, problems);
            for (String key : en.stringPropertyNames()) {
                String zhValue = zh.getProperty(key);
                if (zhValue != null && !placeholders(en.getProperty(key)).equals(placeholders(zhValue))) {
                    problems.add(basename + " 的 " + key + " 中英文参数不一致：英文 " + placeholders(en.getProperty(key))
                            + "，中文 " + placeholders(zhValue));
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    void everyErrorCodeHasBothLanguages() throws IOException {
        Properties en = new Properties();
        Properties zh = new Properties();
        for (String basename : Messages.BASENAMES) {
            en.putAll(load(basename + ".properties"));
            zh.putAll(load(basename + "_zh.properties"));
        }
        List<String> problems = new ArrayList<>();
        Map<Integer, String> seen = new HashMap<>();
        for (ErrorCode[] codes : List.<ErrorCode[]>of(CommonError.values(), PlatformError.values(),
                IntegrationError.values(), AiError.values())) {
            for (ErrorCode code : codes) {
                String name = code.getClass().getSimpleName() + "." + code;
                String previous = seen.put(code.code(), name);
                if (previous != null) {
                    problems.add("错误码 " + code.code() + " 重复：" + previous + "、" + name);
                }
                String key = "error." + code.code();
                if (en.getProperty(key) == null || zh.getProperty(key) == null) {
                    problems.add(name + " 缺 " + key);
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    /** 代码里写死的键都要在资源文件里。拼出来的键（前缀 + 枚举名之类）不在这里查。 */
    @Test
    void keysUsedInCodeExist() throws IOException {
        Path root = Path.of("..").toAbsolutePath().normalize();
        assumeThat(Files.isDirectory(root.resolve("env-hub-core/src/main/java"))).as("在仓库目录里运行").isTrue();
        Set<String> keys = new HashSet<>();
        for (String basename : Messages.BASENAMES) {
            keys.addAll(load(basename + ".properties").stringPropertyNames());
        }
        List<String> problems = new ArrayList<>();
        int references = 0;
        List<Path> sources;
        try (Stream<Path> files = Files.walk(root)) {
            sources = files.filter(I18nBundlesTest::isMainSource).toList();
        }
        for (Path file : sources) {
            // 注释里举例用的键不算
            String source = COMMENT.matcher(Files.readString(file)).replaceAll("");
            for (Pattern pattern : KEY_REFERENCES) {
                Matcher m = pattern.matcher(source);
                while (m.find()) {
                    references++;
                    if (!keys.contains(m.group(1))) {
                        problems.add(root.relativize(file) + " 用了不存在的键 " + m.group(1));
                    }
                }
            }
        }
        assertThat(references).as("找到的键引用数").isGreaterThan(100);
        assertThat(problems).isEmpty();
    }

    private static boolean isMainSource(Path file) {
        String p = file.toString().replace('\\', '/');
        return p.endsWith(".java") && p.contains("/src/main/java/") && !p.contains("/node_modules/");
    }

    /**
     * 空值和单引号：带参数的文案走 MessageFormat，单引号要写成两个；
     * 不带参数的文案原样输出，写成两个就会显示两个。
     */
    private static void checkValues(String file, Properties p, List<String> problems) {
        for (String key : p.stringPropertyNames()) {
            String v = p.getProperty(key);
            if (v.isBlank()) {
                problems.add(file + " 的 " + key + " 是空的");
                continue;
            }
            boolean formatted = PLACEHOLDER.matcher(v).find();
            if (formatted && v.replace("''", "").contains("'")) {
                problems.add(file + " 的 " + key + " 带参数，单引号要写成两个");
            }
            if (!formatted && v.contains("''")) {
                problems.add(file + " 的 " + key + " 不带参数，单引号只写一个");
            }
        }
    }

    private static Set<String> placeholders(String value) {
        Set<String> result = new TreeSet<>();
        Matcher m = PLACEHOLDER.matcher(value);
        while (m.find()) {
            result.add(m.group(1));
        }
        return result;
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
