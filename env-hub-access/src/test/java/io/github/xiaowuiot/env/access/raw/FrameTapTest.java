package io.github.xiaowuiot.env.access.raw;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.event.LocalEventBus;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 报文监视的取样点：明文原样、加密解开的给明文、密钥对不上的密文段给十六进制并报一次解密失败。
 */
class FrameTapTest {

    static final String MN = "010000A8900016F000169DC0";
    static final String DATA = "QN=20240601085857223;ST=31;CN=2011;PW=123456;MN=" + MN
            + ";Flag=9;CP=&&DataTime=20240601085857;a21026-Rtd=27.80,a21026-Flag=N;a19001-Rtd=9.72,a19001-Flag=N&&";

    private final LocalEventBus bus = new LocalEventBus();

    @AfterEach
    void tearDown() {
        bus.close();
    }

    private EmbeddedChannel channel(FrameTap tap, String registeredKey) {
        return channel(tap, registeredKey, true);
    }

    /**
     * @param passwordOk 业务处理器是否让这帧通过密码校验（协议库通过时建会话）
     */
    private EmbeddedChannel channel(FrameTap tap, String registeredKey, boolean passwordOk) {
        Hj212Codecs.KeyLookup keys = new Hj212Codecs.KeyLookup() {
            @Override
            public List<byte[]> keys(String mn) {
                return List.of(registeredKey.getBytes(StandardCharsets.US_ASCII));
            }

            @Override
            public Mode mode(String mn) {
                return Mode.REQUIRED;
            }
        };
        EmbeddedChannel ch = new EmbeddedChannel();
        Hj212Codecs.addTo(ch.pipeline(), keys);
        ch.pipeline().addLast("handler", new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) {
                // 业务处理不在这里测，只模拟协议库校验密码：通过时在连接上建会话
                if (passwordOk && msg instanceof Hj212Packet p && ctx.channel().attr(Session.KEY).get() == null) {
                    ctx.channel().attr(Session.KEY).set(new Session(p.getMn(), "hj212", ctx.channel()));
                }
            }
        });
        tap.install(ch);
        return ch;
    }

    @Test
    void decryptedAndUndecryptableFrames() {
        DeviceRegistry registry = new DeviceRegistry(Clock.systemUTC());
        registry.register(MN, "123456", EncryptMode.REQUIRED, null, false);
        RecentFrames recent = new RecentFrames(10);
        FrameTap tap = new FrameTap(recent, registry, bus, Clock.systemUTC());
        List<HubEvent> events = new CopyOnWriteArrayList<>();
        bus.subscribe(EventBus.Spec.of("test"), events::add);

        // 登记的密钥和现场机的一致：给解密后的明文
        EmbeddedChannel ok = channel(tap, "1234567890abcdef");
        ok.writeInbound(Unpooled.wrappedBuffer(Hj212Format.frameBytes(DATA, Hj212Crypto.key("1234567890abcdef"))));
        FrameMonitor.Frame decrypted = recent.recent(MN, 1).get(0);
        assertThat(decrypted.decrypted()).isTrue();
        assertThat(decrypted.decryptFailed()).isFalse();
        assertThat(decrypted.frame()).contains("a21026-Rtd=27.80");
        assertThat(decrypted.authenticated()).isTrue();
        // 最近帧保留原文（接口按权限打码），推送出去的访问密码一律打码
        assertThat(decrypted.frame()).contains("PW=123456");
        // 解密后重新组的帧和明文帧一样不带包尾：整帧就是 ## + 长度 + 数据段 + CRC
        assertThat(decrypted.frame()).isEqualTo(Hj212Format.frame(DATA).strip());
        await().atMost(Duration.ofSeconds(5)).until(() -> events.stream().anyMatch(e -> e instanceof HubEvent.RawFrame));
        assertThat(events).filteredOn(e -> e instanceof HubEvent.RawFrame)
                .allSatisfy(e -> assertThat(((HubEvent.RawFrame) e).frame()).contains("PW=******")
                        .doesNotContain("123456"));

        // 现场机还在用另一把密钥（平台重置过）：密文段给十六进制，标 decryptFailed，报一次解密失败
        EmbeddedChannel stale = channel(tap, "abcdefghijklmnop");
        byte[] frame = Hj212Format.frameBytes(DATA, Hj212Crypto.key("1234567890abcdef"));
        stale.writeInbound(Unpooled.wrappedBuffer(frame));
        stale.writeInbound(Unpooled.wrappedBuffer(frame.clone()));
        FrameMonitor.Frame failed = recent.recent(MN, 1).get(0);
        assertThat(failed.decryptFailed()).isTrue();
        assertThat(failed.decrypted()).isFalse();
        assertThat(failed.crcOk()).isFalse();
        assertThat(failed.cn()).isEqualTo("2011");
        // 这条连接一帧都没解开、没有会话：报文里写的 MN 只用来显示，不算这台的报文
        assertThat(failed.authenticated()).isFalse();
        assertThat(failed.frame()).startsWith("##").contains("MN=" + MN + ";Flag=9;CP=&&")
                .endsWith(new String(frame, frame.length - 6, 4, StandardCharsets.US_ASCII))
                .doesNotContain("a21026")
                .matches("(?s)##\\d{4}QN=.*CP=&&[0-9A-F]+&&[0-9A-F]{4}");
        await().atMost(Duration.ofSeconds(5)).until(() -> events.stream().anyMatch(
                e -> e instanceof HubEvent.KeyEvent k && k.action() == HubEvent.KeyAction.DECRYPT_FAILED));
        // 每分钟最多报一次；连接没通过密码校验，不挂到登记的数采仪名下
        assertThat(events).filteredOn(e -> e instanceof HubEvent.KeyEvent).hasSize(1)
                .allSatisfy(e -> {
                    assertThat(e.device().mn()).isEqualTo(MN);
                    assertThat(e.device().dauId()).isNull();
                });
    }

    /** 已经通过密码校验的连接上解不开（平台重置了密钥，现场机还在用旧的）：算这台数采仪的，和冒用的分开限频 */
    @Test
    void decryptFailedOnAuthenticatedConnectionBelongsToDevice() {
        DeviceRegistry registry = new DeviceRegistry(Clock.systemUTC());
        registry.register(MN, "123456", EncryptMode.REQUIRED, null, false);
        FrameTap tap = new FrameTap(new RecentFrames(10), registry, bus, Clock.systemUTC());
        List<HubEvent> events = new CopyOnWriteArrayList<>();
        bus.subscribe(EventBus.Spec.of("test"), events::add);

        // 冒用的连接先刷一次
        EmbeddedChannel fake = channel(tap, "abcdefghijklmnop", false);
        fake.writeInbound(Unpooled.wrappedBuffer(Hj212Format.frameBytes(DATA, Hj212Crypto.key("1234567890abcdef"))));
        // 真设备的连接已经以这个 MN 通过校验，之后发来的密文解不开
        EmbeddedChannel real = channel(tap, "abcdefghijklmnop", true);
        real.attr(Session.KEY).set(new Session(MN, "hj212", real));
        real.writeInbound(Unpooled.wrappedBuffer(Hj212Format.frameBytes(DATA, Hj212Crypto.key("1234567890abcdef"))));

        await().atMost(Duration.ofSeconds(5)).until(() -> events.stream()
                .filter(e -> e instanceof HubEvent.KeyEvent).count() == 2);
        assertThat(events).filteredOn(e -> e instanceof HubEvent.KeyEvent && e.device().dauId() != null).hasSize(1);
        assertThat(events).filteredOn(e -> e instanceof HubEvent.KeyEvent && e.device().dauId() == null).hasSize(1);
    }

    /**
     * 没通过密码校验的连接冒用登记过的 MN：帧不进这台的最近报文（只单独留少量、标 authenticated=false），
     * 事件里不挂到这台数采仪名下
     */
    @Test
    void unauthenticatedFramesKeptApart() {
        DeviceRegistry registry = new DeviceRegistry(Clock.systemUTC());
        registry.register(MN, "123456", EncryptMode.NONE, null, false);
        RecentFrames recent = new RecentFrames(200);
        FrameTap tap = new FrameTap(recent, registry, bus, Clock.systemUTC());
        List<HubEvent> events = new CopyOnWriteArrayList<>();
        bus.subscribe(EventBus.Spec.of("test"), events::add);

        EmbeddedChannel real = channel(tap, "1234567890abcdef", true);
        // 登记为必须加密：两边都发密文
        real.writeInbound(Unpooled.wrappedBuffer(Hj212Format.frameBytes(DATA, Hj212Crypto.key("1234567890abcdef"))));
        EmbeddedChannel fake = channel(tap, "1234567890abcdef", false);
        String forged = DATA.replace("PW=123456", "PW=000000").replace("27.80", "99.99");
        for (int i = 0; i < 30; i++) {
            fake.writeInbound(Unpooled.wrappedBuffer(Hj212Format.frameBytes(forged, Hj212Crypto.key("1234567890abcdef"))));
        }
        List<FrameMonitor.Frame> frames = recent.recent(MN, 200);
        // 真设备那一帧还在，冒用的最多留 10 帧
        assertThat(frames).filteredOn(FrameMonitor.Frame::authenticated).hasSize(1)
                .allSatisfy(f -> assertThat(f.frame()).contains("27.80"));
        assertThat(frames).filteredOn(f -> !f.authenticated()).hasSize(RecentFrames.UNTRUSTED_PER_DEVICE)
                .allSatisfy(f -> assertThat(f.frame()).contains("99.99"));
        await().atMost(Duration.ofSeconds(5)).until(() -> events.stream()
                .filter(e -> e instanceof HubEvent.RawFrame r && !r.authenticated()).count() == 30);
        assertThat(events).filteredOn(e -> e instanceof HubEvent.RawFrame r && !r.authenticated())
                .allSatisfy(e -> assertThat(((HubEvent.RawFrame) e).device().dauId()).isNull());
        assertThat(events).filteredOn(e -> e instanceof HubEvent.RawFrame r && r.authenticated())
                .allSatisfy(e -> assertThat(((HubEvent.RawFrame) e).device().dauId()).isNotNull());
    }

    @Test
    void cipherTextKeepsHeaderAndCrc() {
        byte[] frame = Hj212Format.frameBytes(DATA, Hj212Crypto.key("1234567890abcdef"));
        assertThat(FrameTap.looksEncrypted(frame)).isTrue();
        assertThat(FrameTap.looksEncrypted(Hj212Format.frame(DATA).getBytes(StandardCharsets.US_ASCII))).isFalse();
        String text = FrameTap.cipherText(frame);
        assertThat(text).startsWith(new String(frame, 0, DATA.indexOf("CP=&&") + 6 + 5, StandardCharsets.US_ASCII));
        assertThat(text).doesNotContain("\r").doesNotContain("\n");
    }

    /** 原始报文事件里的帧都不带包尾：明文帧切帧后去掉了，解密后、平台发出的重新组的帧也不带 */
    @Test
    void rebuiltFramesHaveNoTail() {
        Hj212Packet p = Hj212Format.parse(DATA);
        String text = FrameTap.text(p);
        assertThat(text).doesNotEndWith("\n").doesNotEndWith("\r").startsWith("##");
        assertThat(text + "\r\n").isEqualTo(Hj212Format.frame(Hj212Format.format(p)));
    }

    /** 新密钥、新访问密码都打码，其余原样 */
    @Test
    void secretsMasked() {
        assertThat(FrameTap.mask("CN=1014;CP=&&SKCreateTime=20240601085857223;NewSK=abcdefghijklmnop&&"))
                .isEqualTo("CN=1014;CP=&&SKCreateTime=20240601085857223;NewSK=****************&&");
        assertThat(FrameTap.mask("CN=1072;PW=123456;CP=&&NewPW=654321&&"))
                .isEqualTo("CN=1072;PW=123456;CP=&&NewPW=****************&&");
        assertThat(FrameTap.mask(DATA)).isEqualTo(DATA);
    }
}
