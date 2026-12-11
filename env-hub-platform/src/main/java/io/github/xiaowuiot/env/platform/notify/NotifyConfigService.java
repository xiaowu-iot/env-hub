package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.PlatformError;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 通知渠道、策略的管理，渠道测试发送，发送记录查询。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class NotifyConfigService {

    private static final String HHMM = "^$|^([01]\\d|2[0-3]):[0-5]\\d$";

    private final NotifyChannelRepository channels;
    private final NotifyPolicyRepository policies;
    private final NotifyRecordRepository records;
    private final NotifyService notifier;
    private final ChannelDispatcher dispatcher;
    private final DataScopeResolver scopes;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    public record ChannelForm(@NotBlank @Size(max = 64) String name, @NotNull ChannelConfig config, Boolean enabled,
                              Long ownerOrgId, @Size(max = 255) String remark) {
    }

    /** 配置里的密钥已打码。 */
    public record ChannelView(long id, String name, ChannelType channelType, ChannelConfig config, boolean enabled,
                              long ownerOrgId, String remark, Instant createdAt) {
    }

    /**
     * @param alarmTypes       报警类型编码，空表示全部
     * @param minLevel         最低级别 1~3
     * @param orgIds           报警站点所属组织（含下级），空表示策略所属组织
     * @param quietStart       免打扰开始 HH:mm（可跨午夜）
     * @param quietBypassLevel 免打扰时段内不低于这个级别的仍通知，0 表示一律不发，默认 3（报警最高级）
     * @param throttleMinutes  同一数采仪同类型多少分钟内只通知一次，0 不限，默认 10
     * @param titleTemplate    标题模板，空用默认；占位符见 {@link MessageTemplate}
     * @param notifyRecovered  报警恢复（数据回到正常、重新上线）时也通知；新建不传默认开，修改不传保持原样
     */
    public record PolicyForm(@NotBlank @Size(max = 64) String name, List<String> alarmTypes,
                             @Min(1) @Max(3) Integer minLevel, Set<Long> orgIds,
                             @NotEmpty Set<Long> channelIds,
                             @Pattern(regexp = HHMM) String quietStart, @Pattern(regexp = HHMM) String quietEnd,
                             @Min(0) @Max(3) Integer quietBypassLevel, @Min(0) @Max(1440) Integer throttleMinutes,
                             @Size(max = 255) String titleTemplate, @Size(max = 2000) String contentTemplate,
                             Boolean notifyClosed, Boolean enabled, Long ownerOrgId, @Size(max = 255) String remark,
                             Boolean notifyRecovered) {
    }

    public record PolicyView(long id, String name, List<String> alarmTypes, int minLevel, Set<Long> orgIds,
                             Set<Long> channelIds, String quietStart, String quietEnd, int quietBypassLevel,
                             int throttleMinutes, String titleTemplate, String contentTemplate, boolean notifyClosed,
                             boolean enabled, long ownerOrgId, String remark, Instant createdAt,
                             boolean notifyRecovered) {
    }

    public record RecordQuery(Long channelId, Long policyId, Long alarmId, NotifyRecord.Status status,
                              Instant from, Instant to) {
    }

    public record RecordView(long id, Long policyId, Long channelId, ChannelType channelType, String channelName,
                             Long alarmId, String siteName, String mn, String alarmType, String title, String content,
                             NotifyRecord.Status status, int attempts, String error, Instant sentAt) {
    }

    public record TestResult(boolean success, int attempts, String error) {
    }

    // ---------------- 渠道 ----------------

    @Transactional(readOnly = true)
    public List<ChannelView> channels() {
        return channels.findAll(scopes.current().<NotifyChannel>spec("ownerOrgId"), Sort.by("id")).stream()
                .map(this::view).toList();
    }

    @Transactional
    public long createChannel(ChannelForm form) {
        NotifyChannel c = new NotifyChannel();
        applyChannel(c, form, null);
        long id = channels.save(c).getId();
        events.publishEvent(new NotifyChanged());
        return id;
    }

    @Transactional
    public void updateChannel(long id, ChannelForm form) {
        NotifyChannel c = loadChannel(id);
        applyChannel(c, form, parse(c));
        events.publishEvent(new NotifyChanged());
    }

    @Transactional
    public void deleteChannel(long id) {
        NotifyChannel c = loadChannel(id);
        List<String> using = policies.findAll().stream().filter(p -> p.getChannelIds().contains(id))
                .map(NotifyPolicy::getName).toList();
        if (!using.isEmpty()) {
            throw BizException.i18n(PlatformError.NOTIFY_CHANNEL_IN_USE, "platform.notify.channelInUse",
                    String.join(Messages.isChinese() ? "、" : ", ", using));
        }
        channels.delete(c);
        events.publishEvent(new NotifyChanged());
    }

    /** 测试发送：同步发一条固定内容，返回结果，也记进发送记录。 */
    public TestResult test(long id) {
        NotifyChannel c = loadChannel(id);
        ChannelConfig config = parse(c);
        NotifyMessage msg = new NotifyMessage("test", Messages.get("platform.notify.testTitle"),
                Messages.get("platform.notify.testContent", c.getName()), null);
        NotifyService.SendOutcome outcome = notifier.sendWithRetry(config, msg);
        notifier.record(null, new NotifyService.ChannelEntry(c.getId(), c.getName(), config, c.isEnabled()), msg,
                outcome);
        return new TestResult(outcome.success(), outcome.attempts(), outcome.error());
    }

    // ---------------- 策略 ----------------

    @Transactional(readOnly = true)
    public List<PolicyView> policies() {
        return policies.findAll(scopes.current().<NotifyPolicy>spec("ownerOrgId"), Sort.by("id")).stream()
                .map(NotifyConfigService::view).toList();
    }

    @Transactional
    public long createPolicy(PolicyForm form) {
        NotifyPolicy p = new NotifyPolicy();
        applyPolicy(p, form);
        long id = policies.save(p).getId();
        events.publishEvent(new NotifyChanged());
        return id;
    }

    @Transactional
    public void updatePolicy(long id, PolicyForm form) {
        applyPolicy(loadPolicy(id), form);
        events.publishEvent(new NotifyChanged());
    }

    @Transactional
    public void deletePolicy(long id) {
        policies.delete(loadPolicy(id));
        events.publishEvent(new NotifyChanged());
    }

    // ---------------- 记录 ----------------

    @Transactional(readOnly = true)
    public PageResult<RecordView> records(RecordQuery q, PageQuery page) {
        var spec = scopes.current().<NotifyRecord>spec("orgId")
                .and(Specs.eq("channelId", q.channelId()))
                .and(Specs.eq("policyId", q.policyId()))
                .and(Specs.eq("alarmId", q.alarmId()))
                .and(Specs.eq("status", q.status()))
                .and(Specs.between("sentAt", q.from(), q.to()));
        if (!scopes.current().unrestricted()) {
            // 测试发送的记录没有组织，只给不受限的管理员看；其余按报警站点的组织过滤
            spec = spec.and(Specs.isNull("orgId", false));
        }
        return PageQuery.result(records.findAll(spec, page.pageable(Sort.by(Sort.Direction.DESC, "sentAt"))),
                r -> new RecordView(r.getId(), r.getPolicyId(), r.getChannelId(), r.getChannelType(),
                        r.getChannelName(), r.getAlarmId(), r.getSiteName(), r.getMn(), r.getAlarmType(), r.getTitle(),
                        r.getContent(), r.getStatus(), r.getAttempts(), r.getError(), r.getSentAt()));
    }

    public boolean referencesOrg(long orgId) {
        return channels.existsByOwnerOrgId(orgId) || policies.existsByOwnerOrgId(orgId)
                || policies.findAll().stream().anyMatch(p -> p.getOrgIds().contains(orgId));
    }

    // ---------------- 内部 ----------------

    private void applyChannel(NotifyChannel c, ChannelForm form, ChannelConfig old) {
        ChannelConfig config = old == null ? form.config() : form.config().keepSecrets(old);
        config.validate();
        dispatcher.checkTarget(config);
        long owner = owner(form.ownerOrgId(), c.getOwnerOrgId());
        c.setName(form.name().trim());
        c.setChannelType(config.channelType());
        c.setConfig(json.writeValueAsString(config));
        c.setEnabled(form.enabled() == null || form.enabled());
        c.setOwnerOrgId(owner);
        c.setRemark(form.remark());
    }

    private void applyPolicy(NotifyPolicy p, PolicyForm form) {
        for (Long channelId : form.channelIds()) {
            loadChannel(channelId);
        }
        Set<Long> orgIds = form.orgIds() == null ? Set.of() : Set.copyOf(form.orgIds());
        orgIds.forEach(scopes::checkOrg);
        p.setName(form.name().trim());
        p.setAlarmTypes(form.alarmTypes() == null || form.alarmTypes().isEmpty() ? null
                : String.join(",", form.alarmTypes().stream().map(s -> s.trim().toUpperCase(Locale.ROOT))
                .filter(s -> !s.isEmpty()).distinct().toList()));
        p.setMinLevel(form.minLevel() == null ? 1 : form.minLevel());
        p.setOrgIds(orgIds);
        p.setChannelIds(Set.copyOf(form.channelIds()));
        p.setQuietStart(blankToNull(form.quietStart()));
        p.setQuietEnd(blankToNull(form.quietEnd()));
        p.setQuietBypassLevel(form.quietBypassLevel() == null ? 3 : form.quietBypassLevel());
        p.setThrottleMinutes(form.throttleMinutes() == null ? 10 : form.throttleMinutes());
        p.setTitleTemplate(blankToNull(form.titleTemplate()));
        p.setContentTemplate(blankToNull(form.contentTemplate()));
        p.setNotifyClosed(Boolean.TRUE.equals(form.notifyClosed()));
        if (form.notifyRecovered() != null) {
            // 不传保持原样（新建默认开）
            p.setNotifyRecovered(form.notifyRecovered());
        }
        p.setEnabled(form.enabled() == null || form.enabled());
        p.setOwnerOrgId(owner(form.ownerOrgId(), p.getOwnerOrgId()));
        p.setRemark(form.remark());
    }

    private long owner(Long requested, Long current) {
        long owner = requested != null ? requested
                : current != null ? current : SecurityContexts.requirePrincipal().orgId();
        scopes.checkOrg(owner);
        return owner;
    }

    private ChannelConfig parse(NotifyChannel c) {
        try {
            return json.readValue(c.getConfig(), ChannelConfig.class);
        } catch (RuntimeException e) {
            throw BizException.i18n(PlatformError.NOTIFY_CHANNEL_INVALID, "platform.notify.configCorrupt");
        }
    }

    private NotifyChannel loadChannel(long id) {
        NotifyChannel c = channels.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.channel")));
        scopes.checkOrg(c.getOwnerOrgId());
        return c;
    }

    private NotifyPolicy loadPolicy(long id) {
        NotifyPolicy p = policies.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.policy")));
        scopes.checkOrg(p.getOwnerOrgId());
        return p;
    }

    private ChannelView view(NotifyChannel c) {
        ChannelConfig config;
        try {
            config = parse(c).masked();
        } catch (BizException e) {
            config = null;
        }
        return new ChannelView(c.getId(), c.getName(), c.getChannelType(), config, c.isEnabled(), c.getOwnerOrgId(),
                c.getRemark(), c.getCreatedAt());
    }

    private static PolicyView view(NotifyPolicy p) {
        List<String> types = p.getAlarmTypes() == null ? List.of() : List.of(p.getAlarmTypes().split(","));
        return new PolicyView(p.getId(), p.getName(), types, p.getMinLevel(), p.getOrgIds(), p.getChannelIds(),
                p.getQuietStart(), p.getQuietEnd(), p.getQuietBypassLevel(), p.getThrottleMinutes(),
                p.getTitleTemplate(), p.getContentTemplate(), p.isNotifyClosed(), p.isEnabled(), p.getOwnerOrgId(),
                p.getRemark(), p.getCreatedAt(), p.isNotifyRecovered());
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
