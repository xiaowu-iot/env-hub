package io.github.xiaowuiot.env.access.session;

import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.util.AttributeKey;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/**
 * 每条连接的守门：插在协议库的业务处理器之前。
 * <ul>
 *   <li>连上之后 {@code auth-timeout} 内没有一帧通过密码校验、也没发联网激活请求（1001）的连接断开：
 *   公网端口上什么都不发、或者隔几分钟滴一个字节的连接不能一直占着</li>
 *   <li>处理一帧报文期间记下"当前连接"（{@link #current()}）：协议库的密码校验回调只给 MN 和 PW，
 *   接入层要按连接判断（这条连接上是不是已经有会话）时从这里取</li>
 * </ul>
 */
@Slf4j
@ChannelHandler.Sharable
public final class ConnectionGuard extends ChannelInboundHandlerAdapter {

    static final String HANDLER = "handler";
    public static final String NAME = "ehConnectionGuard";
    /** 这条连接发过 1001（没激活的数采仪等管理员赋码，可能要等很久），不按认证超时断开。 */
    private static final AttributeKey<Boolean> ACTIVATING = AttributeKey.valueOf("eh.activating");
    /** 这条连接上报过的硬件序号（1001），连接级、只增不减 */
    private static final AttributeKey<Set<String>> HARDWARE_SNS = AttributeKey.valueOf("eh.hardwareSns");
    /** 这条连接上出现过的未登记 MN */
    private static final AttributeKey<Set<String>> UNKNOWN_MNS = AttributeKey.valueOf("eh.unknownMns");
    private static final ThreadLocal<Channel> CURRENT = new ThreadLocal<>();
    private static final io.github.xiaowuiot.protocol.codec.util.RateLimitedLog LIMIT_LOG =
            new io.github.xiaowuiot.protocol.codec.util.RateLimitedLog(org.slf4j.LoggerFactory.getLogger(ConnectionGuard.class), 10_000);

    private final Duration authTimeout;
    private final int maxHardwareSns;
    private final LongAdder authTimeouts = new LongAdder();
    private final LongAdder kicked = new LongAdder();

    /** @param authTimeout 认证超时，null 或 0 表示不限 */
    public ConnectionGuard(Duration authTimeout) {
        this(authTimeout, 0);
    }

    /**
     * @param authTimeout    认证超时，null 或 0 表示不限
     * @param maxHardwareSns 一条连接上最多报几个不同的硬件序号（1001），超了断开；0 表示不限
     */
    public ConnectionGuard(Duration authTimeout, int maxHardwareSns) {
        this.authTimeout = authTimeout == null || authTimeout.isNegative() ? Duration.ZERO : authTimeout;
        this.maxHardwareSns = Math.max(0, maxHardwareSns);
    }

    /** 连接建立时调用（IO 线程上）：插进流水线，开始计认证超时。 */
    public void install(Channel channel) {
        ChannelPipeline p = channel.pipeline();
        if (p.get(HANDLER) == null || p.get(NAME) != null) {
            return;
        }
        p.addBefore(HANDLER, NAME, this);
        if (!authTimeout.isZero()) {
            channel.eventLoop().schedule(() -> checkAuthenticated(channel), authTimeout.toMillis(),
                    TimeUnit.MILLISECONDS);
        }
    }

    private void checkAuthenticated(Channel channel) {
        if (!channel.isActive() || SessionManager.get(channel) != null
                || Boolean.TRUE.equals(channel.attr(ACTIVATING).get())) {
            return;
        }
        authTimeouts.increment();
        log.debug("{} 连上 {} 秒还没有通过校验，断开", channel, authTimeout.toSeconds());
        SessionManager.closeReason(channel, "超时未通过校验");
        channel.close();
    }

    /** 当前 IO 线程正在处理哪条连接的报文；不在处理报文时为空。 */
    public static Channel current() {
        return CURRENT.get();
    }

    /** 当前处理报文的连接上已经有会话（以某个 MN 通过了密码校验）。 */
    public static Session currentSession() {
        Channel ch = CURRENT.get();
        return ch == null ? null : SessionManager.get(ch);
    }

    private boolean hardwareSnAllowed(Channel ch, String sn) {
        if (maxHardwareSns == 0) {
            return true;
        }
        Set<String> seen = ch.attr(HARDWARE_SNS).get();
        if (seen == null) {
            seen = new HashSet<>();
            ch.attr(HARDWARE_SNS).set(seen);
        }
        seen.add(String.valueOf(sn));
        return seen.size() <= maxHardwareSns;
    }

    private static String hardwareSn(Hj212Packet p) {
        Map<String, String> f = p.getFactors().get("i23005");
        return f == null ? null : f.get("Info");
    }

    /**
     * 记下这条连接上又出现了一个未登记的 MN（IO 线程上调用）。
     *
     * @param max 一条连接最多几个，0 表示不限
     * @return false 表示超过上限，调用方断开连接
     */
    public static boolean noteUnknownMn(Channel ch, String mn, int max) {
        if (max <= 0) {
            return true;
        }
        Set<String> seen = ch.attr(UNKNOWN_MNS).get();
        if (seen == null) {
            seen = new HashSet<>();
            ch.attr(UNKNOWN_MNS).set(seen);
        }
        if (seen.size() > max) {
            return false;
        }
        seen.add(mn);
        return seen.size() <= max;
    }

    /** 因为超出各项上限被断开了多少条连接（不含认证超时）。 */
    public long kicked() {
        return kicked.sum();
    }

    /** 按上限断开一条连接（IO 线程上调用），原因写进下线记录。 */
    public void kick(Channel ch, String reason) {
        kicked.increment();
        SessionManager.closeReason(ch, reason);
        ch.close();
    }

    /** 因为认证超时断开了多少条连接。 */
    public long authTimeouts() {
        return authTimeouts.sum();
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (msg instanceof Hj212Packet p && p.getMn().isEmpty() && Hj212Commands.HARDWARE_SN.equals(p.getCn())) {
            ctx.channel().attr(ACTIVATING).set(Boolean.TRUE);
            if (!hardwareSnAllowed(ctx.channel(), hardwareSn(p))) {
                // 1001 不校验密码：一条连接换着硬件序号刷，就能把待激活列表、事件、写库队列都占满
                kicked.increment();
                LIMIT_LOG.warn("一条连接上报的硬件序号超过 " + maxHardwareSns + " 个，断开", ctx.channel().toString(), null);
                SessionManager.closeReason(ctx.channel(), "硬件序号过多");
                ctx.channel().close();
                io.netty.util.ReferenceCountUtil.release(msg);
                return;
            }
        }
        Channel previous = CURRENT.get();
        CURRENT.set(ctx.channel());
        try {
            ctx.fireChannelRead(msg);
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }
}
