package io.github.xiaowuiot.env.ai.assist.frame;

import io.github.xiaowuiot.env.ai.assist.Level;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 两版附录 C 的示例报文（协议库测试夹具，按原文逐条录入，去掉了示例里的省略号）逐条解读：不能有错误；
 * 提醒只能是协议库解析时记下的那几种宽进写法（原文示例自己就有逗号当分号、字段名前多空格这些），
 * 以及下面登记过的、原文示例确实写得不对的地方。宽进写法也必须指出来，不能漏。
 */
class AppendixExplainTest {

    /**
     * 原文示例本身的问题（不是误报）：表号#序号 → 允许出现的提醒。
     */
    static final Map<String, Set<String>> KNOWN = Map.of(
            // 上传留样信息：QN 是 08:58，DataTime 却是当天 16:01，原文示例的时间对不上
            "2025 C.63#1", Set.of("DATATIME_AFTER_QN"));

    record Row(String version, String table, int seq, String direction, String note, String raw, String norm,
               Set<String> anomalies) {
        String id() {
            return version + " " + table + "#" + seq;
        }
    }

    static List<Row> rows(String version) throws IOException {
        List<Row> out = new ArrayList<>();
        try (InputStream in = AppendixExplainTest.class.getResourceAsStream("/hj212/appendix-c-" + version + ".txt");
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] c = line.split("\\|", -1);
                Set<String> anomalies = c[6].isEmpty() ? Set.of() : new LinkedHashSet<>(Arrays.asList(c[6].split(",")));
                out.add(new Row(version, c[0], Integer.parseInt(c[1]), c[2], c[3], c[4], c[5], anomalies));
            }
        }
        return out;
    }

    @Test
    void appendix2017() throws IOException {
        check(rows("2017"), "2017");
    }

    @Test
    void appendix2025() throws IOException {
        check(rows("2025"), "2025");
    }

    private void check(List<Row> rows, String version) {
        assertThat(rows).hasSizeGreaterThan(150);
        List<String> problems = new ArrayList<>();
        for (Row row : rows) {
            FrameExplainer.Result r = FrameExplainer.explain(Hj212Format.frame(row.norm()), version, null);
            Set<String> allowed = new LinkedHashSet<>(row.anomalies());
            allowed.add("MN_EMPTY");
            allowed.addAll(KNOWN.getOrDefault(row.version() + " " + row.table() + "#" + row.seq(), Set.of()));
            for (FrameExplainer.Check c : r.checks()) {
                if (c.level() == Level.ERROR || c.level() == Level.WARN && !allowed.contains(c.code())) {
                    problems.add(row.id() + " " + row.note() + " → " + c.code() + "：" + c.message());
                }
            }
            assertThat(r.version()).as(row.id()).isEqualTo(version);
            for (String a : row.anomalies()) {
                // 省略号在 norm 里已经去掉；MN 为空另按命令说明
                if (!a.equals("ITEM_WITHOUT_EQUALS") && !a.equals("MN_EMPTY")) {
                    assertThat(r.checks()).as(row.id() + " " + a)
                            .anyMatch(c -> c.code().equals(a) && c.level() == Level.WARN);
                }
            }
        }
        assertThat(problems).as(String.join("\n", problems)).isEmpty();
    }
}
