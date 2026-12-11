package io.github.xiaowuiot.env.platform.command;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.device.FrameMasks;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.ledger.Dau;
import io.github.xiaowuiot.env.platform.ledger.DauRepository;
import io.github.xiaowuiot.env.platform.ledger.LedgerSupport;
import io.github.xiaowuiot.env.platform.ledger.Site;
import io.github.xiaowuiot.env.platform.ledger.SiteRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 命令记录查询和临时抓包。命令记录、抓到的报文由接入节点写，这里只读；抓包任务由这里建。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class CommandService {

    private final CommandRecordRepository records;
    private final RawCaptureRepository captures;
    private final RawFrameRepository frames;
    private final DauRepository daus;
    private final LedgerSupport support;
    private final Clock clock;
    private final CommandEventRepository events;
    private final SiteRepository sites;
    private final JsonMapper json;

    /**
     * @param payload 下发参数 JSON（新密钥、新密码已打码），同 params
     * @param params  下发参数：字段 → 值
     * @param siteId  数采仪所在站点（数采仪删了或没挂站点为空）
     * @param events  时间线，只有详情接口给，列表里为空
     */
    public record CommandView(long id, Long dauId, String mn, String cn, String cnName, String qn, String status,
                              Integer qnRtn, Integer exeRtn, int attempts, int dataCount, String source,
                              String operator, Instant sentAt, Instant acceptedAt, Instant finishedAt, String error,
                              String payload, Map<String, String> params, Long siteId, String siteName,
                              List<EventView> events) {
    }

    /**
     * 时间线上的一步。
     *
     * @param kind    SENT / RESENT / QN_RTN / DATA / EXE_RTN / TIMEOUT / ERROR
     * @param summary 报文里的写法（不分语言），如 QnRtn=1
     * @param text    按当前语言的一句话
     */
    public record EventView(Instant at, String kind, String summary, Map<String, String> data, String text) {
    }

    /**
     * 命令记录的筛选。
     *
     * @param begin 下发时间不早于（ISO-8601）
     * @param end   下发时间早于
     */
    public record CommandQuery(Long dauId, Long siteId, String cn, String status, String source, Instant begin,
                               Instant end) {
    }

    /**
     * @param minutes   抓多久，默认 10 分钟，最长 24 小时
     * @param maxFrames 最多抓几帧，默认 1000，最多 10000
     */
    public record CaptureForm(@NotNull Long dauId, @Min(1) @Max(1440) Integer minutes,
                              @Min(1) @Max(10_000) Integer maxFrames) {
    }

    public record CaptureView(long id, long dauId, String mn, Instant startedAt, Instant endsAt, int maxFrames,
                              int frameCount, String createdBy, boolean active) {
    }

    /** @param decryptFailed 密文用登记的密钥解不开（密钥不同步），frame 里的密文段是十六进制 */
    public record FrameView(long id, Instant time, String direction, String frame, boolean crcOk, boolean decrypted,
                            boolean decryptFailed, String cn) {
    }

    // ---------------- 命令记录 ----------------

    @Transactional(readOnly = true)
    public PageResult<CommandView> page(Long dauId, PageQuery page) {
        return page(new CommandQuery(dauId, null, null, null, null, null, null), page);
    }

    @Transactional(readOnly = true)
    public PageResult<CommandView> page(CommandQuery q, PageQuery page) {
        if (q.dauId() != null) {
            loadDau(q.dauId());
        }
        if (q.siteId() != null) {
            support.site(q.siteId());
        }
        Specification<CommandRecord> spec = scope(support.scope()).and(Specs.eq("dauId", q.dauId()))
                .and(site(q.siteId()))
                .and(Specs.eq("cn", LedgerSupport.trim(q.cn())))
                .and(Specs.eq("status", LedgerSupport.upper(q.status())))
                .and(Specs.eq("source", LedgerSupport.upper(q.source())))
                .and(Specs.between("sentAt", q.begin(), q.end()));
        PageResult<CommandRecord> result = PageQuery.result(records.findAll(spec,
                page.pageable(Sort.by(Sort.Direction.DESC, "sentAt"))), r -> r);
        return new PageResult<>(views(result.items()), result.total(), result.page(), result.size());
    }

    private static Specification<CommandRecord> site(Long siteId) {
        if (siteId == null) {
            return Specification.unrestricted();
        }
        return (root, q, cb) -> {
            Subquery<Long> dq = q.subquery(Long.class);
            Root<Dau> d = dq.from(Dau.class);
            dq.select(d.get("id")).where(cb.equal(d.get("siteId"), siteId));
            return root.get("dauId").in(dq);
        };
    }

    /** 列表：数采仪、站点批量查。 */
    private List<CommandView> views(List<CommandRecord> list) {
        Set<Long> dauIds = list.stream().map(CommandRecord::getDauId).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, Long> siteOf = new HashMap<>();
        daus.findAllById(dauIds).forEach(d -> {
            if (d.getSiteId() != null) {
                siteOf.put(d.getId(), d.getSiteId());
            }
        });
        Map<Long, String> siteNames = new HashMap<>();
        sites.findAllById(new HashSet<>(siteOf.values())).forEach(s -> siteNames.put(s.getId(), s.getName()));
        return list.stream().map(r -> {
            Long siteId = r.getDauId() == null ? null : siteOf.get(r.getDauId());
            return view(r, siteId, siteId == null ? null : siteNames.get(siteId), null);
        }).toList();
    }

    @Transactional(readOnly = true)
    public CommandView get(long id) {
        CommandRecord r = records.findById(id)
                .orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.command")));
        // 数采仪已删除（查不到）的和没有数采仪的一样：只有不受限的用户能看
        Dau d = r.getDauId() == null ? null : daus.findById(r.getDauId()).orElse(null);
        if (d != null) {
            support.checkDau(d);
        } else if (!support.scope().unrestricted()) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.scope.noDevice"));
        }
        Long siteId = d == null ? null : d.getSiteId();
        String siteName = siteId == null ? null : sites.findById(siteId).map(Site::getName).orElse(null);
        List<EventView> timeline = events.findTop500ByCommandIdOrderByAtAscIdAsc(id).stream()
                .map(e -> eventView(e, map(e.getData()))).toList();
        return view(r, siteId, siteName, timeline);
    }

    private static Specification<CommandRecord> scope(DataScope scope) {
        if (scope.unrestricted()) {
            return Specification.unrestricted();
        }
        return (root, q, cb) -> {
            if (scope.orgIds().isEmpty()) {
                return cb.disjunction();
            }
            Subquery<Long> dq = q.subquery(Long.class);
            Root<Dau> d = dq.from(Dau.class);
            Subquery<Long> sq = q.subquery(Long.class);
            Root<Site> s = sq.from(Site.class);
            sq.select(s.get("id")).where(s.get("orgId").in(scope.orgIds()));
            dq.select(d.get("id")).where(d.get("siteId").in(sq));
            return root.get("dauId").in(dq);
        };
    }

    private CommandView view(CommandRecord r, Long siteId, String siteName, List<EventView> timeline) {
        return new CommandView(r.getId(), r.getDauId(), r.getMn(), r.getCn(), cnName(r.getCn()), r.getQn(),
                r.getStatus(), r.getQnRtn(), r.getExeRtn(), r.getAttempts(), r.getDataCount(), r.getSource(),
                r.getOperator(), r.getSentAt(), r.getAcceptedAt(), r.getFinishedAt(), r.getError(), r.getPayload(),
                map(r.getPayload()), siteId, siteName, timeline);
    }

    /** 接入层写的「字段 → 字符串」JSON；解析不了的给空。 */
    private Map<String, String> map(String text) {
        if (text == null || text.isBlank()) {
            return Map.of();
        }
        try {
            JsonNode node = json.readTree(text);
            Map<String, String> out = new LinkedHashMap<>();
            node.properties().forEach(e -> out.put(e.getKey(), e.getValue().isNull() ? null : e.getValue().asString()));
            return out;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    /** 时间线的一步，配上当前语言的说明。 */
    static EventView eventView(CommandEvent e, Map<String, String> data) {
        String text = switch (e.getKind()) {
            case "SENT" -> Messages.get("platform.cmd.event.SENT");
            case "RESENT" -> Messages.get("platform.cmd.event.RESENT", data.getOrDefault("attempt", "?"));
            case "QN_RTN" -> {
                String v = data.getOrDefault("QnRtn", "");
                yield Messages.get("platform.cmd.event.QN_RTN",
                        Messages.getOrDefault("platform.cmd.qnRtn." + v, v), v);
            }
            case "DATA" -> Messages.get("platform.cmd.event.DATA", e.getSummary());
            case "EXE_RTN" -> {
                if (data.containsKey("ExeRtn")) {
                    String v = data.get("ExeRtn");
                    yield Messages.get("platform.cmd.event.EXE_RTN",
                            Messages.getOrDefault("platform.cmd.exeRtn." + v, v), v);
                }
                yield Messages.get("platform.cmd.event.NOTIFIED");
            }
            case "TIMEOUT" -> Messages.get("platform.cmd.event.TIMEOUT");
            case "ERROR" -> Messages.get("platform.cmd.event.ERROR", e.getSummary());
            default -> e.getSummary();
        };
        return new EventView(e.getAt(), e.getKind(), e.getSummary(), data, text);
    }

    /** 命令名称（当前语言），没有登记的命令给编码本身。 */
    static String cnName(String cn) {
        return cn == null ? null : Messages.getOrDefault("platform.cn." + cn, cn);
    }

    private Dau loadDau(long dauId) {
        Dau d = daus.findById(dauId).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.dau")));
        support.checkDau(d);
        return d;
    }

    // ---------------- 临时抓包 ----------------

    @Transactional
    public long capture(CaptureForm form) {
        Dau d = loadDau(form.dauId());
        if (d.getMn() == null) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.dau.mnRequired");
        }
        // 锁住这台数采仪的行：同时两个请求不会各建一个任务
        daus.lockById(d.getId());
        Instant now = clock.instant();
        for (RawCapture existing : captures.findByDauIdAndEndsAtAfter(d.getId(), now)) {
            if (existing.getFrameCount() < existing.getMaxFrames()) {
                throw new CaptureActiveException(existing.getId());
            }
        }
        RawCapture c = new RawCapture();
        c.setId(Ids.next());
        c.setDauId(d.getId());
        c.setMn(d.getMn());
        c.setStartedAt(now);
        c.setEndsAt(now.plus(Duration.ofMinutes(form.minutes() == null ? 10 : form.minutes())));
        c.setMaxFrames(form.maxFrames() == null ? 1000 : form.maxFrames());
        c.setCreatedBy(SecurityContexts.operatorName());
        c.setCreatedAt(now);
        captures.save(c);
        // 让接入层马上读到新的抓包任务
        support.invalidateAfterCommit(d.getMn());
        return c.getId();
    }

    @Transactional(readOnly = true)
    public List<CaptureView> captures(long dauId) {
        loadDau(dauId);
        Instant now = clock.instant();
        return captures.findTop50ByDauIdOrderByStartedAtDesc(dauId).stream().map(c -> new CaptureView(c.getId(),
                c.getDauId(), c.getMn(), c.getStartedAt(), c.getEndsAt(), c.getMaxFrames(), c.getFrameCount(),
                c.getCreatedBy(), now.isBefore(c.getEndsAt()) && c.getFrameCount() < c.getMaxFrames())).toList();
    }

    @Transactional(readOnly = true)
    public List<FrameView> frames(long captureId) {
        RawCapture c = captures.findById(captureId)
                .orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.capture")));
        loadDau(c.getDauId());
        // 访问密码：有 dau:key 的给原文，其他打码（库里保留原文）
        boolean plain = support.canSeePassword();
        return frames.findTop5000ByCaptureIdOrderByIdDesc(captureId).stream().map(f -> new FrameView(f.getId(),
                f.getReceivedAt(), f.getDirection(), plain ? f.getFrame() : FrameMasks.maskPassword(f.getFrame()),
                f.isCrcOk(), f.isDecrypted(), f.isDecryptFailed(), f.getCn())).toList();
    }

    /** 同一台数采仪已经有进行中的抓包任务（409），带上那个任务的 ID。 */
    public static final class CaptureActiveException extends BizException {

        private final long captureId;

        CaptureActiveException(long captureId) {
            super(CommonError.CONFLICT, Messages.get("platform.capture.active", String.valueOf(captureId)));
            this.captureId = captureId;
        }

        public long captureId() {
            return captureId;
        }
    }
}
