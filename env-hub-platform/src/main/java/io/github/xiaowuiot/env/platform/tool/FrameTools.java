package io.github.xiaowuiot.env.platform.tool;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.Sm4;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 报文工具的组包、CRC、SM4（解析见 {@link FrameInspector}）。全部用协议库算，和接入层收发报文是同一套代码。
 * <p>
 * 密钥、密码只在这次计算里用：不打日志、不进审计、不留存；错误提示里也不带它们。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
public class FrameTools {

    /** 组包的输入。cp（字段 → 值）和 cpText（CP=&amp;&amp; 和 &amp;&amp; 之间的原文）二选一，cpText 优先。 */
    public record BuildForm(String version, String st, String cn, String mn, String pw, Integer flag, String qn,
                            Map<String, String> cp, String cpText, String key) {
    }

    /**
     * 组包结果。
     *
     * @param frame       整帧（带包尾 \r\n）。加密时 CP 里的密文用十六进制显示（和报文监视一样），实际发出的字节见 frameHex
     * @param length      数据段长度（UTF-8 字节，按明文）
     * @param crc         CRC（按明文）
     * @param dataSegment 明文数据段
     * @param encrypted   CP 用 SM4 加密了
     * @param frameHex    加密时整帧实际字节的十六进制，不加密为空
     * @param warnings    提示：超过标准的 1024 字节、CP 写法不规范等
     */
    public record BuildResult(String frame, int length, String crc, String dataSegment, boolean encrypted,
                              String frameHex, List<String> warnings) {
    }

    public record CrcResult(String crc, int length) {
    }

    /**
     * SM4 结果。
     *
     * @param result 加密：密文十六进制（整条报文时是 CP 换成十六进制的报文）；解密：明文文本（不是可读文本时为空）
     * @param hex    解密得到的明文的十六进制，加密时为空
     * @param hint   长度不是 16 的整数倍、解出来不是可读文本这类提示，没有为空
     */
    public record Sm4Result(String result, String hex, String hint) {
    }

    private static final Pattern KEY_TEXT = Pattern.compile("[\\x21-\\x7E]{16}");
    private static final Pattern KEY_HEX = Pattern.compile("[0-9A-Fa-f]{32}");
    private static final Pattern CN = Pattern.compile("\\d{4}");
    private static final Pattern ST = Pattern.compile("\\d{2}");
    private static final Pattern QN = Pattern.compile("\\d{1,20}");
    private static final Pattern HEX_INPUT = Pattern.compile("(?:0[xX])?[0-9A-Fa-f]{2}");
    private static final DateTimeFormatter QN_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final HexFormat HEX = HexFormat.of().withUpperCase();
    private static final int BLOCK = 16;

    private final FrameInspector inspector;
    private final Clock clock;
    private final ProtocolZone zone;

    public FrameTools(FrameInspector inspector, Clock clock, ProtocolZone zone) {
        this.inspector = inspector;
        this.clock = clock;
        this.zone = zone;
    }

    // ======================= 解析 =======================

    public FrameInspector.Result parse(String frame, String key) {
        return inspector.inspect(frame, key);
    }

    // ======================= 组包 =======================

    public BuildResult build(BuildForm f) {
        int versionBits = switch (f.version() == null ? "" : f.version().trim()) {
            case "2005" -> Hj212Packet.VERSION_2005;
            case "2017" -> Hj212Packet.VERSION_2017;
            case "2025" -> Hj212Packet.VERSION_2025;
            default -> throw bad("platform.tool.build.version");
        };
        String st = require(f.st(), "ST");
        String cn = require(f.cn(), "CN");
        if (!ST.matcher(st).matches()) {
            throw bad("platform.tool.build.st");
        }
        if (!CN.matcher(cn).matches()) {
            throw bad("platform.tool.build.cn");
        }
        String mn = f.mn() == null ? "" : f.mn().trim();
        String pw = f.pw() == null ? "" : f.pw().trim();
        headerValue(mn, "MN");
        headerValue(pw, "PW");
        String qn = f.qn() == null || f.qn().isBlank() ? QN_TIME.format(clock.instant().atZone(zone.zone()))
                : f.qn().trim();
        if (!QN.matcher(qn).matches()) {
            throw bad("platform.tool.build.qn");
        }
        int flag;
        if (f.flag() == null) {
            // 默认要求应答：2017 是 5，2025 是 9
            flag = versionBits << 2 | Hj212Packet.FLAG_NEED_ACK;
        } else {
            flag = f.flag();
            if (flag < 0 || flag > 0xFF) {
                throw bad("platform.tool.build.flag");
            }
            if (flag >> 2 != versionBits) {
                throw bad("platform.tool.build.flagVersion");
            }
        }
        String body = body(f);
        String data = "QN=" + qn + ";ST=" + st + ";CN=" + cn + ";PW=" + pw + ";MN=" + mn + ";Flag=" + flag
                + ";CP=&&" + body + "&&";
        int length = data.getBytes(StandardCharsets.UTF_8).length;
        if (length > 9999) {
            throw bad("platform.tool.build.tooLong");
        }
        List<String> warnings = new ArrayList<>();
        if (mn.length() != 24 && !(mn.isEmpty() && versionBits == Hj212Packet.VERSION_2025)
                && versionBits != Hj212Packet.VERSION_2005) {
            warnings.add(Messages.get("platform.tool.build.mnLength", mn.length()));
        }
        if (Hj212Format.exceedsStandard(data)) {
            warnings.add(Messages.get("platform.tool.build.overStandard", length));
        }
        try {
            Hj212Format.parse(data).getAnomalies().forEach(a -> warnings.add(
                    Messages.getOrDefault("platform.tool.anomaly." + a.type().name(), a.type().name())));
        } catch (IllegalArgumentException e) {
            warnings.add(Messages.get("platform.tool.msg.badData"));
        }
        String plainFrame = Hj212Format.frame(data);
        String crc = plainFrame.substring(plainFrame.length() - 6, plainFrame.length() - 2);
        if (f.key() == null || f.key().isBlank()) {
            return new BuildResult(plainFrame, length, crc, data, false, null, List.copyOf(warnings));
        }
        if (versionBits != Hj212Packet.VERSION_2025) {
            throw bad("platform.tool.build.keyNot2025");
        }
        byte[] bytes = Hj212Format.frameBytes(data, key(f.key()));
        int cpEnd = bytes.length - 2 - 4 - 2;
        int cpStart = 6 + data.substring(0, data.indexOf("CP=&&") + 5).getBytes(StandardCharsets.UTF_8).length;
        String shown = new String(bytes, 0, cpStart, StandardCharsets.UTF_8) + HEX.formatHex(bytes, cpStart, cpEnd)
                + new String(bytes, cpEnd, bytes.length - cpEnd, StandardCharsets.US_ASCII);
        return new BuildResult(shown, length, crc, data, true, HEX.formatHex(bytes), List.copyOf(warnings));
    }

    /** CP=&amp;&amp; 和 &amp;&amp; 之间的内容。 */
    private static String body(BuildForm f) {
        if (f.cpText() != null && !f.cpText().isEmpty()) {
            // 原样用（空格也保留，复现原文的不规范写法）；连 CP=&&…&& 一起贴进来的去掉外壳
            String t = f.cpText();
            if (t.startsWith("CP=&&") && t.endsWith("&&") && t.length() >= 7) {
                t = t.substring(5, t.length() - 2);
            }
            return t;
        }
        if (f.cp() == null || f.cp().isEmpty()) {
            return "";
        }
        // 普通参数在前、同一个因子的字段放一组，和协议库组包一致
        Hj212Packet p = new Hj212Packet();
        for (Map.Entry<String, String> e : f.cp().entrySet()) {
            String k = e.getKey() == null ? "" : e.getKey().trim();
            String v = e.getValue() == null ? "" : e.getValue().trim();
            if (k.isEmpty() || k.contains(";") || k.contains("=") || v.contains(";") || v.contains("&&")) {
                throw bad("platform.tool.build.cpItem");
            }
            int dash = k.indexOf('-');
            if (dash > 0) {
                p.putFactor(k.substring(0, dash), k.substring(dash + 1), v);
            } else {
                p.putParam(k, v);
            }
        }
        String data = Hj212Format.format(p.setCn("0000").setMn(""));
        return data.substring(data.indexOf("CP=&&") + 5, data.length() - 2);
    }

    // ======================= CRC =======================

    public CrcResult crc(String text) {
        if (text == null) {
            throw bad("platform.tool.crc.empty");
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return new CrcResult(FrameInspector.crc(bytes), bytes.length);
    }

    // ======================= SM4 =======================

    /**
     * SM4 加密，ECB、不填充。输入是整条报文（或数据段）时按 HJ 212 只加密 CP 里的内容；否则按文本（hex=true 时按十六进制）
     * 整段加密，长度不是 16 的整数倍时最后不足一组的部分保持原样（和 HJ 212 的做法一样），并给出提示。
     */
    public Sm4Result encrypt(String keyText, String plaintext, boolean hex) {
        byte[] key = key(keyText);
        if (plaintext == null || plaintext.isEmpty()) {
            throw bad("platform.tool.sm4.empty");
        }
        if (!hex && plaintext.contains("CP=&&")) {
            return encryptFrame(key, plaintext.strip());
        }
        byte[] in = hex ? hexBytes(plaintext) : plaintext.getBytes(StandardCharsets.UTF_8);
        int blocks = in.length / BLOCK * BLOCK;
        byte[] out = in.clone();
        if (blocks > 0) {
            System.arraycopy(Sm4.encryptEcb(key, Arrays.copyOf(in, blocks)), 0, out, 0, blocks);
        }
        String hint = blocks == in.length ? null
                : Messages.get("platform.tool.sm4.partial", in.length, blocks / BLOCK, in.length - blocks);
        return new Sm4Result(HEX.formatHex(out), null, hint);
    }

    private Sm4Result encryptFrame(byte[] key, String text) {
        boolean full = text.startsWith("##");
        String data = full ? stripFrame(text) : text;
        if (!data.endsWith("&&")) {
            throw bad("platform.tool.sm4.noCp");
        }
        byte[] plain = data.getBytes(StandardCharsets.UTF_8);
        byte[] cipher;
        try {
            cipher = Hj212Crypto.encrypt(plain, key);
        } catch (IllegalArgumentException e) {
            throw bad("platform.tool.sm4.noCp");
        }
        int cpStart = data.indexOf("CP=&&") + 5;
        int prefix = data.substring(0, cpStart).getBytes(StandardCharsets.UTF_8).length;
        int cpBytes = plain.length - 2 - prefix;
        String shown = new String(cipher, 0, prefix, StandardCharsets.UTF_8)
                + HEX.formatHex(cipher, prefix, plain.length - 2) + "&&";
        if (full) {
            shown = String.format("##%04d", plain.length) + shown + FrameInspector.crc(plain) + "\r\n";
        }
        String hint = Messages.get("platform.tool.sm4.frame", cpBytes, cpBytes / BLOCK, cpBytes % BLOCK);
        return new Sm4Result(shown, null, hint);
    }

    /**
     * SM4 解密。输入是十六进制（可以带空格、逗号、0x、花括号，也就是附录 A.2 印的写法），或者 CP 里是十六进制密文的整条报文。
     */
    public Sm4Result decrypt(String keyText, String ciphertext) {
        byte[] key = key(keyText);
        if (ciphertext == null || ciphertext.isBlank()) {
            throw bad("platform.tool.sm4.empty");
        }
        if (ciphertext.contains("CP=&&")) {
            return decryptFrame(key, ciphertext.strip());
        }
        byte[] in = hexBytes(ciphertext);
        int blocks = in.length / BLOCK * BLOCK;
        if (blocks == 0) {
            throw bad("platform.tool.sm4.tooShort");
        }
        byte[] out = in.clone();
        System.arraycopy(Sm4.decryptEcb(key, Arrays.copyOf(in, blocks)), 0, out, 0, blocks);
        List<String> hints = new ArrayList<>();
        if (blocks != in.length) {
            hints.add(Messages.get("platform.tool.sm4.partial", in.length, blocks / BLOCK, in.length - blocks));
        }
        boolean readable = FrameInspector.readable(out, 0);
        if (!readable) {
            hints.add(Messages.get("platform.tool.sm4.unreadable"));
        }
        return new Sm4Result(readable ? new String(out, StandardCharsets.UTF_8) : null, HEX.formatHex(out),
                hints.isEmpty() ? null : String.join(Messages.isChinese() ? "；" : "; ", hints));
    }

    private Sm4Result decryptFrame(byte[] key, String text) {
        boolean full = text.startsWith("##");
        String data = full ? stripFrame(text) : text;
        FrameInspector.Wire wire = FrameInspector.wire(data);
        if (!wire.encrypted() || wire.prefix() == null) {
            throw bad("platform.tool.sm4.notCipher");
        }
        byte[] plain = Hj212Crypto.decrypt(wire.bytes(), key);
        int prefix = wire.prefix().getBytes(StandardCharsets.UTF_8).length;
        if (!FrameInspector.readable(plain, prefix)) {
            return new Sm4Result(null, HEX.formatHex(plain), Messages.get("platform.tool.sm4.unreadable"));
        }
        String out = new String(plain, StandardCharsets.UTF_8);
        if (full) {
            out = String.format("##%04d", plain.length) + out + FrameInspector.crc(plain) + "\r\n";
        }
        return new Sm4Result(out, null, null);
    }

    /** 整帧 → 数据段：去掉 ##、长度、CRC、包尾。 */
    private static String stripFrame(String text) {
        String t = text.replace("\\r\\n", "").strip();
        if (t.length() < 10) {
            throw bad("platform.tool.sm4.noCp");
        }
        return t.substring(6, t.length() - 4);
    }

    // ======================= 工具 =======================

    /**
     * 密钥：16 个字符（报文里 NewSK 的写法，按 ASCII 取字节），或者 32 位十六进制（直接是 16 字节）。
     * 格式不对时报 400，提示里不带密钥本身。
     */
    static byte[] key(String text) {
        String t = text == null ? "" : text.strip();
        if (KEY_HEX.matcher(t).matches()) {
            return HexFormat.of().parseHex(t);
        }
        if (KEY_TEXT.matcher(t).matches()) {
            return t.getBytes(StandardCharsets.US_ASCII);
        }
        throw bad("platform.tool.key.invalid");
    }

    /** 十六进制输入：允许空格、逗号、换行、0x 前缀、花括号。 */
    static byte[] hexBytes(String text) {
        String t = text.replace("{", " ").replace("}", " ").replace(",", " ").strip();
        if (t.isEmpty()) {
            throw bad("platform.tool.sm4.badHex");
        }
        StringBuilder sb = new StringBuilder();
        for (String part : t.split("\\s+")) {
            if (part.startsWith("0x") || part.startsWith("0X")) {
                if (!HEX_INPUT.matcher(part).matches()) {
                    throw bad("platform.tool.sm4.badHex");
                }
                sb.append(part, 2, 4);
            } else {
                sb.append(part);
            }
        }
        String hex = sb.toString();
        if (hex.length() % 2 != 0 || !hex.chars().allMatch(c -> Character.digit(c, 16) >= 0)) {
            throw bad("platform.tool.sm4.badHex");
        }
        return HexFormat.of().parseHex(hex);
    }

    private static String require(String value, String name) {
        if (value == null || value.isBlank()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.tool.build.required", name);
        }
        return value.trim();
    }

    private static void headerValue(String value, String name) {
        if (value.contains(";") || value.contains(",") || value.contains("=") || value.contains("&")) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.tool.build.badChar", name);
        }
    }

    private static BizException bad(String key) {
        return BizException.i18n(CommonError.BAD_REQUEST, key);
    }
}
