package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.integration.support.OutboundGuard;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * 连通测试：单独建一条连接（不影响正在转发的链路），连上以后发一条 9015 心跳（要求应答）等上级回 9013。
 * <p>
 * 只发心跳，不发示例监测数据：上级平台是真实的业务系统，测试数据会进它的库。2017 版没有心跳，只测 TCP 能不能连上；
 * 还没有绑定（不知道用哪个 MN）时也只测连接。
 */
final class LinkTester {

    /** @param ok 连上了（有心跳时还要收到应答） */
    record Result(boolean ok, long latencyMs, String message) {
    }

    private LinkTester() {
    }

    /**
     * @param heartbeat 用哪个身份发心跳；为空或不是 2025 版时只测连接
     */
    static Result test(String host, int port, UpstreamLink.Heartbeat heartbeat, OutboundGuard guard,
                       EventLoopGroup group, Duration timeout, Supplier<String> qn) {
        long start = System.nanoTime();
        InetSocketAddress address;
        try {
            address = guard.resolveAsync(host, port).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            return new Result(false, 0, Messages.get("forward.link.unresolved", host, OutboundGuard.describe(e)));
        }
        CompletableFuture<Void> replied = new CompletableFuture<>();
        String[] expect = new String[1];
        Channel ch;
        try {
            ch = new Bootstrap().group(group).channel(NioSocketChannel.class)
                    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) timeout.toMillis())
                    .handler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel c) {
                            Hj212Codecs.addTo(c.pipeline(), null, Hj212Codecs.Role.DEVICE,
                                    Hj212Codecs.PlaintextPolicy.ACCEPT_WITH_ANOMALY);
                            c.pipeline().addLast(new SimpleChannelInboundHandler<Hj212Packet>() {
                                @Override
                                protected void channelRead0(ChannelHandlerContext ctx, Hj212Packet p) {
                                    if (Hj212Commands.NOTIFY_ACK.equals(p.getCn()) && p.getQn() != null
                                            && p.getQn().equals(expect[0])) {
                                        replied.complete(null);
                                    }
                                }
                            });
                        }
                    }).connect(address).syncUninterruptibly().channel();
        } catch (Exception e) {
            return new Result(false, elapsed(start), Messages.get("forward.link.connectFailed", host,
                    String.valueOf(port), String.valueOf(e.getMessage())));
        }
        long connected = elapsed(start);
        try {
            if (heartbeat == null || heartbeat.version() < Hj212Packet.VERSION_2025) {
                return new Result(true, connected, Messages.get("forward.test.connected"));
            }
            expect[0] = qn.get();
            Hj212Packet p = new Hj212Packet().setQn(expect[0]).setSt(heartbeat.st()).setCn(Hj212Commands.HEARTBEAT)
                    .setPw(heartbeat.password()).setMn(heartbeat.mn()).setFlag(FrameComposer.flag(heartbeat.version(), true));
            ch.writeAndFlush(Unpooled.wrappedBuffer(Hj212Format.frameBytes(Hj212Format.format(p), null)));
            try {
                replied.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                return new Result(true, elapsed(start), Messages.get("forward.test.replied", heartbeat.mn()));
            } catch (TimeoutException e) {
                return new Result(false, connected, Messages.get("forward.test.noReply", heartbeat.mn()));
            } catch (Exception e) {
                return new Result(false, connected, String.valueOf(e.getMessage()));
            }
        } finally {
            ch.close();
        }
    }

    private static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }
}
