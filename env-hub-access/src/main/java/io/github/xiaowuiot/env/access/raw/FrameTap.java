package io.github.xiaowuiot.env.access.raw;

import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.core.device.FrameMasks;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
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
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 报文监视的取样点：每条连接建立时插进协议库的流水线，两处各一个处理器——
 * <ul>
 *   <li>切帧之后、解码之前（{@link RawTap}）：看到每一帧原文。解码器把它丢掉了（CRC 错、解不开、格式不对）的，
 *   按 crcOk=false 记下；是密文却解不开的（密钥不同步）密文段用十六进制、标 decryptFailed，并报一次解密失败。
 *   原文也留在连接上，未登记设备记"最近一帧"用</li>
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
    private static final Pattern NEW_SECRET = Pattern.compile("(NewSK|NewPW)=[^;&]*");
    /** 协议库流水线里的处理器名（Hj212Codecs.addTo、Hj212Server） */
    private static final String FRAME_DECODER = "hj212FrameDecoder";
    private static final String HANDLER = "handler";
    private static final int HEAD = 6;
    private static final int TAIL = 6;
    private static final byte[] CP_START = "CP=&&".getBytes(StandardCharsets.US_ASCII);
    private static final long DECRYPT_FAILED_INTERVAL_MS = 60_000;

    private final RecentFrames recent;
    private final DeviceStore store;
    private final EventBus bus;
    private final Clock clock;
    private volatile RawCaptureWriter captures;
    private final RawTap rawTap = new RawTap();
    private final PacketTap packetTap = new PacketTap();
    private volatile boolean warned;
    private final Map<String, Long> decryptFailures = new ConcurrentHashMap<>();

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
                        boolean decrypted, boolean decryptFailed, String cn) {
        Instant now = clock.instant();
        String frame = text.length() > RecentFrames.MAX_CHARS ? text.substring(0, RecentFrames.MAX_CHARS) : text;
        FrameMonitor.Frame f = new FrameMonitor.Frame(now, direction.name(), frame, crcOk, decrypted, decryptFailed,
                cn);
        if (store.find(mn).isPresent()) {
            recent.add(mn, f);
        }
        RawCaptureWriter c = captures;
        if (c != null) {
            c.record(mn, f);
        }
        if (bus.hasSubscribers(EventType.RAW_FRAME)) {
            // 推送出去的（WebSocket、数据推送）访问密码一律打码；最近帧、抓包保留原文，接口按权限给
            bus.publish(new HubEvent.RawFrame(store.resolve(mn), ch.id().asShortText(), direction,
                    FrameMasks.maskPassword(frame), crcOk, decrypted, now));
        }
    }

    /**
     * 登记过的数采仪发来密文、密钥都解不开：多半是密钥不同步（平台重置了密钥，现场机还在用旧的）。
     * 每台每分钟最多报一次：打警告、发 KEY_EVENT（DECRYPT_FAILED），设备状态里记下时间。
     */
    private void decryptFailed(String mn) {
        if (mn == null || mn.isEmpty() || store.find(mn).isEmpty()) {
            return;
        }
        long now = clock.millis();
        Long last = decryptFailures.get(mn);
        if (last != null && now - last < DECRYPT_FAILED_INTERVAL_MS) {
            return;
        }
        decryptFailures.put(mn, now);
        log.warn("数采仪 {} 的密文用登记的密钥解不开，密钥可能不同步", mn);
        bus.publish(new HubEvent.KeyEvent(store.resolve(mn), HubEvent.KeyAction.DECRYPT_FAILED, null, null,
                clock.instant()));
    }

    /**
     * 解密后的报文是不是乱码：CP 里出现控制字符或无法按 UTF-8 解码的字节（解析时变成 U+FFFD）。
     * 正常的 CP 是 ASCII，日志里可以有汉字，都不会有这两种。
     */
    static boolean garbled(Hj212Packet p) {
        String data = Hj212Format.format(p);
        int cp = data.indexOf("CP=&&");
        for (int i = Math.max(0, cp); i < data.length(); i++) {
            char c = data.charAt(i);
            if (c == '�' || c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    /** 数据段（不含 ##、长度、CRC）像不像密文。 */
    static boolean looksEncrypted(byte[] frame) {
        if (frame.length <= HEAD + TAIL) {
            return false;
        }
        return Hj212Crypto.looksLikeCiphertext(Arrays.copyOfRange(frame, HEAD, frame.length - TAIL));
    }

    /** 密文帧的可读形式：包头原样，CP 里的密文段换成十六进制（大写），包尾的 && 和 CRC 原样。 */
    static String cipherText(byte[] frame) {
        int dataEnd = frame.length - TAIL;
        int cp = indexOf(frame, CP_START, HEAD, dataEnd);
        if (cp < 0) {
            return HexFormat.of().withUpperCase().formatHex(frame);
        }
        int bodyStart = cp + CP_START.length;
        int bodyEnd = dataEnd - 2 >= bodyStart && frame[dataEnd - 2] == '&' && frame[dataEnd - 1] == '&'
                ? dataEnd - 2 : dataEnd;
        return new String(frame, 0, bodyStart, StandardCharsets.US_ASCII)
                + HexFormat.of().withUpperCase().formatHex(frame, bodyStart, bodyEnd)
                + new String(frame, bodyEnd, frame.length - bodyEnd, StandardCharsets.US_ASCII).trim();
    }

    private static int indexOf(byte[] data, byte[] target, int from, int to) {
        outer:
        for (int i = from; i <= to - target.length; i++) {
            for (int j = 0; j < target.length; j++) {
                if (data[i + j] != target[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /** 报文原文里的新密钥 NewSK、新访问密码 NewPW（1072）打码，和命令记录一致。 */
    static String mask(String frame) {
        return frame.contains("NewSK=") || frame.contains("NewPW=")
                ? NEW_SECRET.matcher(frame).replaceAll("$1=****************") : frame;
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
            byte[] bytes = ByteBufUtil.getBytes(buf);
            boolean cipher = looksEncrypted(bytes);
            // 密文按 UTF-8 转出来是乱码：密文段改用十六进制
            String text = cipher ? cipherText(bytes) : mask(new String(bytes, StandardCharsets.UTF_8).trim());
            ch.attr(LAST_FRAME).set(text);
            ch.attr(DECODED).set(Boolean.FALSE);
            ctx.fireChannelRead(msg);
            if (Boolean.TRUE.equals(ch.attr(DECODED).get())) {
                return;
            }
            // 解码器丢掉了：CRC 错、密钥解不开、格式不对
            Session s = ch.attr(Session.KEY).get();
            String mn = s != null ? s.getDeviceId() : find(MN, text);
            if (wanted(mn)) {
                record(ch, mn, HubEvent.Direction.UP, text, false, false, cipher, find(CN, text));
            }
            if (cipher) {
                decryptFailed(mn);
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
                if (p.isEncrypted() && garbled(p)) {
                    // 错密钥解出的乱码（CP 末尾的明文让 CRC 碰巧对上）：不交给业务，按解不开的密文记（RawTap 接着处理）
                    return;
                }
                ch.attr(DECODED).set(Boolean.TRUE);
                try {
                    if (wanted(p.getMn())) {
                        // 明文报文给原文（一字不差），加密的给解密后重新组的明文
                        String raw = ch.attr(LAST_FRAME).get();
                        String text = p.isEncrypted() || raw == null ? text(p) : raw;
                        record(ch, p.getMn(), HubEvent.Direction.UP, text, true, p.isEncrypted(), false, p.getCn());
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
                                p.getCipherKey() != null, false, p.getCn());
                    }
                } catch (RuntimeException e) {
                    log.debug("记录下行报文失败", e);
                }
            }
            ctx.write(msg, promise);
        }
    }
}
