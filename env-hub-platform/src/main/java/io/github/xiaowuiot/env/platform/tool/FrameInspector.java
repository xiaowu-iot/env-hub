package io.github.xiaowuiot.env.platform.tool;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.protocol.codec.util.Checksums;
import io.github.xiaowuiot.protocol.hj212.Hj212Anomaly;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Factors;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.Hj212Versions;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 报文解析（报文工具的「解析」页签，报文解读也可以直接用）：一条报文拆成逐段的原文、解释和校验结论。
 * <p>
 * 宽进：前后空白、缺包尾、粘贴时带进来的字面 {@code \r\n}、只给了数据段，都照样解析，问题记成警告；
 * 长度、CRC 不对、数据段拆不开记成错误，能解释的部分照样给出。全部靠协议库：解析、CRC、版本判断、命令表、
 * 因子字典、解密。
 * <p>
 * 2025 版的密文：CP 内容可以是十六进制（报文监视里显示的样子），也可以是附录 A.2 印的 {0xE4,0x3E,...} 写法；
 * 给了密钥就解密后再校验 CRC、拆字段，没给只能核对长度。密钥只在这次计算里用，不记日志、不留存。
 * <p>
 * 无状态、线程安全。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public final class FrameInspector {

    public enum Level {
        OK, WARN, ERROR
    }

    /**
     * 解析结果。
     *
     * @param ok        没有错误级的问题（长度、CRC 都对，数据段拆得开）
     * @param version   协议版本：2005 / 2017 / 2025，Flag 里是更新的版本号时为 unknown(n)；数据段拆不开时为空
     * @param encrypted CP 是密文
     * @param decrypted 用密钥解开后的整帧明文（带包尾），没有解密为空
     * @param errors    错误级的问题（文案已按当前语言）
     * @param warnings  警告级的问题：宽进收下的不规范写法、缺包尾、需要密钥才能核对等
     */
    public record Result(boolean ok, String version, Length length, Crc crc, boolean encrypted, String decrypted,
                         List<Segment> segments, List<Field> fields, List<String> errors, List<String> warnings) {
    }

    /** 长度：报文里声明的（不是 4 位数字时为空）和实际数据段的 UTF-8 字节数。 */
    public record Length(Integer declared, int actual) {
    }

    /**
     * CRC：报文里写的、按数据段算出的（4 位大写十六进制）。密文没给密钥时算不了，actual、ok 为空。
     */
    public record Crc(String declared, String actual, Boolean ok) {
    }

    /**
     * 逐段解析的一行。
     *
     * @param key   段的代号：head、len、QN、ST、CN、PW、MN、Flag、PNUM、PNO、RF、CP、crc、tail
     * @param name  段名（按当前语言）
     * @param raw   报文里的原文
     * @param value 解释出来的值（时间、名称、二进制位……），没有为空
     * @param note  说明
     * @param level 校验结论
     */
    public record Segment(String key, String name, String raw, String value, String note, Level level) {
    }

    /**
     * 一个字段。
     *
     * @param group   header 包头、cp CP 里的普通参数、factor 监测因子（w01018-Rtd 这类）
     * @param meaning 含义（按当前语言），认不出的为空
     */
    public record Field(String group, String key, String value, String meaning) {
    }

    /** 粘贴时常见的字面转义写法 */
    private static final Pattern LITERAL_CRLF = Pattern.compile("\\\\r\\\\n|\\\\n|\\\\r");
    private static final Pattern DIGITS4 = Pattern.compile("\\d{4}");
    private static final Pattern HEX4 = Pattern.compile("[0-9A-Fa-f]{4}");
    private static final Pattern HEX_BODY = Pattern.compile("(?:[0-9A-Fa-f]{2})+");
    /** 附录 A.2 印密文的写法：{0xE4,0x3E,...} */
    private static final Pattern BRACE = Pattern.compile("\\{((?:\\s*0[xX][0-9A-Fa-f]{2}\\s*,?)+)\\s*}");
    private static final Pattern BRACE_BYTE = Pattern.compile("0[xX]([0-9A-Fa-f]{2})");
    private static final Pattern QN = Pattern.compile("\\d{17}");
    private static final Pattern TIME14 = Pattern.compile("\\d{14}(\\d{3})?");
    private static final Set<String> TIME_PARAMS = Set.of("DataTime", "BeginTime", "EndTime", "SystemTime",
            "RestartTime", "SKCreateTime", "CompleteTime");
    private static final Pattern FLAG_FIELD = Pattern.compile("(^|[;,])\\s*Flag=");
    private static final String CP_START = "CP=&&";
    private static final HexFormat HEX = HexFormat.of().withUpperCase();

    // ======================= 入口 =======================

    /**
     * 解析一条报文。
     *
     * @param input   整帧（## 开头），或者只有数据段（QN=… 到 CP=&amp;&amp;…&amp;&amp;）
     * @param keyText 密钥：16 个字符，或 32 位十六进制；没有为空
     */
    public Result inspect(String input, String keyText) {
        Collector c = new Collector();
        if (input == null || input.isBlank()) {
            c.error(Messages.get("platform.tool.msg.empty"));
            return c.result(null, null, null, false, null);
        }
        String text = LITERAL_CRLF.matcher(input).replaceAll(m -> m.group().equals("\\r\\n") ? "\r\n"
                : m.group().equals("\\n") ? "\n" : "\r");
        String lead = text.stripLeading();
        if (lead.length() != text.length()) {
            c.warn(Messages.get("platform.tool.msg.leadingSpace"));
        }
        String tail = lead.endsWith("\r\n") ? "\r\n" : lead.endsWith("\n") ? "\n" : lead.endsWith("\r") ? "\r" : "";
        String body = lead.substring(0, lead.length() - tail.length());
        String stripped = body.stripTrailing();
        boolean trailingSpace = stripped.length() != body.length();
        if (stripped.indexOf('\r') >= 0 || stripped.indexOf('\n') >= 0) {
            // 复制时折行带进来的换行：去掉再解析
            stripped = stripped.replace("\r", "").replace("\n", "");
            c.warn(Messages.get("platform.tool.msg.innerBreak"));
        }
        byte[] key = keyText == null || keyText.isBlank() ? null : FrameTools.key(keyText);
        if (!stripped.startsWith("##")) {
            if (stripped.contains(CP_START) && stripped.endsWith("&&")) {
                // 只给了数据段：照样算长度、CRC
                c.warn(Messages.get("platform.tool.msg.dataOnly"));
                return dataOnly(c, stripped, key);
            }
            c.error(Messages.get("platform.tool.msg.noHeader"));
            return c.result(null, null, null, false, null);
        }
        if (stripped.length() < 6 + 4) {
            c.error(Messages.get("platform.tool.msg.tooShort"));
            return c.result(null, null, null, false, null);
        }
        String lenText = stripped.substring(2, 6);
        Integer declared = DIGITS4.matcher(lenText).matches() ? Integer.parseInt(lenText) : null;
        String crcText = stripped.substring(stripped.length() - 4);
        String data = stripped.substring(6, stripped.length() - 4);
        if (!HEX4.matcher(crcText).matches()) {
            c.error(Messages.get("platform.tool.msg.crcNotHex", crcText));
        }
        Wire wire = wire(data);
        Decoded d = decode(c, wire, key);
        int actual = wire.bytes().length;

        c.segment("head", "##", null, Messages.get("platform.tool.note.head"), Level.OK);
        boolean lenOk = declared != null && declared == actual;
        if (declared == null) {
            c.error(Messages.get("platform.tool.msg.lenNotDigits", lenText));
        } else if (!lenOk) {
            c.error(Messages.get("platform.tool.msg.lenMismatch", declared, actual));
        }
        c.segment("len", lenText, String.valueOf(actual), Messages.get("platform.tool.note.len",
                lenText, actual) + (wire.encrypted()
                ? Messages.get("platform.tool.note.lenCipher") : ""), lenOk ? Level.OK : Level.ERROR);

        String actualCrc = d.plain() == null ? null : crc(d.plain());
        Boolean crcOk = actualCrc == null ? null : actualCrc.equalsIgnoreCase(crcText);
        Hj212Packet p = parse(c, d, wire);
        headerSegments(c, p, wire.prefix());
        cpSegment(c, p, wire, d);
        crcSegment(c, crcText, actualCrc, crcOk);
        tailSegment(c, tail, trailingSpace);
        String decrypted = d.decrypted() && d.plain() != null
                ? "##" + lenText + new String(d.plain(), StandardCharsets.UTF_8) + crcText + "\r\n" : null;
        return c.result(p, new Length(declared, actual), new Crc(crcText, actualCrc, crcOk), wire.encrypted(),
                decrypted);
    }

    /** 只有数据段：长度、CRC 按它算出来（没有声明值可比）。 */
    private Result dataOnly(Collector c, String data, byte[] key) {
        Wire wire = wire(data);
        Decoded d = decode(c, wire, key);
        int actual = wire.bytes().length;
        c.segment("len", "", String.valueOf(actual), Messages.get("platform.tool.note.lenOnly", actual), Level.OK);
        String actualCrc = d.plain() == null ? null : crc(d.plain());
        Hj212Packet p = parse(c, d, wire);
        headerSegments(c, p, wire.prefix());
        cpSegment(c, p, wire, d);
        if (actualCrc != null) {
            c.segment("crc", "", actualCrc, Messages.get("platform.tool.note.crcOnly", actualCrc), Level.OK);
        }
        String decrypted = d.decrypted() && d.plain() != null
                ? Hj212Format.frame(new String(d.plain(), StandardCharsets.UTF_8)) : null;
        return c.result(p, new Length(null, actual), new Crc(null, actualCrc, null), wire.encrypted(), decrypted);
    }

    // ======================= 密文 =======================

    /**
     * 链路上的数据段字节。CP 内容是十六进制或 {0x..} 写法时还原成密文字节。
     *
     * @param prefix CP 内容之前（含 CP=&amp;&amp;）
     */
    record Wire(byte[] bytes, boolean encrypted, String prefix) {
    }

    /** 数据段文本 → 链路上的字节，认出密文的几种写法。 */
    static Wire wire(String data) {
        int cp = data.indexOf(CP_START);
        if (cp >= 0 && data.endsWith("&&") && data.length() >= cp + CP_START.length() + 2) {
            String prefix = data.substring(0, cp + CP_START.length());
            String inner = data.substring(cp + CP_START.length(), data.length() - 2);
            Matcher brace = BRACE.matcher(inner);
            if (brace.find() && brace.start() == 0) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                out.writeBytes(prefix.getBytes(StandardCharsets.UTF_8));
                Matcher b = BRACE_BYTE.matcher(brace.group(1));
                while (b.find()) {
                    out.write(Integer.parseInt(b.group(1), 16));
                }
                out.writeBytes(inner.substring(brace.end()).getBytes(StandardCharsets.UTF_8));
                out.writeBytes("&&".getBytes(StandardCharsets.US_ASCII));
                return new Wire(out.toByteArray(), true, prefix);
            }
            // 明文的 CP 每一项都有等号，整段只有十六进制的只能是密文（报文监视里的显示方式）
            if (inner.length() >= 32 && HEX_BODY.matcher(inner).matches()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                out.writeBytes(prefix.getBytes(StandardCharsets.UTF_8));
                out.writeBytes(HexFormat.of().parseHex(inner));
                out.writeBytes("&&".getBytes(StandardCharsets.US_ASCII));
                return new Wire(out.toByteArray(), true, prefix);
            }
        }
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        return new Wire(bytes, Hj212Crypto.looksLikeCiphertext(bytes), cp >= 0 ? data.substring(0, cp + 5) : null);
    }

    /**
     * @param plain     明文数据段字节；密文没给密钥（或解不开）时为空
     * @param decrypted 是解密得到的
     */
    private record Decoded(byte[] plain, boolean decrypted) {
    }

    private Decoded decode(Collector c, Wire wire, byte[] key) {
        if (!wire.encrypted()) {
            if (key != null) {
                c.warn(Messages.get("platform.tool.msg.keyUnused"));
            }
            return new Decoded(wire.bytes(), false);
        }
        if (key == null) {
            c.warn(Messages.get("platform.tool.msg.needKey"));
            return new Decoded(null, false);
        }
        byte[] plain;
        try {
            plain = Hj212Crypto.decrypt(wire.bytes(), key);
        } catch (IllegalArgumentException e) {
            c.error(Messages.get("platform.tool.msg.cipherBroken"));
            return new Decoded(null, false);
        }
        if (!readable(plain, wire.prefix() == null ? 0 : wire.prefix().getBytes(StandardCharsets.UTF_8).length)) {
            c.error(Messages.get("platform.tool.msg.wrongKey"));
            return new Decoded(null, false);
        }
        return new Decoded(plain, true);
    }

    /** 解出来的 CP 是不是可读文本：合法 UTF-8、没有控制字符。错密钥解出来的是乱码。 */
    static boolean readable(byte[] data, int from) {
        String s;
        try {
            s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, from, data.length - from)).toString();
        } catch (CharacterCodingException e) {
            return false;
        }
        return s.chars().noneMatch(ch -> ch < 0x20 || ch == 0x7F);
    }

    static String crc(byte[] data) {
        return String.format("%04X", Checksums.crc16Hj212(data));
    }

    // ======================= 数据段 =======================

    private Hj212Packet parse(Collector c, Decoded d, Wire wire) {
        if (d.plain() == null) {
            // 密文没解开：只拆 CP 前面的明文包头
            try {
                return Hj212Format.parseHeader(wire.bytes());
            } catch (IllegalArgumentException e) {
                c.error(Messages.get("platform.tool.msg.badData"));
                return null;
            }
        }
        String data = new String(d.plain(), StandardCharsets.UTF_8);
        try {
            Hj212Packet p = Hj212Format.parse(data);
            for (Hj212Anomaly a : p.getAnomalies()) {
                c.warn(anomaly(a));
            }
            return p;
        } catch (IllegalArgumentException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            c.error(Messages.get(msg.contains("CP=&&") ? "platform.tool.msg.noCp"
                    : msg.contains("CN") ? "platform.tool.msg.noCnMn" : "platform.tool.msg.badData"));
            return null;
        }
    }

    private static String anomaly(Hj212Anomaly a) {
        String text = Messages.getOrDefault("platform.tool.anomaly." + a.type().name(), a.type().name());
        return a.detail() == null || a.detail().isEmpty() ? text
                : text + (Messages.isChinese() ? "：" : ": ") + a.detail();
    }

    /**
     * @param head 数据段里 CP 之前的部分（看有没有写 Flag：2005 版的报文可以不带）
     */
    private void headerSegments(Collector c, Hj212Packet p, String head) {
        if (p == null) {
            return;
        }
        int version = Hj212Versions.detectVersion(p);
        if (p.getQn() != null) {
            boolean ok = QN.matcher(p.getQn()).matches();
            c.segment("QN", p.getQn(), ok ? time(p.getQn()) : null,
                    Messages.get(ok ? "platform.tool.note.qn" : "platform.tool.note.qnBad"), ok ? Level.OK : Level.WARN);
            c.field("header", "QN", p.getQn(), seg("QN"));
        }
        if (p.getSt() != null) {
            String name = Messages.getOrDefault("platform.tool.st." + p.getSt(), null);
            c.segment("ST", p.getSt(), name, name == null ? Messages.get("platform.tool.note.stUnknown") : null,
                    name == null ? Level.WARN : Level.OK);
            c.field("header", "ST", p.getSt(), name);
        }
        String cn = p.getCn();
        Hj212Commands.Spec spec = Hj212Commands.spec(cn, version);
        String cnName = Messages.getOrDefault("platform.tool.cn." + cn, null);
        Hj212Commands.Kind kind = spec == null ? null : kind(spec, p);
        String cnNote = spec == null ? Messages.get("platform.tool.note.cnUnknown", versionName(version))
                : Messages.get("platform.tool.note.cn", Messages.get("platform.tool.kind." + kind.name()),
                reply(p, kind));
        c.segment("CN", cn, cnName, cnNote, spec == null ? Level.WARN : Level.OK);
        c.field("header", "CN", cn, cnName);
        if (p.getPw() != null) {
            c.segment("PW", p.getPw(), null, Messages.get("platform.tool.note.pw"), Level.OK);
            c.field("header", "PW", p.getPw(), seg("PW"));
        }
        String mn = p.getMn();
        int n = mn.length();
        boolean mnOk = n == 24 || n == 14 || n == 0 && version >= Hj212Packet.VERSION_2025;
        c.segment("MN", mn, null, n == 0 ? Messages.get("platform.tool.note.mnEmpty")
                : Messages.get("platform.tool.note.mn", n), mnOk ? Level.OK : Level.WARN);
        c.field("header", "MN", mn, seg("MN"));
        if (head != null && FLAG_FIELD.matcher(head).find()) {
            flagSegment(c, p, version);
        }
        if (p.getPnum() != null) {
            c.segment("PNUM", String.valueOf(p.getPnum()), null, Messages.get("platform.tool.note.pnum", p.getPnum()),
                    Level.OK);
            c.field("header", "PNUM", String.valueOf(p.getPnum()), seg("PNUM"));
        }
        if (p.getPno() != null) {
            boolean ok = p.getPnum() == null || p.getPno() >= 1 && p.getPno() <= p.getPnum();
            c.segment("PNO", String.valueOf(p.getPno()), null, Messages.get("platform.tool.note.pno", p.getPno()),
                    ok ? Level.OK : Level.WARN);
            c.field("header", "PNO", String.valueOf(p.getPno()), seg("PNO"));
        }
        if (p.getRfRaw() != null) {
            c.segment("RF", p.getRfRaw(), null, Messages.get(p.isRefill() ? "platform.tool.note.rf"
                    : "platform.tool.note.rfBad"), p.isRefill() ? Level.OK : Level.WARN);
            c.field("header", "RF", p.getRfRaw(), seg("RF"));
        }
    }

    /** Flag：版本位、分包位、应答位。 */
    private void flagSegment(Collector c, Hj212Packet p, int version) {
        int flag = p.getFlag();
        String bits = String.format("%8s", Integer.toBinaryString(flag & 0xFF)).replace(' ', '0');
        boolean flagOk = p.version() <= Hj212Packet.VERSION_2025 && flag >= 0 && flag <= 0xFF;
        String flagNote = Messages.get("platform.tool.note.flag", bits.substring(0, 6), versionName(version),
                Messages.get(p.isSplit() ? "platform.tool.note.flagSplit" : "platform.tool.note.flagNoSplit"),
                Messages.get(p.needAck() ? "platform.tool.note.flagAck" : "platform.tool.note.flagNoAck"));
        Level flagLevel = flagOk ? Level.OK : Level.WARN;
        if (p.isSplit() && p.getPnum() == null) {
            flagNote += Messages.get("platform.tool.note.flagSplitMissing");
            flagLevel = Level.WARN;
        }
        c.segment("Flag", String.valueOf(flag), bits, flagNote, flagLevel);
        c.field("header", "Flag", String.valueOf(flag), seg("Flag"));
    }

    /**
     * 两个方向都有的命令（2011 取 / 上传这类），看 CP 里带的是什么判断这一条是请求还是上传：
     * 只有 PolId、InfoId、BeginTime、EndTime（或者空）的是请求，带了数据、时间、参数值的是上传。
     * 1014 带 NewSK 的是平台下发新密钥。
     */
    static Hj212Commands.Kind kind(Hj212Commands.Spec spec, Hj212Packet p) {
        if (spec.direction != Hj212Commands.Direction.BOTH) {
            return spec.kind();
        }
        if (Hj212Commands.SECRET_KEY.equals(spec.cn)) {
            return p.getParam("NewSK") != null ? spec.downKind : spec.upKind;
        }
        Set<String> requestOnly = Set.of("PolId", "InfoId", "BeginTime", "EndTime");
        boolean upload = !p.getFactors().isEmpty()
                || p.getParams().keySet().stream().anyMatch(k -> !requestOnly.contains(k));
        return upload ? spec.upKind : spec.downKind;
    }

    /** 收到这一条该回什么。 */
    private static String reply(Hj212Packet p, Hj212Commands.Kind kind) {
        if (!p.needAck()) {
            return Messages.get("platform.tool.reply.none");
        }
        if (kind == Hj212Commands.Kind.REQUEST) {
            return Messages.get("platform.tool.reply.request");
        }
        String ack = Hj212Commands.ackFor(p);
        if (ack != null) {
            return Messages.get("platform.tool.reply.ack", ack, Messages.get("platform.tool.cn." + ack));
        }
        return Messages.get(kind == Hj212Commands.Kind.INTERACTION ? "platform.tool.reply.interaction"
                : "platform.tool.reply.none");
    }

    private void cpSegment(Collector c, Hj212Packet p, Wire wire, Decoded d) {
        String raw;
        if (d.plain() != null) {
            String data = new String(d.plain(), StandardCharsets.UTF_8);
            int cp = data.indexOf(CP_START);
            raw = cp < 0 ? "" : data.substring(cp);
        } else if (wire.prefix() != null) {
            // 密文没解开：密文段用十六进制显示
            int from = wire.prefix().getBytes(StandardCharsets.UTF_8).length;
            raw = CP_START + HEX.formatHex(wire.bytes(), from, wire.bytes().length - 2) + "&&";
        } else {
            raw = "";
        }
        if (p == null) {
            c.segment("CP", raw, null, null, d.plain() == null && wire.encrypted() ? Level.WARN : Level.ERROR);
            return;
        }
        if (d.plain() == null) {
            c.segment("CP", raw, null, Messages.get("platform.tool.note.cpCipher"), Level.WARN);
            return;
        }
        int version = Hj212Versions.detectVersion(p);
        int count = 0;
        for (Hj212Packet.Item it : p.getItems()) {
            count++;
            if (it.isFactor()) {
                c.field("factor", it.key(), it.value(), factorMeaning(it, version, p.getSt()));
            } else {
                c.field("cp", it.key(), it.value(), paramMeaning(it.field(), it.value()));
            }
        }
        String note = count == 0 ? Messages.get("platform.tool.note.cpEmpty")
                : Messages.get("platform.tool.note.cp", count) + (d.decrypted()
                ? Messages.get("platform.tool.note.cpDecrypted") : "");
        boolean anomalies = !p.getAnomalies().isEmpty();
        c.segment("CP", raw, String.valueOf(count), note, anomalies ? Level.WARN : Level.OK);
    }

    private void crcSegment(Collector c, String declared, String actual, Boolean ok) {
        if (actual == null) {
            c.segment("crc", declared, null, Messages.get("platform.tool.note.crcCipher"), Level.WARN);
            return;
        }
        if (!ok) {
            c.error(Messages.get("platform.tool.msg.crcMismatch", declared, actual));
        } else if (!declared.equals(actual)) {
            c.warn(anomaly(new Hj212Anomaly(Hj212Anomaly.Type.LOWERCASE_CRC, -1, null)));
        }
        c.segment("crc", declared, actual, Messages.get("platform.tool.note.crc", actual),
                ok ? (declared.equals(actual) ? Level.OK : Level.WARN) : Level.ERROR);
    }

    private void tailSegment(Collector c, String tail, boolean trailingSpace) {
        if ("\r\n".equals(tail) && !trailingSpace) {
            c.segment("tail", "\\r\\n", null, Messages.get("platform.tool.note.tailOk"), Level.OK);
            return;
        }
        String raw = "\r\n".equals(tail) ? "\\r\\n" : "\n".equals(tail) ? "\\n" : "\r".equals(tail) ? "\\r" : "";
        String note = Messages.get(tail.isEmpty() ? "platform.tool.note.tailMissing" : "platform.tool.note.tailBad");
        c.warn(note);
        c.segment("tail", raw, null, note, Level.WARN);
    }

    // ======================= 含义 =======================

    private static String factorMeaning(Hj212Packet.Item it, int version, String st) {
        String code = it.code();
        Hj212Factors.Factor f = Hj212Factors.get(code, version);
        String name = f == null ? code : Messages.isChinese() || f.nameEn == null || f.nameEn.isEmpty()
                ? f.name : f.nameEn;
        String field = Messages.getOrDefault("platform.tool.field." + it.field(), it.field());
        String extra = "";
        if ("Flag".equals(it.field())) {
            extra = " " + flagName(it.value(), version);
        } else if (f != null && f.unit != null && !f.unit.isEmpty() && !"—".equals(f.unit)
                && (it.field().endsWith("Rtd") || it.field().endsWith("Min") || it.field().endsWith("Avg")
                || it.field().endsWith("Max"))) {
            if (Messages.isChinese()) {
                extra = "（" + f.unit + "）";
            } else if (f.unit.chars().allMatch(ch -> ch < 0x80)) {
                extra = " (" + f.unit + ")";
            }
        }
        return name + " · " + field + extra;
    }

    private static String flagName(String flag, int version) {
        String table = version >= Hj212Packet.VERSION_2025 ? "flag2025" : "flag2017";
        return Messages.getOrDefault("platform.tool." + table + "." + flag,
                Messages.get("platform.tool.msg.flagUnknown", flag));
    }

    private static String paramMeaning(String key, String value) {
        String name = Messages.getOrDefault("platform.tool.param." + key, null);
        if (name == null) {
            return null;
        }
        if (TIME_PARAMS.contains(key) && TIME14.matcher(value).matches()) {
            return name + " " + time(value);
        }
        if (("QnRtn".equals(key) || "ExeRtn".equals(key)) && value.matches("\\d{1,3}")) {
            String rtn = Messages.getOrDefault("platform.cmd." + ("QnRtn".equals(key) ? "qnRtn." : "exeRtn.") + value,
                    null);
            return rtn == null ? name : name + " " + rtn;
        }
        return name;
    }

    private static String seg(String key) {
        return Messages.get("platform.tool.seg." + key);
    }

    static String versionName(int version) {
        return switch (version) {
            case Hj212Packet.VERSION_2005 -> Messages.get("platform.tool.version.2005");
            case Hj212Packet.VERSION_2017 -> Messages.get("platform.tool.version.2017");
            case Hj212Packet.VERSION_2025 -> Messages.get("platform.tool.version.2025");
            default -> Messages.get("platform.tool.version.unknown") + " " + version;
        };
    }

    /** yyyyMMddHHmmss[SSS] → yyyy-MM-dd HH:mm:ss[.SSS] */
    static String time(String s) {
        String out = s.substring(0, 4) + "-" + s.substring(4, 6) + "-" + s.substring(6, 8) + " " + s.substring(8, 10)
                + ":" + s.substring(10, 12) + ":" + s.substring(12, 14);
        return s.length() > 14 ? out + "." + s.substring(14) : out;
    }

    // ======================= 收集 =======================

    private static final class Collector {
        final List<Segment> segments = new ArrayList<>();
        final List<Field> fields = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();

        void segment(String key, String raw, String value, String note, Level level) {
            segments.add(new Segment(key, Messages.get("platform.tool.seg." + key), raw, value, note, level));
        }

        void field(String group, String key, String value, String meaning) {
            fields.add(new Field(group, key, value, meaning));
        }

        void error(String message) {
            errors.add(message);
        }

        void warn(String message) {
            if (!warnings.contains(message)) {
                warnings.add(message);
            }
        }

        Result result(Hj212Packet p, Length length, Crc crc, boolean encrypted, String decrypted) {
            String version = p == null ? null : Hj212Versions.detect(p).toLowerCase(Locale.ROOT);
            return new Result(errors.isEmpty(), version, length, crc, encrypted, decrypted, List.copyOf(segments),
                    List.copyOf(fields), List.copyOf(errors), List.copyOf(warnings));
        }
    }
}
