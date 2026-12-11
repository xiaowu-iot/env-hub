package io.github.xiaowuiot.env.platform.tool;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 两版附录 A、附录 C 的示例报文（src/test/resources/hj212，和协议库测试用的是同一份夹具：
 * 按原文逐条录入，原文笔误按「库与原文差异」改过，每条的长度、CRC 按附录 A.1 独立算出）。
 */
final class AppendixSamples {

    private AppendixSamples() {
    }

    /**
     * 附录 C 的一条。
     *
     * @param norm   数据段（原文里的省略号已删掉）
     * @param length 数据段字节数
     * @param crc    CRC，4 位大写十六进制
     */
    record Row(String version, String table, int seq, String note, String norm, int length, String crc) {

        String frame() {
            return "##" + String.format("%04d", length) + norm + crc + "\r\n";
        }

        @Override
        public String toString() {
            return version + " " + table + "#" + seq + " " + note;
        }
    }

    static List<Row> appendixC(String version) {
        List<Row> rows = new ArrayList<>();
        for (String line : lines("hj212/appendix-c-" + version + ".txt")) {
            String[] c = line.split("\\|", -1);
            rows.add(new Row(version, c[0], Integer.parseInt(c[1]), c[3], c[5], Integer.parseInt(c[7]), c[8]));
        }
        return rows;
    }

    static Map<String, String> appendixA() {
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : lines("hj212/appendix-a.txt")) {
            int bar = line.indexOf('|');
            m.put(line.substring(0, bar), line.substring(bar + 1));
        }
        return m;
    }

    private static List<String> lines(String resource) {
        InputStream in = AppendixSamples.class.getClassLoader().getResourceAsStream(resource);
        if (in == null) {
            throw new IllegalStateException("找不到 " + resource);
        }
        List<String> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.isEmpty() && !line.startsWith("#")) {
                    out.add(line);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }
}
