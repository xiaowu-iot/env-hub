package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.integration.support.Backoff;
import io.github.xiaowuiot.env.integration.support.OutboundGuard;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.timeout.IdleState;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.concurrent.ScheduledFuture;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * 到上级平台的一条 TCP 连接，本平台在这条连接上扮演「现场机」。
 * <pre>
 * CONNECTING ──连上──▶ CONNECTED ──断开 / 出错──▶ DOWN ──退避到期──▶ CONNECTING
 *                         │ 按间隔发 9015 心跳（2025）
 *                         │ 收到 9014 / 9013：交给等应答的发送方
 *                         │ 收到上级的请求（提取历史数据、取时间、换钥……）：交给 {@link Listener#onRequest}
 * </pre>
 * 断线指数退避重连（带抖动）；连接前先在虚拟线程里解析地址并过出站检查（{@link OutboundGuard}），再连检查过的那个 IP。
 * Netty 回调都在 IO 线程上，这里不查库；要查库的活由监听方转到虚拟线程。
 */
@Slf4j
final class UpstreamLink {

    enum State {CONNECTING, CONNECTED, DOWN, CLOSED}

    /** 链路的事件。 */
    interface Listener {
        void onConnected(UpstreamLink link);

        void onDisconnected(UpstreamLink link);

        /** 上级发来的请求（9011~9014 以外的），在 IO 线程上调用，实现方不能阻塞。 */
        void onRequest(UpstreamLink link, Hj212Packet request);
    }

    /** 心跳用的身份（每个 MN 一条），只对 2025 版。 */
    record Heartbeat(String mn, String password, String st, int version) {
    }

    /**
     * @param heartbeatSec 心跳间隔，0 不发
     * @param waitAck      心跳要不要上级回 9013（D 位）；要的话长时间没收到任何东西就断开重连
     */
    record Config(String name, String host, int port, int heartbeatSec, boolean waitAck, Duration connectTimeout) {
    }

    /** 链路的状态快照。 */
    record Snapshot(State state, Instant since, Instant connectedAt, String lastError, Instant lastErrorAt) {
    }

    /** 链路断了：等应答的、待写的都以它结束。 */
    static final class LinkDownException extends RuntimeException {
        LinkDownException(String message) {
            super(message, null, false, false);
        }
    }

    private final Config config;
    private final EventLoopGroup group;
    private final OutboundGuard guard;
    private final Backoff backoff;
    private final Clock clock;
    private final Listener listener;
    private final Hj212Codecs.KeyLookup keys;
    private final Supplier<List<Heartbeat>> heartbeats;
    private final Supplier<String> qn;
    private final AtomicInteger reconnects = new AtomicInteger();
    private final Map<String, CompletableFuture<Void>> acks = new ConcurrentHashMap<>();

    private volatile Channel channel;
    private volatile State state = State.CONNECTING;
    private volatile Instant since;
    private volatile Instant connectedAt;
    /** 从什么时候起没连上（启动时刻或上次断开的时刻），连着时为空 */
    private volatile Instant downSince;
    private volatile String lastError;
    private volatile Instant lastErrorAt;
    private volatile boolean closed;
    private volatile ScheduledFuture<?> heartbeatTask;

    UpstreamLink(Config config, EventLoopGroup group, OutboundGuard guard, Backoff backoff, Clock clock,
                 Listener listener, Hj212Codecs.KeyLookup keys, Supplier<List<Heartbeat>> heartbeats,
                 Supplier<String> qn) {
        this.config = config;
        this.group = group;
        this.guard = guard;
        this.backoff = backoff;
        this.clock = clock;
        this.listener = listener;
        this.keys = keys;
        this.heartbeats = heartbeats;
        this.qn = qn;
        this.since = clock.instant();
        this.downSince = since;
    }

    // ======================= 生命周期 =======================

    void start() {
        connect();
    }

    void close() {
        if (closed) {
            return;
        }
        closed = true;
        setState(State.CLOSED);
        Channel ch = channel;
        if (ch != null) {
            ch.close();
        }
        failAcks(Messages.get("forward.link.closed"));
    }

    private void connect() {
        if (closed) {
            return;
        }
        setState(State.CONNECTING);
        guard.resolveAsync(config.host(), config.port()).whenComplete((address, e) -> {
            if (e != null) {
                error(Messages.get("forward.link.unresolved", config.host(), OutboundGuard.describe(e)));
                scheduleReconnect();
            } else {
                connectTo(address);
            }
        });
    }

    private void connectTo(InetSocketAddress address) {
        if (closed) {
            return;
        }
        new Bootstrap().group(group).channel(NioSocketChannel.class)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) config.connectTimeout().toMillis())
                .option(ChannelOption.TCP_NODELAY, true)
                .option(ChannelOption.SO_KEEPALIVE, true)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        int hb = config.heartbeatSec();
                        int readerIdle = hb > 0 && config.waitAck() ? hb * 3 + 10 : 0;
                        ch.pipeline().addLast(new IdleStateHandler(readerIdle, 0, 0, TimeUnit.SECONDS));
                        // 本平台是现场机一侧：收到的是上级的下行报文，1014 用上级密钥解密
                        Hj212Codecs.addTo(ch.pipeline(), keys, Hj212Codecs.Role.DEVICE,
                                Hj212Codecs.PlaintextPolicy.ACCEPT_WITH_ANOMALY);
                        ch.pipeline().addLast(new Handler());
                    }
                })
                .connect(address)
                .addListener((ChannelFuture f) -> {
                    if (!f.isSuccess()) {
                        error(Messages.get("forward.link.connectFailed", config.host(), String.valueOf(config.port()),
                                String.valueOf(f.cause().getMessage())));
                        scheduleReconnect();
                    }
                });
    }

    private void scheduleReconnect() {
        if (closed) {
            return;
        }
        setState(State.DOWN);
        Duration delay = backoff.delay(reconnects.incrementAndGet());
        group.schedule(this::connect, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    // ======================= 发送 =======================

    boolean connected() {
        Channel ch = channel;
        return state == State.CONNECTED && ch != null && ch.isActive();
    }

    /** 写一帧；链路没连上时立即以 {@link LinkDownException} 结束。 */
    CompletableFuture<Void> write(byte[] frame) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Channel ch = channel;
        if (!connected() || ch == null) {
            done.completeExceptionally(new LinkDownException(Messages.get("forward.link.notConnected")));
            return done;
        }
        ch.writeAndFlush(Unpooled.wrappedBuffer(frame)).addListener((ChannelFuture f) -> {
            if (f.isSuccess()) {
                done.complete(null);
            } else {
                done.completeExceptionally(new LinkDownException(String.valueOf(f.cause().getMessage())));
            }
        });
        return done;
    }

    /** 等上级对这条（MN + QN）的应答（9014 数据应答或 9013 通知应答）。要在写出之前登记。 */
    CompletableFuture<Void> expectAck(String mn, String qn) {
        CompletableFuture<Void> f = new CompletableFuture<>();
        if (!connected()) {
            f.completeExceptionally(new LinkDownException(Messages.get("forward.link.notConnected")));
            return f;
        }
        acks.put(key(mn, qn), f);
        f.whenComplete((v, e) -> acks.remove(key(mn, qn), f));
        return f;
    }

    void cancelAck(String mn, String qn) {
        CompletableFuture<Void> f = acks.remove(key(mn, qn));
        if (f != null) {
            f.cancel(false);
        }
    }

    private static String key(String mn, String qn) {
        return mn + "|" + qn;
    }

    private void failAcks(String reason) {
        LinkDownException e = new LinkDownException(reason);
        acks.values().forEach(f -> f.completeExceptionally(e));
        acks.clear();
    }

    private void sendHeartbeats(Channel ch) {
        if (!ch.isActive()) {
            return;
        }
        for (Heartbeat h : heartbeats.get()) {
            if (h.version() < Hj212Packet.VERSION_2025) {
                // 9015 是 2025 新增的，不发给 2017 的上级
                continue;
            }
            Hj212Packet p = new Hj212Packet().setQn(qn.get()).setSt(h.st()).setCn(Hj212Commands.HEARTBEAT)
                    .setPw(h.password()).setMn(h.mn()).setFlag(FrameComposer.flag(h.version(), config.waitAck()));
            ch.write(Unpooled.wrappedBuffer(Hj212Format.frameBytes(Hj212Format.format(p), null)));
        }
        ch.flush();
    }

    // ======================= 状态 =======================

    Snapshot snapshot() {
        return new Snapshot(state, since, connectedAt, lastError, lastErrorAt);
    }

    State state() {
        return state;
    }

    /** 从什么时候起没连上；连着时为空。 */
    Instant downSince() {
        return downSince;
    }

    String name() {
        return config.name();
    }

    private void setState(State s) {
        if (state != s) {
            state = s;
            since = clock.instant();
        }
    }

    private void error(String message) {
        lastError = message;
        lastErrorAt = clock.instant();
        log.debug("HJ 212 转发 {}：{}", config.name(), message);
    }

    // ======================= Netty =======================

    private final class Handler extends SimpleChannelInboundHandler<Hj212Packet> {

        @Override
        public void channelActive(ChannelHandlerContext c) {
            Channel ch = c.channel();
            if (closed) {
                ch.close();
                return;
            }
            channel = ch;
            if (closed) {
                // 和 close() 赛跑：它可能在上面的判断之后、赋值之前读过 channel
                ch.close();
                return;
            }
            connectedAt = clock.instant();
            downSince = null;
            reconnects.set(0);
            setState(State.CONNECTED);
            log.info("HJ 212 转发 {} 已连上 {}:{}", config.name(), config.host(), config.port());
            int hb = config.heartbeatSec();
            if (hb > 0) {
                heartbeatTask = ch.eventLoop().scheduleAtFixedRate(() -> sendHeartbeats(ch), hb, hb, TimeUnit.SECONDS);
            }
            listener.onConnected(UpstreamLink.this);
        }

        @Override
        public void channelInactive(ChannelHandlerContext c) {
            ScheduledFuture<?> t = heartbeatTask;
            if (t != null) {
                t.cancel(false);
            }
            boolean mine = channel == c.channel();
            if (mine) {
                channel = null;
                downSince = clock.instant();
            }
            failAcks(Messages.get("forward.link.disconnected"));
            if (!closed && mine) {
                if (lastErrorAt == null || connectedAt == null || lastErrorAt.isBefore(connectedAt)) {
                    error(Messages.get("forward.link.disconnected"));
                }
                log.info("HJ 212 转发 {} 断开，稍后重连", config.name());
                listener.onDisconnected(UpstreamLink.this);
                scheduleReconnect();
            }
        }

        @Override
        protected void channelRead0(ChannelHandlerContext c, Hj212Packet p) {
            String cn = p.getCn();
            if (Hj212Commands.DATA_ACK.equals(cn) || Hj212Commands.NOTIFY_ACK.equals(cn)) {
                CompletableFuture<Void> f = acks.get(key(p.getMn(), p.getQn()));
                if (f != null) {
                    f.complete(null);
                }
                return;
            }
            if (Hj212Commands.REQUEST_ACK.equals(cn) || Hj212Commands.EXEC_RESULT.equals(cn)) {
                // 本平台不向上级发请求，这两种不该出现
                return;
            }
            listener.onRequest(UpstreamLink.this, p);
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext c, Object evt) {
            if (evt instanceof IdleStateEvent e && e.state() == IdleState.READER_IDLE) {
                error(Messages.get("forward.link.idle"));
                c.close();
                return;
            }
            c.fireUserEventTriggered(evt);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext c, Throwable cause) {
            error(Messages.get("forward.link.error", String.valueOf(cause.getMessage())));
            c.close();
        }
    }
}
