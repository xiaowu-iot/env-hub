package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.DataType;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.LinkMode;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.Mode;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.TargetStatus;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * 一个上级平台的运行时：连接（每台一条或共用一条）、每条绑定一个发送通道（{@link ForwardLane}），汇总链路状态，
 * 处理上级发来的请求。
 * <p>
 * 上级的请求（本平台这时是「现场机」，按附录 C 回）：
 * <ul>
 *   <li>2051 / 2061 / 2031 提取历史数据：9011 → 从本地库组包逐条回（新 QN、不要求应答）→ 9012（没有数据 ExeRtn=100）。
 *       9011、9012 沿用请求的 QN，数据包每包新 QN，和 2017、2025 附录 C 的示例一致。时间段超过上限（分钟 31 天、小时 1 年、
 *       日 5 年）回 9012 条件错误；每条链路同时只处理一个提取请求，正在处理时再来的回 9011 QnRtn=2</li>
 *   <li>1011 取现场机时间：9011 → 1011（SystemTime，平台当前时间）→ 9012</li>
 *   <li>1014 上级下发新密钥（附录 A.3.2）：只认重组、目标为 2025、并且这一帧是用当前上级密钥加密的；
 *       9011 → 保存新密钥 → 9012。不满足的回 9011 QnRtn=2（明文 1014 不能换掉加密链路的密钥）</li>
 *   <li>其他：9011 QnRtn=2（请求被拒绝）；MN 不认识回 QnRtn=4，密码不对回 QnRtn=3</li>
 * </ul>
 * 上级请求各开一个虚拟线程处理，同一个上级平台同时最多处理
 * {@code eh.integration.forward.max-upstream-requests} 个（默认 8），多出来的直接回 QnRtn=2。
 */
@Slf4j
final class TargetRuntime implements UpstreamLink.Listener {

    private static final Pattern KEY = Pattern.compile("[0-9a-zA-Z]{16}");
    private final AtomicInteger inFlight = new AtomicInteger();
    /** 每条链路正在处理的提取请求（同时只处理一个） */
    private final Map<UpstreamLink, Semaphore> extracting = new ConcurrentHashMap<>();

    private final ForwardTarget target;
    private final ForwardContext ctx;
    private final List<ForwardLane> lanes = new ArrayList<>();
    private final Map<Long, ForwardLane> byBinding = new LinkedHashMap<>();
    private final Map<String, ForwardLane> byMn = new LinkedHashMap<>();
    private final List<UpstreamLink> links = new ArrayList<>();
    private volatile Instant lastSuccessAt;
    private volatile boolean stopped;

    TargetRuntime(ForwardTarget target, ForwardContext ctx) {
        this.target = target;
        this.ctx = ctx;
    }

    ForwardTarget target() {
        return target;
    }

    Mode mode() {
        return target.modeEnum();
    }

    /** 目标要求加密：重组、目标 2025、开了加密。 */
    boolean encrypt() {
        return mode() == Mode.REBUILD && target.isEncrypt() && "2025".equals(target.getTargetVersion());
    }

    // ======================= 组装 =======================

    /** 加一条绑定（启动前调用）。 */
    void add(ForwardLane lane) {
        lanes.add(lane);
        byBinding.put(lane.bindingId(), lane);
        if (lane.mn() != null) {
            byMn.put(lane.mn(), lane);
        }
    }

    Collection<ForwardLane> lanes() {
        return Collections.unmodifiableList(lanes);
    }

    ForwardLane lane(long bindingId) {
        return byBinding.get(bindingId);
    }

    void start() {
        if (target.linkModeEnum() == LinkMode.SHARED) {
            UpstreamLink link = newLink(target.getName(), lanes);
            lanes.forEach(l -> l.attach(link));
            links.add(link);
        } else {
            for (ForwardLane lane : lanes) {
                UpstreamLink link = newLink(target.getName() + "/" + lane.mn(), List.of(lane));
                lane.attach(link);
                links.add(link);
            }
        }
        lanes.forEach(ForwardLane::start);
        links.forEach(UpstreamLink::start);
    }

    void stop() {
        stopped = true;
        links.forEach(UpstreamLink::close);
        lanes.forEach(ForwardLane::stop);
    }

    private UpstreamLink newLink(String name, List<ForwardLane> served) {
        List<ForwardLane> mine = List.copyOf(served);
        Hj212Codecs.KeyLookup keys = mn -> {
            ForwardLane l = byMn.get(mn);
            return l == null ? List.of() : l.keys();
        };
        return new UpstreamLink(new UpstreamLink.Config(name, target.getHost(), target.getPort(),
                target.getHeartbeatSec(), target.isWaitAck(), ctx.props().getConnectTimeout()), ctx.group(), ctx.guard(),
                ctx.reconnectBackoff(), ctx.clock(), this, keys, () -> heartbeats(mine), ctx.qn());
    }

    private static List<UpstreamLink.Heartbeat> heartbeats(List<ForwardLane> lanes) {
        List<UpstreamLink.Heartbeat> out = new ArrayList<>(lanes.size());
        for (ForwardLane l : lanes) {
            FrameComposer.Identity id = l.identity();
            if (id != null && l.mn() != null) {
                out.add(new UpstreamLink.Heartbeat(l.mn(), id.password(), id.st(), id.version()));
            }
        }
        return out;
    }

    // ======================= 事件 =======================

    void wake(long bindingId) {
        ForwardLane l = byBinding.get(bindingId);
        if (l != null) {
            l.wake();
        }
    }

    /** 这条绑定现在连着上级（进队时用来判断算不算补发）。 */
    boolean connected(ForwardLane lane) {
        UpstreamLink l = lane.link();
        return l != null && l.connected();
    }

    void sent() {
        lastSuccessAt = ctx.clock().instant();
    }

    void failed() {
        // 失败计数从队列表里统计，这里不重复记
    }

    Instant lastSuccessAt() {
        return lastSuccessAt;
    }

    @Override
    public void onConnected(UpstreamLink link) {
        for (ForwardLane l : lanes) {
            if (l.link() == link) {
                l.wake();
            }
        }
    }

    @Override
    public void onDisconnected(UpstreamLink link) {
        // 发送通道在等应答的会以链路断开结束，自己放回积压
    }

    @Override
    public void onRequest(UpstreamLink link, Hj212Packet request) {
        if (!tryStartRequest()) {
            log.debug("HJ 212 转发 {}：上级请求太多，拒绝 {}", target.getName(), request.getCn());
            // 在 IO 线程里，只发不等
            link.write(Hj212Format.frameBytes(Hj212Format.format(request.reply(Hj212Commands.REQUEST_ACK)
                    .putParam("QnRtn", String.valueOf(Hj212Commands.QN_REJECTED))), null));
            return;
        }
        Thread.ofVirtual().name("eh-forward-request").start(() -> {
            try {
                handle(link, request);
            } catch (RuntimeException e) {
                log.warn("HJ 212 转发 {}：处理上级请求 {} 出错：{}", target.getName(), request.getCn(), e.toString());
            } finally {
                finishRequest();
            }
        });
    }

    /** 占一个处理名额；同时在处理的已经到上限（{@code max-upstream-requests}，至少 1）时返回 false。 */
    boolean tryStartRequest() {
        if (inFlight.incrementAndGet() > Math.max(1, ctx.props().getMaxUpstreamRequests())) {
            inFlight.decrementAndGet();
            return false;
        }
        return true;
    }

    void finishRequest() {
        inFlight.decrementAndGet();
    }

    // ======================= 上级的请求 =======================

    void handle(UpstreamLink link, Hj212Packet p) {
        if (stopped) {
            return;
        }
        ForwardLane lane = byMn.get(p.getMn());
        if (lane == null || lane.link() != link) {
            reply9011(link, p, Hj212Commands.QN_BAD_MN);
            return;
        }
        FrameComposer.Identity id = lane.loadIdentity();
        if (id == null || !Objects.equals(id.password(), p.getPw())) {
            reply9011(link, p, Hj212Commands.QN_BAD_PW);
            return;
        }
        switch (p.getCn()) {
            case Hj212Commands.MINUTE, Hj212Commands.HOUR, Hj212Commands.DAY -> extract(link, lane, id, p);
            case Hj212Commands.GET_TIME -> systemTime(link, p);
            case Hj212Commands.SECRET_KEY -> rotateKey(link, lane, id, p);
            default -> reply9011(link, p, Hj212Commands.QN_REJECTED);
        }
    }

    private void extract(UpstreamLink link, ForwardLane lane, FrameComposer.Identity id, Hj212Packet p) {
        Semaphore busy = extracting.computeIfAbsent(link, l -> new Semaphore(1));
        if (!busy.tryAcquire()) {
            // 这条链路上一个提取还没回完：不排队，让上级稍后再取
            reply9011(link, p, Hj212Commands.QN_REJECTED);
            return;
        }
        try {
            extractNow(link, lane, id, p);
        } finally {
            busy.release();
        }
    }

    private void extractNow(UpstreamLink link, ForwardLane lane, FrameComposer.Identity id, Hj212Packet p) {
        reply9011(link, p, Hj212Commands.QN_READY);
        Instant begin = time(p.getParam("BeginTime"));
        Instant end = time(p.getParam("EndTime"));
        DataType type = DataType.ofCn(p.getCn());
        if (begin == null || end == null || end.isBefore(begin)
                || Duration.between(begin, end).compareTo(type.maxSpan()) > 0) {
            reply9012(link, p, Hj212Commands.EXE_BAD_CONDITION);
            return;
        }
        ForwardDevices.Dau dau = lane.dau();
        FrameComposer.Rules rules = replyRules(lane, id);
        boolean encrypt = mode() == Mode.REBUILD ? encrypt()
                : id.key() != null && !"NONE".equals(dau.encryptMode()) && id.version() >= Hj212Packet.VERSION_2025;
        int sent = 0;
        for (HistoryReader.Record r : ctx.history().read(dau.id(), type, begin, end, ctx.props().getExtractMaxRows())) {
            FrameComposer.Draft d = FrameComposer.rebuild(p.getCn(), r.dataTime(), r.values(), dau.version(), dau.st(),
                    false, rules, ctx.protocolZone(), ctx.qn());
            if (d == null) {
                continue;
            }
            try {
                for (FrameComposer.Outgoing f : FrameComposer.composeRebuild(d.segment(), lane.mn(), false, id, false,
                        encrypt, ctx.qn())) {
                    link.write(f.bytes()).get(ctx.props().getConnectTimeout().toMillis(), TimeUnit.MILLISECONDS);
                }
                sent++;
            } catch (FrameComposer.ComposeException e) {
                log.debug("HJ 212 转发 {}：提取历史数据组包失败 {}", target.getName(), e.getMessage());
            } catch (Exception e) {
                // 链路断了，不用再回 9012
                return;
            }
        }
        reply9012(link, p, sent > 0 ? Hj212Commands.EXE_SUCCESS : Hj212Commands.EXE_NO_DATA);
    }

    /** 回上级请求的数据：不要求应答，原样透传的按设备自己的版本、编码。 */
    private FrameComposer.Rules replyRules(ForwardLane lane, FrameComposer.Identity id) {
        if (mode() == Mode.REBUILD) {
            FrameComposer.Rules r = lane.rules();
            return new FrameComposer.Rules(r.targetVersion(), false, r.upstreamMn(), r.st(), r.factorFilter(),
                    r.codeMap());
        }
        return new FrameComposer.Rules(id.version(), false, lane.mn(), id.st(), null, null);
    }

    private void systemTime(UpstreamLink link, Hj212Packet p) {
        reply9011(link, p, Hj212Commands.QN_READY);
        Hj212Packet r = p.dataReply();
        r.putParam("SystemTime", FrameComposer.TIME.format(ctx.clock().instant().atZone(ctx.protocolZone())));
        write(link, r);
        reply9012(link, p, Hj212Commands.EXE_SUCCESS);
    }

    private void rotateKey(UpstreamLink link, ForwardLane lane, FrameComposer.Identity id, Hj212Packet p) {
        String newKey = p.getParam("NewSK");
        String created = p.getParam("SKCreateTime");
        // 只有重组、目标 2025 的链路有上级密钥；新密钥必须用当前上级密钥加密送来，明文 1014（中间人）不认
        boolean trusted = trustedKeyRotation(mode(), target.getTargetVersion(), p.isEncrypted(), p.getCipherKey(),
                id.key());
        if (!trusted || newKey == null || !KEY.matcher(newKey).matches()) {
            reply9011(link, p, Hj212Commands.QN_REJECTED);
            return;
        }
        reply9011(link, p, Hj212Commands.QN_READY);
        boolean ok = ctx.keys().saveUpstreamKey(lane.bindingId(), newKey, created);
        if (ok) {
            lane.rotated(newKey.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    ctx.clock().instant().plus(ctx.props().getPreviousKeyGrace()));
            log.info("HJ 212 转发 {}：上级为 {} 下发了新密钥", target.getName(), lane.mn());
        }
        reply9012(link, p, ok ? Hj212Commands.EXE_SUCCESS : Hj212Commands.EXE_FAILED);
    }

    /**
     * 上级下发的 1014 能不能信：重组、目标 2025（只有这种链路有上级密钥），并且这一帧是用当前上级密钥加密送来的。
     */
    static boolean trustedKeyRotation(Mode mode, String targetVersion, boolean encrypted, byte[] cipherKey,
                                      byte[] currentKey) {
        return mode == Mode.REBUILD && "2025".equals(targetVersion) && encrypted && currentKey != null
                && Arrays.equals(cipherKey, currentKey);
    }

    private void reply9011(UpstreamLink link, Hj212Packet p, int qnRtn) {
        write(link, p.reply(Hj212Commands.REQUEST_ACK).putParam("QnRtn", String.valueOf(qnRtn)));
    }

    private void reply9012(UpstreamLink link, Hj212Packet p, int exeRtn) {
        write(link, p.reply(Hj212Commands.EXEC_RESULT).putParam("ExeRtn", String.valueOf(exeRtn)));
    }

    private void write(UpstreamLink link, Hj212Packet r) {
        try {
            link.write(Hj212Format.frameBytes(Hj212Format.format(r), null))
                    .get(ctx.props().getConnectTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            log.debug("HJ 212 转发 {}：回上级 {} 失败：{}", target.getName(), r.getCn(), e.toString());
        }
    }

    private Instant time(String s) {
        if (s == null || s.length() < 14) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.substring(0, 14), FrameComposer.TIME).atZone(ctx.protocolZone()).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    // ======================= 状态 =======================

    /** 汇总的链路状态。 */
    record Health(TargetStatus status, LinkStatus.State linkState, int up, int total, Instant since,
                  Instant lastConnectedAt, String lastError) {
    }

    Health health() {
        Instant now = ctx.clock().instant();
        if (!target.isEnabled()) {
            return new Health(TargetStatus.DISABLED, LinkStatus.State.STOPPED, 0, 0, target.getUpdatedAt(), null, null);
        }
        if (links.isEmpty()) {
            return new Health(TargetStatus.CONNECTING, LinkStatus.State.STOPPED, 0, 0, target.getUpdatedAt(), null,
                    Messages.get("forward.link.noBinding"));
        }
        int up = 0;
        int down = 0;
        Instant lastConnected = null;
        Instant upSince = null;
        Instant downSince = null;
        UpstreamLink.Snapshot latestError = null;
        for (UpstreamLink l : links) {
            UpstreamLink.Snapshot s = l.snapshot();
            if (l.connected()) {
                up++;
                upSince = max(upSince, s.connectedAt());
            } else if (s.state() == UpstreamLink.State.DOWN || s.lastError() != null) {
                down++;
                downSince = max(downSince, l.downSince());
            }
            lastConnected = max(lastConnected, s.connectedAt());
            if (s.lastErrorAt() != null && (latestError == null || s.lastErrorAt().isAfter(latestError.lastErrorAt()))) {
                latestError = s;
            }
        }
        int total = links.size();
        String error = latestError == null ? null : latestError.lastError();
        if (up == total) {
            return new Health(TargetStatus.CONNECTED, LinkStatus.State.UP, up, total, upSince, lastConnected, error);
        }
        if (down == total) {
            return new Health(TargetStatus.DOWN, LinkStatus.State.DOWN, up, total, downSince, lastConnected, error);
        }
        if (down > 0) {
            return new Health(TargetStatus.DOWN, LinkStatus.State.DEGRADED, up, total, downSince, lastConnected, error);
        }
        return new Health(TargetStatus.CONNECTING, LinkStatus.State.DEGRADED, up, total, now, lastConnected, error);
    }

    private static Instant max(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        return b == null ? a : Collections.max(List.of(a, b), Comparator.naturalOrder());
    }
}
