package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.device.FrameMasks;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.DataType;
import io.github.xiaowuiot.protocol.codec.util.Checksums;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 转发组包：跨版本重组逐字段核对（版本位、应答位、标记、字段、编码、过滤）、加密、补发 RF、分包、原样透传一字不差。
 * 发出去的帧一律用协议库的解码器解回来比（长度、CRC 由解码器校验，加密的用同一把密钥解）。
 */
class FrameComposerTest {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final Instant T = Instant.parse("2026-06-01T01:30:00Z");
    private static final String UP_MN = "370200A1B2C3D4E5F6000101";
    private static final String DEV_MN = "010000A8900016F000169DC0";
    private static final byte[] KEY = "Ab3dEf7hJk9mNp2q".getBytes(StandardCharsets.US_ASCII);

    private final AtomicLong seq = new AtomicLong(20260601093000000L);
    private final Supplier<String> qn = () -> Long.toString(seq.incrementAndGet());

    private static Map<String, Map<String, String>> values(Object... kv) {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 3) {
            out.computeIfAbsent((String) kv[i], k -> new LinkedHashMap<>()).put((String) kv[i + 1], (String) kv[i + 2]);
        }
        return out;
    }

    /** 用协议库的平台侧解码器解回来（校验长度、CRC；有密钥时按 2025 解密）。 */
    private static Hj212Packet decode(byte[] frame, byte[] key) {
        EmbeddedChannel ch = new EmbeddedChannel();
        Hj212Codecs.addTo(ch.pipeline(), key == null ? null : new Hj212Codecs.KeyLookup() {
            @Override
            public List<byte[]> keys(String mn) {
                return List.of(key);
            }

            @Override
            public Mode mode(String mn) {
                return Mode.REQUIRED;
            }
        }, Hj212Codecs.Role.PLATFORM, Hj212Codecs.PlaintextPolicy.REJECT);
        ch.writeInbound(Unpooled.wrappedBuffer(frame));
        Hj212Packet p = ch.readInbound();
        ch.finishAndReleaseAll();
        assertThat(p).as("协议库解不开：%s", new String(frame, StandardCharsets.ISO_8859_1)).isNotNull();
        return p;
    }

    /** 帧结构：## + 4 位长度（明文 UTF-8 字节数）+ 数据段 + 4 位 CRC（明文算）+ \r\n。 */
    private static void assertFrame(byte[] frame, byte[] key) {
        String head = new String(frame, 0, 6, StandardCharsets.US_ASCII);
        assertThat(head).startsWith("##");
        int len = Integer.parseInt(head.substring(2));
        assertThat(frame.length).isEqualTo(6 + len + 6);
        byte[] data = java.util.Arrays.copyOfRange(frame, 6, 6 + len);
        byte[] plain = key == null ? data : Hj212Crypto.decrypt(data, key);
        assertThat(new String(frame, 6 + len, 4, StandardCharsets.US_ASCII))
                .isEqualTo(String.format("%04X", Checksums.crc16Hj212(plain)));
        assertThat(new String(frame, frame.length - 2, 2, StandardCharsets.US_ASCII)).isEqualTo("\r\n");
        if (key != null) {
            assertThat(Hj212Crypto.looksLikeCiphertext(data)).as("CP 应该是密文").isTrue();
        }
    }

    @Test
    void rebuild2017To2025EncryptedFieldByField() {
        FrameComposer.Rules rules = new FrameComposer.Rules(2, true, UP_MN, "31", Set.of("w01018", "w21003"), Map.of());
        HubEvent.RtdReported e = new HubEvent.RtdReported(new DeviceRef(DEV_MN, 1L, 2L, "站", 1L), "2017", T, false,
                values("w01018", "Rtd", "25.6", "w01018", "Flag", "B", "w21003", "Rtd", "1.32", "w21003", "Flag", "S",
                        "w01001", "Rtd", "7.1", "w01001", "Flag", "N"), T);
        List<FrameComposer.Draft> drafts = FrameComposer.rebuild(e, rules, "32", BEIJING, qn);
        assertThat(drafts).hasSize(1);
        FrameComposer.Draft d = drafts.getFirst();
        assertThat(d.type()).isEqualTo(DataType.RTD);
        // 队列里存的数据段：访问密码打码，没有密钥
        assertThat(d.segment()).contains("PW=" + FrameMasks.MASKED_PW + ";").contains("MN=" + UP_MN)
                .doesNotContain("w01001");

        FrameComposer.Identity id = new FrameComposer.Identity(UP_MN, "up-pass", "31", 2, KEY);
        List<FrameComposer.Outgoing> out = FrameComposer.composeRebuild(d.segment(), UP_MN, false, id, true, true, qn);
        assertThat(out).hasSize(1);
        byte[] frame = out.getFirst().bytes();
        assertFrame(frame, KEY);
        assertThat(new String(frame, StandardCharsets.ISO_8859_1)).doesNotContain("w01018");

        Hj212Packet p = decode(frame, KEY);
        assertThat(p.isEncrypted()).isTrue();
        assertThat(p.getCn()).isEqualTo("2011");
        assertThat(p.getMn()).isEqualTo(UP_MN);
        assertThat(p.getPw()).isEqualTo("up-pass");
        assertThat(p.getSt()).isEqualTo("31");
        assertThat(p.getFlag()).isEqualTo(9);
        assertThat(p.version()).isEqualTo(2);
        assertThat(p.needAck()).isTrue();
        assertThat(p.isRefill()).isFalse();
        assertThat(p.getQn()).isEqualTo(out.getFirst().qn());
        assertThat(p.getParam("DataTime")).isEqualTo("20260601093000");
        // 2017 的 B（通讯异常）、S（手工设定值）在 2025 都按故障报
        assertThat(p.getFactors().get("w01018")).containsEntry("Rtd", "25.6").containsEntry("Flag", "D");
        assertThat(p.getFactors().get("w21003")).containsEntry("Rtd", "1.32").containsEntry("Flag", "D");
        assertThat(p.getFactors()).doesNotContainKey("w01001");
    }

    @Test
    void rebuild2025To2017DropsNewFieldsAndMapsFlags() {
        FrameComposer.Rules rules = new FrameComposer.Rules(1, false, UP_MN, "32", null, null);
        Map<String, Map<String, String>> v = values("a21026", "Rtd", "12.5", "a21026", "WcRtd", "13.0", "a21026",
                "Flag", "Td", "a34013", "Rtd", "7.1", "a34013", "Flag", "St", "a00000", "Rtd", "16.4", "a00000", "Flag",
                "B", "a19001", "Rtd", "8.0", "a19001", "Flag", "N");
        FrameComposer.Draft d = FrameComposer.rebuild("2011", T, v, "2025", "31", false, rules, BEIJING, qn);
        FrameComposer.Identity id = new FrameComposer.Identity(UP_MN, "pw2017", "32", 1, KEY);
        // 目标是 2017：就算绑定里有密钥也不加密
        byte[] frame = FrameComposer.composeRebuild(d.segment(), UP_MN, true, id, false, true, qn).getFirst().bytes();
        assertFrame(frame, null);
        Hj212Packet p = decode(frame, null);
        assertThat(p.getFlag()).isEqualTo(4);
        assertThat(p.isRefill()).as("2017 没有 RF").isFalse();
        assertThat(new String(frame, StandardCharsets.US_ASCII)).doesNotContain("RF=");
        assertThat(p.getFactors().get("a21026")).containsEntry("Flag", "D").doesNotContainKey("WcRtd");
        assertThat(p.getFactors().get("a34013")).containsEntry("Flag", "F");
        assertThat(p.getFactors().get("a00000")).containsEntry("Flag", "F");
        assertThat(p.getFactors().get("a19001")).containsEntry("Flag", "N");
        // 只有 2025 才有的命令不转给 2017 目标
        assertThat(FrameComposer.rebuild("2013", T, v, "2025", "31", false, rules, BEIJING, qn)).isNull();
        assertThat(FrameComposer.rebuild("2081", T, values("", "RestartTime", "20260601080000"), "2025", "31", false,
                rules, BEIJING, qn)).isNotNull();
    }

    @Test
    void rebuild2005CodesUseTableAndCodeMap() {
        FrameComposer.Rules rules = new FrameComposer.Rules(1, true, UP_MN, "32", Set.of("w01018", "w99999"),
                Map.of("B01", "w99999"));
        Map<String, Map<String, String>> v = values("011", "Avg", "40.1", "011", "Flag", "N", "B01", "Cou", "63",
                "060", "Avg", "1.3");
        FrameComposer.Draft d = FrameComposer.rebuild("2061", T, v, "2005", "32", false, rules, BEIJING, qn);
        Hj212Packet p = decode(FrameComposer.composeRebuild(d.segment(), UP_MN, false,
                new FrameComposer.Identity(UP_MN, "p", "32", 1, null), true, false, qn).getFirst().bytes(), null);
        // 011（COD）按水表换成 w01018；B01 按对照表换成自定义编码；060（氨氮 w21003）不在过滤里
        assertThat(p.getFactors()).containsOnlyKeys("w01018", "w99999");
        assertThat(p.getFactors().get("w01018")).containsEntry("Avg", "40.1");
        assertThat(p.getFlag()).isEqualTo(5);
    }

    @Test
    void refillTo2025AddsRfAndNewQn() {
        FrameComposer.Rules rules = new FrameComposer.Rules(2, true, UP_MN, "32", null, null);
        FrameComposer.Draft d = FrameComposer.rebuild("2061", T, values("w01018", "Avg", "40.1"), "2017", "32", true,
                rules, BEIJING, qn);
        assertThat(d.refill()).isTrue();
        String queuedQn = Hj212Format.parse(d.segment()).getQn();
        List<FrameComposer.Outgoing> out = FrameComposer.composeRebuild(d.segment(), UP_MN, true,
                new FrameComposer.Identity(UP_MN, "p", "32", 2, null), true, false, qn);
        Hj212Packet p = decode(out.getFirst().bytes(), null);
        assertThat(p.isRefill()).isTrue();
        assertThat(p.getRfRaw()).isEqualTo("1");
        assertThat(p.getQn()).isNotEqualTo(queuedQn).isEqualTo(out.getFirst().qn());
        assertThat(Hj212Format.format(p)).contains("Flag=9;RF=1;CP=&&");
    }

    @Test
    void oversizedRebuildIsSplitWithNewQnPerPart() {
        FrameComposer.Rules rules = new FrameComposer.Rules(2, true, UP_MN, "32", null, null);
        Map<String, Map<String, String>> v = new LinkedHashMap<>();
        for (int i = 0; i < 40; i++) {
            String code = String.format("a%05d", 20000 + i);
            v.put(code, new LinkedHashMap<>(Map.of("Min", "1.234", "Avg", "2.345", "Max", "3.456", "Flag", "N")));
        }
        FrameComposer.Draft d = FrameComposer.rebuild("2051", T, v, "2025", "31", false, rules, BEIJING, qn);
        List<FrameComposer.Outgoing> out = FrameComposer.composeRebuild(d.segment(), UP_MN, false,
                new FrameComposer.Identity(UP_MN, "p", "31", 2, KEY), true, true, qn);
        assertThat(out.size()).isGreaterThan(1);
        Set<String> qns = new java.util.HashSet<>();
        int factors = 0;
        for (int i = 0; i < out.size(); i++) {
            byte[] f = out.get(i).bytes();
            assertThat(f.length - 12).isLessThanOrEqualTo(1024);
            assertFrame(f, KEY);
            Hj212Packet p = decode(f, KEY);
            assertThat(p.isSplit()).isTrue();
            assertThat(p.getPnum()).isEqualTo(out.size());
            assertThat(p.getPno()).isEqualTo(i + 1);
            assertThat(p.getParam("DataTime")).isEqualTo("20260601093000");
            qns.add(p.getQn());
            factors += p.getFactors().size();
        }
        assertThat(qns).hasSize(out.size());
        assertThat(factors).isEqualTo(40);
    }

    @Test
    void siteInfoIsOnePacketPerPolId() {
        FrameComposer.Rules rules = new FrameComposer.Rules(2, true, UP_MN, "32", null, null);
        Map<String, Map<String, String>> v = new LinkedHashMap<>();
        v.put("w01018", Map.of("i13004", "12.3"));
        v.put("", Map.of("i11001", "//清洗管路;完成//"));
        HubEvent.SiteInfoReported e = new HubEvent.SiteInfoReported(new DeviceRef(DEV_MN, 1L, 2L, "站", 1L), "2025",
                "3020", T, v, T);
        List<FrameComposer.Draft> drafts = FrameComposer.rebuild(e, rules, "32", BEIJING, qn);
        assertThat(drafts).hasSize(2);
        Hj212Packet first = Hj212Format.parse(drafts.get(0).segment());
        assertThat(first.getParam("PolId")).isEqualTo("w01018");
        assertThat(first.getFactors().get("i13004")).containsEntry("Info", "12.3");
        Hj212Packet second = Hj212Format.parse(drafts.get(1).segment());
        assertThat(second.getParam("PolId")).isNull();
        assertThat(second.getFactors().get("i11001")).containsEntry("Info", "//清洗管路;完成//");
    }

    @Test
    void rawPlaintextIsByteForByteIdentical() {
        String data = "QN=20260601093000123;ST=32;CN=2011;PW=123456;MN=" + DEV_MN
                + ";Flag=5;CP=&&DataTime=20260601093000;w01018-Rtd=25.6,w01018-Flag=N&&";
        String original = Hj212Format.frame(data);
        // 接入层发出的原始报文事件里密码打了码、包尾去掉了 \r\n
        HubEvent.RawFrame ev = new HubEvent.RawFrame(new DeviceRef(DEV_MN, 1L, 2L, "站", 1L), "c1",
                HubEvent.Direction.UP, FrameMasks.maskPassword(original.trim()), true, false, T, true);
        FrameComposer.Draft d = FrameComposer.raw(ev, BEIJING);
        assertThat(d.segment()).doesNotContain("123456");
        assertThat(d.dataTime()).isEqualTo(T);
        FrameComposer.Identity dev = new FrameComposer.Identity(DEV_MN, "123456", "32", 1, null);
        List<FrameComposer.Outgoing> out = FrameComposer.composeRaw(d.segment(), false, false, dev, true, qn);
        assertThat(new String(out.getFirst().bytes(), StandardCharsets.UTF_8)).isEqualTo(original);
        assertThat(out.getFirst().needAck()).isTrue();
        assertThat(out.getFirst().qn()).isEqualTo("20260601093000123");

        // 不是数据（应答、心跳）、没通过密码校验、下行的都不转
        assertThat(FrameComposer.raw(new HubEvent.RawFrame(ev.device(), "c1", HubEvent.Direction.UP,
                ev.frame(), true, false, T, false), BEIJING)).isNull();
        assertThat(FrameComposer.raw(new HubEvent.RawFrame(ev.device(), "c1", HubEvent.Direction.DOWN,
                ev.frame(), true, false, T, true), BEIJING)).isNull();
        String hb = Hj212Format.frame("QN=1;ST=32;CN=9015;PW=******;MN=" + DEV_MN + ";Flag=9;CP=&&&&").trim();
        assertThat(FrameComposer.raw(new HubEvent.RawFrame(ev.device(), "c1", HubEvent.Direction.UP, hb, true, false,
                T, true), BEIJING)).isNull();
    }

    @Test
    void rawEncryptedIsReEncryptedWithDeviceKeyAndRefillGetsRf() {
        String data = "QN=20260601093000123;ST=31;CN=2061;PW=654321;MN=" + DEV_MN
                + ";Flag=9;CP=&&DataTime=20260601080000;a21026-Avg=12.5,a21026-Flag=N;a34013-Avg=7.1,a34013-Flag=N&&";
        HubEvent.RawFrame ev = new HubEvent.RawFrame(new DeviceRef(DEV_MN, 1L, 2L, "站", 1L), "c1",
                HubEvent.Direction.UP, FrameMasks.maskPassword(Hj212Format.frame(data)), true, true, T, true);
        FrameComposer.Draft d = FrameComposer.raw(ev, BEIJING);
        assertThat(d.deviceEncrypted()).isTrue();
        FrameComposer.Identity dev = new FrameComposer.Identity(DEV_MN, "654321", "31", 2, KEY);

        byte[] live = FrameComposer.composeRaw(d.segment(), true, false, dev, true, qn).getFirst().bytes();
        assertFrame(live, KEY);
        assertThat(live).isEqualTo(Hj212Format.frameBytes(data, KEY));

        FrameComposer.Outgoing refill = FrameComposer.composeRaw(d.segment(), true, true, dev, true, qn).getFirst();
        Hj212Packet p = decode(refill.bytes(), KEY);
        assertThat(p.isRefill()).isTrue();
        assertThat(p.getQn()).isEqualTo(refill.qn()).isNotEqualTo("20260601093000123");
        assertThat(p.getPw()).isEqualTo("654321");
        assertThat(p.getFactors()).containsKeys("a21026", "a34013");

        assertThatThrownBy(() -> FrameComposer.composeRaw(d.segment(), true, false,
                new FrameComposer.Identity(DEV_MN, "654321", "31", 2, null), true, qn))
                .isInstanceOf(FrameComposer.ComposeException.class).hasMessage("missing-device-key");
    }

    @Test
    void passwordIsOnlyRestoredInHeader() {
        String data = "QN=1;ST=32;CN=2011;PW=******;MN=X;Flag=4;CP=&&DataTime=20260601093000;i11001-Info=//PW=******//&&";
        assertThat(FrameComposer.restorePassword(data, "abc"))
                .isEqualTo("QN=1;ST=32;CN=2011;PW=abc;MN=X;Flag=4;CP=&&DataTime=20260601093000;i11001-Info=//PW=******//&&");
    }

    @Test
    void missingSecretsFailTheRow() {
        FrameComposer.Rules rules = new FrameComposer.Rules(2, true, UP_MN, "32", null, null);
        FrameComposer.Draft d = FrameComposer.rebuild("2011", T, values("w01018", "Rtd", "1"), "2025", "32", false,
                rules, BEIJING, qn);
        assertThatThrownBy(() -> FrameComposer.composeRebuild(d.segment(), UP_MN, false,
                new FrameComposer.Identity(UP_MN, "p", "32", 2, null), true, true, qn))
                .hasMessage("missing-key");
        assertThatThrownBy(() -> FrameComposer.composeRebuild(d.segment(), UP_MN, false,
                new FrameComposer.Identity(UP_MN, null, "32", 2, KEY), true, true, qn))
                .hasMessage("missing-password");
    }

    @Test
    void flagTable() {
        assertThat(VersionBridge.flag("B", 1, 2)).isEqualTo("D");
        assertThat(VersionBridge.flag("S", 0, 2)).isEqualTo("D");
        assertThat(VersionBridge.flag("F", 1, 2)).isEqualTo("F");
        assertThat(VersionBridge.flag("B", 2, 1)).isEqualTo("F");
        assertThat(VersionBridge.flag("Td", 2, 1)).isEqualTo("D");
        assertThat(VersionBridge.flag("Sr", 2, 1)).isEqualTo("F");
        assertThat(VersionBridge.flag("T", 2, 1)).isEqualTo("T");
        assertThat(VersionBridge.flag("B", 2, 2)).isEqualTo("B");
        assertThat(VersionBridge.flag("B", 1, 1)).isEqualTo("B");
    }
}
