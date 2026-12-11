package io.github.xiaowuiot.env.platform.data.export;

import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 流式表格写出：边查边写，内存里只有当前一行，十万行也不会撑爆堆。CSV 或 xlsx。
 */
public sealed interface TabularWriter extends AutoCloseable permits TabularWriter.Csv, TabularWriter.Xlsx {

    DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    void header(List<String> headers);

    /** 一行：Instant 按时区格式化，数字按数字写。 */
    void row(List<?> values);

    @Override
    void close() throws IOException;

    static TabularWriter open(String format, OutputStream out, ZoneId zone) {
        return "xlsx".equalsIgnoreCase(format) ? new Xlsx(out, zone) : new Csv(out, zone);
    }

    /** RFC 4180 CSV，带 BOM 让 Excel 正确识别 UTF-8。 */
    final class Csv implements TabularWriter {

        private static final String FORMULA_START = "=+-@\t\r";

        private final BufferedWriter writer;
        private final ZoneId zone;

        Csv(OutputStream out, ZoneId zone) {
            this.writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), 64 * 1024);
            this.zone = zone;
            write("﻿");
        }

        @Override
        public void header(List<String> headers) {
            row(headers);
        }

        @Override
        public void row(List<?> values) {
            StringBuilder line = new StringBuilder(128);
            for (int i = 0; i < values.size(); i++) {
                if (i > 0) {
                    line.append(',');
                }
                Object v = values.get(i);
                // 数字原样输出：负数不能被当成公式加上单引号
                line.append(v instanceof Number n ? n.toString() : escape(text(v, zone)));
            }
            write(line.append("\r\n").toString());
        }

        @Override
        public void close() throws IOException {
            writer.flush();
        }

        private void write(String s) {
            try {
                writer.write(s);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        /** 公式注入防护：= + - @ 制表符、回车开头的文本前加单引号，避免在 Excel 里被当成公式执行。 */
        static String escape(String s) {
            if (s.isEmpty()) {
                return s;
            }
            if (FORMULA_START.indexOf(s.charAt(0)) >= 0) {
                s = "'" + s;
            }
            if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
                return '"' + s.replace("\"", "\"\"") + '"';
            }
            return s;
        }
    }

    /** fastexcel 流式写 xlsx，每 1000 行刷一次盘。 */
    final class Xlsx implements TabularWriter {

        private static final int FLUSH_EVERY = 1000;

        private final Workbook workbook;
        private final Worksheet sheet;
        private final ZoneId zone;
        private int rowIndex;

        Xlsx(OutputStream out, ZoneId zone) {
            this.workbook = new Workbook(out, "env-hub", "1.0");
            this.sheet = workbook.newWorksheet("Sheet1");
            this.zone = zone;
        }

        @Override
        public void header(List<String> headers) {
            for (int c = 0; c < headers.size(); c++) {
                sheet.value(0, c, headers.get(c));
                sheet.width(c, Math.clamp(headers.get(c).length() * 2.5 + 4, 10, 40));
            }
            sheet.range(0, 0, 0, Math.max(0, headers.size() - 1)).style().bold().fillColor("EEEEEE").set();
            rowIndex = 1;
        }

        @Override
        public void row(List<?> values) {
            for (int c = 0; c < values.size(); c++) {
                Object v = values.get(c);
                if (v instanceof Number n) {
                    sheet.value(rowIndex, c, n);
                } else if (v != null) {
                    sheet.value(rowIndex, c, text(v, zone));
                }
            }
            if (++rowIndex % FLUSH_EVERY == 0) {
                try {
                    sheet.flush();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }

        @Override
        public void close() throws IOException {
            sheet.finish();
            workbook.finish();
        }
    }

    static String text(Object v, ZoneId zone) {
        return switch (v) {
            case null -> "";
            case Instant t -> TIME.format(t.atZone(zone));
            default -> v.toString();
        };
    }
}
