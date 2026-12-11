package io.github.xiaowuiot.env.ai.agent.action;

import io.github.xiaowuiot.env.ai.AiError;
import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.ai.Redactor;
import io.github.xiaowuiot.env.ai.agent.ActionOutcome;
import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.ConfirmableTool;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolRegistry;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.ai.agent.ToolSource;
import io.github.xiaowuiot.env.ai.log.AiLogRecorder;
import io.github.xiaowuiot.env.ai.log.AiToolLog;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.security.AuthPrincipal;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import io.github.xiaowuiot.env.platform.common.DataScope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.HashSet;
import java.util.Set;

/**
 * 待确认动作：生成、确认、拒绝、过期。人在环里的关键环节：
 * <ul>
 *   <li>生成时只存参数，不执行</li>
 *   <li>确认时重新检查：动作归属（本人，或有 ai:manage 且发起人在自己的数据范围内）、工具要求的权限点（角色可能已经变了）、
 *       数据范围（执行时平台服务按确认人身份再查一遍）</li>
 *   <li>先把状态从 PENDING 抢占成 EXECUTING（乐观锁），并发确认只有一次生效</li>
 * </ul>
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class ActionService {

    public static final String MANAGE = "ai:manage";

    private final PendingActionRepository repository;
    private final ToolRegistry registry;
    private final AccessGuard guard;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final AiProperties props;
    private final AiLogRecorder logs;
    private final Clock clock;
    private final ObjectProvider<DataScopeResolver> scopes;
    private final JdbcTemplate jdbc;
    /** 本进程开始的时间：早于它进入执行中的动作，执行它的进程已经不在了 */
    private final Instant startedAt = Instant.now();

    public ActionView create(AgentTool tool, ToolResult.Proposal proposal, ToolContext ctx, String refKey) {
        PendingAction a = new PendingAction();
        a.setTool(tool.name());
        a.setTitle(abbreviate(proposal.title(), 250));
        a.setDetail(proposal.detail());
        a.setPayload(json.writeValueAsString(proposal.payload()));
        a.setPermission(tool.permission());
        a.setSource(ctx.source());
        a.setUserId(ctx.userId());
        a.setUsername(ctx.username());
        a.setConversationId(ctx.conversationId());
        a.setRefKey(refKey);
        a.setExpiresAt(clock.instant().plus(props.getAction().getTtl()));
        PendingAction saved = tx.execute(s -> repository.save(a));
        log.info("生成待确认动作 #{}（{}）：{}，发起人 {}", saved.getId(), tool.name(), Redactor.text(saved.getTitle()),
                ctx.username());
        return view(saved);
    }

    public PageResult<ActionView> page(PendingAction.Status status, String tool, PageQuery page) {
        Specification<PendingAction> spec = Specification.<PendingAction>unrestricted()
                .and(Specs.eq("status", status)).and(Specs.eq("tool", tool));
        long me = SecurityContexts.requirePrincipal().userId();
        if (!guard.hasPermission(MANAGE)) {
            spec = spec.and(Specs.eq("userId", me));
        } else {
            // 有 ai:manage 的受限用户：只看发起人在自己数据范围内的（含自己的）
            Set<Long> visible = visibleUsers(me);
            if (visible != null) {
                spec = spec.and(Specs.in("userId", visible));
            }
        }
        return PageQuery.result(repository.findAll(spec, page.pageable(Sort.by(Sort.Direction.DESC, "id"))), this::view);
    }

    public ActionView get(long id) {
        PendingAction a = find(id);
        checkOwner(a, SecurityContexts.requirePrincipal());
        return view(a);
    }

    public Optional<ActionView> find(Long id, long userId) {
        if (id == null) {
            return Optional.empty();
        }
        return repository.findById(id).filter(a -> a.getUserId() != null && a.getUserId() == userId).map(this::view);
    }

    /**
     * 确认并执行。
     *
     * @param overrides 确认人修改的字段，只能改工具声明可编辑的
     */
    public ActionView confirm(long id, JsonNode overrides) {
        AuthPrincipal user = SecurityContexts.requirePrincipal();
        PendingAction a = find(id);
        checkOwner(a, user);
        checkOpen(a);
        ConfirmableTool tool = registry.find(a.getTool()).filter(ConfirmableTool.class::isInstance)
                .map(ConfirmableTool.class::cast)
                .orElseThrow(() -> BizException.i18n(AiError.TOOL_NOT_FOUND, "ai.action.toolMissing", a.getTool()));
        if (!tool.available()) {
            throw BizException.i18n(AiError.TOOL_NOT_ALLOWED, "ai.action.featureOff");
        }
        if (!guard.hasPermission(a.getPermission()) || !guard.hasPermission(tool.permission())) {
            throw BizException.i18n(AiError.ACTION_FORBIDDEN, "ai.action.permissionRecheck", tool.permission());
        }
        JsonNode payload = merge(json.readTree(a.getPayload()), overrides, tool.editableFields());
        claim(a.getId(), payload);

        ToolContext ctx = new ToolContext(a.getSource(), user.userId(), user.username(), a.getConversationId(), true);
        long start = System.nanoTime();
        ActionOutcome outcome;
        try {
            outcome = tool.perform(payload, ctx);
        } catch (BizException e) {
            outcome = ActionOutcome.failed(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("待确认动作 #{}（{}）执行出错", id, a.getTool(), e);
            outcome = ActionOutcome.failed(Messages.get("ai.action.execFailed", e.getClass().getSimpleName()));
        }
        ActionOutcome done = outcome;
        PendingAction finished = tx.execute(s -> {
            PendingAction x = find(id);
            x.setStatus(done.success() ? PendingAction.Status.SUCCEEDED : PendingAction.Status.FAILED);
            x.setSuccess(done.success());
            x.setResult(json.writeValueAsString(Map.of("message", nz(done.message()),
                    "data", done.data() == null ? Map.of() : done.data())));
            x.setDecidedBy(user.username());
            x.setDecidedAt(clock.instant());
            return repository.save(x);
        });
        record(a, ctx, done, (System.nanoTime() - start) / 1_000_000);
        log.info("待确认动作 #{}（{}）由 {} 确认执行：{} {}", id, a.getTool(), user.username(),
                done.success() ? "成功" : "失败", Redactor.text(nz(done.message())));
        return view(finished);
    }

    public ActionView reject(long id, String reason) {
        AuthPrincipal user = SecurityContexts.requirePrincipal();
        PendingAction a = find(id);
        checkOwner(a, user);
        checkOpen(a);
        try {
            PendingAction saved = tx.execute(s -> {
                PendingAction x = find(id);
                if (x.getStatus() != PendingAction.Status.PENDING) {
                    throw new BizException(AiError.ACTION_STATE);
                }
                x.setStatus(PendingAction.Status.REJECTED);
                x.setDecidedBy(user.username());
                x.setDecidedAt(clock.instant());
                x.setResult(json.writeValueAsString(Map.of("message",
                        reason == null || reason.isBlank() ? Messages.get("ai.action.rejected") : reason)));
                return repository.saveAndFlush(x);
            });
            ToolContext ctx = new ToolContext(a.getSource(), user.userId(), user.username(), a.getConversationId(), true);
            record(a, ctx, ActionOutcome.failed(reason), 0, "REJECTED");
            return view(saved);
        } catch (OptimisticLockingFailureException e) {
            throw new BizException(AiError.ACTION_STATE);
        }
    }

    /**
     * 启动时收尾：上次进程在执行中（已确认、还没写回结果）时退出的动作，执行结果不得而知，
     * 标成失败（原因「执行中断」），不重新执行——命令可能已经下发了，重来会重复下发。确认人到对应页面核实后再决定要不要重做。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterrupted() {
        String result = json.writeValueAsString(Map.of("message", Messages.get("ai.action.interrupted"),
                "data", Map.of()));
        Integer n = tx.execute(s -> repository.failInterrupted(startedAt, Instant.now(), result,
                PendingAction.Status.EXECUTING, PendingAction.Status.FAILED));
        if (n != null && n > 0) {
            log.warn("{} 个待确认动作在上次退出时正在执行，结果未知，已标成失败（执行中断），请人工核实", n);
        }
    }

    /** 每分钟把过期的动作作废。AI 关着时不跑。 */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void expire() {
        if (!props.isEnabled()) {
            return;
        }
        Integer n = tx.execute(s -> repository.expire(clock.instant(), PendingAction.Status.PENDING,
                PendingAction.Status.EXPIRED));
        if (n != null && n > 0) {
            log.info("{} 个待确认动作已过期", n);
        }
    }

    // ---------------- 内部 ----------------

    /** 本人的；或者有 ai:manage、并且发起人在自己的数据范围内（不受限的看全部）。 */
    private void checkOwner(PendingAction a, AuthPrincipal user) {
        boolean own = a.getUserId() != null && a.getUserId() == user.userId();
        if (own) {
            return;
        }
        if (!guard.hasPermission(MANAGE)) {
            throw new BizException(AiError.ACTION_FORBIDDEN);
        }
        Set<Long> visible = visibleUsers(user.userId());
        if (visible != null && (a.getUserId() == null || !visible.contains(a.getUserId()))) {
            throw new BizException(AiError.ACTION_FORBIDDEN);
        }
    }

    /**
     * 当前用户数据范围内的用户 ID（所属组织在范围内），总含自己；不受限时返回 null（不过滤）。
     */
    private Set<Long> visibleUsers(long me) {
        DataScopeResolver r = scopes.getIfAvailable();
        DataScope scope = r == null ? DataScope.ALL : r.current();
        if (scope.unrestricted()) {
            return null;
        }
        Set<Long> out = new HashSet<>();
        out.add(me);
        if (!scope.orgIds().isEmpty()) {
            String marks = String.join(",", java.util.Collections.nCopies(scope.orgIds().size(), "?"));
            out.addAll(jdbc.queryForList("select id from eh_user where org_id in (" + marks + ")", Long.class,
                    scope.orgIds().toArray()));
        }
        return out;
    }

    private void checkOpen(PendingAction a) {
        if (a.getStatus() != PendingAction.Status.PENDING) {
            throw BizException.i18n(AiError.ACTION_STATE, "ai.action.state", String.valueOf(a.getStatus()));
        }
        if (a.getExpiresAt().isBefore(clock.instant())) {
            tx.executeWithoutResult(s -> repository.findById(a.getId()).ifPresent(x -> {
                x.setStatus(PendingAction.Status.EXPIRED);
                repository.save(x);
            }));
            throw new BizException(AiError.ACTION_EXPIRED);
        }
    }

    /** 抢占：PENDING → EXECUTING，同时写回确认人改过的参数。并发确认时只有一个能成功。 */
    private void claim(long id, JsonNode payload) {
        try {
            tx.executeWithoutResult(s -> {
                PendingAction x = find(id);
                if (x.getStatus() != PendingAction.Status.PENDING) {
                    throw new BizException(AiError.ACTION_STATE);
                }
                x.setStatus(PendingAction.Status.EXECUTING);
                x.setPayload(json.writeValueAsString(payload));
                repository.saveAndFlush(x);
            });
        } catch (OptimisticLockingFailureException e) {
            throw new BizException(AiError.ACTION_STATE);
        }
    }

    static JsonNode merge(JsonNode payload, JsonNode overrides, Set<String> editable) {
        if (overrides == null || overrides.isNull() || overrides.isMissingNode() || overrides.isEmpty()) {
            return payload;
        }
        if (!overrides.isObject() || !payload.isObject()) {
            throw BizException.badRequest(Messages.get("ai.action.editNotObject"));
        }
        ObjectNode merged = (ObjectNode) payload.deepCopy();
        for (Map.Entry<String, JsonNode> e : overrides.properties()) {
            if (!editable.contains(e.getKey())) {
                throw BizException.badRequest(Messages.get("ai.action.fieldLocked", e.getKey()));
            }
            merged.set(e.getKey(), e.getValue());
        }
        return merged;
    }

    private void record(PendingAction a, ToolContext ctx, ActionOutcome outcome, long durationMs) {
        record(a, ctx, outcome, durationMs, outcome.success() ? "CONFIRMED" : "FAILED");
    }

    private void record(PendingAction a, ToolContext ctx, ActionOutcome outcome, long durationMs, String result) {
        AiToolLog l = new AiToolLog();
        l.setSource(a.getSource() == null ? ToolSource.AGENT.name() : a.getSource().name());
        l.setConversationId(a.getConversationId());
        l.setUserId(ctx.userId());
        l.setUsername(ctx.username());
        l.setTool(a.getTool());
        l.setArguments("#" + a.getId());
        l.setOutcome(result);
        l.setSummary(abbreviate(Redactor.text(nz(outcome.message())), 480));
        l.setDurationMs(durationMs);
        l.setOccurredAt(clock.instant());
        logs.tool(l);
    }

    private PendingAction find(long id) {
        return repository.findById(id).orElseThrow(() -> new BizException(AiError.ACTION_NOT_FOUND));
    }

    public ActionView view(PendingAction a) {
        JsonNode payload = json.readTree(a.getPayload());
        Set<String> editable = registry.find(a.getTool()).filter(ConfirmableTool.class::isInstance)
                .map(t -> ((ConfirmableTool) t).editableFields(payload)).orElse(Set.of());
        return new ActionView(a.getId(), a.getTool(), a.getTitle(), a.getDetail(), payload, editable,
                a.getPermission(), a.getStatus(), a.getSource(), a.getUserId(), a.getUsername(), a.getConversationId(),
                a.getRefKey(), a.getExpiresAt(), a.getDecidedBy(), a.getDecidedAt(), a.getSuccess(),
                a.getResult() == null ? null : json.readTree(a.getResult()), a.getCreatedAt());
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String abbreviate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
