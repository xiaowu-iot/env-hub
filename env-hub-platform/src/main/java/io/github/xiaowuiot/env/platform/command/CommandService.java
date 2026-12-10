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
import java.util.List;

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

    public record CommandView(long id, Long dauId, String mn, String cn, String cnName, String qn, String status,
                              Integer qnRtn, Integer exeRtn, int attempts, int dataCount, String source,
                              String operator, Instant sentAt, Instant acceptedAt, Instant finishedAt, String error,
                              String payload) {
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
        if (dauId != null) {
            loadDau(dauId);
        }
        Specification<CommandRecord> spec = scope(support.scope()).and(Specs.eq("dauId", dauId));
        return PageQuery.result(records.findAll(spec, page.pageable(Sort.by(Sort.Direction.DESC, "sentAt"))),
                CommandService::view);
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
        return view(r);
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

    static CommandView view(CommandRecord r) {
        return new CommandView(r.getId(), r.getDauId(), r.getMn(), r.getCn(), cnName(r.getCn()), r.getQn(),
                r.getStatus(), r.getQnRtn(), r.getExeRtn(), r.getAttempts(), r.getDataCount(), r.getSource(),
                r.getOperator(), r.getSentAt(), r.getAcceptedAt(), r.getFinishedAt(), r.getError(), r.getPayload());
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
