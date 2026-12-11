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
    private static final ThreadLocal<Channel> CURRENT = new ThreadLocal<>();

    private final Duration authTimeout;
    private final LongAdder authTimeouts = new LongAdder();

    /** @param authTimeout 认证超时，null 或 0 表示不限 */
    public ConnectionGuard(Duration authTimeout) {
        this.authTimeout = authTimeout == null || authTimeout.isNegative() ? Duration.ZERO : authTimeout;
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

    /** 因为认证超时断开了多少条连接。 */
    public long authTimeouts() {
        return authTimeouts.sum();
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (msg instanceof Hj212Packet p && p.getMn().isEmpty() && Hj212Commands.HARDWARE_SN.equals(p.getCn())) {
            ctx.channel().attr(ACTIVATING).set(Boolean.TRUE);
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
