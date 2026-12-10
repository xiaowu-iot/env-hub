package io.github.xiaowuiot.env.access.raw;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.event.LocalEventBus;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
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
                // 业务处理不在这里测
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
        // 最近帧保留原文（接口按权限打码），推送出去的访问密码一律打码
        assertThat(decrypted.frame()).contains("PW=123456");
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
        assertThat(failed.frame()).startsWith("##").contains("MN=" + MN + ";Flag=9;CP=&&")
                .endsWith(new String(frame, frame.length - 6, 4, StandardCharsets.US_ASCII))
                .doesNotContain("a21026")
                .matches("(?s)##\\d{4}QN=.*CP=&&[0-9A-F]+&&[0-9A-F]{4}");
        await().atMost(Duration.ofSeconds(5)).until(() -> events.stream().anyMatch(
                e -> e instanceof HubEvent.KeyEvent k && k.action() == HubEvent.KeyAction.DECRYPT_FAILED));
        // 每分钟最多报一次
        assertThat(events.stream().filter(e -> e instanceof HubEvent.KeyEvent).count()).isEqualTo(1);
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
