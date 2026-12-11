package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.DataType;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.LinkMode;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.Mode;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.Status;
import io.github.xiaowuiot.env.integration.support.OutboundGuard;
import io.github.xiaowuiot.env.integration.support.ScopeGuard;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * HJ 212 转发的配置管理：上级平台、绑定的增删改查，转发队列查询、重发，按时间段补发。改完配置让运行时重建。
 * <p>
 * 上级密码、密钥只写不读：存库前用 {@link SecretFields} 加密（附加认证数据绑定本行），接口只返回「有没有密码」和密钥指纹。
 * 绑定和队列按数据范围（数采仪所属站点的组织）过滤；上级平台本身是全局配置，不分组织。
 * <p>
 * 上级平台和绑定是全平台共用的配置：增删改、测试、重发、补发只允许不受数据范围限制的用户；
 * 受限用户看不到上级平台列表，绑定、队列里也不带上级平台名称和错误信息（{@link ScopeGuard}）。
 */
@Service
@ConditionalOnHubRole(HubRole.INTEGRATION)
public class ForwardAdminService {

    private static final String CODE = "[0-9A-Za-z]{1,16}";
    private static final java.util.regex.Pattern CODE_PATTERN = java.util.regex.Pattern.compile(CODE);
    private static final java.util.regex.Pattern KEY = java.util.regex.Pattern.compile("[0-9a-zA-Z]{16}");

    private final ForwardTargetRepository targets;
    private final ForwardBindingRepository bindings;
    private final ForwardService runtime;
    private final OutboxStore store;
    private final ForwardDevices devices;
    private final SecretFields secrets;
    private final OutboundGuard guard;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final ObjectProvider<DataScopeResolver> scopes;
    private final ScopeGuard global;

    public ForwardAdminService(ForwardTargetRepository targets, ForwardBindingRepository bindings,
                               ForwardService runtime, OutboxStore store, ForwardDevices devices, SecretFields secrets,
                               OutboundGuard guard, JdbcTemplate jdbc, JsonMapper json,
                               ObjectProvider<DataScopeResolver> scopes, ScopeGuard global) {
        this.targets = targets;
        this.bindings = bindings;
        this.runtime = runtime;
        this.store = store;
        this.devices = devices;
        this.secrets = secrets;
        this.guard = guard;
        this.jdbc = jdbc;
        this.json = json;
        this.scopes = scopes;
        this.global = global;
    }

    // ======================= 上级平台 =======================

    @Schema(description = "上级平台")
    public record TargetView(long id, String name, String host, int port, String mode, String targetVersion,
                             boolean encrypt, List<String> dataTypes, boolean waitAck, int heartbeatSec,
                             String linkMode, int ackTimeoutSec, int resendCount, int maxAttempts, int backlogLimit,
                             boolean enabled, String remark,
                             @Schema(description = "CONNECTED / CONNECTING / DOWN / DISABLED") String status,
                             @Schema(description = "在线的连接数") int linksUp,
                             @Schema(description = "连接总数（每台一条时等于启用的绑定数）") int linksTotal,
                             Instant lastConnectedAt, String lastError,
                             @Schema(description = "积压（待发 + 失败待重试）") long backlog, long sentToday,
                             long failedToday, Instant lastSuccessAt,
                             @Schema(description = "积压超上限累计丢弃的条数") long dropped, long bindingCount,
                             Instant createdAt, Instant updatedAt) {
    }

    @Schema(description = "上级平台表单")
    public record TargetForm(@NotBlank @Size(max = 64) String name,
                             @NotBlank @Size(max = 255) String host,
                             @NotNull @Min(1) @Max(65535) Integer port,
                             @NotBlank @Pattern(regexp = "RAW|REBUILD") String mode,
                             @Schema(description = "2017 / 2025；原样透传跟随设备，可不填") String targetVersion,
                             Boolean encrypt,
                             @NotEmpty List<@Pattern(regexp = "RTD|MINUTE|HOUR|DAY|OTHER") String> dataTypes,
                             Boolean waitAck,
                             @Min(0) @Max(3600) Integer heartbeatSec,
                             @Pattern(regexp = "^$|PER_DEVICE|SHARED") String linkMode,
                             @Min(1) @Max(120) Integer ackTimeoutSec,
                             @Min(0) @Max(10) Integer resendCount,
                             @Min(1) @Max(1000) Integer maxAttempts,
                             @Min(100) @Max(10_000_000) Integer backlogLimit,
                             Boolean enabled,
                             @Size(max = 255) String remark,
                             @Schema(description = "改了主机或端口时必须为 true：清除这个上级平台下所有绑定的上级密码、密钥并停用这些绑定，"
                                     + "之后逐条重新填写（库里的秘密不能发给新地址）") Boolean clearSecrets,
                             @Schema(description = "原样透传的上级平台改主机或端口、并且已有绑定时必须为 true：原始报文里带着"
                                     + "设备的访问密码，改地址后会发到新地址") Boolean confirmRawRedirect) {
    }

    /** 上级平台列表；受限用户看不到（返回空）。 */
    public List<TargetView> listTargets() {
        if (!global.unrestricted()) {
            return List.of();
        }
        Map<Long, Long> bindingCount = bindingCounts();
        return targets.findAllByOrderByIdAsc().stream().map(t -> view(t, bindingCount.getOrDefault(t.getId(), 0L)))
                .toList();
    }

    public TargetView getTarget(long id) {
        global.requireUnrestricted();
        return view(target(id), bindingCounts().getOrDefault(id, 0L));
    }

    public TargetView createTarget(TargetForm form) {
        global.requireUnrestricted();
        if (targets.existsByName(form.name().trim())) {
            throw new BizException(IntegrationError.NAME_EXISTS);
        }
        ForwardTarget t = new ForwardTarget();
        apply(t, form);
        targets.save(t);
        runtime.reload(t.getId());
        return getTarget(t.getId());
    }

    public TargetView updateTarget(long id, TargetForm form) {
        global.requireUnrestricted();
        ForwardTarget t = target(id);
        if (targets.existsByNameAndIdNot(form.name().trim(), id)) {
            throw new BizException(IntegrationError.NAME_EXISTS);
        }
        boolean moved = !t.getHost().equalsIgnoreCase(form.host().trim()) || t.getPort() != form.port();
        List<ForwardBinding> existing = moved ? bindings.findByTargetId(id) : List.of();
        if (moved && Mode.RAW.name().equals(form.mode()) && !existing.isEmpty()
                && !Boolean.TRUE.equals(form.confirmRawRedirect())) {
            // 原样透传发的是设备原始报文，里面有设备的访问密码（PW=）：换地址等于把它们发给新地址，要明确确认
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "forward.form.rawRedirect", existing.size());
        }
        List<ForwardBinding> withSecrets = existing.stream()
                .filter(b -> b.getUpstreamPwEnc() != null || b.getUpstreamKeyEnc() != null).toList();
        if (!withSecrets.isEmpty() && !Boolean.TRUE.equals(form.clearSecrets())) {
            // 上级密码、密钥只写不读：换地址还沿用，等于把它们随每一帧（PW=）发给新地址
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "forward.form.secretAgain", withSecrets.size());
        }
        apply(t, form);
        targets.save(t);
        for (ForwardBinding b : withSecrets) {
            b.setUpstreamPwEnc(null);
            b.setUpstreamKeyEnc(null);
            b.setUpstreamKeyFp(null);
            b.setUpstreamKeyCreated(null);
            b.setUpstreamPrevKeyEnc(null);
            b.setPrevKeyUntil(null);
            b.setEnabled(false);
            bindings.save(b);
        }
        runtime.reload(id);
        return getTarget(id);
    }

    public void deleteTarget(long id) {
        global.requireUnrestricted();
        ForwardTarget t = target(id);
        List<ForwardBinding> list = bindings.findByTargetId(id);
        bindings.deleteAll(list);
        targets.delete(t);
        store.deleteByTarget(id);
        runtime.reload(id);
    }

    public LinkTester.Result test(long id) {
        global.requireUnrestricted();
        return runtime.test(target(id));
    }

    private void apply(ForwardTarget t, TargetForm f) {
        Mode mode = Mode.valueOf(f.mode());
        guard.validate(f.host().trim());
        String version;
        boolean encrypt = Boolean.TRUE.equals(f.encrypt());
        if (mode == Mode.RAW) {
            // 原样透传：版本、加密都跟着设备，这里不用配
            version = ForwardTarget.VERSION_AUTO;
            encrypt = false;
        } else {
            version = f.targetVersion();
            if (!"2017".equals(version) && !"2025".equals(version)) {
                throw BizException.i18n(IntegrationError.INVALID_CONFIG, "forward.form.version");
            }
            if (encrypt && !"2025".equals(version)) {
                throw BizException.i18n(IntegrationError.INVALID_CONFIG, "forward.form.encrypt2017");
            }
        }
        t.setName(f.name().trim());
        t.setHost(f.host().trim());
        t.setPort(f.port());
        t.setMode(mode.name());
        t.setTargetVersion(version);
        t.setEncrypt(encrypt);
        t.setDataTypes(DataType.join(DataType.parse(String.join(",", f.dataTypes()))));
        t.setWaitAck(f.waitAck() == null || f.waitAck());
        t.setHeartbeatSec(f.heartbeatSec() == null ? defaultHeartbeatSec(mode, version) : f.heartbeatSec());
        t.setLinkMode(f.linkMode() == null || f.linkMode().isBlank() ? LinkMode.PER_DEVICE.name() : f.linkMode());
        t.setAckTimeoutSec(f.ackTimeoutSec() == null ? 10 : f.ackTimeoutSec());
        t.setResendCount(f.resendCount() == null ? 2 : f.resendCount());
        t.setMaxAttempts(f.maxAttempts() == null ? 10 : f.maxAttempts());
        t.setBacklogLimit(f.backlogLimit() == null ? 100_000 : f.backlogLimit());
        t.setEnabled(f.enabled() == null || f.enabled());
        t.setRemark(f.remark());
    }

    /**
     * 没填心跳间隔时的默认值：重组成 2017 的不发心跳（9015 是 2025 新增的，2017 没有），其余 60 秒
     * （原样透传按每台设备的版本，只给 2025 的发）。
     */
    static int defaultHeartbeatSec(Mode mode, String version) {
        return mode == Mode.REBUILD && "2017".equals(version) ? 0 : 60;
    }

    private TargetView view(ForwardTarget t, long bindingCount) {
        ForwardService.State s = runtime.state(t);
        return new TargetView(t.getId(), t.getName(), t.getHost(), t.getPort(), t.getMode(), t.getTargetVersion(),
                t.isEncrypt(), DataType.names(DataType.parse(t.getDataTypes())), t.isWaitAck(), t.getHeartbeatSec(),
                t.getLinkMode(), t.getAckTimeoutSec(), t.getResendCount(), t.getMaxAttempts(), t.getBacklogLimit(),
                t.isEnabled(), t.getRemark(), s.status().name(), s.linksUp(), s.linksTotal(), s.lastConnectedAt(),
                s.lastError(), s.backlog(), s.sentToday(), s.failedToday(),
                s.lastSuccessAt() != null ? s.lastSuccessAt() : store.lastSuccess(t.getId()), t.getDropped(),
                bindingCount, t.getCreatedAt(), t.getUpdatedAt());
    }

    private Map<Long, Long> bindingCounts() {
        Map<Long, Long> out = new LinkedHashMap<>();
        jdbc.query("select target_id, count(*) n from eh_forward_binding group by target_id",
                rs -> {
                    out.put(rs.getLong("target_id"), rs.getLong("n"));
                });
        return out;
    }

    private ForwardTarget target(long id) {
        return targets.findById(id).orElseThrow(() -> new BizException(IntegrationError.FORWARD_TARGET_NOT_FOUND));
    }

    /** 首页、平台监控用的汇总。 */
    public record Summary(long targetId, String name, String status, long backlog, String lastError, int linksUp,
                          int linksTotal) {
    }

    /** 汇总；链路名称和错误只给不受限用户，受限用户返回空。 */
    public List<Summary> summary() {
        if (!global.unrestricted()) {
            return List.of();
        }
        List<Summary> out = new ArrayList<>();
        for (ForwardTarget t : targets.findAllByOrderByIdAsc()) {
            ForwardService.State s = runtime.state(t);
            out.add(new Summary(t.getId(), t.getName(), s.status().name(), s.backlog(), s.lastError(), s.linksUp(),
                    s.linksTotal()));
        }
        return out;
    }

    // ======================= 绑定 =======================

    @Schema(description = "转发绑定")
    public record BindingView(long id, long targetId, String targetName, long dauId, String mn, Long siteId,
                              String siteName, @Schema(description = "数采仪协议版本") String version,
                              @Schema(description = "上级 MN；原样透传为空（用设备自己的）") String upstreamMn,
                              @Schema(description = "是否设置了上级密码（密码本身不返回）") boolean hasPassword,
                              @Schema(description = "上级密钥指纹（SHA-256 前 8 位）") String upstreamKeyFingerprint,
                              @Schema(description = "上级密钥创建时间（1014 的 SKCreateTime）") String upstreamKeyCreatedAt,
                              String upstreamSt, List<String> factorFilter, Map<String, String> codeMap,
                              @Schema(description = "只转这些数据类型，空表示跟随上级平台") List<String> dataTypes,
                              boolean enabled, Instant createdAt, Instant updatedAt) {
    }

    @Schema(description = "转发绑定表单。upstreamPassword、upstreamKey 只写：不传（null）表示不改，传空字符串表示清除")
    public record BindingForm(@NotNull Long targetId, @NotNull Long dauId,
                              @Pattern(regexp = "^$|^[0-9A-Za-z]{1,24}$") String upstreamMn,
                              @Size(max = 32) String upstreamPassword,
                              @Pattern(regexp = "^$|^[0-9a-zA-Z]{16}$", message = "{platform.validation.key}")
                              String upstreamKey,
                              @Pattern(regexp = "^$|^\\d{2}$") String upstreamSt,
                              List<String> factorFilter,
                              Map<String, String> codeMap,
                              List<@Pattern(regexp = "RTD|MINUTE|HOUR|DAY|OTHER") String> dataTypes,
                              Boolean enabled) {
        @Override
        public String toString() {
            return "BindingForm[targetId=" + targetId + ", dauId=" + dauId + ", upstreamMn=" + upstreamMn + "]";
        }
    }

    public List<BindingView> listBindings(Long targetId, Long dauId) {
        DataScope scope = scope();
        List<ForwardBinding> list = targetId != null ? bindings.findByTargetId(targetId) : bindings.findAll();
        Map<Long, ForwardDevices.Dau> daus = devices.find(list.stream().map(ForwardBinding::getDauId)
                .collect(Collectors.toSet()));
        Map<Long, String> names = targetNames();
        List<BindingView> out = new ArrayList<>();
        for (ForwardBinding b : list) {
            ForwardDevices.Dau d = daus.get(b.getDauId());
            if ((dauId != null && !dauId.equals(b.getDauId())) || d == null || !scope.allows(d.orgId())) {
                continue;
            }
            out.add(view(b, names.get(b.getTargetId()), d));
        }
        out.sort((a, b) -> a.targetId() != b.targetId() ? Long.compare(a.targetId(), b.targetId())
                : Long.compare(a.id(), b.id()));
        return out;
    }

    public BindingView getBinding(long id) {
        ForwardBinding b = binding(id);
        ForwardDevices.Dau d = dau(b.getDauId());
        return view(b, global.unrestricted() ? target(b.getTargetId()).getName() : null, d);
    }

    public BindingView createBinding(BindingForm form) {
        global.requireUnrestricted();
        ForwardTarget t = target(form.targetId());
        ForwardDevices.Dau d = dau(form.dauId());
        if (bindings.existsByTargetIdAndDauId(t.getId(), d.id())) {
            throw new BizException(IntegrationError.FORWARD_BINDING_EXISTS);
        }
        ForwardBinding b = new ForwardBinding();
        b.setId(Ids.next());
        b.setTargetId(t.getId());
        b.setDauId(d.id());
        apply(b, t, form);
        bindings.save(b);
        runtime.reload(t.getId());
        return getBinding(b.getId());
    }

    public BindingView updateBinding(long id, BindingForm form) {
        global.requireUnrestricted();
        ForwardBinding b = binding(id);
        if (!b.getTargetId().equals(form.targetId()) || !b.getDauId().equals(form.dauId())) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "forward.form.bindingKeyChanged");
        }
        dau(b.getDauId());
        ForwardTarget t = target(b.getTargetId());
        apply(b, t, form);
        bindings.save(b);
        runtime.reload(t.getId());
        return getBinding(id);
    }

    public void deleteBinding(long id) {
        global.requireUnrestricted();
        ForwardBinding b = binding(id);
        dau(b.getDauId());
        bindings.delete(b);
        store.deleteByBinding(id);
        runtime.reload(b.getTargetId());
    }

    private void apply(ForwardBinding b, ForwardTarget t, BindingForm f) {
        b.setEnabled(f.enabled() == null || f.enabled());
        b.setDataTypes(f.dataTypes() == null ? null : DataType.join(DataType.parse(String.join(",", f.dataTypes()))));
        if (t.modeEnum() == Mode.RAW) {
            // 原样透传：用设备自己的 MN、密码、密钥，报文不改，过滤、对照都不适用
            b.setUpstreamMn(null);
            b.setUpstreamPwEnc(null);
            b.setUpstreamKeyEnc(null);
            b.setUpstreamKeyFp(null);
            b.setUpstreamKeyCreated(null);
            b.setUpstreamPrevKeyEnc(null);
            b.setPrevKeyUntil(null);
            b.setUpstreamSt(null);
            b.setFactorFilter(null);
            b.setCodeMap(null);
            return;
        }
        if (f.upstreamMn() == null || f.upstreamMn().isBlank()) {
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "forward.form.upstreamMn");
        }
        b.setUpstreamMn(f.upstreamMn().trim());
        b.setUpstreamSt(blankToNull(f.upstreamSt()));
        if (f.upstreamPassword() != null) {
            b.setUpstreamPwEnc(f.upstreamPassword().isEmpty() ? null
                    : secrets.seal(SecretField.FORWARD_PASSWORD, b.getId(), f.upstreamPassword()));
        }
        if (b.getUpstreamPwEnc() == null) {
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "forward.form.upstreamPassword");
        }
        if (f.upstreamKey() != null) {
            if (f.upstreamKey().isEmpty()) {
                b.setUpstreamKeyEnc(null);
                b.setUpstreamKeyFp(null);
            } else {
                if (!KEY.matcher(f.upstreamKey()).matches()) {
                    throw BizException.i18n(CommonError.BAD_REQUEST, "platform.validation.key");
                }
                b.setUpstreamKeyEnc(secrets.seal(SecretField.FORWARD_KEY, b.getId(), f.upstreamKey()));
                b.setUpstreamKeyFp(MasterKeyCipher.fingerprint(f.upstreamKey()));
            }
            // 手工换的密钥：没有创建时间，也不保留上一把
            b.setUpstreamKeyCreated(null);
            b.setUpstreamPrevKeyEnc(null);
            b.setPrevKeyUntil(null);
        }
        if (t.isEncrypt() && b.getUpstreamKeyEnc() == null) {
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "forward.form.upstreamKey");
        }
        Set<String> filter = new LinkedHashSet<>();
        if (f.factorFilter() != null) {
            for (String c : f.factorFilter()) {
                String code = c == null ? "" : c.trim();
                if (!CODE_PATTERN.matcher(code).matches()) {
                    throw BizException.i18n(CommonError.BAD_REQUEST, "forward.form.code", c);
                }
                filter.add(code);
            }
        }
        b.setFactorFilter(filter.isEmpty() ? null : String.join(",", filter));
        Map<String, String> map = new LinkedHashMap<>();
        if (f.codeMap() != null) {
            f.codeMap().forEach((k, v) -> {
                String from = k == null ? "" : k.trim();
                String to = v == null ? "" : v.trim();
                if (!CODE_PATTERN.matcher(from).matches() || !CODE_PATTERN.matcher(to).matches()) {
                    throw BizException.i18n(CommonError.BAD_REQUEST, "forward.form.code", k + " → " + v);
                }
                map.put(from, to);
            });
        }
        b.setCodeMap(map.isEmpty() ? null : json.writeValueAsString(map));
    }

    private BindingView view(ForwardBinding b, String targetName, ForwardDevices.Dau d) {
        return new BindingView(b.getId(), b.getTargetId(), targetName, b.getDauId(), d == null ? null : d.mn(),
                d == null ? null : d.siteId(), d == null ? null : d.siteName(), d == null ? null : d.version(),
                b.getUpstreamMn(), b.getUpstreamPwEnc() != null, b.getUpstreamKeyFp(), b.getUpstreamKeyCreated(),
                b.getUpstreamSt(), List.copyOf(runtime.csv(b.getFactorFilter())),
                runtime.codeMap(b.getCodeMap()), DataType.names(DataType.parse(b.getDataTypes())), b.isEnabled(),
                b.getCreatedAt(), b.getUpdatedAt());
    }

    private ForwardBinding binding(long id) {
        return bindings.findById(id).orElseThrow(() -> new BizException(IntegrationError.FORWARD_BINDING_NOT_FOUND));
    }

    /** 数采仪存在、在当前用户的数据范围内。 */
    private ForwardDevices.Dau dau(long dauId) {
        ForwardDevices.Dau d = devices.find(dauId).orElseThrow(() -> BizException.notFound(Messages.get("forward.dau")));
        if (!scope().allows(d.orgId())) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.scope.noOrg"));
        }
        return d;
    }

    // ======================= 转发队列 =======================

    @Schema(description = "转发队列的一条")
    public record OutboxView(long id, long targetId, String targetName, long bindingId, long dauId, String mn,
                             String siteName, String upstreamMn, String cn, String dataType, Instant dataTime,
                             @Schema(description = "PENDING / SENT / ACKED / FAILED / DEAD") String status,
                             int attempts, Instant nextAt, String lastError,
                             @Schema(description = "最近一次发送用的 QN") String qn,
                             @Schema(description = "补发（2025 目标带 RF=1）") boolean refill, Instant sentAt,
                             Instant ackedAt, Instant createdAt) {
    }

    @Schema(description = "转发队列的一条（含待发的数据段，访问密码打码）")
    public record OutboxDetail(OutboxView item, @Schema(description = "待发的数据段明文，访问密码是 ******") String frame,
                               boolean deviceEncrypted) {
    }

    public PageResult<OutboxView> outbox(Long targetId, String status, Long dauId, PageQuery page) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        List<Object> args = new ArrayList<>();
        if (targetId != null) {
            where.append(" and o.target_id = ?");
            args.add(targetId);
        }
        if (dauId != null) {
            where.append(" and o.dau_id = ?");
            args.add(dauId);
        }
        if (status != null && !status.isBlank()) {
            Status s;
            try {
                s = Status.valueOf(status.trim());
            } catch (IllegalArgumentException e) {
                throw BizException.badRequest(Messages.get("forward.form.status", status));
            }
            where.append(" and o.status = ?");
            args.add(s.name());
        }
        DataScope scope = scope();
        if (!scope.unrestricted()) {
            if (scope.orgIds().isEmpty()) {
                return PageResult.empty(page.page(), page.size());
            }
            where.append(" and s.org_id in (").append(OutboxStore.marks(scope.orgIds().size())).append(")");
            args.addAll(scope.orgIds());
        }
        String from = " from eh_forward_outbox o left join eh_dau d on d.id = o.dau_id left join eh_site s "
                + "on s.id = d.site_id";
        Long total = jdbc.queryForObject("select count(*)" + from + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.size());
        pageArgs.add(page.offset());
        Map<Long, String> names = targetNames();
        List<OutboxView> items = jdbc.query("select o.*, s.name site_name" + from + where
                + " order by o.created_at desc, o.id desc limit ? offset ?", (rs, i) -> new OutboxView(
                rs.getLong("id"), rs.getLong("target_id"), names.get(rs.getLong("target_id")),
                rs.getLong("binding_id"), rs.getLong("dau_id"), rs.getString("mn"), rs.getString("site_name"),
                rs.getString("upstream_mn"), rs.getString("cn"), rs.getString("data_type"),
                DbTimes.get(rs, "data_time"), rs.getString("status"), rs.getInt("attempts"),
                DbTimes.get(rs, "next_at"), scope.unrestricted() ? rs.getString("last_error") : null,
                rs.getString("qn"), rs.getBoolean("refill"),
                DbTimes.get(rs, "sent_at"), DbTimes.get(rs, "acked_at"), DbTimes.get(rs, "created_at")),
                pageArgs.toArray());
        return new PageResult<>(items, total == null ? 0 : total, page.page(), page.size());
    }

    /**
     * 转发队列按状态计数（页签上的数字）：过滤条件和数据范围同 {@link #outbox}，五种状态都给出，没有的为 0。
     */
    public Map<String, Long> outboxCounts(Long targetId, Long dauId) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (Status s : Status.values()) {
            out.put(s.name(), 0L);
        }
        StringBuilder where = new StringBuilder(" where 1 = 1");
        List<Object> args = new ArrayList<>();
        if (targetId != null) {
            where.append(" and o.target_id = ?");
            args.add(targetId);
        }
        if (dauId != null) {
            where.append(" and o.dau_id = ?");
            args.add(dauId);
        }
        DataScope scope = scope();
        if (!scope.unrestricted()) {
            if (scope.orgIds().isEmpty()) {
                return out;
            }
            where.append(" and s.org_id in (").append(OutboxStore.marks(scope.orgIds().size())).append(")");
            args.addAll(scope.orgIds());
        }
        jdbc.query("select o.status, count(*) n from eh_forward_outbox o left join eh_dau d on d.id = o.dau_id "
                + "left join eh_site s on s.id = d.site_id" + where + " group by o.status", rs -> {
            String status = rs.getString("status");
            if (out.containsKey(status)) {
                out.put(status, rs.getLong("n"));
            }
        }, args.toArray());
        return out;
    }

    public OutboxDetail outboxDetail(long id) {
        OutboxStore.Row r = store.find(id).orElseThrow(() -> new BizException(IntegrationError.FORWARD_OUTBOX_NOT_FOUND));
        ForwardDevices.Dau d = dau(r.dauId());
        OutboxView v = new OutboxView(r.id(), r.targetId(), targetNames().get(r.targetId()), r.bindingId(), r.dauId(),
                r.mn(), d.siteName(), r.upstreamMn(), r.cn(), r.dataType().name(), r.dataTime(), r.status().name(),
                r.attempts(), r.nextAt(), global.unrestricted() ? r.lastError() : null, r.qn(), r.refill(), r.sentAt(),
                r.ackedAt(), r.createdAt());
        return new OutboxDetail(v, r.frame(), r.deviceEncrypted());
    }

    public void retry(long id) {
        global.requireUnrestricted();
        OutboxStore.Row r = store.find(id).orElseThrow(() -> new BizException(IntegrationError.FORWARD_OUTBOX_NOT_FOUND));
        dau(r.dauId());
        store.retry(id, Instant.now());
        runtime.wake(r.targetId(), r.bindingId());
    }

    // ======================= 补发 =======================

    @Schema(description = "按时间段补发")
    public record ReplayForm(@Schema(description = "只补这些数采仪，空表示这个上级平台的全部绑定") List<Long> dauIds,
                             @NotEmpty List<@Pattern(regexp = "RTD|MINUTE|HOUR|DAY|OTHER") String> dataTypes,
                             @NotNull Instant begin, @NotNull Instant end) {
    }

    public record ReplayResult(int queued) {
    }

    public ReplayResult replay(long targetId, ReplayForm form) {
        global.requireUnrestricted();
        ForwardTarget t = target(targetId);
        if (t.modeEnum() == Mode.RAW) {
            throw new BizException(IntegrationError.FORWARD_REPLAY_RAW);
        }
        if (!t.isEnabled()) {
            throw new BizException(IntegrationError.FORWARD_DISABLED);
        }
        if (!form.end().isAfter(form.begin())) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "forward.form.range");
        }
        java.time.Duration span = java.time.Duration.between(form.begin(), form.end());
        for (DataType type : DataType.parse(String.join(",", form.dataTypes()))) {
            if (span.compareTo(type.maxSpan()) > 0) {
                throw BizException.i18n(CommonError.BAD_REQUEST, "forward.form.span", type.name(),
                        type.maxSpan().toDays());
            }
        }
        DataScope scope = scope();
        Set<Long> wanted = form.dauIds() == null || form.dauIds().isEmpty() ? null : Set.copyOf(form.dauIds());
        List<ForwardBinding> list = bindings.findByTargetId(targetId).stream().filter(ForwardBinding::isEnabled)
                .filter(b -> wanted == null || wanted.contains(b.getDauId())).toList();
        Map<Long, ForwardDevices.Dau> daus = devices.find(list.stream().map(ForwardBinding::getDauId).toList());
        list = list.stream().filter(b -> daus.containsKey(b.getDauId()) && scope.allows(daus.get(b.getDauId()).orgId()))
                .toList();
        Set<DataType> types = DataType.parse(String.join(",", form.dataTypes()));
        return new ReplayResult(runtime.replay(t, list, types, form.begin(), form.end()));
    }

    // ======================= 工具 =======================

    /** 上级平台名称；受限用户不给（空表）。 */
    private Map<Long, String> targetNames() {
        if (!global.unrestricted()) {
            return Map.of();
        }
        return targets.findAll().stream().collect(Collectors.toMap(ForwardTarget::getId, ForwardTarget::getName));
    }

    private DataScope scope() {
        DataScopeResolver r = scopes.getIfAvailable();
        return r == null ? DataScope.ALL : r.current();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
