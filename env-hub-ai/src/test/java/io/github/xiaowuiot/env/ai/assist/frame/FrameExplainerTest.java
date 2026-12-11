package io.github.xiaowuiot.env.ai.assist.frame;

import io.github.xiaowuiot.env.ai.assist.Level;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 报文解读规则：现场常见的坑（长度按字符数、CRC 大小写和算法、缺包尾、MN 大小写、DataTime 写成结束时间、
 * Flag 不按版本写、逗号分号、字段名空格、累计值单位、转发改了内容没重算 CRC）都能指出来，加密报文能解开。
 * 报文取自课程里用工具核对过的写法。
 */
class FrameExplainerTest {

    static final String RTD = "QN=20260315093000012;ST=32;CN=2011;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
            + "CP=&&DataTime=20260315093000;w01018-Rtd=25.6,w01018-Flag=N;w21003-Rtd=1.32,w21003-Flag=N&&";

    static FrameExplainer.Result explain(String frame) {
        return FrameExplainer.explain(frame, null, null);
    }

    static List<String> codes(FrameExplainer.Result r, Level level) {
        return r.checks().stream().filter(c -> c.level() == level).map(FrameExplainer.Check::code).toList();
    }

    static String withCrc(String data, String crc) {
        return "##" + String.format("%04d", data.getBytes(StandardCharsets.UTF_8).length) + data + crc + "\r\n";
    }

    @Test
    void maskedPasswordFromFrameMonitor() {
        // 报文监视给没有密钥权限的人看的帧：PW 打成 ******，前端原样发来
        FrameExplainer.Result six = explain(Hj212Format.frame(RTD).replace("PW=123456", "PW=******"));
        assertThat(codes(six, Level.ERROR)).isEmpty();
        assertThat(codes(six, Level.WARN)).containsExactly("CRC_PW_MASKED");
        assertThat(codes(six, Level.OK)).contains("LENGTH_OK");
        String four = Hj212Format.frame(RTD.replace("PW=123456", "PW=1234")).replace("PW=1234", "PW=******");
        FrameExplainer.Result r = explain(four);
        assertThat(codes(r, Level.ERROR)).isEmpty();
        assertThat(codes(r, Level.WARN)).containsExactlyInAnyOrder("LENGTH_PW_MASKED", "CRC_PW_MASKED");
        assertThat(r.segments()).extracting(FrameExplainer.Segment::name).contains("w01018-Rtd");
    }

    @Test
    void correctFrameHasNoProblems() {
        FrameExplainer.Result r = explain(Hj212Format.frame(RTD));
        assertThat(r.version()).isEqualTo("2025");
        assertThat(r.cn()).isEqualTo("2011");
        assertThat(codes(r, Level.ERROR)).isEmpty();
        assertThat(codes(r, Level.WARN)).isEmpty();
        assertThat(codes(r, Level.OK)).contains("VERSION", "LENGTH_OK", "CRC_OK", "TAIL_OK");
        assertThat(r.segments()).extracting(FrameExplainer.Segment::name)
                .containsSubsequence("##", "length", "QN", "ST", "CN", "PW", "MN", "Flag", "CP", "DataTime",
                        "w01018-Rtd", "w01018-Flag", "CRC", "tail");
        FrameExplainer.Segment flag = r.segments().stream().filter(s -> s.name().equals("w01018-Flag")).findFirst()
                .orElseThrow();
        assertThat(flag.value()).isNotBlank();
    }

    @Test
    void lengthCountedInCharacters() {
        // 日志里 4 个汉字：按字节 152，按字符写成了 0144（只改了长度字段）
        String data = "QN=20260315093512345;ST=32;CN=3020;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                + "CP=&&DataTime=20260315093500;PolId=w01018;i11001-Info=//清洗管路//&&";
        assertThat(Hj212Format.frame(data)).startsWith("##0152").contains("&&8701");
        FrameExplainer.Result r = explain("##0144" + data + "8701\r\n");
        assertThat(codes(r, Level.ERROR)).containsExactly("LENGTH_BY_CHARS");
        assertThat(codes(r, Level.OK)).contains("CRC_OK");
        assertThat(explain(Hj212Format.frame(data)).checks()).noneMatch(c -> c.level() != Level.OK);
    }

    @Test
    void lengthCountedInGbk() {
        String data = "QN=20260315093512345;ST=32;CN=3020;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                + "CP=&&DataTime=20260315093500;PolId=w01018;i11001-Info=//清洗管路//&&";
        int gbk = data.getBytes(Charset.forName("GBK")).length;
        FrameExplainer.Result r = explain("##" + String.format("%04d", gbk) + data + "8701\r\n");
        assertThat(codes(r, Level.ERROR)).containsExactly("LENGTH_BY_GBK");
    }

    @Test
    void lowercaseCrcIsAWarningOnly() {
        FrameExplainer.Result r = explain(withCrc(RTD, "e681"));
        assertThat(codes(r, Level.WARN)).containsExactly("LOWERCASE_CRC");
        assertThat(codes(r, Level.OK)).contains("CRC_OK");
    }

    @Test
    void wrongCrcRangesAndAlgorithmAreNamed() {
        assertThat(codes(explain(withCrc(RTD, "AA01")), Level.ERROR)).containsExactly("CRC_INCLUDES_HEADER");
        assertThat(codes(explain(withCrc(RTD, "F3C1")), Level.ERROR)).containsExactly("CRC_INCLUDES_TAIL");
        assertThat(codes(explain(withCrc(RTD, "5E8F")), Level.ERROR)).containsExactly("CRC_MODBUS");
        // 转发程序把 Flag=5 改成 9 没重算 CRC
        assertThat(codes(explain(withCrc(RTD, "2640")), Level.ERROR)).containsExactly("CRC_MISMATCH");
    }

    @Test
    void trailer() {
        String frame = Hj212Format.frame(RTD);
        String noTail = frame.substring(0, frame.length() - 2);
        // 粘贴的文本看不出包尾，不算错
        assertThat(codes(explain(noTail), Level.OK)).contains("TAIL_UNKNOWN");
        assertThat(codes(explain(noTail), Level.ERROR)).isEmpty();
        // 字面写的 \r\n 也认
        assertThat(codes(explain(noTail + "\\r\\n"), Level.OK)).contains("TAIL_OK");
        // 抓包的十六进制是真实字节：没有包尾就是没有
        String hex = HexFormat.of().formatHex(noTail.getBytes(StandardCharsets.UTF_8));
        assertThat(codes(explain(hex), Level.ERROR)).containsExactly("NO_TAIL");
        String hexOk = HexFormat.of().formatHex(frame.getBytes(StandardCharsets.UTF_8));
        assertThat(codes(explain(hexOk), Level.OK)).contains("TAIL_OK", "CRC_OK");
        assertThat(codes(explain(noTail + "\\n"), Level.ERROR)).containsExactly("TAIL_LF_ONLY");
    }

    @Test
    void lowercaseMn() {
        String data = RTD.replace("010000A8900016F000169DC0", "010000a8900016f000169dc0");
        FrameExplainer.Result r = explain(Hj212Format.frame(data));
        assertThat(Hj212Format.frame(data)).contains("&&A881");
        assertThat(codes(r, Level.WARN)).containsExactly("MN_LOWERCASE");
    }

    @Test
    void hourlyDataTimeWrittenAsEndTime() {
        String start = "QN=20260315100000001;ST=32;CN=2061;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                + "CP=&&DataTime=20260315090000;w00000-Cou=63.0,w00000-Avg=17.5,w00000-Flag=N;"
                + "w01018-Avg=40.1,w01018-Cou=2.53,w01018-Flag=N&&";
        FrameExplainer.Result ok = explain(Hj212Format.frame(start));
        assertThat(codes(ok, Level.WARN)).isEmpty();
        assertThat(codes(ok, Level.OK)).contains("DATATIME_START");
        FrameExplainer.Result end = explain(Hj212Format.frame(start.replace("DataTime=20260315090000",
                "DataTime=20260315100000")));
        assertThat(Hj212Format.frame(start.replace("DataTime=20260315090000", "DataTime=20260315100000")))
                .contains("&&95C1");
        assertThat(codes(end, Level.WARN)).containsExactly("DATATIME_LIKE_END");
    }

    @Test
    void misalignedAndFutureDataTime() {
        String data = "QN=20260315093000000;ST=31;CN=2051;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                + "CP=&&DataTime=20260315093730;a21026-Avg=35.0,a21026-ZsAvg=50.0,a21026-Flag=N&&";
        assertThat(codes(explain(Hj212Format.frame(data)), Level.WARN))
                .containsExactlyInAnyOrder("DATATIME_NOT_ALIGNED", "DATATIME_AFTER_QN");
    }

    @Test
    void flagWithoutVersionBits() {
        String data = "QN=20260315093000012;ST=32;CN=2011;PW=123456;MN=010000A8900016F000169DC0;Flag=1;"
                + "CP=&&DataTime=20260315093000;w01018-Rtd=25.6,w01018-Flag=N&&";
        FrameExplainer.Result r = explain(Hj212Format.frame(data));
        assertThat(Hj212Format.frame(data)).contains("&&3480");
        assertThat(r.version()).isEqualTo("2017");
        assertThat(codes(r, Level.WARN)).containsExactly("FLAG_VERSION_ZERO");
    }

    @Test
    void versionHintMismatch() {
        // 说是 2025，Flag 却是 5（半升级）
        String data = RTD.replace("Flag=9", "Flag=5");
        FrameExplainer.Result r = FrameExplainer.explain(Hj212Format.frame(data), "2025", null);
        assertThat(codes(r, Level.WARN)).containsExactly("VERSION_MISMATCH");
    }

    @Test
    void commaAndSpaceAreTolerantWarnings() {
        String comma = "QN=20260315101000000;ST=32;CN=2041;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                + "CP=&&BeginTime=20260314000000,EndTime=20260314000000&&";
        assertThat(codes(explain(Hj212Format.frame(comma)), Level.WARN)).containsExactly("COMMA_BETWEEN_ITEMS");
        String space = "QN=20240601085857223;ST=31;CN=2111;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                + "CP=&&DataTime=20240601011000; a01901-Avg=868&&";
        FrameExplainer.Result r = explain(Hj212Format.frame(space));
        assertThat(codes(r, Level.WARN)).containsExactly("KEY_WHITESPACE");
        assertThat(r.segments()).extracting(FrameExplainer.Segment::name).contains("a01901-Avg");
    }

    @Test
    void cumulativeValueInWrongUnit() {
        String data = "QN=20260315100000001;ST=32;CN=2061;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                + "CP=&&DataTime=20260315090000;w00000-Cou=63000,w00000-Avg=17.5,w00000-Flag=N;"
                + "w01018-Avg=40.1,w01018-Cou=2526.3,w01018-Flag=N&&";
        assertThat(Hj212Format.frame(data)).contains("&&60C0");
        assertThat(codes(explain(Hj212Format.frame(data)), Level.WARN)).containsExactly("COU_UNIT");
    }

    @Test
    void commandNotInThisVersionAndWrongReplySt() {
        // 2017 版没有心跳 9015
        String hb = "QN=20260318100000001;ST=32;CN=9015;PW=123456;MN=010000A8900016F000169DC0;Flag=5;CP=&&&&";
        assertThat(codes(explain(Hj212Format.frame(hb)), Level.WARN)).containsExactly("CN_NOT_IN_VERSION");
        String reply = "QN=20260318100000001;ST=32;CN=9014;PW=123456;MN=010000A8900016F000169DC0;Flag=8;CP=&&&&";
        assertThat(codes(explain(Hj212Format.frame(reply)), Level.WARN)).containsExactly("ST_FOR_REPLY");
        String vendor = "QN=20260318100000001;ST=32;CN=8001;PW=123456;MN=010000A8900016F000169DC0;Flag=9;CP=&&&&";
        assertThat(codes(explain(Hj212Format.frame(vendor)), Level.WARN)).containsExactly("CN_UNKNOWN");
    }

    @Test
    void flagValuesAreReadPerVersion() {
        String b2017 = RTD.replace("Flag=9", "Flag=5").replace("w01018-Flag=N", "w01018-Flag=B");
        FrameExplainer.Result r = explain(Hj212Format.frame(b2017));
        assertThat(codes(r, Level.OK)).contains("FLAG_B_MEANING");
        String td2017 = RTD.replace("Flag=9", "Flag=5").replace("w01018-Flag=N", "w01018-Flag=Td");
        assertThat(codes(explain(Hj212Format.frame(td2017)), Level.WARN)).containsExactly("FLAG_UNKNOWN");
    }

    @Test
    void splitFields() {
        String split = "QN=20240601085857534;ST=32;CN=2061;PW=123456;MN=010000A8900016F000169DC0;Flag=10;PNUM=2;PNO=3;"
                + "CP=&&DataTime=20240601080000;w01018-Avg=40.1,w01018-Flag=N&&";
        assertThat(codes(explain(Hj212Format.frame(split)), Level.ERROR)).containsExactly("SPLIT_PNO");
        String missing = "QN=20240601085857534;ST=32;CN=2061;PW=123456;MN=010000A8900016F000169DC0;Flag=10;"
                + "CP=&&DataTime=20240601080000;w01018-Avg=40.1,w01018-Flag=N&&";
        assertThat(codes(explain(Hj212Format.frame(missing)), Level.ERROR)).containsExactly("SPLIT_FIELDS_MISSING");
    }

    @Test
    void encryptedFrame() {
        String key = "0000000000000000";
        byte[] cipher = Hj212Format.frameBytes(RTD, key.getBytes(StandardCharsets.US_ASCII));
        String hex = HexFormat.of().formatHex(cipher);
        FrameExplainer.Result noKey = explain(hex);
        assertThat(noKey.encrypted()).isTrue();
        assertThat(codes(noKey, Level.WARN)).containsExactly("ENCRYPTED_NO_KEY");
        assertThat(codes(noKey, Level.ERROR)).isEmpty();

        FrameExplainer.Result ok = FrameExplainer.explain(hex, null, key);
        assertThat(ok.decrypted()).isTrue();
        assertThat(codes(ok, Level.OK)).contains("DECRYPTED", "CRC_OK", "LENGTH_OK");
        assertThat(codes(ok, Level.ERROR)).isEmpty();
        assertThat(ok.segments()).extracting(FrameExplainer.Segment::name).contains("w01018-Rtd");

        FrameExplainer.Result wrong = FrameExplainer.explain(hex, null, "1111111111111111");
        assertThat(codes(wrong, Level.ERROR)).containsExactly("KEY_MISMATCH");
        assertThat(codes(FrameExplainer.explain(hex, null, "short"), Level.ERROR)).containsExactly("BAD_KEY");
    }

    @Test
    void frameMonitorHexCipherCanBeDecrypted() {
        // 报文监视里解不开的帧：CP 内容写成十六进制
        String key = "0000000000000000";
        byte[] cipher = Hj212Format.frameBytes(RTD, key.getBytes(StandardCharsets.US_ASCII));
        String text = new String(cipher, StandardCharsets.ISO_8859_1);
        int cp = text.indexOf("CP=&&") + 5;
        int end = text.length() - 2 - 4 - 2;
        String shown = text.substring(0, cp) + HexFormat.of().withUpperCase().formatHex(cipher, cp, end)
                + text.substring(end).trim();
        FrameExplainer.Result r = FrameExplainer.explain(shown, "2025", key);
        assertThat(codes(r, Level.OK)).contains("HEX_CIPHER_INPUT", "DECRYPTED", "CRC_OK");
        assertThat(codes(r, Level.ERROR)).isEmpty();
    }

    @Test
    void gbkTextIn2017IsNotEncryption() {
        String data = "QN=20260315093512345;ST=32;CN=3020;PW=123456;MN=010000A8900016F000169DC0;Flag=5;"
                + "CP=&&DataTime=20260315093500;PolId=w01018;i11001-Info=//清洗管路清洗管路//&&";
        byte[] gbk = data.getBytes(Charset.forName("GBK"));
        byte[] head = String.format("##%04d", gbk.length).getBytes(StandardCharsets.US_ASCII);
        byte[] tail = "0000\r\n".getBytes(StandardCharsets.US_ASCII);
        byte[] all = new byte[head.length + gbk.length + tail.length];
        System.arraycopy(head, 0, all, 0, head.length);
        System.arraycopy(gbk, 0, all, head.length, gbk.length);
        System.arraycopy(tail, 0, all, head.length + gbk.length, tail.length);
        FrameExplainer.Result r = explain(HexFormat.of().formatHex(all));
        assertThat(codes(r, Level.ERROR)).contains("NOT_UTF8");
        assertThat(r.encrypted()).isFalse();
    }

    @Test
    void secretsAreMasked() {
        String data = "QN=20240601085857223;ST=32;CN=1014;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                + "CP=&&SKCreateTime=20240601085857223;NewSK=Ab12Cd34Ef56Gh78&&";
        FrameExplainer.Result r = explain(Hj212Format.frame(data));
        assertThat(r.segments()).noneMatch(s -> s.raw() != null && s.raw().contains("Ab12Cd34Ef56Gh78"));
        assertThat(r.segments()).noneMatch(s -> s.value() != null && s.value().contains("Ab12Cd34Ef56Gh78"));
        assertThat(r.checks()).noneMatch(c -> c.message().contains("Ab12Cd34Ef56Gh78"));
        String pw = "QN=20240601085857223;ST=32;CN=1072;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                + "CP=&&NewPW=654321&&";
        assertThat(explain(Hj212Format.frame(pw)).segments()).noneMatch(s -> s.raw() != null && s.raw().contains("654321"));
    }

    @Test
    void notAFrame() {
        assertThat(codes(explain("hello"), Level.ERROR)).containsExactly("NO_HEADER");
        assertThat(codes(explain(" "), Level.ERROR)).containsExactly("EMPTY");
        FrameExplainer.Result data = explain(RTD);
        assertThat(codes(data, Level.OK)).contains("DATA_SEGMENT_ONLY");
        assertThat(codes(data, Level.ERROR)).isEmpty();
        assertThat(codes(explain("##01" + RTD), Level.ERROR)).contains("BAD_LENGTH_FIELD");
    }
}
