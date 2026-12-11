package io.github.xiaowuiot.env.platform.tool;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 报文工具：两版附录 C 的示例逐条解析、组包、算 CRC，结果和原文一致；SM4 和附录 A.2、GB/T 32907 的向量一致。
 */
class FrameToolsTest {

    private static final Map<String, String> A = AppendixSamples.appendixA();
    private static final String KEY = "0000000000000000";
    /** 组包能原样复现的包头写法：QN;ST;CN;PW;MN;Flag;CP（分包、补传、原文里逗号分隔的那几条不算） */
    private static final Pattern PLAIN_HEADER = Pattern.compile(
            "QN=\\d+;ST=\\d+;CN=\\d{4};PW=[^;,]*;MN=[^;,]*;Flag=\\d+;CP=&&.*&&");

    private final FrameInspector inspector = new FrameInspector();
    private final FrameTools tools = new FrameTools(inspector,
            Clock.fixed(Instant.parse("2026-12-11T06:30:05.123Z"), ZoneOffset.UTC), ProtocolZone.BEIJING);

    static Stream<AppendixSamples.Row> rows() {
        return Stream.concat(AppendixSamples.appendixC("2017").stream(), AppendixSamples.appendixC("2025").stream());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void appendixFramesParse(AppendixSamples.Row r) {
        FrameInspector.Result res = tools.parse(r.frame(), null);
        assertThat(res.errors()).as(r.toString()).isEmpty();
        assertThat(res.ok()).isTrue();
        assertThat(res.length().declared()).isEqualTo(r.length());
        assertThat(res.length().actual()).isEqualTo(r.length());
        assertThat(res.crc().actual()).isEqualTo(r.crc());
        assertThat(res.crc().ok()).isTrue();
        assertThat(res.encrypted()).isFalse();
        // 2017 C.14 的 01018 少了 w、MN 为空这些都算版本判断，版本按 Flag
        assertThat(res.version()).isEqualTo(r.version());
        Map<String, FrameInspector.Segment> segs = res.segments().stream()
                .collect(Collectors.toMap(FrameInspector.Segment::key, s -> s, (a, b) -> a, LinkedHashMap::new));
        assertThat(segs).containsKeys("head", "len", "QN", "ST", "CN", "PW", "MN", "Flag", "CP", "crc", "tail");
        assertThat(segs.get("CN").level()).as("%s 的命令在命令表里", r).isEqualTo(FrameInspector.Level.OK);
        assertThat(segs.get("crc").level()).isEqualTo(FrameInspector.Level.OK);
        assertThat(segs.get("tail").level()).isEqualTo(FrameInspector.Level.OK);
        Hj212Packet p = Hj212Format.parse(r.norm());
        long cpFields = res.fields().stream().filter(f -> !"header".equals(f.group())).count();
        assertThat(cpFields).isEqualTo(p.getItems().size());
        // 字段的值和协议库解析的一样
        assertThat(res.fields().stream().filter(f -> f.key().equals("MN")).findFirst().orElseThrow().value())
                .isEqualTo(p.getMn());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void appendixCrcAndLength(AppendixSamples.Row r) {
        FrameTools.CrcResult crc = tools.crc(r.norm());
        assertThat(crc.crc()).isEqualTo(r.crc());
        assertThat(crc.length()).isEqualTo(r.length());
    }

    @Test
    void appendixFramesBuildIdentically() {
        int built = 0;
        for (AppendixSamples.Row r : rows().toList()) {
            if (!PLAIN_HEADER.matcher(r.norm()).matches()) {
                continue;
            }
            Hj212Packet p = Hj212Format.parse(r.norm());
            String version = switch (p.version()) {
                case 1 -> "2017";
                case 2 -> "2025";
                default -> "2005";
            };
            String cp = r.norm().substring(r.norm().indexOf("CP=&&") + 5, r.norm().length() - 2);
            FrameTools.BuildResult b = tools.build(new FrameTools.BuildForm(version, p.getSt(), p.getCn(), p.getMn(),
                    p.getPw(), p.getFlag(), p.getQn(), null, cp, null));
            assertThat(b.frame()).as(r.toString()).isEqualTo(r.frame());
            assertThat(b.length()).isEqualTo(r.length());
            assertThat(b.crc()).isEqualTo(r.crc());
            assertThat(b.dataSegment()).isEqualTo(r.norm());
            built++;
        }
        // 两版合计 343 条，除了分包、补传和原文用逗号分隔包头的，都能原样组出来
        assertThat(built).isGreaterThanOrEqualTo(330);
    }

    @Test
    void buildFromFieldMapGroupsFactors() {
        Map<String, String> cp = new LinkedHashMap<>();
        cp.put("DataTime", "20240601085857");
        cp.put("w01018-Rtd", "42.6");
        cp.put("w21003-Rtd", "3.12");
        cp.put("w01018-Flag", "N");
        cp.put("w21003-Flag", "N");
        FrameTools.BuildResult b = tools.build(new FrameTools.BuildForm("2025", "32", "2011",
                "010000A8900016F000169DC0", "123456", null, null, cp, null, null));
        // QN 不填取当前时间（协议时区），Flag 不填按版本要求应答
        assertThat(b.dataSegment()).isEqualTo("QN=20261211143005123;ST=32;CN=2011;PW=123456;"
                + "MN=010000A8900016F000169DC0;Flag=9;CP=&&DataTime=20240601085857;w01018-Rtd=42.6,w01018-Flag=N;"
                + "w21003-Rtd=3.12,w21003-Flag=N&&");
        assertThat(b.frame()).isEqualTo(Hj212Format.frame(b.dataSegment()));
        assertThat(b.warnings()).isEmpty();
        assertThat(tools.parse(b.frame(), null).ok()).isTrue();
    }

    @Test
    void buildRejectsBadInput() {
        assertThatThrownBy(() -> tools.build(new FrameTools.BuildForm("2016", "32", "2011", "", "", null, null, null,
                null, null))).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> tools.build(new FrameTools.BuildForm("2017", "32", "2011", "", "", 9, null, null,
                null, null))).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> tools.build(new FrameTools.BuildForm("2017", "32", "2011", "a;b", "", null, null,
                null, null, null))).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> tools.build(new FrameTools.BuildForm("2017", "32", "2011", "", "", null, null,
                null, null, KEY))).isInstanceOf(BizException.class);
    }

    // ======================= 附录 A =======================

    @Test
    void appendixA1AndA2017Crc() {
        FrameInspector.Result a1 = tools.parse(A.get("A1_2025") + "\r\n", null);
        assertThat(a1.ok()).isTrue();
        assertThat(a1.crc().actual()).isEqualTo("2200");
        FrameInspector.Result a2017 = tools.parse(A.get("A_2017") + "\r\n", null);
        assertThat(a2017.ok()).isTrue();
        assertThat(a2017.crc().actual()).isEqualTo("1C80");
        // 原文说明文字写的 1C08 是笔误
        FrameInspector.Result typo = tools.parse(A.get("A_2017").replace("1C80", "1C08"), null);
        assertThat(typo.ok()).isFalse();
        assertThat(typo.crc().ok()).isFalse();
        assertThat(typo.errors()).anyMatch(e -> e.contains("1C08") && e.contains("1C80"));
    }

    @Test
    void sm4StandardVector() {
        // GB/T 32907 附录 A 示例 1
        String hex = "0123456789ABCDEFFEDCBA9876543210";
        FrameTools.Sm4Result enc = tools.encrypt(hex, hex, true);
        assertThat(enc.result()).isEqualTo("681EDF34D206965E86B3E94F536E4246");
        assertThat(enc.hint()).isNull();
        FrameTools.Sm4Result dec = tools.decrypt(hex, "68 1e df 34 d2 06 96 5e 86 b3 e9 4f 53 6e 42 46");
        assertThat(dec.hex()).isEqualTo(hex);
    }

    @Test
    void appendixA2ExamplesEncryptAndDecrypt() {
        String ex1 = A.get("A2_EX1");
        String ex2Cipher = A.get("A2_EX2_CIPHER").replace(" ", "");
        // 整条报文加密：只换 CP 里的内容，长度、CRC 按明文
        FrameTools.Sm4Result enc = tools.encrypt(KEY, ex1, false);
        String head = ex1.substring(0, ex1.indexOf("CP=&&") + 5);
        assertThat(enc.result()).isEqualTo(head + ex2Cipher + "&&2200\r\n");
        // 组包时加密得到同样的结果
        Hj212Packet p = Hj212Format.parse(ex1.substring(6, ex1.length() - 4));
        String cp = ex1.substring(ex1.indexOf("CP=&&") + 5, ex1.length() - 6);
        FrameTools.BuildResult built = tools.build(new FrameTools.BuildForm("2025", p.getSt(), p.getCn(), p.getMn(),
                p.getPw(), p.getFlag(), p.getQn(), null, cp, KEY));
        assertThat(built.encrypted()).isTrue();
        assertThat(built.frame()).isEqualTo(enc.result());
        assertThat(built.crc()).isEqualTo("2200");
        assertThat(built.frameHex()).contains(ex2Cipher);

        // 示例 2 按原文印的 {0x..} 写法解析：给密钥解开，和示例 1 的明文一致
        String printed = head + "{" + Arrays.stream(A.get("A2_EX2_CIPHER").split(" ")).map(b -> "0x" + b)
                .collect(Collectors.joining(",")) + "}&&2200\r\n";
        FrameInspector.Result noKey = tools.parse(printed, null);
        assertThat(noKey.encrypted()).isTrue();
        assertThat(noKey.crc().ok()).isNull();
        assertThat(noKey.length().actual()).isEqualTo(295);
        assertThat(noKey.ok()).isTrue();
        assertThat(noKey.warnings()).isNotEmpty();
        FrameInspector.Result withKey = tools.parse(printed, KEY);
        assertThat(withKey.ok()).isTrue();
        assertThat(withKey.crc().ok()).isTrue();
        assertThat(withKey.decrypted()).isEqualTo(ex1 + "\r\n");
        assertThat(withKey.fields()).anyMatch(f -> f.key().equals("a01011-Avg") && f.value().equals("1.35"));
        // 报文监视里的十六进制写法同样能解
        assertThat(tools.parse(enc.result(), KEY).decrypted()).isEqualTo(ex1 + "\r\n");
        assertThat(tools.decrypt(KEY, enc.result()).result()).isEqualTo(ex1 + "\r\n");

        // 示例 4：9 组密文 + 明文尾巴 g=N
        String ex3 = A.get("A2_EX3");
        String head3 = ex3.substring(0, ex3.indexOf("CP=&&") + 5);
        String printed4 = head3 + "{" + Arrays.stream(A.get("A2_EX4_CIPHER").split(" ")).map(b -> "0x" + b)
                .collect(Collectors.joining(",")) + "}" + A.get("A2_EX4_TAIL") + "&&B541";
        FrameInspector.Result ex4 = tools.parse(printed4, KEY);
        assertThat(ex4.ok()).isTrue();
        assertThat(ex4.decrypted()).isEqualTo(ex3 + "\r\n");
        // 缺包尾只是警告
        assertThat(ex4.segments().getLast().level()).isEqualTo(FrameInspector.Level.WARN);
        FrameTools.Sm4Result enc4 = tools.encrypt(KEY, ex3, false);
        assertThat(enc4.result()).startsWith(head3 + A.get("A2_EX4_CIPHER").replace(" ", ""));
        assertThat(enc4.hint()).contains("147").contains("9");

        // 错的密钥：解出来是乱码，报错而不是给出乱码
        FrameInspector.Result wrong = tools.parse(printed, "1111111111111111");
        assertThat(wrong.ok()).isFalse();
        assertThat(wrong.decrypted()).isNull();
    }

    @Test
    void sm4BlockModeHintsOnPartialLength() {
        FrameTools.Sm4Result enc = tools.encrypt(KEY, "DataTime=20261210143000;w01018-Rtd=42.6", false);
        assertThat(enc.hint()).isNotNull();
        FrameTools.Sm4Result dec = tools.decrypt(KEY, enc.result());
        assertThat(dec.result()).isEqualTo("DataTime=20261210143000;w01018-Rtd=42.6");
        assertThat(dec.hint()).isNotNull();
        assertThatThrownBy(() -> tools.encrypt("short", "abc", false)).isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("short"));
        assertThatThrownBy(() -> tools.decrypt(KEY, "zz")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> tools.decrypt(KEY, "0011")).isInstanceOf(BizException.class);
    }

    // ======================= 宽进 =======================

    @Test
    void lenientInput() {
        String frame = A.get("A1_2025");
        // 字面的 \r\n、前后空白
        FrameInspector.Result literal = tools.parse("  " + frame + "\\r\\n  ", null);
        assertThat(literal.ok()).isTrue();
        assertThat(literal.warnings()).isNotEmpty();
        // 只有数据段
        FrameInspector.Result data = tools.parse(frame.substring(6, frame.length() - 4), null);
        assertThat(data.ok()).isTrue();
        assertThat(data.crc().actual()).isEqualTo("2200");
        assertThat(data.length().actual()).isEqualTo(87);
        // 长度不对、不是报文
        FrameInspector.Result badLen = tools.parse(frame.replace("##0087", "##0088"), null);
        assertThat(badLen.ok()).isFalse();
        assertThat(badLen.segments()).anyMatch(s -> s.key().equals("len") && s.level() == FrameInspector.Level.ERROR);
        assertThat(tools.parse("hello", null).ok()).isFalse();
        assertThat(tools.parse("", null).ok()).isFalse();
        // 拆不开的数据段照样给出能给的
        FrameInspector.Result broken = tools.parse(Hj212Format.frame("QN=1;ST=32;CN=2011;CP=&&a=1&&"), null);
        assertThat(broken.ok()).isFalse();
        assertThat(broken.crc().ok()).isTrue();
        // 附录 C 原文里的不规范写法（逗号当分号）：照样解析，记警告
        FrameInspector.Result comma = tools.parse(Hj212Format.frame(
                "QN=20160801085857534,ST=32;CN=2061;PW=123456;MN=010000A8900016F000169DC0;Flag=5;CP=&&DataTime=20160801080000&&"),
                null);
        assertThat(comma.ok()).isTrue();
        assertThat(comma.warnings()).isNotEmpty();
    }

    @Test
    void requestAndUploadOfTheSameCommandAreTold() {
        List<FrameInspector.Segment> req = tools.parse(Hj212Format.frame("QN=20240601085857223;ST=32;CN=2061;"
                + "PW=123456;MN=010000A8900016F000169DC0;Flag=9;CP=&&BeginTime=20240601000000;EndTime=20240601020000&&"),
                null).segments();
        List<FrameInspector.Segment> up = tools.parse(Hj212Format.frame("QN=20240601085857223;ST=32;CN=2061;"
                + "PW=123456;MN=010000A8900016F000169DC0;Flag=9;CP=&&DataTime=20240601010000;w01018-Avg=1.0&&"),
                null).segments();
        String reqNote = req.stream().filter(s -> s.key().equals("CN")).findFirst().orElseThrow().note();
        String upNote = up.stream().filter(s -> s.key().equals("CN")).findFirst().orElseThrow().note();
        assertThat(reqNote).contains("请求").contains("9011");
        assertThat(upNote).contains("上传").contains("9014");
    }
}
