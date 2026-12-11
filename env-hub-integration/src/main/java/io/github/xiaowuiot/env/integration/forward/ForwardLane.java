package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.DataType;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.Mode;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 一条转发绑定（一台数采仪 → 一个上级平台）的发送通道：在自己的虚拟线程里按数据时间先后从队列取出来发，保证同一台设备的数据
 * 按顺序到上级。
 * <ul>
 *   <li>不等应答：写出去就记 SENT</li>
 *   <li>等应答（Flag 的 D 位）：写出去等 9014，超时原样重发（同一 QN，6.2）几次；还没有算这一轮失败，按退避再试，
 *   失败轮数到上限进死信。一条没确认之前不发下一条</li>
 *   <li>链路断了：这一条放回积压（不算失败），恢复后按补发处理（2025 目标新 QN、RF=1）</li>
 * </ul>
 */
@Slf4j
final class ForwardLane {

    private static final Duration IDLE_WAIT = Duration.ofSeconds(30);
    private static final Duration IDENTITY_TTL = Duration.ofSeconds(60);

    private final TargetRuntime runtime;
    private final ForwardContext ctx;
    private final ForwardBinding binding;
    private final ForwardDevices.Dau dau;
    private final Set<DataType> types;
    private final FrameComposer.Rules rules;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition signal = lock.newCondition();

    private volatile UpstreamLink link;
    private volatile FrameComposer.Identity identity;
    private volatile Instant identityAt;
    private volatile byte[] previousKey;
    private volatile Instant previousKeyUntil;
    private volatile boolean running;
    private volatile boolean woken;
    private Thread thread;

    ForwardLane(TargetRuntime runtime, ForwardContext ctx, ForwardBinding binding, ForwardDevices.Dau dau,
                Set<DataType> types, FrameComposer.Rules rules, FrameComposer.Identity identity, byte[] previousKey,
                Instant previousKeyUntil) {
        this.runtime = runtime;
        this.ctx = ctx;
        this.binding = binding;
        this.dau = dau;
        this.types = types;
        this.rules = rules;
        this.identity = identity;
        this.identityAt = identity == null ? null : ctx.clock().instant();
        this.previousKey = previousKey;
        this.previousKeyUntil = previousKeyUntil;
    }

    // ======================= 属性 =======================

    long bindingId() {
        return binding.getId();
    }

    TargetRuntime runtime() {
        return runtime;
    }

    long dauId() {
        return dau.id();
    }

    ForwardDevices.Dau dau() {
        return dau;
    }

    Mode mode() {
        return runtime.mode();
    }

    /** 在上级那里用的 MN：重组是上级 MN，原样透传是设备自己的。 */
    String mn() {
        return mode() == Mode.REBUILD ? binding.getUpstreamMn() : dau.mn();
    }

    boolean accepts(DataType type) {
        return types.contains(type);
    }

    FrameComposer.Rules rules() {
        return rules;
    }

    UpstreamLink link() {
        return link;
    }

    void attach(UpstreamLink link) {
        this.link = link;
    }

    /** 当前身份（心跳、校验上级请求的密码用）；原样透传还没加载过时为空。 */
    FrameComposer.Identity identity() {
        return identity;
    }

    /** 解上级下行报文（1014）用的密钥：当前的在前，过渡期内的上一把在后。 */
    List<byte[]> keys() {
        List<byte[]> out = new ArrayList<>(2);
        FrameComposer.Identity id = identity;
        if (id != null && id.key() != null) {
            out.add(id.key());
        }
        Instant until = previousKeyUntil;
        if (previousKey != null && until != null && until.isAfter(ctx.clock().instant())) {
            out.add(previousKey);
        }
        return out;
    }

    /** 上级 1014 换钥成功后：新密钥立即用于加密，旧的留一段时间解晚到的下行报文。 */
    void rotated(byte[] newKey, Instant previousUntil) {
        FrameComposer.Identity id = identity;
        previousKey = id == null ? null : id.key();
        previousKeyUntil = previousUntil;
        if (id != null) {
            identity = new FrameComposer.Identity(id.mn(), id.password(), id.st(), id.version(), newKey);
        }
    }

    /** 原样透传：设备的密码、密钥会在台账里改，定时重新加载。 */
    FrameComposer.Identity loadIdentity() {
        FrameComposer.Identity id = identity;
        Instant at = identityAt;
        if (mode() == Mode.REBUILD && id != null) {
            return id;
        }
        if (id == null || at == null || at.plus(IDENTITY_TTL).isBefore(ctx.clock().instant())) {
            id = ctx.devices().find(dau.id()).map(ctx.devices()::identity).orElse(id);
            identity = id;
            identityAt = ctx.clock().instant();
        }
        return id;
    }

    // ======================= 线程 =======================

    void start() {
        running = true;
        thread = Thread.ofVirtual().name("eh-forward-" + binding.getId()).start(this::loop);
    }

    void stop() {
        running = false;
        wake();
        Thread t = thread;
        if (t != null) {
            t.interrupt();
            try {
                t.join(Duration.ofSeconds(5));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** 有新数据进队或链路恢复了。 */
    void wake() {
        lock.lock();
        try {
            woken = true;
            signal.signalAll();
        } finally {
            lock.unlock();
        }
    }

    private void await(Duration d) throws InterruptedException {
        lock.lock();
        try {
            if (!woken && running) {
                signal.await(Math.max(1, d.toMillis()), TimeUnit.MILLISECONDS);
            }
            woken = false;
        } finally {
            lock.unlock();
        }
    }

    private void loop() {
        try {
            loadIdentity();
        } catch (RuntimeException e) {
            log.warn("HJ 212 转发：加载数采仪 {} 的档案失败：{}", dau.mn(), e.toString());
        }
        while (running) {
            try {
                UpstreamLink l = link;
                if (l == null || !l.connected()) {
                    await(IDLE_WAIT);
                    continue;
                }
                Instant now = ctx.clock().instant();
                List<OutboxStore.Row> rows = ctx.store().due(binding.getId(), now, ctx.props().getFetchSize());
                if (rows.isEmpty()) {
                    Duration wait = ctx.store().nextDue(binding.getId())
                            .map(t -> Duration.between(ctx.clock().instant(), t)).orElse(IDLE_WAIT);
                    await(wait.compareTo(IDLE_WAIT) > 0 ? IDLE_WAIT : wait.isNegative() ? Duration.ofMillis(50) : wait);
                    continue;
                }
                for (OutboxStore.Row r : rows) {
                    if (!running || !l.connected()) {
                        break;
                    }
                    send(l, r);
                }
            } catch (InterruptedException e) {
                if (!running) {
                    return;
                }
            } catch (RuntimeException e) {
                log.warn("HJ 212 转发 {} 发送出错：{}", binding.getId(), e.toString());
                try {
                    await(Duration.ofSeconds(2));
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    // ======================= 发送一条 =======================

    private void send(UpstreamLink l, OutboxStore.Row r) throws InterruptedException {
        Instant now = ctx.clock().instant();
        int attempts = r.attempts() + 1;
        List<FrameComposer.Outgoing> frames;
        try {
            frames = compose(r);
        } catch (FrameComposer.ComposeException e) {
            fail(r, attempts, Messages.get("forward.error." + e.getMessage()));
            return;
        } catch (RuntimeException e) {
            fail(r, attempts, Messages.get("forward.error.compose", String.valueOf(e.getMessage())));
            return;
        }
        boolean needAck = frames.stream().anyMatch(FrameComposer.Outgoing::needAck);
        String firstQn = frames.getFirst().qn();
        if (!needAck) {
            try {
                for (FrameComposer.Outgoing f : frames) {
                    l.write(f.bytes()).get(ctx.props().getConnectTimeout().toMillis(), TimeUnit.MILLISECONDS);
                }
            } catch (ExecutionException | TimeoutException e) {
                ctx.store().requeue(r.id(), cause(e), ctx.clock().instant());
                return;
            }
            ctx.store().markSent(r.id(), firstQn, attempts, now);
            runtime.sent();
            return;
        }
        List<CompletableFuture<Void>> acks = new ArrayList<>(frames.size());
        for (FrameComposer.Outgoing f : frames) {
            acks.add(l.expectAck(f.mn(), f.qn()));
        }
        ctx.store().markInFlight(r.id(), firstQn, attempts, now);
        long timeout = runtime.target().getAckTimeoutSec() * 1000L;
        int rounds = 1 + Math.max(0, runtime.target().getResendCount());
        try {
            for (int round = 0; round < rounds; round++) {
                for (int i = 0; i < frames.size(); i++) {
                    if (!acks.get(i).isDone()) {
                        l.write(frames.get(i).bytes());
                    }
                }
                try {
                    CompletableFuture.allOf(acks.toArray(CompletableFuture[]::new)).get(timeout, TimeUnit.MILLISECONDS);
                    ctx.store().markAcked(r.id(), ctx.clock().instant());
                    runtime.sent();
                    return;
                } catch (TimeoutException e) {
                    // 原样重发：同一 QN，不带 RF（6.2 超时重发，和补发不同）
                }
            }
        } catch (ExecutionException e) {
            ctx.store().requeue(r.id(), cause(e), ctx.clock().instant());
            return;
        } finally {
            for (FrameComposer.Outgoing f : frames) {
                l.cancelAck(f.mn(), f.qn());
            }
        }
        fail(r, attempts, Messages.get("forward.error.ackTimeout", String.valueOf(rounds)));
    }

    private List<FrameComposer.Outgoing> compose(OutboxStore.Row r) {
        if (mode() == Mode.RAW) {
            FrameComposer.Identity id = loadIdentity();
            if (id == null) {
                throw new FrameComposer.ComposeException("missing-device");
            }
            return FrameComposer.composeRaw(r.frame(), r.deviceEncrypted(), r.refill(), id,
                    runtime.target().isWaitAck(), ctx.qn());
        }
        FrameComposer.Identity id = identity;
        if (id == null) {
            throw new FrameComposer.ComposeException("missing-password");
        }
        return FrameComposer.composeRebuild(r.frame(), r.upstreamMn(), r.refill(), id, runtime.target().isWaitAck(),
                runtime.encrypt(), ctx.qn());
    }

    private void fail(OutboxStore.Row r, int attempts, String error) {
        Instant now = ctx.clock().instant();
        boolean dead = attempts >= Math.max(1, runtime.target().getMaxAttempts());
        Instant next = now.plus(ctx.retryBackoff().delay(attempts));
        ctx.store().markFailed(r.id(), attempts, dead, next, error, now);
        runtime.failed();
        log.debug("HJ 212 转发 {} 第 {} 次失败{}：{}", r.id(), attempts, dead ? "，进死信" : "", error);
    }

    private static String cause(Exception e) {
        Throwable t = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
        return t.getMessage() != null ? t.getMessage() : t.toString();
    }

    /** 报文版本号：重组跟目标，原样透传跟设备。 */
    int version() {
        FrameComposer.Identity id = identity;
        return id != null ? id.version() : VersionBridge.code(dau.version());
    }

    boolean is2025() {
        return version() >= Hj212Packet.VERSION_2025;
    }
}
