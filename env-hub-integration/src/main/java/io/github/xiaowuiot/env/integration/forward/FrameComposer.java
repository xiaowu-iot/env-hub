package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.device.FrameMasks;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.DataType;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.Hj212Split;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 转发报文的组包，分两步：
 * <ol>
 *   <li>进队（{@link #rebuild}、{@link #raw}）：数据进来时按绑定的规则（上级 MN、ST、因子过滤和对照、目标版本）组好数据段明文，
 *   访问密码写成 {@value FrameMasks#MASKED_PW}，存进转发队列。队列里没有任何秘密</li>
 *   <li>发送（{@link #composeRebuild}、{@link #composeRaw}）：填上真实密码、新 QN、补发标记 RF，超长的分包，
 *   需要时用 SM4 加密 CP，算长度和 CRC（都按明文，协议库 {@link Hj212Format#frameBytes}）</li>
 * </ol>
 * 和 Netty、数据库无关，纯函数，单独可测。
 */
public final class FrameComposer {

    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final String MASKED = FrameMasks.MASKED_PW;
    private static final Pattern HEADER_PW = Pattern.compile("(^|[;,])PW=" + Pattern.quote(MASKED) + "(?=[;,])");

    private FrameComposer() {
    }

    /**
     * 重组规则：来自上级平台和绑定。
     *
     * @param targetVersion Flag 里的版本号（1 = 2017，2 = 2025）
     * @param st            上级系统编码，为空时不写
     * @param factorFilter  只转这些因子（换编码以后的），空集合表示全部
     * @param codeMap       因子编码对照（原编码 → 新编码），优先于 2005 对照表
     */
    public record Rules(int targetVersion, boolean waitAck, String upstreamMn, String st, Set<String> factorFilter,
                        Map<String, String> codeMap) {
        public Rules {
            factorFilter = factorFilter == null ? Set.of() : Set.copyOf(factorFilter);
            codeMap = codeMap == null ? Map.of() : Map.copyOf(codeMap);
        }
    }

    /**
     * 一条待进队的数据。
     *
     * @param segment         数据段明文，访问密码是 ******
     * @param deviceEncrypted 原样透传时设备发来的是密文
     */
    public record Draft(String cn, DataType type, Instant dataTime, String segment, boolean deviceEncrypted,
                        boolean refill) {
    }

    /**
     * 发送时的身份。
     *
     * @param version Flag 里的版本号；原样透传时不用（跟着报文自己的）
     * @param key     SM4 密钥：重组时是上级密钥，原样透传时是设备的当前密钥；不加密为空
     */
    public record Identity(String mn, String password, String st, int version, byte[] key) {
        @Override
        public String toString() {
            return "Identity[mn=" + mn + ", st=" + st + ", version=" + version + "]";
        }
    }

    /**
     * 组好的一帧。
     *
     * @param needAck 要等上级的 9014
     */
    public record Outgoing(String mn, String qn, String cn, byte[] bytes, boolean needAck) {
    }

    /** 组包失败（缺密码、缺密钥、报文坏了）：这一条记失败，不影响其他。 */
    public static final class ComposeException extends RuntimeException {
        public ComposeException(String message) {
            super(message, null, false, false);
        }
    }

    // ======================= 进队：重组 =======================

    /**
     * 数据事件 → 重组后的数据段。不转发的事件（数采仪事件以外、目标版本没有的命令、过滤后没有因子的监测数据）返回空列表。
     *
     * @param deviceSt 数采仪登记的系统编码，2005 设备换编码时按它选水表或气表
     */
    public static List<Draft> rebuild(HubEvent event, Rules rules, String deviceSt, ZoneId zone, Supplier<String> qn) {
        return switch (event) {
            case HubEvent.RtdReported r -> one(rebuild(Hj212Commands.REALTIME, r.dataTime(), r.values(), r.version(),
                    deviceSt, r.refill(), rules, zone, qn));
            case HubEvent.StatReported s -> one(rebuild(s.cn(), s.dataTime(), s.values(), s.version(), deviceSt,
                    s.refill() || s.fetched(), rules, zone, qn));
            case HubEvent.OtherDataReported o -> one(rebuild(o.cn(), o.dataTime(), o.values(), o.version(), deviceSt,
                    o.refill(), rules, zone, qn));
            case HubEvent.SiteInfoReported i -> siteInfo(i, rules, zone, qn);
            default -> List.of();
        };
    }

    /**
     * 一条数据 → 重组后的数据段。
     *
     * @param values 因子 → 字段 → 值；空编码下是 CP 里不属于因子的参数（如 RestartTime）
     * @return 不转发时为空
     */
    public static Draft rebuild(String cn, Instant dataTime, Map<String, Map<String, String>> values,
                                String deviceVersion, String deviceSt, boolean refill, Rules rules, ZoneId zone,
                                Supplier<String> qn) {
        DataType type = DataType.ofCn(cn);
        if (type == null || !VersionBridge.cnSupported(cn, rules.targetVersion())) {
            return null;
        }
        int from = VersionBridge.code(deviceVersion);
        Hj212Packet p = header(cn, rules, qn);
        p.putParam("DataTime", TIME.format(dataTime.atZone(zone)));
        boolean anyFactor = false;
        for (Map.Entry<String, Map<String, String>> e : values.entrySet()) {
            String code = e.getKey();
            if (code.isEmpty()) {
                e.getValue().forEach((k, v) -> {
                    if (!"DataTime".equals(k)) {
                        p.putParam(k, v);
                    }
                });
                continue;
            }
            String mapped = mapCode(code, from, deviceSt, rules);
            if (!rules.factorFilter().isEmpty() && !rules.factorFilter().contains(mapped)) {
                continue;
            }
            for (Map.Entry<String, String> f : e.getValue().entrySet()) {
                String field = f.getKey();
                if (!VersionBridge.keepField(field, rules.targetVersion())) {
                    continue;
                }
                String v = "Flag".equals(field) ? VersionBridge.flag(f.getValue(), from, rules.targetVersion())
                        : f.getValue();
                p.putFactor(mapped, field, v == null ? "" : v);
                anyFactor = true;
            }
        }
        if (!anyFactor && type != DataType.OTHER) {
            return null;
        }
        return new Draft(cn, type, dataTime, Hj212Format.format(p), false, refill);
    }

    /** 3020 现场机信息：按监测因子（PolId）一组一包；3019、3015 按因子字段照常组。 */
    private static List<Draft> siteInfo(HubEvent.SiteInfoReported i, Rules rules, ZoneId zone, Supplier<String> qn) {
        if (!Hj212Commands.GET_INFO.equals(i.cn())) {
            return one(rebuild(i.cn(), i.dataTime(), i.values(), i.version(), null, false, rules, zone, qn));
        }
        if (!VersionBridge.cnSupported(i.cn(), rules.targetVersion())) {
            return List.of();
        }
        List<Draft> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> e : i.values().entrySet()) {
            String pol = e.getKey();
            if (!pol.isEmpty() && !rules.factorFilter().isEmpty() && !rules.factorFilter().contains(
                    mapCode(pol, VersionBridge.code(i.version()), null, rules))) {
                continue;
            }
            Hj212Packet p = header(i.cn(), rules, qn);
            p.putParam("DataTime", TIME.format(i.dataTime().atZone(zone)));
            if (!pol.isEmpty()) {
                p.putParam("PolId", mapCode(pol, VersionBridge.code(i.version()), null, rules));
            }
            e.getValue().forEach((info, v) -> p.putFactor(info, "Info", v == null ? "" : v));
            out.add(new Draft(i.cn(), DataType.OTHER, i.dataTime(), Hj212Format.format(p), false, false));
        }
        return out;
    }

    private static Hj212Packet header(String cn, Rules rules, Supplier<String> qn) {
        return new Hj212Packet().setQn(qn.get()).setSt(rules.st()).setCn(cn).setPw(MASKED).setMn(rules.upstreamMn())
                .setFlag(flag(rules.targetVersion(), rules.waitAck()));
    }

    static String mapCode(String code, int deviceVersion, String deviceSt, Rules rules) {
        String m = rules.codeMap().get(code);
        return m != null ? m : VersionBridge.code2017(code, deviceVersion, deviceSt);
    }

    static int flag(int version, boolean needAck) {
        return (version << 2) | (needAck ? Hj212Packet.FLAG_NEED_ACK : 0);
    }

    private static List<Draft> one(Draft d) {
        return d == null ? List.of() : List.of(d);
    }

    // ======================= 进队：原样透传 =======================

    /**
     * 接入层的原始报文 → 原样透传的数据段。只要通过了密码校验的上行数据（不转应答、心跳、密钥这类和本平台之间的交互）。
     * 报文里的访问密码在事件里已经打码，发送时再填回。
     *
     * @return 不转发时为空
     */
    public static Draft raw(HubEvent.RawFrame f, ZoneId zone) {
        if (f.direction() != HubEvent.Direction.UP || !f.authenticated() || !f.crcOk()) {
            return null;
        }
        // 明文帧在事件里去掉了包尾的 \r\n，解密后重新组的帧带着
        String text = f.frame().trim();
        if (!text.startsWith("##") || text.length() < 12) {
            return null;
        }
        String data = text.substring(6, text.length() - 4);
        Hj212Packet p;
        try {
            p = Hj212Format.parse(data);
        } catch (IllegalArgumentException e) {
            return null;
        }
        DataType type = DataType.ofCn(p.getCn());
        if (type == null) {
            return null;
        }
        return new Draft(p.getCn(), type, dataTime(p.getParam("DataTime"), zone, f.occurredAt()), data, f.decrypted(),
                p.isRefill());
    }

    /** CP 里的 DataTime（协议时区）；没有或格式不对时用收到的时间。 */
    static Instant dataTime(String s, ZoneId zone, Instant fallback) {
        if (s == null || s.length() < 14) {
            return fallback;
        }
        try {
            return java.time.LocalDateTime.parse(s.substring(0, 14), TIME).atZone(zone).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            return fallback;
        }
    }

    // ======================= 发送 =======================

    /**
     * 重组的一条 → 发出去的帧（超过 1024 字节的分包，每包新 QN）。
     *
     * @param encrypt 目标要求加密（只对 2025 目标、6.4.4 规定要加密的命令生效）
     */
    public static List<Outgoing> composeRebuild(String segment, String upstreamMn, boolean refill, Identity id,
                                                boolean waitAck, boolean encrypt, Supplier<String> qn) {
        if (id.password() == null) {
            throw new ComposeException("missing-password");
        }
        Hj212Packet p = parse(segment);
        p.setQn(qn.get()).setPw(id.password()).setMn(upstreamMn != null ? upstreamMn : id.mn())
                .setFlag(flag(id.version(), waitAck)).setRefill(refill && id.version() >= Hj212Packet.VERSION_2025);
        if (id.st() != null) {
            p.setSt(id.st());
        }
        byte[] key = null;
        if (encrypt && Hj212Crypto.mustEncrypt(p.getCn(), Hj212Crypto.Direction.UPLINK, id.version())) {
            if (id.key() == null) {
                throw new ComposeException("missing-key");
            }
            key = id.key();
        }
        List<Hj212Packet> parts = Hj212Split.split(p, Hj212Split.SplitOptions.standard().qnSupplier(qn)
                .firstPartKeepsQn(true));
        List<Outgoing> out = new ArrayList<>(parts.size());
        for (Hj212Packet part : parts) {
            out.add(new Outgoing(part.getMn(), part.getQn(), part.getCn(),
                    Hj212Format.frameBytes(Hj212Format.format(part), key), waitAck));
        }
        return out;
    }

    /**
     * 原样透传的一条 → 发出去的帧。实时发送时除了填回访问密码一个字节不改（CRC 不变）；补发且报文是 2025 版时按 14 讲 /
     * 6.3.3 换新 QN、加 RF=1（其余字段和顺序不变）。设备发来的是密文的，用设备的当前密钥重新加密。
     *
     * @param device 设备自己的身份（MN、密码、当前密钥）
     */
    public static List<Outgoing> composeRaw(String segment, boolean deviceEncrypted, boolean refill, Identity device,
                                            boolean waitAck, Supplier<String> qn) {
        Hj212Packet head = parse(segment);
        String data = segment;
        if (data.contains("PW=" + MASKED)) {
            if (device.password() == null) {
                throw new ComposeException("missing-device-password");
            }
            data = restorePassword(data, device.password());
        }
        String sendQn = head.getQn();
        if (refill && head.version() >= Hj212Packet.VERSION_2025 && !head.isRefill()) {
            Hj212Packet p = parse(data);
            sendQn = qn.get();
            p.setQn(sendQn).setRefill(true);
            data = Hj212Format.format(p, Hj212Format.FormatStyle.ORDERED);
        }
        byte[] key = null;
        if (deviceEncrypted) {
            if (device.key() == null) {
                throw new ComposeException("missing-device-key");
            }
            key = device.key();
        }
        return List.of(new Outgoing(head.getMn(), sendQn, head.getCn(), Hj212Format.frameBytes(data, key),
                waitAck && head.needAck()));
    }

    /** 数据段里打码的访问密码换回真实的（只换 CP 之前包头里的那个）。 */
    static String restorePassword(String data, String password) {
        int cp = data.indexOf("CP=&&");
        String head = cp < 0 ? data : data.substring(0, cp);
        Matcher m = HEADER_PW.matcher(head);
        if (!m.find()) {
            return data;
        }
        String replaced = head.substring(0, m.start()) + m.group(1) + "PW=" + password + head.substring(m.end());
        return cp < 0 ? replaced : replaced + data.substring(cp);
    }

    private static Hj212Packet parse(String segment) {
        try {
            return Hj212Format.parse(segment);
        } catch (IllegalArgumentException e) {
            throw new ComposeException("bad-frame");
        }
    }
}
