package io.github.xiaowuiot.env.ai.assist.frame;

import io.github.xiaowuiot.env.ai.assist.Level;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.protocol.codec.util.Checksums;
import io.github.xiaowuiot.protocol.hj212.Hj212Anomaly;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Factors;
import io.github.xiaowuiot.protocol.hj212.Hj212Flags;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.Hj212Versions;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 报文解读的规则部分（纯函数，不碰数据库和网络）：把一帧 HJ 212 报文逐段拆开，按标准逐项检查。
 * 拆包、CRC、解密、版本判断都用协议库；这里只负责把结果整理成「每段是什么」「哪里不对」。
 * <p>
 * 检查项来自标准原文和现场常见的坑：
 * <ul>
 *   <li>外壳：包头、长度按 UTF-8 字节数（按字符数、按 GBK 算的单独指出）、CRC 只算数据段（从 ## 算、带包尾算、
 *   用了 Modbus 算法的单独指出）、CRC 大小写、包尾</li>
 *   <li>包头字段：QN 时间格式、ST / CN 在这一版里有没有、应答的 ST 是不是 91、PW 长度、MN 大小写和长度、
 *   Flag 的版本号和分包 / 应答位、PNUM / PNO、RF</li>
 *   <li>CP：分隔符、空格、空项这些宽进的写法（协议库记下的异常）、数据标记在这一版里认不认、
 *   时间字段格式、分钟 / 小时 / 日数据 DataTime 是不是时段开始、累计值的单位</li>
 *   <li>加密：2025 版密文、给了密钥就解开再校验；2017 版出现非 UTF-8 字节多半是 GBK 写的中文</li>
 * </ul>
 * 粘贴来的文本常常没有包尾（复制和报文监视都会去掉换行），这种情况只说明看不出，不算错。
 */
public final class FrameExplainer {

    /** 粘贴时把包尾写成字面的 \r\n */
    private static final String LITERAL_CRLF = "\\r\\n";
    private static final String CP_START = "CP=&&";
    private static final Pattern HEX = Pattern.compile("[0-9A-Fa-f]+");
    private static final Pattern HEX_INPUT = Pattern.compile("(?s)\\s*23\\s*23[0-9A-Fa-f\\s]*");
    private static final Pattern MN_CHARSET = Pattern.compile("[0-9A-F]*");
    private static final Pattern KEY = Pattern.compile("[0-9A-Za-z]{16}");
    private static final DateTimeFormatter QN_FORMAT = DateTimeFormatter.ofPattern("uuuuMMddHHmmssSSS")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("uuuuMMddHHmmss")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter SHOW = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter SHOW_MS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    /** 2017 表 5 的系统编码 */
    static final Set<String> ST_2017 = Set.of("21", "22", "23", "24", "25", "26", "27", "31", "32", "33", "34", "35",
            "36", "37", "38", "39", "41", "51", "52", "91");
    /** 2025 表 7 的系统编码 */
    static final Set<String> ST_2025 = Set.of("21", "22", "23", "24", "25", "26", "27", "28", "31", "32", "33", "34",
            "35", "36", "37", "38", "39", "41", "42", "43", "44", "45", "51", "52", "71", "72", "73", "74", "75", "76",
            "77", "78", "79", "91");
    /** 只由现场机发的应答（9011、9012）和双方都发的应答（9013、9014）：ST 应为 91 */
    private static final Set<String> REPLIES = Set.of("9011", "9012", "9013", "9014");
    /** 值是时间（YYYYMMDDhhmmss）的参数 */
    private static final Set<String> TIME_PARAMS = Set.of("DataTime", "BeginTime", "EndTime", "SystemTime",
            "RestartTime");
    /** 值要打码的参数（新访问密码、新密钥） */
    private static final Set<String> SECRET_PARAMS = Set.of("NewPW", "NewSK");
    public static final String MASK = "******";
    private static final Pattern MASKED_PW = Pattern.compile("(?<![0-9A-Za-z])PW=\\*{6}(?=[;,&])");
    /** DataTime 比 QN 晚多少算异常 */
    static final Duration FUTURE_TOLERANCE = Duration.ofMinutes(1);
    /** 小时、日数据的 QN 和 DataTime 差不到这么多，多半是把结束时间写成了 DataTime */
    static final Duration END_TIME_SUSPECT = Duration.ofMinutes(2);

    private FrameExplainer() {
    }

    /**
     * 报文里的一段。
     *
     * @param name  段名：包头 {@code ##}、{@code length}、包头字段名（QN、ST……）、{@code CP}、CP 里的字段名（w01018-Rtd）、
     *              {@code CRC}、{@code tail}
     * @param raw   报文里的原文（密文段是十六进制；新密钥、新密码已打码）
     * @param value 解释后的值（时间格式化、标记含义……）
     * @param note  这一段是什么
     */
    public record Segment(String name, String raw, String value, String note, Level level) {
    }

    /** 一项检查：code 稳定（前端、测试按它判断），message 是当前语言的说明。 */
    public record Check(String code, Level level, String message) {
    }

    /**
     * @param version   判出的版本 2005 / 2017 / 2025，拆不出包头时为空
     * @param cn        命令编码
     * @param encrypted 数据段是 SM4 密文
     * @param decrypted 用给的密钥解开了
     */
    public record Result(String version, String cn, boolean encrypted, boolean decrypted, List<Segment> segments,
                         List<Check> checks) {

        /** 最严重的一项检查。 */
        public Level level() {
            return checks.stream().map(Check::level).reduce(Level.OK, Level::max);
        }
    }

    /**
     * @param input       一帧报文：文本（包尾可以没有，也可以写成字面的 \r\n），或者整帧的十六进制；
     *                    报文监视里解不开的帧（CP 是十六进制）也认
     * @param versionHint 已知的版本（2005 / 2017 / 2025），不知道为空；和报文里的对不上会指出来
     * @param key         2025 版的密钥（16 个字符），只用来解密，不进结果
     */
    public static Result explain(String input, String versionHint, String key) {
        return new Work(versionHint, key).run(input);
    }

    // ======================= 实现 =======================

    private static final class Work {
        final String versionHint;
        final String key;
        final List<Segment> segments = new ArrayList<>();
        final List<Check> checks = new ArrayList<>();
        int version = -1;
        String cn;
        boolean encrypted;
        boolean decrypted;

        Work(String versionHint, String key) {
            this.versionHint = versionHint == null || versionHint.isBlank() ? null : versionHint.trim();
            this.key = key == null || key.isBlank() ? null : key.trim();
        }

        Result run(String input) {
            if (input == null || input.isBlank()) {
                check("EMPTY", Level.ERROR);
                return result();
            }
            String compact = input.replaceAll("\\s", "");
            // 整帧的十六进制（抓包工具里复制出来的）：23 23 开头、全是十六进制、偶数位
            boolean hexInput = HEX_INPUT.matcher(input).matches() && compact.length() % 2 == 0;
            byte[] bytes;
            if (hexInput) {
                bytes = HexFormat.of().parseHex(compact);
            } else {
                String text = input.strip();
                // 粘贴时常把包尾写成字面的 \r\n、\n
                boolean literalCrlf = text.endsWith(LITERAL_CRLF);
                boolean literalLf = !literalCrlf && text.endsWith("\\n");
                if (literalCrlf) {
                    text = text.substring(0, text.length() - LITERAL_CRLF.length()) + "\r\n";
                } else if (literalLf) {
                    text = text.substring(0, text.length() - 2) + "\n";
                } else if (input.endsWith("\r\n")) {
                    text = text + "\r\n";
                }
                bytes = text.getBytes(StandardCharsets.UTF_8);
            }
            int start = indexOf(bytes, "##".getBytes(StandardCharsets.US_ASCII), 0);
            if (start < 0) {
                String text = new String(bytes, StandardCharsets.UTF_8).strip();
                if (text.startsWith("QN=") || text.startsWith("ST=")) {
                    // 只贴了数据段：不查外壳，只拆字段
                    check("DATA_SEGMENT_ONLY", Level.OK);
                    explainData(text.getBytes(StandardCharsets.UTF_8), null, false);
                } else {
                    check("NO_HEADER", Level.ERROR);
                }
                return result();
            }
            if (start > 0) {
                check("LEADING_GARBAGE", Level.WARN, start);
            }
            bytes = java.util.Arrays.copyOfRange(bytes, start, bytes.length);
            shell(bytes, hexInput);
            return result();
        }

        /** 外壳：包头、长度、数据段、CRC、包尾。 */
        void shell(byte[] bytes, boolean realBytes) {
            segments.add(new Segment("##", "##", null, msg("seg.header"), Level.OK));
            if (bytes.length < 6) {
                check("TOO_SHORT", Level.ERROR);
                return;
            }
            String lengthText = new String(bytes, 2, 4, StandardCharsets.US_ASCII);
            Integer declared = lengthText.chars().allMatch(Character::isDigit) ? Integer.parseInt(lengthText) : null;
            if (declared == null) {
                segments.add(new Segment("length", lengthText, null, msg("seg.length"), Level.ERROR));
                check("BAD_LENGTH_FIELD", Level.ERROR, lengthText);
            }
            // 报文监视里解不开的帧：CP 的内容是十六进制，先还原成字节
            byte[] restored = restoreHexCipher(bytes, declared);
            boolean hexCipher = restored != null;
            if (hexCipher) {
                bytes = restored;
                check("HEX_CIPHER_INPUT", Level.OK);
            }
            int end = dataEnd(bytes, declared);
            if (end < 0) {
                check("NO_CP_END", Level.ERROR);
                return;
            }
            byte[] data = java.util.Arrays.copyOfRange(bytes, 6, end);
            if (declared != null) {
                lengthCheck(lengthText, declared, data, hexCipher || Hj212Crypto.looksLikeCiphertext(data));
            }
            // CRC
            String crcText = end + 4 <= bytes.length ? new String(bytes, end, 4, StandardCharsets.US_ASCII) : null;
            Integer crcDeclared = crcText != null && HEX.matcher(crcText).matches() ? Integer.parseInt(crcText, 16) : null;
            // 包尾
            byte[] tail = crcText == null ? new byte[0] : java.util.Arrays.copyOfRange(bytes, end + 4, bytes.length);
            explainData(data, crcDeclared, hexCipher);
            crcCheck(crcText, crcDeclared, data, lengthText);
            tailCheck(tail, realBytes);
        }

        void lengthCheck(String lengthText, int declared, byte[] data, boolean cipher) {
            int actual = data.length;
            if (declared == actual) {
                segments.add(new Segment("length", lengthText, String.valueOf(declared), msg("seg.length"), Level.OK));
                check("LENGTH_OK", Level.OK, declared);
                return;
            }
            if (maskedPassword(data)) {
                // 报文监视给的帧访问密码已打码，打码前后位数不一定一样：长度没法按原报文核对
                segments.add(new Segment("length", lengthText, String.valueOf(declared), msg("seg.length"), Level.WARN));
                check("LENGTH_PW_MASKED", Level.WARN, declared, actual);
                return;
            }
            segments.add(new Segment("length", lengthText, String.valueOf(declared), msg("seg.length"), Level.ERROR));
            if (cipher || !validUtf8(data)) {
                check("LENGTH_MISMATCH", Level.ERROR, declared, actual);
                return;
            }
            String text = new String(data, StandardCharsets.UTF_8);
            int chars = text.codePointCount(0, text.length());
            int gbk = gbkLength(text);
            if (declared == chars) {
                check("LENGTH_BY_CHARS", Level.ERROR, declared, actual);
            } else if (gbk > 0 && declared == gbk) {
                check("LENGTH_BY_GBK", Level.ERROR, declared, actual);
            } else {
                check("LENGTH_MISMATCH", Level.ERROR, declared, actual);
            }
        }

        void crcCheck(String crcText, Integer declared, byte[] data, String lengthText) {
            if (crcText == null) {
                check("NO_CRC", Level.ERROR);
                return;
            }
            if (declared == null) {
                segments.add(new Segment("CRC", crcText, null, msg("seg.crc"), Level.ERROR));
                check("BAD_CRC_FIELD", Level.ERROR, crcText);
                return;
            }
            if (!crcText.equals(crcText.toUpperCase(Locale.ROOT))) {
                check("LOWERCASE_CRC", Level.WARN, crcText);
            }
            if (encrypted && !decrypted) {
                // CRC 按明文算，解不开就没法核对
                segments.add(new Segment("CRC", crcText, null, msg("seg.crc"), Level.OK));
                return;
            }
            int actual = Checksums.crc16Hj212(data);
            if (actual == declared) {
                segments.add(new Segment("CRC", crcText, hex4(actual), msg("seg.crc"), Level.OK));
                check("CRC_OK", Level.OK, hex4(actual));
                return;
            }
            if (maskedPassword(data)) {
                // 访问密码已打码：CRC 是按原密码算的，没法核对，不算错
                segments.add(new Segment("CRC", crcText, null, msg("seg.crc"), Level.WARN));
                check("CRC_PW_MASKED", Level.WARN, crcText);
                return;
            }
            segments.add(new Segment("CRC", crcText, hex4(actual), msg("seg.crc"), Level.ERROR));
            // 现场最常见的三种算错：从 ## 算、带上包尾、用了 Modbus 的 CRC
            byte[] head = ("##" + lengthText).getBytes(StandardCharsets.US_ASCII);
            if (Checksums.crc16Hj212(concat(head, data)) == declared) {
                check("CRC_INCLUDES_HEADER", Level.ERROR, crcText, hex4(actual));
            } else if (Checksums.crc16Hj212(concat(data, "\r\n".getBytes(StandardCharsets.US_ASCII))) == declared) {
                check("CRC_INCLUDES_TAIL", Level.ERROR, crcText, hex4(actual));
            } else if (Checksums.crc16Modbus(data) == declared) {
                check("CRC_MODBUS", Level.ERROR, crcText, hex4(actual));
            } else {
                check("CRC_MISMATCH", Level.ERROR, crcText, hex4(actual));
            }
        }

        void tailCheck(byte[] tail, boolean realBytes) {
            String t = new String(tail, StandardCharsets.US_ASCII);
            if (t.equals("\r\n")) {
                segments.add(new Segment("tail", "\\r\\n", null, msg("seg.tail"), Level.OK));
                check("TAIL_OK", Level.OK);
            } else if (t.isEmpty()) {
                if (realBytes) {
                    segments.add(new Segment("tail", "", null, msg("seg.tail"), Level.ERROR));
                    check("NO_TAIL", Level.ERROR);
                } else {
                    check("TAIL_UNKNOWN", Level.OK);
                }
            } else if (t.equals("\n")) {
                segments.add(new Segment("tail", "\\n", null, msg("seg.tail"), Level.ERROR));
                check("TAIL_LF_ONLY", Level.ERROR);
            } else if (t.startsWith("\r\n")) {
                segments.add(new Segment("tail", "\\r\\n", null, msg("seg.tail"), Level.OK));
                check("TRAILING_DATA", Level.WARN, tail.length - 2);
            } else {
                check("BAD_TAIL", Level.ERROR);
            }
        }

        /**
         * 数据段：先看是不是密文、能不能解开，再用协议库解析。
         *
         * @param crcDeclared 报文里的 CRC，用来验证密钥对不对；只贴数据段时为空
         */
        void explainData(byte[] data, Integer crcDeclared, boolean hexCipher) {
            Hj212Packet header;
            try {
                header = Hj212Format.parseHeader(data);
            } catch (IllegalArgumentException e) {
                check("BAD_DATA_SEGMENT", Level.ERROR);
                return;
            }
            version = Hj212Versions.detectVersion(header);
            cn = header.getCn();
            boolean cipher = hexCipher || Hj212Crypto.looksLikeCiphertext(data);
            byte[] plain = data;
            if (cipher && version < Hj212Packet.VERSION_2025 || !cipher && !validUtf8(data)) {
                // 2025 之前没有加密，或者不像密文：多半是用 GBK 写的中文（现场机日志）
                check("NOT_UTF8", Level.ERROR);
                headerSegments(header);
                return;
            }
            if (cipher) {
                encrypted = true;
                if (key == null) {
                    check("ENCRYPTED_NO_KEY", Level.WARN);
                    headerSegments(header);
                    segments.add(new Segment("CP", cipherCp(data), null, msg("seg.cpCipher"), Level.OK));
                    return;
                }
                if (!KEY.matcher(key).matches()) {
                    check("BAD_KEY", Level.ERROR);
                    headerSegments(header);
                    return;
                }
                byte[] tried;
                try {
                    tried = Hj212Crypto.decrypt(data, Hj212Crypto.key(key));
                } catch (IllegalArgumentException e) {
                    check("BAD_DATA_SEGMENT", Level.ERROR);
                    return;
                }
                boolean ok = crcDeclared == null ? validUtf8(tried) && !Hj212Crypto.looksLikeCiphertext(tried)
                        : Checksums.crc16Hj212(tried) == crcDeclared;
                if (!ok) {
                    check("KEY_MISMATCH", Level.ERROR);
                    headerSegments(header);
                    segments.add(new Segment("CP", cipherCp(data), null, msg("seg.cpCipher"), Level.ERROR));
                    return;
                }
                decrypted = true;
                plain = tried;
                // 解密后的明文覆盖回去，后面的 CRC 按明文核对
                System.arraycopy(tried, 0, data, 0, data.length);
                check("DECRYPTED", Level.OK);
            } else if (key != null) {
                check("KEY_UNUSED", Level.OK);
            }
            String text = new String(plain, StandardCharsets.UTF_8);
            Hj212Packet p;
            try {
                p = Hj212Format.parse(text);
            } catch (IllegalArgumentException e) {
                check("BAD_DATA_SEGMENT", Level.ERROR);
                headerSegments(header);
                return;
            }
            version = Hj212Versions.detectVersion(p);
            cn = p.getCn();
            versionCheck(p);
            headerSegments(p);
            fieldChecks(p, cipher);
            anomalies(p);
            cpSegments(p, text);
            timeChecks(p);
            couCheck(p);
        }

        // ---------------- 版本、包头 ----------------

        void versionCheck(Hj212Packet p) {
            int raw = p.version();
            String v = name(version);
            check("VERSION", Level.OK, v, p.getFlag());
            if (raw == 0 && version == Hj212Packet.VERSION_2017) {
                // Flag 没按版本写（还当成 0~3 的应答位），MN 是 24 位，按 2017 处理
                check("FLAG_VERSION_ZERO", Level.WARN, p.getFlag());
            } else if (raw > Hj212Packet.VERSION_2025) {
                check("FLAG_VERSION_UNKNOWN", Level.WARN, raw);
            }
            if (versionHint != null && !"AUTO".equalsIgnoreCase(versionHint) && !versionHint.equals(v)) {
                check("VERSION_MISMATCH", Level.WARN, versionHint, v);
            }
        }

        void headerSegments(Hj212Packet p) {
            int v = Math.max(version, 0);
            add("QN", p.getQn(), qnValue(p.getQn()), msg("seg.qn"));
            String st = p.getSt();
            add("ST", st, st == null ? null : stName(st, v), msg("seg.st"));
            add("CN", p.getCn(), p.getCn() == null ? null : cnName(p.getCn()), msg("seg.cn"));
            add("PW", p.getPw(), null, msg("seg.pw"));
            add("MN", p.getMn(), p.getMn() != null && p.getMn().isEmpty() ? msg("seg.mnEmpty") : null, msg("seg.mn"));
            String flag = String.valueOf(p.getFlag());
            segments.add(new Segment("Flag", flag, msg("seg.flagValue", name(version), p.version(),
                    yesNo(p.needAck()), yesNo(p.isSplit())), msg("seg.flag"), Level.OK));
            if (p.getPnum() != null || p.getPno() != null) {
                add("PNUM", str(p.getPnum()), null, msg("seg.pnum"));
                add("PNO", str(p.getPno()), null, msg("seg.pno"));
            }
            if (p.getRfRaw() != null) {
                add("RF", p.getRfRaw(), null, msg("seg.rf"));
            }
        }

        void fieldChecks(Hj212Packet p, boolean cipher) {
            // QN
            if (p.getQn() != null && parseQn(p.getQn()) == null) {
                check("QN_FORMAT", Level.WARN, p.getQn());
            }
            // ST
            String st = p.getSt();
            Set<String> table = version >= Hj212Packet.VERSION_2025 ? ST_2025 : ST_2017;
            if (st == null) {
                check("ST_MISSING", Level.WARN);
            } else if (!table.contains(st)) {
                boolean extension = st.length() == 2 && Character.isLetter(st.charAt(0));
                check(extension ? "ST_EXTENSION" : "ST_UNKNOWN", extension ? Level.OK : Level.WARN, st, name(version));
            } else if ("51".equals(st) || "52".equals(st)) {
                check("ST_MEANING_CHANGED", Level.OK, st, stName(st, version));
            }
            String c = p.getCn();
            if (c != null && st != null) {
                if (REPLIES.contains(c) && !"91".equals(st)) {
                    check("ST_FOR_REPLY", Level.WARN, c, st);
                } else if (!REPLIES.contains(c) && "91".equals(st)) {
                    check("ST_91_NOT_REPLY", Level.WARN, c);
                }
            }
            // CN
            if (c != null) {
                Hj212Commands.Spec spec = Hj212Commands.spec(c, version);
                if (spec == null) {
                    int other = version >= Hj212Packet.VERSION_2025 ? Hj212Packet.VERSION_2017 : Hj212Packet.VERSION_2025;
                    if (Hj212Commands.spec(c, other) != null) {
                        check("CN_NOT_IN_VERSION", Level.WARN, c, name(version));
                    } else {
                        check("CN_UNKNOWN", Level.WARN, c);
                    }
                }
            }
            // PW
            if (p.getPw() != null && p.getPw().length() > 6) {
                check("PW_TOO_LONG", Level.WARN, p.getPw().length());
            }
            // MN
            String mn = p.getMn();
            if (mn != null && mn.isEmpty()) {
                boolean activation = Hj212Commands.HARDWARE_SN.equals(c) || Hj212Commands.NOTIFY_ACK.equals(c);
                check(activation ? "MN_EMPTY_ACTIVATION" : "MN_EMPTY", activation ? Level.OK : Level.WARN, c);
            } else if (mn != null) {
                if (!mn.equals(mn.toUpperCase(Locale.ROOT))) {
                    check("MN_LOWERCASE", Level.WARN, mn);
                } else if (!MN_CHARSET.matcher(mn).matches() && version >= Hj212Packet.VERSION_2017) {
                    check("MN_CHARSET", Level.WARN, mn);
                }
                int expect = version == Hj212Packet.VERSION_2005 ? 14 : 24;
                if (mn.length() != expect) {
                    check("MN_LENGTH", Level.WARN, mn.length(), expect, name(version));
                }
            }
            // 分包
            boolean split = p.isSplit();
            if (split && (p.getPnum() == null || p.getPno() == null)) {
                check("SPLIT_FIELDS_MISSING", Level.ERROR, p.getFlag());
            } else if (!split && (p.getPnum() != null || p.getPno() != null)) {
                check("SPLIT_FLAG_MISSING", Level.WARN, p.getFlag());
            } else if (split && (p.getPno() < 1 || p.getPno() > p.getPnum())) {
                check("SPLIT_PNO", Level.ERROR, p.getPno(), p.getPnum());
            } else if (split) {
                check("SPLIT", Level.OK, p.getPno(), p.getPnum());
            }
            // RF
            if (p.getRfRaw() != null && version < Hj212Packet.VERSION_2025) {
                check("RF_IN_OLD_VERSION", Level.WARN, name(version));
            } else if (p.isRefill()) {
                check("REFILL", Level.OK);
            }
            // 加密：2025 版现场机上传的数据按 6.4 应加密（互联网）、宜加密（专网），明文只提示
            if (!cipher && version >= Hj212Packet.VERSION_2025 && c != null && uplinkData(p)
                    && Hj212Crypto.mustEncrypt(c, Hj212Crypto.Direction.UPLINK, version)) {
                check("PLAINTEXT_2025", Level.OK);
            }
        }

        void anomalies(Hj212Packet p) {
            Map<Hj212Anomaly.Type, String> seen = new LinkedHashMap<>();
            for (Hj212Anomaly a : p.getAnomalies()) {
                seen.putIfAbsent(a.type(), a.detail());
            }
            for (Map.Entry<Hj212Anomaly.Type, String> e : seen.entrySet()) {
                Hj212Anomaly.Type t = e.getKey();
                // MN 为空在字段检查里按命令区分说过了
                if (t == Hj212Anomaly.Type.MN_EMPTY) {
                    continue;
                }
                check(t.name(), Level.WARN, e.getValue() == null ? "" : e.getValue());
            }
        }

        void cpSegments(Hj212Packet p, String text) {
            int cp = text.indexOf(CP_START);
            String cpRaw = cp < 0 ? null : maskSecrets(text.substring(cp));
            segments.add(new Segment("CP", cpRaw, null, msg("seg.cp"), Level.OK));
            Hj212Flags.Medium medium = Hj212Flags.Medium.fromSt(p.getSt());
            for (Hj212Packet.Item it : p.getItems()) {
                String key = it.key();
                String value = it.value();
                if (it.code() == null) {
                    if (SECRET_PARAMS.contains(it.field())) {
                        segments.add(new Segment(key, key + "=" + MASK, MASK, paramName(it.field()), Level.OK));
                        continue;
                    }
                    segments.add(paramSegment(it.field(), value));
                    continue;
                }
                segments.add(factorSegment(it.code(), it.field(), value, medium));
            }
        }

        Segment paramSegment(String field, String value) {
            String shown = null;
            Level level = Level.OK;
            if (TIME_PARAMS.contains(field)) {
                LocalDateTime t = parseTime(value);
                if (t == null) {
                    level = Level.WARN;
                    check("TIME_FORMAT", Level.WARN, field, value);
                } else {
                    shown = SHOW.format(t);
                }
            } else if ("SKCreateTime".equals(field)) {
                LocalDateTime t = parseQn(value);
                shown = t == null ? null : SHOW_MS.format(t);
            } else if ("QnRtn".equals(field) && isInt(value)) {
                int n = Integer.parseInt(value);
                shown = Messages.getOrDefault("ai.frame.qnRtn." + n, Hj212Commands.qnRtnName(n));
                level = n == Hj212Commands.QN_READY ? Level.OK : Level.WARN;
                if (level == Level.WARN) {
                    check("QN_RTN", Level.WARN, n, shown);
                }
            } else if ("ExeRtn".equals(field) && isInt(value)) {
                int n = Integer.parseInt(value);
                shown = Messages.getOrDefault("ai.frame.exeRtn." + n, Hj212Commands.exeRtnName(n));
                level = n == Hj212Commands.EXE_SUCCESS || n == Hj212Commands.EXE_NO_DATA ? Level.OK : Level.WARN;
                if (level == Level.WARN) {
                    check("EXE_RTN", Level.WARN, n, shown);
                }
            }
            return new Segment(field, field + "=" + value, shown, paramName(field), level);
        }

        Segment factorSegment(String code, String field, String value, Hj212Flags.Medium medium) {
            int v = Math.max(version, 0);
            Hj212Factors.Factor f = Hj212Factors.get(code, v);
            String name = f == null ? null : Messages.isChinese() || f.nameEn == null || f.nameEn.isBlank() ? f.name : f.nameEn;
            String fieldName = Messages.getOrDefault("ai.frame.field." + field, field);
            String note;
            if (name == null) {
                String code2017 = v == Hj212Packet.VERSION_2005 ? Hj212Versions.toCode2017(code) : code;
                Hj212Factors.Factor mapped = code2017.equals(code) ? null : Hj212Factors.get(code2017, Hj212Packet.VERSION_2017);
                note = mapped != null ? msg("seg.factor2005", code2017, mapped.name, fieldName)
                        : msg("seg.factorUnknown", code, fieldName);
            } else {
                note = msg("seg.factor", name, fieldName);
            }
            String shown = null;
            Level level = Level.OK;
            if ("Flag".equals(field)) {
                Hj212Flags.Validity validity = Hj212Flags.validity(value, v, medium);
                shown = flagName(value, v, medium);
                if (validity == Hj212Flags.Validity.UNKNOWN) {
                    level = Level.WARN;
                    check("FLAG_UNKNOWN", Level.WARN, code, value, name(version));
                } else if ("B".equals(value)) {
                    check("FLAG_B_MEANING", Level.OK, code, shown, name(version));
                }
            } else if (f != null && f.unit != null && !f.unit.isBlank() && !"—".equals(f.unit) && isNumber(value)
                    && !"Cou".equals(field)) {
                shown = value + " " + f.unit;
            } else if ("Cou".equals(field) && f != null && f.emissionUnit != null && !f.emissionUnit.isBlank()
                    && isNumber(value)) {
                shown = value + " " + f.emissionUnit;
            }
            return new Segment(code + "-" + field, code + "-" + field + "=" + value, shown, note, level);
        }

        // ---------------- 时间语义 ----------------

        void timeChecks(Hj212Packet p) {
            String dt = p.getParam("DataTime");
            String c = p.getCn();
            LocalDateTime qn = parseQn(p.getQn());
            LocalDateTime data = parseTime(dt);
            if (c == null || data == null) {
                rangeCheck(p);
                return;
            }
            switch (c) {
                case Hj212Commands.MINUTE -> {
                    if (data.getSecond() != 0) {
                        check("DATATIME_NOT_ALIGNED", Level.WARN, dt, msg("period.minute"));
                    }
                }
                case Hj212Commands.HOUR -> {
                    if (data.getMinute() != 0 || data.getSecond() != 0) {
                        check("DATATIME_NOT_ALIGNED", Level.WARN, dt, msg("period.hour"));
                    }
                    endTimeCheck(qn, data, dt);
                }
                case Hj212Commands.DAY, Hj212Commands.RUN_TIME_DAY -> {
                    if (data.getHour() != 0 || data.getMinute() != 0 || data.getSecond() != 0) {
                        check("DATATIME_NOT_ALIGNED", Level.WARN, dt, msg("period.day"));
                    }
                    endTimeCheck(qn, data, dt);
                }
                default -> {
                    // 其他命令只看是不是晚于发送时间
                }
            }
            if (qn != null && data.isAfter(qn.plus(FUTURE_TOLERANCE))) {
                check("DATATIME_AFTER_QN", Level.WARN, SHOW.format(data), SHOW_MS.format(qn));
            }
            if (Hj212Commands.MINUTE.equals(c) || Hj212Commands.HOUR.equals(c) || Hj212Commands.DAY.equals(c)) {
                check("DATATIME_START", Level.OK, SHOW.format(data));
            }
            rangeCheck(p);
        }

        /** 小时、日数据的 QN 和 DataTime 几乎相等：多半把时段结束时间写成了 DataTime（格式上看不出来）。 */
        void endTimeCheck(LocalDateTime qn, LocalDateTime data, String dt) {
            if (qn == null) {
                return;
            }
            Duration gap = Duration.between(data, qn);
            if (!gap.isNegative() && gap.compareTo(END_TIME_SUSPECT) < 0) {
                check("DATATIME_LIKE_END", Level.WARN, dt);
            }
        }

        void rangeCheck(Hj212Packet p) {
            LocalDateTime b = parseTime(p.getParam("BeginTime"));
            LocalDateTime e = parseTime(p.getParam("EndTime"));
            if (b != null && e != null && b.isAfter(e)) {
                check("TIME_RANGE", Level.WARN, p.getParam("BeginTime"), p.getParam("EndTime"));
            }
        }

        /**
         * 废水小时数据的累计值单位：流量 Avg（L/s）× 3.6 应约等于 Cou（m³），污染物 Avg（mg/L）× 水量（m³）/ 1000
         * 应约等于 Cou（kg）。只在差了上百倍时提示（按升、按克传的典型情况），示例里的小误差不算。
         */
        void couCheck(Hj212Packet p) {
            if (!Hj212Commands.HOUR.equals(p.getCn())) {
                return;
            }
            Map<String, String> flow = p.getFactors().get("w00000");
            if (flow == null) {
                return;
            }
            Double flowAvg = number(flow.get("Avg"));
            Double flowCou = number(flow.get("Cou"));
            if (flowAvg != null && flowCou != null && flowAvg > 0 && flowCou > 0) {
                double ratio = flowCou / (flowAvg * 3.6);
                if (ratio > 100 || ratio < 0.01) {
                    check("COU_UNIT", Level.WARN, "w00000", fmt(flowCou), fmt(flowAvg * 3.6));
                    return;
                }
            }
            if (flowCou == null || flowCou <= 0) {
                return;
            }
            for (Map.Entry<String, Map<String, String>> e : p.getFactors().entrySet()) {
                if (e.getKey().equals("w00000")) {
                    continue;
                }
                Double avg = number(e.getValue().get("Avg"));
                Double cou = number(e.getValue().get("Cou"));
                if (avg == null || cou == null || avg <= 0 || cou <= 0) {
                    continue;
                }
                double expect = avg * flowCou / 1000;
                double ratio = cou / expect;
                if (ratio > 100 || ratio < 0.01) {
                    check("COU_UNIT", Level.WARN, e.getKey(), fmt(cou), fmt(expect));
                    return;
                }
            }
        }

        // ---------------- 工具 ----------------

        boolean uplinkData(Hj212Packet p) {
            return p.getParam("DataTime") != null && (!p.getFactors().isEmpty() || p.getParams().size() > 1);
        }

        void add(String name, String raw, String value, String note) {
            if (raw != null) {
                segments.add(new Segment(name, name + "=" + raw, value, note, Level.OK));
            }
        }

        void check(String code, Level level, Object... args) {
            // 数字先转成字符串：MessageFormat 会给 1024 加千分位
            Object[] a = java.util.Arrays.stream(args).map(x -> x instanceof Number ? x.toString() : x).toArray();
            checks.add(new Check(code, level, Messages.get("ai.frame.check." + code, a)));
        }

        Result result() {
            return new Result(version < 0 ? null : name(version), cn, encrypted, decrypted, List.copyOf(segments),
                    List.copyOf(checks));
        }

        /**
         * 报文监视把解不开的密文段写成十六进制（长度字段是密文的字节数）：认出来就还原成字节。
         */
        byte[] restoreHexCipher(byte[] bytes, Integer declared) {
            if (declared == null) {
                return null;
            }
            int cp = indexOf(bytes, CP_START.getBytes(StandardCharsets.US_ASCII), 6);
            int end = lastAmpBeforeCrc(bytes);
            if (cp < 0 || end < 0) {
                return null;
            }
            int bodyStart = cp + CP_START.length();
            int bodyEnd = end - 2;
            if (bodyEnd - bodyStart < 32 || (bodyEnd - bodyStart) % 2 != 0) {
                return null;
            }
            String body = new String(bytes, bodyStart, bodyEnd - bodyStart, StandardCharsets.US_ASCII);
            if (!HEX.matcher(body).matches() || (bodyStart - 6) + body.length() / 2 + 2 != declared) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length);
            out.write(bytes, 0, bodyStart);
            out.writeBytes(HexFormat.of().parseHex(body));
            out.write(bytes, bodyEnd, bytes.length - bodyEnd);
            return out.toByteArray();
        }
    }

    /**
     * 数据标记按版本的名称（B 在 2017 是通讯异常、在 2025 是闷炉；F 在废气是停运、在废水是停排）。
     *
     * @param version 协议库的版本号
     */
    public static String flagName(String flag, int version, Hj212Flags.Medium medium) {
        String zh = Hj212Flags.name(flag, version, medium);
        if (Messages.isChinese()) {
            return zh;
        }
        String ver = version >= Hj212Packet.VERSION_2025 ? "2025" : "2017";
        return Messages.getOrDefault("ai.frame.flag" + ver + "." + flag, zh);
    }

    /**
     * 数据段在哪结束（不含）：长度字段指的位置正好是 && 就用它；否则找最后一个后面跟着 4 位十六进制的 &&。
     */
    static int dataEnd(byte[] bytes, Integer declared) {
        if (declared != null) {
            int end = 6 + declared;
            if (end <= bytes.length && end >= 8 && bytes[end - 2] == '&' && bytes[end - 1] == '&') {
                return end;
            }
        }
        return lastAmpBeforeCrc(bytes);
    }

    static int lastAmpBeforeCrc(byte[] bytes) {
        for (int i = bytes.length - 6; i >= 6; i--) {
            if (bytes[i] == '&' && bytes[i + 1] == '&' && isHex(bytes, i + 2, 4)) {
                return i + 2;
            }
        }
        return -1;
    }

    private static boolean isHex(byte[] b, int from, int n) {
        for (int i = from; i < from + n; i++) {
            char c = (char) b[i];
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F')) {
                return false;
            }
        }
        return true;
    }

    static int indexOf(byte[] data, byte[] target, int from) {
        outer:
        for (int i = Math.max(0, from); i <= data.length - target.length; i++) {
            for (int j = 0; j < target.length; j++) {
                if (data[i + j] != target[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    static boolean validUtf8(byte[] data) {
        try {
            StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(data));
            return true;
        } catch (java.nio.charset.CharacterCodingException e) {
            return false;
        }
    }

    private static int gbkLength(String text) {
        try {
            return text.getBytes(Charset.forName("GBK")).length;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static String cipherCp(byte[] data) {
        int cp = indexOf(data, CP_START.getBytes(StandardCharsets.US_ASCII), 0);
        if (cp < 0) {
            return null;
        }
        int start = cp + CP_START.length();
        int end = Math.max(start, data.length - 2);
        return CP_START + HexFormat.of().withUpperCase().formatHex(data, start, end) + "&&";
    }

    /** 报文监视给的帧，访问密码打成了 ******（没有 dau:key 权限时）。 */
    static boolean maskedPassword(byte[] data) {
        return MASKED_PW.matcher(new String(data, StandardCharsets.ISO_8859_1)).find();
    }

    static String maskSecrets(String text) {
        return text.replaceAll("(?<![0-9A-Za-z])(NewSK|NewPW)=[^;,&]*", "$1=" + MASK);
    }

    static LocalDateTime parseQn(String qn) {
        if (qn == null || qn.length() != 17) {
            return null;
        }
        try {
            return LocalDateTime.parse(qn, QN_FORMAT);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    static LocalDateTime parseTime(String s) {
        if (s == null || s.length() != 14) {
            return null;
        }
        try {
            return LocalDateTime.parse(s, TIME_FORMAT);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String qnValue(String qn) {
        LocalDateTime t = parseQn(qn);
        return t == null ? null : SHOW_MS.format(t);
    }

    static String name(int version) {
        return switch (version) {
            case Hj212Packet.VERSION_2005 -> Hj212Versions.V2005;
            case Hj212Packet.VERSION_2017 -> Hj212Versions.V2017;
            case Hj212Packet.VERSION_2025 -> Hj212Versions.V2025;
            default -> version < 0 ? null : "unknown(" + version + ")";
        };
    }

    static String stName(String st, int version) {
        if (("51".equals(st) || "52".equals(st)) && version < Hj212Packet.VERSION_2025) {
            return Messages.getOrDefault("ai.frame.st2017." + st, st);
        }
        return Messages.getOrDefault("ai.frame.st." + st, null);
    }

    static String cnName(String cn) {
        return Messages.getOrDefault("ai.frame.cn." + cn, null);
    }

    private static String paramName(String field) {
        return Messages.getOrDefault("ai.frame.param." + field, null);
    }

    private static String msg(String key, Object... args) {
        Object[] a = java.util.Arrays.stream(args).map(x -> x instanceof Number ? x.toString() : x).toArray();
        return Messages.get("ai.frame." + key, a);
    }

    private static String yesNo(boolean b) {
        return Messages.get(b ? "ai.frame.yes" : "ai.frame.no");
    }

    private static String str(Integer i) {
        return i == null ? null : i.toString();
    }

    private static boolean isInt(String s) {
        return s != null && !s.isEmpty() && s.chars().allMatch(Character::isDigit) && s.length() < 9;
    }

    private static boolean isNumber(String s) {
        return number(s) != null;
    }

    private static Double number(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String fmt(double d) {
        return String.format(Locale.ROOT, "%.3f", d).replaceAll("\\.?0+$", "");
    }

    private static String hex4(int v) {
        return String.format("%04X", v);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
