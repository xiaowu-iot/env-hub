package io.github.xiaowuiot.env.access.registry;

import io.github.xiaowuiot.env.access.store.LoadLimiter;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.util.AttributeKey;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 档案、密钥没进缓存时把报文先挂起：插在切帧之后、解码之前。一帧报文的 MN 在缓存里没有确定结果时，交给后台线程池
 * 查库（档案和密钥一起），这条连接上的报文先排队，查完回到这条连接的 EventLoop 按原顺序继续处理。这样解码（取密钥、
 * 加密要求）、密码校验、业务处理在 IO 线程上都只读内存。
 * <ul>
 *   <li>每条连接每秒最多触发 {@value #LOADS_PER_CONNECTION} 次查库，所有连接合计也有上限（{@code eh.hj212.profile-loads-per-second}），
 *   换着 MN 刷的连接超过的直接放过去，按"还没查到"处理（这一帧不收）</li>
 *   <li>每条连接最多挂 {@value #MAX_HELD} 帧，再多的丢弃</li>
 * </ul>
 */
@Slf4j
@ChannelHandler.Sharable
public final class ProfileGate extends ChannelInboundHandlerAdapter {

    /** 协议库流水线里切帧处理器的名字（Hj212Codecs.addTo） */
    static final String FRAME_DECODER = "hj212FrameDecoder";
    static final String NAME = "ehProfileGate";
    static final int LOADS_PER_CONNECTION = 2;
    static final int MAX_HELD = 64;
    private static final AttributeKey<Held> HELD = AttributeKey.valueOf("eh.profileGate");
    private static final byte[] MN_FIELD = "MN=".getBytes(StandardCharsets.US_ASCII);
    /** MN 在包头里，包头不会超过这么长 */
    private static final int HEADER_SCAN = 200;

    /** 一条连接上挂着的报文和这条连接的查库限额。 */
    private static final class Held {
        final Deque<ByteBuf> queue = new ArrayDeque<>();
        final LoadLimiter limiter = new LoadLimiter(LOADS_PER_CONNECTION);
        boolean waiting;
    }

    private final Predicate<String> ready;
    private final Function<String, CompletableFuture<?>> loader;
    private final LoadLimiter global;
    private final java.util.concurrent.atomic.LongAdder throttled = new java.util.concurrent.atomic.LongAdder();

    /**
     * @param ready  这个 MN 的档案、密钥是否都已在缓存里
     * @param loader 后台加载这个 MN 的档案、密钥
     */
    public ProfileGate(Predicate<String> ready, Function<String, CompletableFuture<?>> loader) {
        this(ready, loader, 0);
    }

    /**
     * @param loadsPerSecond 所有连接合计每秒最多触发多少次查库，0 表示不限。随机 MN 刷进来时超过的按"还没查到"处理，
     *                       不把加载线程池和数据库连接池占满
     */
    public ProfileGate(Predicate<String> ready, Function<String, CompletableFuture<?>> loader, int loadsPerSecond) {
        this.ready = ready;
        this.loader = loader;
        this.global = new LoadLimiter(loadsPerSecond);
    }

    /** 因为超过查库上限（单连接或全局）没查、直接放过去的帧数。 */
    public long throttled() {
        return throttled.sum();
    }

    /** 连接建立时插进流水线（切帧之后，报文监视的取样点之前）。 */
    public void install(Channel channel) {
        ChannelPipeline p = channel.pipeline();
        if (p.get(FRAME_DECODER) != null && p.get(NAME) == null) {
            p.addAfter(FRAME_DECODER, NAME, this);
        }
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (!(msg instanceof ByteBuf buf)) {
            ctx.fireChannelRead(msg);
            return;
        }
        Held held = held(ctx.channel());
        if (held.waiting) {
            hold(held, buf);
            return;
        }
        if (!passOrWait(ctx, held, buf)) {
            hold(held, buf);
        }
    }

    /** 能放行就放行（返回 true）；要等加载就开始加载、返回 false（调用方把这帧挂起）。 */
    private boolean passOrWait(ChannelHandlerContext ctx, Held held, ByteBuf buf) {
        String mn = mnOf(buf);
        if (mn == null || mn.isEmpty() || !Mns.valid(mn) || ready.test(mn)) {
            // 不合法的 MN 不查库：放过去由密码校验拒绝（接入服务随后断开）
            ctx.fireChannelRead(buf);
            return true;
        }
        if (!held.limiter.tryAcquire() || !global.tryAcquire()) {
            throttled.increment();
            ctx.fireChannelRead(buf);
            return true;
        }
        CompletableFuture<?> f;
        try {
            f = loader.apply(mn);
        } catch (RuntimeException e) {
            ctx.fireChannelRead(buf);
            return true;
        }
        if (f.isDone()) {
            ctx.fireChannelRead(buf);
            return true;
        }
        held.waiting = true;
        f.whenComplete((v, e) -> ctx.executor().execute(() -> resume(ctx, held)));
        return false;
    }

    private static void hold(Held held, ByteBuf buf) {
        if (held.queue.size() >= MAX_HELD) {
            buf.release();
            return;
        }
        held.queue.addLast(buf);
    }

    /** 加载完了（成功失败都算）：按顺序放行挂着的报文，遇到下一个要加载的 MN 再停下。 */
    private void resume(ChannelHandlerContext ctx, Held held) {
        held.waiting = false;
        if (!ctx.channel().isActive()) {
            release(held);
            return;
        }
        while (!held.queue.isEmpty()) {
            ByteBuf next = held.queue.pollFirst();
            if (!passOrWait(ctx, held, next)) {
                held.queue.addFirst(next);
                return;
            }
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        release(held(ctx.channel()));
        ctx.fireChannelInactive();
    }

    private static void release(Held held) {
        ByteBuf b;
        while ((b = held.queue.pollFirst()) != null) {
            b.release();
        }
    }

    private static Held held(Channel ch) {
        Held h = ch.attr(HELD).get();
        if (h == null) {
            h = new Held();
            ch.attr(HELD).set(h);
        }
        return h;
    }

    /** 从一帧原文的包头里取 MN（明文部分，2025 加密的只有 CP 是密文）；没有返回 null。 */
    static String mnOf(ByteBuf buf) {
        int start = buf.readerIndex();
        int end = Math.min(buf.writerIndex(), start + HEADER_SCAN);
        outer:
        for (int i = start; i <= end - MN_FIELD.length; i++) {
            for (int j = 0; j < MN_FIELD.length; j++) {
                if (buf.getByte(i + j) != MN_FIELD[j]) {
                    continue outer;
                }
            }
            // 前一个字符得是分隔符，免得把 NewMN、PolMN 这类当成 MN
            if (i > start && buf.getByte(i - 1) != ';' && buf.getByte(i - 1) != '#'
                    && !Character.isDigit(buf.getByte(i - 1))) {
                continue;
            }
            int from = i + MN_FIELD.length;
            int to = from;
            while (to < end && buf.getByte(to) != ';' && buf.getByte(to) != '&') {
                to++;
            }
            return buf.toString(from, to - from, StandardCharsets.US_ASCII);
        }
        return null;
    }
}
