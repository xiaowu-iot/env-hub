package io.github.xiaowuiot.env.platform.command;

import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.device.SessionRegistry;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.command.CommandCatalog.Command;
import io.github.xiaowuiot.env.platform.command.CommandCatalog.Field;
import io.github.xiaowuiot.env.platform.command.CommandCatalog.FieldType;
import io.github.xiaowuiot.env.platform.ledger.Dau;
import io.github.xiaowuiot.env.platform.ledger.DauRepository;
import io.github.xiaowuiot.env.platform.ledger.DauService;
import io.github.xiaowuiot.env.platform.ledger.Factor;
import io.github.xiaowuiot.env.platform.ledger.FactorRepository;
import io.github.xiaowuiot.env.platform.ledger.Instrument;
import io.github.xiaowuiot.env.platform.ledger.InstrumentRepository;
import io.github.xiaowuiot.env.platform.ledger.LedgerSupport;
import io.github.xiaowuiot.env.platform.ledger.SiteFactor;
import io.github.xiaowuiot.env.platform.ledger.SiteFactorRepository;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import io.github.xiaowuiot.protocol.hj212.Hj212Factors;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * 命令中心：按数采仪的协议版本给出可用命令和表单定义（{@link CommandCatalog}），校验参数后交给命令网关下发。
 * <ul>
 *   <li>时间参数接口收 ISO-8601（带时区），组包时按协议时区（北京时间）写成 {@code yyyyMMddHHmmss}</li>
 *   <li>仪表（PolId）的选项取这台数采仪所在站点的因子和挂在它下面的监测设备；信息编码（InfoId）按版本取附录 B
 *   表 B.10，提取（3020）列日志、状态、参数，设置（3021）只列参数</li>
 *   <li>目录外的参数一律拒绝，免得夹带新密码、新密钥</li>
 * </ul>
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class CommandCenterService {

    private static final DateTimeFormatter PROTOCOL_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final DauRepository daus;
    private final SiteFactorRepository siteFactors;
    private final InstrumentRepository instruments;
    private final FactorRepository factors;
    private final LedgerSupport support;
    private final ObjectProvider<CommandGateway> gateway;
    private final ObjectProvider<SessionRegistry> sessions;
    private final ProtocolZone zone;
    private final Clock clock;

    /**
     * @param version 这台数采仪的协议版本（在线时取当前连接的，否则取识别到的或登记的），不知道为空
     */
    public record CatalogView(String version, boolean online, List<CommandItem> commands) {
    }

    /**
     * @param available         这台数采仪能不能发（版本不支持的不能发，unavailableReason 说明）
     * @param dedicated         要走专门流程（dedicatedHint 说明去哪里操作）
     */
    public record CommandItem(String cn, String name, String group, boolean available, String unavailableReason,
                              boolean dedicated, String dedicatedHint, List<FieldView> fields, String note) {
    }

    /**
     * @param min 数值下限（NUMBER），不限为空
     * @param max 数值上限（NUMBER），不限为空
     */
    public record FieldView(String key, String label, String type, boolean required, Long min, Long max,
                            String pattern, List<OptionView> options, String defaultValue, String hint) {
    }

    public record OptionView(String value, String label) {
    }

    /**
     * @param params     参数：字段名 → 值；时间用 ISO-8601（带时区）
     * @param timeoutSec 收到 9011 之后多久没有回包算超时，空表示用接入配置
     */
    public record SendForm(@NotNull Long dauId, @NotNull @Pattern(regexp = "\\d{4}") String cn,
                           Map<String, Object> params, @Min(1) @Max(600) Integer timeoutSec) {

        /** 审计里记的：密码类参数打码。 */
        public String auditText() {
            Map<String, Object> shown = new TreeMap<>();
            if (params != null) {
                params.forEach((k, v) -> shown.put(k, secret(cn, k) ? "******" : v));
            }
            return "dauId=" + dauId + " CN=" + cn + " " + shown;
        }

        @Override
        public String toString() {
            return "SendForm[" + auditText() + "]";
        }
    }

    static boolean secret(String cn, String key) {
        if (key == null) {
            return false;
        }
        String k = key.toLowerCase(Locale.ROOT);
        return k.contains("pw") || k.contains("sk") || k.contains("password") || k.contains("secret");
    }

    // ---------------- 目录 ----------------

    @Transactional(readOnly = true)
    public CatalogView catalog(long dauId) {
        Dau d = loadDau(dauId);
        boolean online = online(d.getMn());
        String version = version(d);
        String rule = CommandCatalog.ruleVersion(version);
        List<CommandItem> items = new ArrayList<>();
        List<OptionView> pols = null;
        for (Command c : CommandCatalog.COMMANDS) {
            boolean available = c.availableFor(rule);
            String reason = available ? null : unavailableReason(c, rule);
            List<FieldView> fields = new ArrayList<>();
            for (Field f : c.fields()) {
                if (!f.appliesTo(rule) || (rule == null && f.versions() != null && !f.versions().isEmpty())) {
                    continue;
                }
                List<OptionView> options = switch (f.type()) {
                    case POLID -> pols != null ? pols : (pols = polOptions(d));
                    case INFOID -> infoOptions(rule, "3021".equals(c.cn()));
                    case SELECT -> selectOptions(f);
                    default -> List.of();
                };
                long[] range = rule == null ? null : f.range(rule);
                fields.add(new FieldView(f.key(), label(f.key()), f.type().name(), f.required(),
                        range == null ? null : range[0], range == null ? null : range[1], f.pattern(), options,
                        f.defaultValue(), f.hintKey() == null ? null : Messages.get(f.hintKey())));
            }
            items.add(new CommandItem(c.cn(), cnName(c.cn()), c.group().name(), available, reason, c.dedicated(),
                    c.dedicated() ? Messages.get("platform.cmd.dedicated." + c.cn()) : null, fields,
                    c.noteKey() == null ? null : Messages.get(c.noteKey())));
        }
        return new CatalogView(version, online, items);
    }

    private static String unavailableReason(Command c, String rule) {
        if (rule == null) {
            return Messages.get("platform.cmd.unavailable.unknownVersion");
        }
        return Messages.get(c.versions().contains(CommandCatalog.V2017) ? "platform.cmd.unavailable.only2017"
                : "platform.cmd.unavailable.only2025");
    }

    static String cnName(String cn) {
        return Messages.getOrDefault("platform.cn." + cn, cn);
    }

    private static String label(String key) {
        return Messages.getOrDefault("platform.cmd.field." + key, key);
    }

    private static List<OptionView> selectOptions(Field f) {
        List<OptionView> out = new ArrayList<>();
        f.options().forEach((v, labelKey) -> out.add(new OptionView(v, labelKey == null ? v : Messages.get(labelKey))));
        return out;
    }

    /** 这台数采仪的仪表：所在站点的因子 + 挂在它下面的监测设备的因子，名称按当前语言。 */
    private List<OptionView> polOptions(Dau d) {
        Set<String> codes = new LinkedHashSet<>();
        if (d.getSiteId() != null) {
            siteFactors.findBySiteIdOrderByFactorCode(d.getSiteId()).stream().map(SiteFactor::getFactorCode)
                    .forEach(codes::add);
        }
        instruments.findByDauId(d.getId()).stream().map(Instrument::getFactorCode)
                .filter(c -> c != null && !c.isBlank()).forEach(codes::add);
        if (codes.isEmpty()) {
            return List.of();
        }
        String std = "2025".equals(CommandCatalog.ruleVersion(version(d))) ? "2025" : "2017";
        Map<String, Factor> byCode = new LinkedHashMap<>();
        for (Factor f : factors.findByCodeIn(codes)) {
            // 同一编码两版都有时取这台的版本
            if (!byCode.containsKey(f.getCode()) || std.equals(f.getStdVersion())) {
                byCode.put(f.getCode(), f);
            }
        }
        boolean zh = Messages.isChinese();
        return codes.stream().sorted().map(code -> {
            Factor f = byCode.get(code);
            String name = f == null ? null : zh || f.getNameEn() == null ? f.getNameZh() : f.getNameEn();
            return new OptionView(code, name == null ? code : name + " (" + code + ")");
        }).toList();
    }

    /**
     * 现场端信息编码（附录 B 表 B.10）：提取列日志 i11、状态 i12、参数 i13，设置只列参数 i13；通配的编码不列。
     */
    static List<OptionView> infoOptions(String rule, boolean writableOnly) {
        int v = CommandCatalog.V2025.equals(rule) ? Hj212Packet.VERSION_2025 : Hj212Packet.VERSION_2017;
        boolean zh = Messages.isChinese();
        Map<String, OptionView> out = new TreeMap<>();
        for (Hj212Factors.Factor f : Hj212Factors.all(v)) {
            String c = f.code;
            if (f.category != Hj212Factors.Category.SITE_INFO || f.isWildcard() || c == null
                    || !(writableOnly ? c.startsWith("i13") : c.startsWith("i11") || c.startsWith("i12")
                    || c.startsWith("i13"))) {
                continue;
            }
            String name = zh || f.nameEn == null ? f.name : f.nameEn;
            out.putIfAbsent(c, new OptionView(c, c + " " + name));
        }
        return List.copyOf(out.values());
    }

    // ---------------- 下发 ----------------

    /** 校验后下发（后台页面），返回命令记录 ID。 */
    public DauService.CommandRef send(SendForm form) {
        return send(form, CommandGateway.Source.WEB);
    }

    /**
     * 校验后下发，返回命令记录 ID。
     *
     * @param source 来源：WEB 后台页面、API 开放接口、AI 助手，记进命令记录
     */
    public DauService.CommandRef send(SendForm form, CommandGateway.Source source) {
        Dau d = loadDauReadOnly(form.dauId());
        if (d.getMn() == null) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.dau.mnRequired");
        }
        Command c = CommandCatalog.find(form.cn())
                .orElseThrow(() -> BizException.i18n(CommonError.BAD_REQUEST, "platform.cmd.unknown", form.cn()));
        if (c.dedicated()) {
            throw new BizException(CommonError.BAD_REQUEST, Messages.get("platform.cmd.dedicated." + c.cn()));
        }
        String rule = CommandCatalog.ruleVersion(version(d));
        if (!c.availableFor(rule)) {
            throw new BizException(CommonError.BAD_REQUEST, unavailableReason(c, rule));
        }
        Map<String, String> cp = params(c, rule, form.params());
        CommandGateway g = gateway.getIfAvailable();
        if (g == null) {
            throw new BizException(CommonError.UNAVAILABLE);
        }
        if (!online(d.getMn())) {
            throw new BizException(CommonError.DEVICE_OFFLINE);
        }
        Duration timeout = form.timeoutSec() == null ? null : Duration.ofSeconds(form.timeoutSec());
        CommandGateway.Submitted s = g.submit(d.getMn(), c.cn(), cp, timeout,
                new CommandGateway.Origin(source, SecurityContexts.operatorName()));
        return new DauService.CommandRef(s.commandId());
    }

    /** 按目录校验参数并转成报文里的写法。 */
    Map<String, String> params(Command c, String rule, Map<String, Object> input) {
        Map<String, Object> in = input == null ? Map.of() : input;
        for (String key : in.keySet()) {
            if (c.field(key).filter(f -> f.appliesTo(rule)).isEmpty()) {
                throw BizException.i18n(CommonError.BAD_REQUEST, "platform.cmd.extraParam", key);
            }
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Field f : c.fields()) {
            if (!f.appliesTo(rule)) {
                continue;
            }
            Object raw = in.get(f.key());
            String value = raw == null ? null : raw.toString().trim();
            if (value == null || value.isEmpty()) {
                if ("SystemTime".equals(f.key())) {
                    // 1012 不填时间：取平台当前时间
                    out.put(f.key(), LocalDateTime.ofInstant(clock.instant(), zone.zone()).format(PROTOCOL_TIME));
                } else if (f.required()) {
                    throw BizException.i18n(CommonError.BAD_REQUEST, "platform.cmd.required", label(f.key()));
                }
                continue;
            }
            out.put(f.key(), convert(c, f, rule, value));
        }
        String begin = out.get("BeginTime");
        String end = out.get("EndTime");
        if (begin != null && end != null && begin.compareTo(end) > 0) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.cmd.timeRange");
        }
        if ((begin == null) != (end == null)) {
            // 3020 的时间段要么都填，要么都不填
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.cmd.required",
                    label(begin == null ? "BeginTime" : "EndTime"));
        }
        if (out.containsKey("Info")) {
            // 3021：值写成 <InfoId>-Info
            String info = out.remove("Info");
            out.put(out.get("InfoId") + "-Info", info);
        }
        return out;
    }

    private String convert(Command c, Field f, String rule, String value) {
        String label = label(f.key());
        switch (f.type()) {
            case NUMBER -> {
                long n;
                try {
                    n = Long.parseLong(value);
                } catch (NumberFormatException e) {
                    throw BizException.i18n(CommonError.BAD_REQUEST, "platform.cmd.number", label);
                }
                long[] r = f.range(rule);
                if (r != null && (n < r[0] || n > r[1])) {
                    throw BizException.i18n(CommonError.BAD_REQUEST, "platform.cmd.range", label, String.valueOf(r[0]),
                            String.valueOf(r[1]));
                }
                return Long.toString(n);
            }
            case SELECT -> {
                if (!f.options().containsKey(value)) {
                    throw BizException.i18n(CommonError.BAD_REQUEST, "platform.cmd.option", label);
                }
                return value;
            }
            case DATETIME -> {
                return protocolTime(value, label);
            }
            case INFOID -> {
                matches(f, value, label);
                boolean writable = "3021".equals(c.cn());
                if (infoOptions(rule, writable).stream().noneMatch(o -> o.value().equals(value))) {
                    throw BizException.i18n(CommonError.BAD_REQUEST, "platform.cmd.option", label);
                }
                return value;
            }
            default -> {
                matches(f, value, label);
                return value;
            }
        }
    }

    private static void matches(Field f, String value, String label) {
        if (f.pattern() != null && !value.matches(f.pattern())) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.cmd.pattern", label);
        }
    }

    /** ISO-8601（带时区，或 Z）→ 协议时区的 yyyyMMddHHmmss。 */
    private String protocolTime(String value, String label) {
        Instant t;
        try {
            t = OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException e) {
            try {
                t = Instant.parse(value);
            } catch (DateTimeParseException e2) {
                throw BizException.i18n(CommonError.BAD_REQUEST, "platform.cmd.datetime", label);
            }
        }
        return LocalDateTime.ofInstant(t, zone.zone()).format(PROTOCOL_TIME);
    }

    // ---------------- 公共 ----------------

    private Dau loadDau(long id) {
        Dau d = daus.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.dau")));
        support.checkDau(d);
        return d;
    }

    private Dau loadDauReadOnly(long id) {
        return loadDau(id);
    }

    private boolean online(String mn) {
        SessionRegistry r = sessions.getIfAvailable();
        return r != null && mn != null && r.isOnline(mn);
    }

    /** 协议版本：在线时取当前连接的，否则取识别到的，再否则取登记的（AUTO 不算）。 */
    String version(Dau d) {
        SessionRegistry r = sessions.getIfAvailable();
        if (r != null && d.getMn() != null) {
            Optional<String> live = r.find(d.getMn()).stream()
                    .max(Comparator.comparing(DeviceSession::lastActiveAt,
                            Comparator.nullsFirst(Comparator.naturalOrder())))
                    .map(DeviceSession::protocolVersion).filter(v -> v != null && !v.isBlank());
            if (live.isPresent()) {
                return live.get();
            }
        }
        if (d.getDetectedVersion() != null && !d.getDetectedVersion().isBlank()) {
            return d.getDetectedVersion();
        }
        String v = d.getProtocolVersion();
        return v == null || "AUTO".equals(v) ? null : v;
    }
}
