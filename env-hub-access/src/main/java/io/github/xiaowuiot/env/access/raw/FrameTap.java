package io.github.xiaowuiot.env.access.raw;

import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.util.AttributeKey;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 报文监视的取样点：每条连接建立时插进协议库的流水线，两处各一个处理器——
 * <ul>
 *   <li>切帧之后、解码之前（{@link RawTap}）：看到每一帧原文。解码器把它丢掉了（CRC 错、解不开、格式不对）的，
 *   按 crcOk=false 记下；原文也留在连接上，未登记设备记"最近一帧"用</li>
 *   <li>解码之后、业务处理之前（{@link PacketTap}）：上行看到解好的报文（2025 加密的给明文、标注 decrypted），
 *   下行看到平台发出的每一条（命令、应答）；新密钥 NewSK 打码</li>
 * </ul>
 * 记到 {@link RecentFrames}（只记登记过的数采仪）、进行中的抓包（{@link RawCaptureWriter}），有订阅者时发 RAW_FRAME 事件。
 */
@Slf4j
public final class FrameTap {

    /** 连接上最近收到的一帧原文（未登记设备记"最近一帧"用）。 */
    public static final AttributeKey<String> LAST_FRAME = AttributeKey.valueOf("eh.lastFrame");
    private static final AttributeKey<Boolean> DECODED = AttributeKey.valueOf("eh.decoded");
    private static final Pattern MN = Pattern.compile("MN=([^;&]*)");
    private static final Pattern CN = Pattern.compile("CN=(\\d{4})");
    private static final Pattern NEW_SK = Pattern.compile("NewSK=[^;&]*");
    /** 协议库流水线里的处理器名（Hj212Codecs.addTo、Hj212Server） */
    private static final String FRAME_DECODER = "hj212FrameDecoder";
    private static final String HANDLER = "handler";

    private final RecentFrames recent;
    private final DeviceStore store;
    private final EventBus bus;
    private final Clock clock;
    private volatile RawCaptureWriter captures;
    private final RawTap rawTap = new RawTap();
    private final PacketTap packetTap = new PacketTap();
    private volatile boolean warned;

    public FrameTap(RecentFrames recent, DeviceStore store, EventBus bus, Clock clock) {
        this.recent = recent;
        this.store = store;
        this.bus = bus;
        this.clock = clock;
    }

    public void setCaptures(RawCaptureWriter captures) {
        this.captures = captures;
    }

    /** 连接建立时调用：插进流水线。 */
    public void install(Channel channel) {
        ChannelPipeline p = channel.pipeline();
        if (p.get(FRAME_DECODER) == null || p.get(HANDLER) == null) {
            if (!warned) {
                warned = true;
                log.warn("协议库流水线里找不到 {} / {}，报文监视不可用", FRAME_DECODER, HANDLER);
            }
            return;
        }
        if (p.get("ehRawTap") == null) {
            p.addAfter(FRAME_DECODER, "ehRawTap", rawTap);
            p.addBefore(HANDLER, "ehPacketTap", packetTap);
        }
    }

    private boolean wanted(String mn) {
        if (mn == null || mn.isEmpty()) {
            return false;
        }
        RawCaptureWriter c = captures;
        return (recent.enabled() && store.find(mn).isPresent()) || (c != null && c.capturing(mn))
                || bus.hasSubscribers(EventType.RAW_FRAME);
    }

    private void record(Channel ch, String mn, HubEvent.Direction direction, String text, boolean crcOk,
                        boolean decrypted, String cn) {
        Instant now = clock.instant();
        String frame = text.length() > RecentFrames.MAX_CHARS ? text.substring(0, RecentFrames.MAX_CHARS) : text;
        FrameMonitor.Frame f = new FrameMonitor.Frame(now, direction.name(), frame, crcOk, decrypted, cn);
        if (store.find(mn).isPresent()) {
            recent.add(mn, f);
        }
        RawCaptureWriter c = captures;
        if (c != null) {
            c.record(mn, f);
        }
        if (bus.hasSubscribers(EventType.RAW_FRAME)) {
            bus.publish(new HubEvent.RawFrame(store.resolve(mn), ch.id().asShortText(), direction, frame, crcOk,
                    decrypted, now));
        }
    }

    /** 报文原文里的新密钥打码。 */
    static String mask(String frame) {
        return frame.contains("NewSK=") ? NEW_SK.matcher(frame).replaceAll("NewSK=****************") : frame;
    }

    private static String text(Hj212Packet p) {
        return mask(Hj212Format.frame(Hj212Format.format(p)));
    }

    private static String find(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    /** 切帧之后、解码之前。 */
    @ChannelHandler.Sharable
    final class RawTap extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (!(msg instanceof ByteBuf buf)) {
                ctx.fireChannelRead(msg);
                return;
            }
            Channel ch = ctx.channel();
            String text = buf.toString(StandardCharsets.UTF_8).trim();
            ch.attr(LAST_FRAME).set(mask(text));
            ch.attr(DECODED).set(Boolean.FALSE);
            ctx.fireChannelRead(msg);
            if (Boolean.TRUE.equals(ch.attr(DECODED).get())) {
                return;
            }
            // 解码器丢掉了：CRC 错、解不开、格式不对
            Session s = ch.attr(Session.KEY).get();
            String mn = s != null ? s.getDeviceId() : find(MN, text);
            if (wanted(mn)) {
                record(ch, mn, HubEvent.Direction.UP, mask(text), false, false, find(CN, text));
            }
        }
    }

    /** 解码之后、业务处理之前；也看得到平台写出的每一条。 */
    @ChannelHandler.Sharable
    final class PacketTap extends ChannelDuplexHandler {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof Hj212Packet p) {
                Channel ch = ctx.channel();
                ch.attr(DECODED).set(Boolean.TRUE);
                try {
                    if (wanted(p.getMn())) {
                        // 明文报文给原文（一字不差），加密的给解密后重新组的明文
                        String raw = ch.attr(LAST_FRAME).get();
                        String text = p.isEncrypted() || raw == null ? text(p) : raw;
                        record(ch, p.getMn(), HubEvent.Direction.UP, text, true, p.isEncrypted(), p.getCn());
                    }
                } catch (RuntimeException e) {
                    log.debug("记录上行报文失败", e);
                }
            }
            ctx.fireChannelRead(msg);
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (msg instanceof Hj212Packet p) {
                try {
                    if (wanted(p.getMn())) {
                        record(ctx.channel(), p.getMn(), HubEvent.Direction.DOWN, text(p), true,
                                p.getCipherKey() != null, p.getCn());
                    }
                } catch (RuntimeException e) {
                    log.debug("记录下行报文失败", e);
                }
            }
            ctx.write(msg, promise);
        }
    }
}
