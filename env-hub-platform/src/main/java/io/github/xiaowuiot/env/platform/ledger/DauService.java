package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.Addresses;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.crypto.KeyLimits;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.device.FrameMasks;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.env.core.device.SessionRegistry;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import io.github.xiaowuiot.env.platform.command.RawCaptureRepository;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.PlatformError;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 数采仪台账、密钥、状态、报文监视。
 * <ul>
 *   <li>访问密码、密钥只写不读：库里是主密钥加密后的密文，接口只给「有没有密码」和密钥指纹</li>
 *   <li>改完提交后通知接入层丢缓存（同一进程立即生效，分开部署的靠缓存过期）</li>
 *   <li>停用、删除时断开在线连接</li>
 * </ul>
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
public class DauService {

    static final List<String> KEY_ORDER = List.of("INITIAL", "CURRENT", "PREVIOUS");
    /** 设备状态里"最近解密失败"算多久之内 */
    static final int DECRYPT_FAILED_MINUTES = 10;

    private final DauRepository daus;
    private final DauKeyRepository keys;
    private final SiteRepository sites;
    private final DeviceStateRepository states;
    private final InstrumentRepository instruments;
    private final LedgerSupport support;
    private final SecretFields secrets;
    private final AccessGuard guard;
    private final Clock clock;
    private final ObjectProvider<CommandGateway> gateway;
    private final ObjectProvider<SessionRegistry> sessions;
    private final ObjectProvider<FrameMonitor> frames;
    private final Duration keyValidity;
    private final Duration keyRemind;
    private final RawCaptureRepository captures;
    private final DauStatusLog statusLog;

    public DauService(DauRepository daus, DauKeyRepository keys, SiteRepository sites, DeviceStateRepository states,
                      InstrumentRepository instruments, LedgerSupport support, SecretFields secrets,
                      AccessGuard guard, Clock clock, ObjectProvider<CommandGateway> gateway,
                      ObjectProvider<SessionRegistry> sessions, ObjectProvider<FrameMonitor> frames,
                      @Value("${eh.hj212.key.valid-days:90}") int validDays,
                      @Value("${eh.hj212.key.remind-days:7}") int remindDays, RawCaptureRepository captures,
                      DauStatusLog statusLog) {
        this.statusLog = statusLog;
        this.captures = captures;
        this.daus = daus;
        this.keys = keys;
        this.sites = sites;
        this.states = states;
        this.instruments = instruments;
        this.support = support;
        this.secrets = secrets;
        this.guard = guard;
        this.clock = clock;
        this.gateway = gateway;
        this.sessions = sessions;
        this.frames = frames;
        this.keyValidity = Duration.ofDays(KeyLimits.validDays(validDays));
        this.keyRemind = Duration.ofDays(Math.max(0, remindDays));
    }

    public record DauQuery(String keyword, Long siteId, String version, String status, Boolean online) {
    }

    /**
     * @param password   访问密码，只写不读；修改时留空表示不改
     * @param initialKey 初始密钥（16 个字符），只写不读；要有 dau:key 权限
     */
    public record DauForm(Long siteId, @Pattern(regexp = "^[0-9A-Za-z]{1,24}$", message = "{platform.validation.mn}") String mn,
                          String protocolVersion, @Pattern(regexp = "^$|^\\d{2}$") String st,
                          @Size(max = 32) String password, String encryptMode, @Size(max = 16) String commType,
                          @Min(1) @Max(600) Integer timeoutSec, @Min(0) @Max(20) Integer retries,
                          @Min(1) @Max(86400) Integer rtdInterval, @Min(1) @Max(1440) Integer minInterval,
                          @Size(max = 64) String hwSn, @Size(max = 64) String cpuid, @Size(max = 128) String mac,
                          @Pattern(regexp = LedgerSupport.KEY_REGEX, message = "{platform.validation.key}") String initialKey,
                          @Size(max = 255) String remark,
                          @Pattern(regexp = "^$|^(KEEP|DROP)$") String unknownFactorPolicy) {

        @Override
        public String toString() {
            return "DauForm[siteId=" + siteId + ", mn=" + mn + "]";
        }
    }

    /**
     * @param hasPassword  登记了访问密码（密码本身不返回）
     * @param keyDaysLeft  当前密钥还有几天到期，没有密钥为空
     * @param keyExpiring  当前密钥进入到期提醒期（eh.hj212.key.remind-days）
     */
    public record DauView(long id, Long siteId, String siteName, String mn, String protocolVersion,
                          String detectedVersion, String st, String encryptMode, String commType, Integer timeoutSec,
                          Integer retries, Integer rtdInterval, Integer minInterval, String hwSn, String cpuid,
                          String mac, String status, boolean online, Instant lastSeen, String remoteAddr,
                          String keyFingerprint, Instant keyExpiresAt, Long keyDaysLeft, boolean keyExpiring,
                          boolean hasPassword,
                          boolean autoCreated, Instant activatedAt, String remark, String unknownFactorPolicy,
                          Instant createdAt) {
    }

    public record KeyView(String kind, String fingerprint, String skCreateTime, Instant expiresAt, Instant retiredAt) {
    }

    /**
     * @param decryptFailedAt 最近一次收到解不开的密文（密钥不同步）的时间
     * @param decryptFailed   最近 {@value #DECRYPT_FAILED_MINUTES} 分钟里有解不开的密文
     */
    public record StateView(boolean online, int connections, Instant lastSeen, Instant connectedAt, String remoteAddr,
                            String protocolVersion, boolean encrypted, Instant lastRtdAt, Instant lastMinuteAt,
                            Instant lastHourAt, Instant lastDayAt, Instant keyExpiresAt, Long keyDaysLeft,
                            boolean keyExpiring, Instant bootTime, Long clockOffsetMs, Instant decryptFailedAt,
                            boolean decryptFailed) {
    }

    /** @param commandId 命令记录 ID；不下发命令的操作（重置密钥）为空 */
    public record CommandRef(Long commandId) {
    }

    // ---------------- 查询 ----------------

    @Transactional(readOnly = true)
    public PageResult<DauView> page(DauQuery q, PageQuery page) {
        String version = LedgerSupport.upper(q.version());
        Specification<Dau> spec = scope(support.scope())
                .and(Specs.<Dau>keyword(q.keyword(), "mn", "hwSn", "remark"))
                .and(Specs.eq("siteId", q.siteId()))
                .and(Specs.eq("status", LedgerSupport.upper(q.status())))
                .and(version == null ? Specification.unrestricted()
                        : (root, cq, cb) -> cb.or(cb.equal(root.get("protocolVersion"), version),
                        cb.equal(root.get("detectedVersion"), version)))
                .and(online(q.online()));
        PageResult<Dau> result = PageQuery.result(daus.findAll(spec, page.pageable()), d -> d);
        return new PageResult<>(views(result.items()), result.total(), result.page(), result.size());
    }

    private static Specification<Dau> scope(DataScope scope) {
        if (scope.unrestricted()) {
            return Specification.unrestricted();
        }
        return (root, q, cb) -> {
            if (scope.orgIds().isEmpty()) {
                return cb.disjunction();
            }
            Subquery<Long> sq = q.subquery(Long.class);
            Root<Site> s = sq.from(Site.class);
            sq.select(s.get("id")).where(s.get("orgId").in(scope.orgIds()));
            return root.get("siteId").in(sq);
        };
    }

    private static Specification<Dau> online(Boolean online) {
        if (online == null) {
            return Specification.unrestricted();
        }
        return (root, q, cb) -> {
            Subquery<Long> sq = q.subquery(Long.class);
            Root<DeviceState> s = sq.from(DeviceState.class);
            sq.select(s.get("dauId")).where(cb.isTrue(s.get("online")));
            return online ? root.get("id").in(sq) : cb.not(root.get("id").in(sq));
        };
    }

    @Transactional(readOnly = true)
    public DauView get(long id) {
        return views(List.of(load(id))).get(0);
    }

    Dau load(long id) {
        Dau d = daus.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.dau")));
        support.checkDau(d);
        return d;
    }

    private List<DauView> views(List<Dau> list) {
        if (list.isEmpty()) {
            return List.of();
        }
        Set<Long> ids = list.stream().map(Dau::getId).collect(Collectors.toSet());
        Map<Long, DeviceState> stateMap = states.findAllById(ids).stream()
                .collect(Collectors.toMap(DeviceState::getDauId, Function.identity()));
        Map<Long, DauKey> current = keys.findByDauIdInAndKind(ids, "CURRENT").stream()
                .collect(Collectors.toMap(DauKey::getDauId, Function.identity(), (a, b) -> a));
        Set<Long> siteIds = list.stream().map(Dau::getSiteId).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, String> siteNames = new HashMap<>();
        sites.findAllById(siteIds).forEach(s -> siteNames.put(s.getId(), s.getName()));
        Instant now = clock.instant();
        List<DauView> out = new ArrayList<>(list.size());
        for (Dau d : list) {
            DeviceState st = stateMap.get(d.getId());
            DauKey k = current.get(d.getId());
            out.add(new DauView(d.getId(), d.getSiteId(), siteNames.get(d.getSiteId()), d.getMn(),
                    d.getProtocolVersion(), d.getDetectedVersion(), d.getSt(), d.getEncryptMode(), d.getCommType(),
                    d.getTimeoutSec(), d.getRetries(), d.getRtdInterval(), d.getMinInterval(), d.getHwSn(),
                    d.getCpuid(), d.getMac(), d.getStatus(), st != null && st.isOnline(),
                    st == null ? null : st.getLastSeen(),
                    st == null ? null : Addresses.normalize(st.getRemoteAddr()),
                    k == null ? null : k.getFingerprint(), k == null ? null : k.getExpiresAt(),
                    k == null ? null : daysLeft(now, k.getExpiresAt()), k != null && expiring(now, k.getExpiresAt()),
                    d.getPasswordEnc() != null,
                    d.isAutoCreated(), d.getActivatedAt(), d.getRemark(),
                    d.getUnknownFactorPolicy() == null ? "KEEP" : d.getUnknownFactorPolicy(), d.getCreatedAt()));
        }
        return out;
    }

    static Long daysLeft(Instant now, Instant expiresAt) {
        if (expiresAt == null) {
            return null;
        }
        return (long) Math.ceil(Duration.between(now, expiresAt).toSeconds() / 86400.0);
    }

    /** 进入到期提醒期（到期前 eh.hj212.key.remind-days 天起，含已过期）。 */
    private boolean expiring(Instant now, Instant expiresAt) {
        return expiresAt != null && !now.plus(keyRemind).isBefore(expiresAt);
    }

    // ---------------- 增删改 ----------------

    @Transactional
    public long create(DauForm form) {
        if (form.mn() == null || form.mn().isBlank()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.dau.mnRequired");
        }
        String mn = form.mn().trim();
        support.requireSiteIfRestricted(form.siteId());
        daus.findByMn(mn).ifPresent(existing -> {
            throw support.mnTaken(existing, mn);
        });
        String key = LedgerSupport.trim(form.initialKey());
        if (key != null && !guard.hasPermission("dau:key")) {
            throw new BizException(CommonError.FORBIDDEN);
        }
        Dau d = new Dau();
        d.setId(Ids.next());
        d.setMn(mn);
        d.setStatus("ACTIVE");
        d.setUnknownFactorPolicy("KEEP");
        apply(d, form, key != null);
        if (form.password() != null && !form.password().isEmpty()) {
            d.setPasswordEnc(secrets.seal(SecretField.DAU_PASSWORD, d.getId(), form.password()));
        }
        long id = daus.save(d).getId();
        statusLog.record(id, DauStatusLog.REGISTER, d.getStatus());
        if (key != null) {
            putInitial(d, key, true);
        }
        support.invalidateAfterCommit(mn);
        return id;
    }

    @Transactional
    public void update(long id, DauForm form) {
        Dau d = load(id);
        support.requireSiteIfRestricted(form.siteId());
        String oldMn = d.getMn();
        String key = LedgerSupport.trim(form.initialKey());
        if (key != null && !guard.hasPermission("dau:key")) {
            throw new BizException(CommonError.FORBIDDEN);
        }
        if (form.mn() != null && !form.mn().isBlank() && !form.mn().trim().equals(oldMn)) {
            String mn = form.mn().trim();
            daus.findByMn(mn).ifPresent(existing -> {
                throw support.mnTaken(existing, mn);
            });
            d.setMn(mn);
        }
        boolean hasKey = key != null || keys.findByDauIdAndKind(id, "CURRENT").isPresent();
        apply(d, form, hasKey);
        if (form.password() != null && !form.password().isEmpty()) {
            d.setPasswordEnc(secrets.seal(SecretField.DAU_PASSWORD, d.getId(), form.password()));
        }
        if (key != null) {
            putInitial(d, key, false);
        }
        support.invalidateAfterCommit(oldMn);
        support.invalidateAfterCommit(d.getMn());
        if (key != null || form.password() != null && !form.password().isEmpty()) {
            // 管理员改的密码、密钥为准：接入层没写进库的、现场机改出来的不再保存
            support.overrideSecretsAfterCommit(d.getMn());
        }
        if (oldMn != null && !oldMn.equals(d.getMn())) {
            disconnectAfterCommit(oldMn, "platform.dau.mnChanged");
        }
    }

    private void apply(Dau d, DauForm form, boolean hasKey) {
        if (form.siteId() != null) {
            support.site(form.siteId());
        }
        d.setSiteId(form.siteId());
        String version = LedgerSupport.version(form.protocolVersion());
        d.setProtocolVersion(version);
        String mode = LedgerSupport.encryptMode(form.encryptMode(),
                hasKey ? "REQUIRED" : "2025".equals(version) ? "OPTIONAL" : "NONE");
        if ("REQUIRED".equals(mode) && !hasKey) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.dau.keyRequired");
        }
        d.setEncryptMode(mode);
        d.setSt(LedgerSupport.trim(form.st()));
        d.setCommType(LedgerSupport.trim(form.commType()));
        d.setTimeoutSec(form.timeoutSec());
        d.setRetries(form.retries());
        d.setRtdInterval(form.rtdInterval());
        d.setMinInterval(form.minInterval());
        d.setHwSn(LedgerSupport.trim(form.hwSn()));
        d.setCpuid(LedgerSupport.trim(form.cpuid()));
        d.setMac(LedgerSupport.trim(form.mac()));
        d.setRemark(LedgerSupport.trim(form.remark()));
        // 未知因子：不传保持原样，新建默认保留
        String policy = LedgerSupport.trim(form.unknownFactorPolicy());
        if (policy != null) {
            d.setUnknownFactorPolicy(policy);
        } else if (d.getUnknownFactorPolicy() == null) {
            d.setUnknownFactorPolicy("KEEP");
        }
    }

    @Transactional
    public void delete(long id) {
        Dau d = load(id);
        if (instruments.existsByDauId(id)) {
            throw BizException.i18n(PlatformError.IN_USE, "platform.dau.hasInstrument");
        }
        keys.deleteByDauId(id);
        states.findById(id).ifPresent(states::delete);
        // 进行中的抓包就地结束（接入层收到失效通知后重读任务，不再写）；抓到的报文按保留期清理。
        // 命令记录保留（审计），数采仪删掉后只有不受限的用户能看；内存里的最近帧由接入层在失效时清掉
        Instant now = clock.instant();
        captures.findByDauIdAndEndsAtAfter(id, now).forEach(c -> c.setEndsAt(now));
        daus.delete(d);
        support.invalidateAfterCommit(d.getMn());
        disconnectAfterCommit(d.getMn(), "platform.dau.deleted");
    }

    @Transactional
    public void setEnabled(long id, boolean enabled) {
        Dau d = load(id);
        String status = enabled ? "ACTIVE" : "DISABLED";
        if (!status.equals(d.getStatus())) {
            statusLog.record(id, enabled ? DauStatusLog.ENABLE : DauStatusLog.DISABLE, status);
        }
        d.setStatus(status);
        support.invalidateAfterCommit(d.getMn());
        if (!enabled) {
            disconnectAfterCommit(d.getMn(), "platform.dau.disabled");
        }
    }

    private void disconnectAfterCommit(String mn, String reasonKey) {
        SessionRegistry registry = sessions.getIfAvailable();
        if (mn == null || registry == null) {
            return;
        }
        String reason = Messages.get(reasonKey);
        Runnable task = () -> registry.disconnect(mn, reason);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    // ---------------- 密钥 ----------------

    @Transactional(readOnly = true)
    public List<KeyView> keys(long id) {
        load(id);
        return keys.findByDauId(id).stream()
                .sorted(Comparator.comparingInt(k -> KEY_ORDER.indexOf(k.getKind())))
                .map(k -> new KeyView(k.getKind(), k.getFingerprint(), k.getSkCreateTime(), k.getExpiresAt(),
                        k.getRetiredAt()))
                .toList();
    }

    /** 登记 / 更新初始密钥。当前密钥从来没换过（就是原来的初始密钥）时一起换掉。 */
    @Transactional
    public void setInitialKey(long id, String key) {
        Dau d = load(id);
        putInitial(d, key, false);
        support.invalidateAfterCommit(d.getMn());
        support.overrideSecretsAfterCommit(d.getMn());
    }

    private void putInitial(Dau d, String key, boolean created) {
        if (key == null || !LedgerSupport.KEY.matcher(key).matches()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.dau.keyInvalid");
        }
        Instant now = clock.instant();
        String fp = MasterKeyCipher.fingerprint(key);
        DauKey initial = created ? null : keys.findByDauIdAndKind(d.getId(), "INITIAL").orElse(null);
        if (initial == null) {
            initial = newKey(d.getId(), "INITIAL");
        }
        initial.setKeyEnc(secrets.seal(SecretField.DAU_KEY, initial.getId(), key));
        initial.setFingerprint(fp);
        initial.setSkCreateTime(null);
        initial.setExpiresAt(null);
        keys.save(initial);
        DauKey current = created ? null : keys.findByDauIdAndKind(d.getId(), "CURRENT").orElse(null);
        if (current == null || current.getSkCreateTime() == null) {
            if (current == null) {
                current = newKey(d.getId(), "CURRENT");
            }
            current.setKeyEnc(secrets.seal(SecretField.DAU_KEY, current.getId(), key));
            current.setFingerprint(fp);
            current.setSkCreateTime(null);
            current.setExpiresAt(now.plus(keyValidity));
            current.setRetiredAt(null);
            keys.save(current);
        }
    }

    private DauKey newKey(long dauId, String kind) {
        DauKey k = new DauKey();
        k.setId(Ids.next());
        k.setDauId(dauId);
        k.setKind(kind);
        k.setCreatedBy(SecurityContexts.operatorName());
        return k;
    }

    /** 重置为初始密钥（附录 A.3.3）：当前密钥换回初始密钥，上一把作废。数采仪那边也要重置后再联网换钥。 */
    @Transactional
    public CommandRef resetKey(long id) {
        Dau d = load(id);
        DauKey initial = keys.findByDauIdAndKind(id, "INITIAL")
                .orElseThrow(() -> BizException.i18n(CommonError.BAD_REQUEST, "platform.dau.noInitialKey"));
        keys.findByDauIdAndKind(id, "PREVIOUS").ifPresent(keys::delete);
        DauKey current = keys.findByDauIdAndKind(id, "CURRENT").orElseGet(() -> newKey(id, "CURRENT"));
        // 密文绑定在行上（初始密钥那一行），换到当前密钥这一行要解开重新加密
        current.setKeyEnc(secrets.seal(SecretField.DAU_KEY, current.getId(),
                secrets.open(SecretField.DAU_KEY, initial.getId(), initial.getKeyEnc())));
        current.setFingerprint(initial.getFingerprint());
        current.setSkCreateTime(null);
        current.setExpiresAt(clock.instant().plus(keyValidity));
        current.setRetiredAt(null);
        current.setCreatedBy(SecurityContexts.operatorName());
        keys.save(current);
        support.invalidateAfterCommit(d.getMn());
        support.overrideSecretsAfterCommit(d.getMn());
        return new CommandRef(null);
    }

    /** 改访问密码的后续（9012 成功后更新台账）：命令结果在 IO 线程上完成，写库挪到这里 */
    private final java.util.concurrent.Executor followUp = java.util.concurrent.Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("eh-dau-password-", 0).factory());

    /**
     * 改访问密码（1072）：下发新密码，现场机回 9012 执行成功后才更新台账里的密码（接入层同时改用新密码校验）；
     * 被拒绝、执行失败、超时都不改。新密码不进命令记录、日志和审计。
     */
    public CommandRef changePassword(long id, String newPassword) {
        Dau d = loadReadOnly(id);
        CommandGateway g = gateway.getIfAvailable();
        if (g == null) {
            throw new BizException(CommonError.UNAVAILABLE);
        }
        long dauId = d.getId();
        String mn = d.getMn();
        CommandGateway.Submitted s = g.changePassword(mn, newPassword,
                new CommandGateway.Origin(CommandGateway.Source.WEB, SecurityContexts.operatorName()));
        s.result().thenAcceptAsync(r -> {
            if (r.success()) {
                savePassword(dauId, mn, newPassword);
            } else {
                log.info("数采仪 {} 修改访问密码没有成功（{}），台账不改", mn, r.status());
            }
        }, followUp);
        return new CommandRef(s.commandId());
    }

    /**
     * 9012 成功后更新台账（MN 期间被改过的不动），再让接入层的缓存失效，以库里的为准。
     * 同进程的接入层也会写同一个值（它负责失败重试）：库里已经是新密码就不再写；两边同时写撞了版本号时重读再看一次。
     */
    void savePassword(long dauId, String mn, String newPassword) {
        for (int attempt = 1; ; attempt++) {
            try {
                daus.findById(dauId).filter(x -> mn.equals(x.getMn())).ifPresent(x -> {
                    if (newPassword.equals(secrets.open(SecretField.DAU_PASSWORD, x.getId(), x.getPasswordEnc()))) {
                        return;
                    }
                    x.setPasswordEnc(secrets.seal(SecretField.DAU_PASSWORD, x.getId(), newPassword));
                    daus.save(x);
                });
                support.invalidateAfterCommit(mn);
                return;
            } catch (org.springframework.dao.OptimisticLockingFailureException e) {
                if (attempt >= 3) {
                    log.warn("数采仪 {} 的新访问密码写库失败：{}", mn, e.toString());
                    return;
                }
            } catch (RuntimeException e) {
                log.warn("数采仪 {} 的新访问密码写库失败：{}", mn, e.toString());
                return;
            }
        }
    }

    /** 平台主动换钥：下发 1014 到这台数采仪当前的连接，返回命令记录 ID。 */
    public CommandRef rotateKey(long id) {
        Dau d = loadReadOnly(id);
        CommandGateway g = gateway.getIfAvailable();
        if (g == null) {
            throw new BizException(CommonError.UNAVAILABLE);
        }
        return new CommandRef(g.rotateKey(d.getMn(), new CommandGateway.Origin(CommandGateway.Source.WEB,
                SecurityContexts.operatorName())).commandId());
    }

    private Dau loadReadOnly(long id) {
        Dau d = load(id);
        if (d.getMn() == null) {
            throw new BizException(CommonError.DEVICE_OFFLINE);
        }
        return d;
    }

    // ---------------- 状态、报文 ----------------

    @Transactional(readOnly = true)
    public StateView state(long id) {
        Dau d = load(id);
        DeviceState s = states.findById(id).orElse(null);
        Instant now = clock.instant();
        boolean online = s != null && s.isOnline();
        int connections = s == null ? 0 : s.getConnectionCount();
        boolean encrypted = s != null && s.isEncrypted();
        Instant lastSeen = s == null ? null : s.getLastSeen();
        // 同一进程里有接入层时，在线、加密、最后时间取实时的（库里的状态每几秒才写一次；加密要等第一条加密报文才知道）
        SessionRegistry registry = sessions.getIfAvailable();
        if (registry != null && d.getMn() != null) {
            List<DeviceSession> live = registry.find(d.getMn());
            online = !live.isEmpty();
            connections = live.size();
            if (online) {
                encrypted = live.stream().anyMatch(DeviceSession::encrypted);
                lastSeen = live.stream().map(DeviceSession::lastActiveAt).filter(java.util.Objects::nonNull)
                        .max(Comparator.naturalOrder()).orElse(lastSeen);
            }
        }
        // 密钥到期按台账里的当前密钥算（状态表里的是接入层上次写的）
        Instant keyExpires = keys.findByDauIdAndKind(id, "CURRENT").map(DauKey::getExpiresAt).orElse(null);
        Long daysLeft = daysLeft(now, keyExpires);
        boolean expiring = expiring(now, keyExpires);
        if (s == null) {
            return new StateView(online, connections, lastSeen, null, null, d.getDetectedVersion(), encrypted, null,
                    null, null, null, keyExpires, daysLeft, expiring, null, null, null, false);
        }
        Instant failedAt = s.getDecryptFailedAt();
        return new StateView(online, connections, lastSeen, s.getConnectedAt(),
                Addresses.normalize(s.getRemoteAddr()), s.getProtocolVersion(), encrypted, s.getLastRtdAt(), s.getLastMinuteAt(), s.getLastHourAt(),
                s.getLastDayAt(), keyExpires, daysLeft, expiring, s.getBootAt(), s.getClockOffsetMs(), failedAt,
                failedAt != null && failedAt.isAfter(now.minus(Duration.ofMinutes(DECRYPT_FAILED_MINUTES))));
    }

    @Transactional(readOnly = true)
    public List<FrameMonitor.Frame> frames(long id, int limit) {
        Dau d = load(id);
        FrameMonitor monitor = frames.getIfAvailable();
        if (monitor == null || d.getMn() == null) {
            return List.of();
        }
        List<FrameMonitor.Frame> list = monitor.recent(d.getMn(), Math.max(1, Math.min(limit, 1000)));
        // 访问密码：有 dau:key 的给原文，其他打码
        return support.canSeePassword() ? list : list.stream().map(FrameMasks::maskPassword).toList();
    }
}
