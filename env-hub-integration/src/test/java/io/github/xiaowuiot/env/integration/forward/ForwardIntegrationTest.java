package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.IntegrationTestApplication;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.device.FrameMasks;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.data.store.StatRow;
import io.github.xiaowuiot.env.platform.data.store.StatStore;
import io.github.xiaowuiot.protocol.codec.util.Checksums;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Request;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * HJ 212 转发全流程：本平台按配置连上测试里的「上级平台」（协议库服务端），数据从事件总线进来，上级收到的报文用协议库解回来逐字段核对。
 * <ul>
 *   <li>重组 2017 → 2025 加密、等 9014、心跳；断线积压、恢复后按时间顺序补发且带 RF=1</li>
 *   <li>上级提取历史数据（9011 → 数据 → 9012，没有数据 ExeRtn=100）、取时间、拒绝其他命令、1014 换钥后用新密钥</li>
 *   <li>原样透传：明文一字不差；加密设备用设备密钥重新加密；按时间段补发对原样透传不可用</li>
 *   <li>重组 2025 → 2017 不等应答；按时间段从库里补发</li>
 *   <li>等 9014 超时原样重发、进死信、手动重发</li>
 *   <li>密码、密钥只以密文进库，接口、队列里都没有明文；链路状态给平台监控</li>
 * </ul>
 */
@SpringBootTest(classes = IntegrationTestApplication.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:eh-forward-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;"
                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "eh.integration.outbound.allow-loopback=true",
        "eh.integration.forward.reconnect-initial=200ms",
        "eh.integration.forward.reconnect-max=1s",
        "eh.integration.forward.retry-initial=300ms",
        "eh.integration.forward.retry-max=1s",
        "eh.integration.forward.maintenance-interval=500ms"
})
@AutoConfigureMockMvc
class ForwardIntegrationTest {

    private static final String K1 = "Ab3dEf7hJk9mNp2q";
    private static final String K2 = "Zx8cVb6nM4lK2jH0";
    private static final Duration WAIT = Duration.ofSeconds(20);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JsonMapper json;
    @Autowired
    private EventBus bus;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StatStore statStore;
    @Autowired
    private ForwardService forward;
    @Autowired
    private HistoryReader history;

    private final List<FakeUpstream> upstreams = new ArrayList<>();
    private final String s = Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));
    private String token;

    @AfterEach
    void tearDown() {
        upstreams.forEach(FakeUpstream::close);
    }

    @Test
    void historyReaderStopsAtTheRequestedNumberOfTimes() throws Exception {
        token = login();
        Dau dau = dau("2017", "123456", null, null);
        Instant h0 = Instant.parse("2026-03-01T00:00:00Z");
        List<StatRow> rows = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            rows.add(row(dau, h0.plus(Duration.ofHours(i)), "w01018", String.valueOf(40 + i)));
            rows.add(row(dau, h0.plus(Duration.ofHours(i)), "w21003", "1." + i));
        }
        statStore.write(rows);
        List<HistoryReader.Record> got = history.read(dau.id(), ForwardTypes.DataType.HOUR, h0,
                h0.plus(Duration.ofDays(1)), 3);
        // 只取前 3 个时刻，每个时刻的因子都完整
        assertThat(got).extracting(HistoryReader.Record::dataTime).containsExactly(h0, h0.plus(Duration.ofHours(1)),
                h0.plus(Duration.ofHours(2)));
        assertThat(got).allSatisfy(r -> assertThat(r.values()).containsOnlyKeys("w01018", "w21003"));
    }

    // ======================= 重组：2017 → 2025 加密 =======================

    @Test
    void rebuildEncryptedWaitAckHeartbeatThenBacklogReplaysWithRf() throws Exception {
        token = login();
        Dau dau = dau("2017", "123456", null, null);
        String up = "3702" + s + "00000000000001";
        FakeUpstream upstream = upstream(0);
        upstream.passwords.put(up, "up-pass");
        upstream.keys.put(up, List.of(ascii(K1)));

        long target = id(ok(HttpMethod.POST, "/api/v1/forward/targets", target("省级" + s, upstream.port(), "REBUILD",
                "2025", true, List.of("RTD", "HOUR"), true, 1)));
        JsonNode binding = ok(HttpMethod.POST, "/api/v1/forward/bindings", binding(target, dau.id(), up, "up-pass", K1,
                "31", List.of("w01018", "w21003")));
        // 密码、密钥只写不读
        assertThat(binding.toString()).doesNotContain("up-pass").doesNotContain(K1);
        assertThat(binding.at("/data/hasPassword").asBoolean()).isTrue();
        assertThat(binding.at("/data/upstreamKeyFingerprint").asString()).isEqualTo(MasterKeyCipher.fingerprint(K1));
        Map<String, Object> row = jdbc.queryForMap("select upstream_pw_enc, upstream_key_enc from eh_forward_binding "
                + "where id = ?", id(binding));
        assertThat(row.values()).allSatisfy(v -> assertThat(v.toString()).startsWith("enc:v2:")
                .doesNotContain("up-pass").doesNotContain(K1));

        awaitStatus(target, "CONNECTED");
        Instant t1 = Instant.parse("2026-06-01T01:30:00Z");
        bus.publish(new HubEvent.RtdReported(dau.ref(), "2017", t1, false, values("w01018", "Rtd", "25.6", "w01018",
                "Flag", "B", "w21003", "Rtd", "1.32", "w21003", "Flag", "N", "w01001", "Rtd", "7.1"), Instant.now()));
        Hj212Packet p = await().atMost(WAIT).until(() -> upstream.received(up, "2011"), l -> !l.isEmpty()).getFirst();
        assertThat(p.isEncrypted()).isTrue();
        assertThat(p.getCipherKey()).isEqualTo(ascii(K1));
        assertThat(p.version()).isEqualTo(2);
        assertThat(p.getFlag()).isEqualTo(9);
        assertThat(p.getPw()).isEqualTo("up-pass");
        assertThat(p.getSt()).isEqualTo("31");
        assertThat(p.getParam("DataTime")).isEqualTo("20260601093000");
        assertThat(p.getFactors()).containsOnlyKeys("w01018", "w21003");
        assertThat(p.getFactors().get("w01018")).containsEntry("Flag", "D");
        // 原始字节：长度、CRC 按明文，CP 是密文
        byte[] frame = FakeUpstream.frames(upstream.rawIn(up)).stream()
                .filter(f -> new String(f, StandardCharsets.ISO_8859_1).contains("CN=2011")).findFirst().orElseThrow();
        assertEncryptedFrame(frame, K1);
        // 等 9014：收到后标已确认
        awaitOutbox(target, "ACKED", 1);
        // 2025 目标按间隔发心跳
        await().atMost(WAIT).until(() -> new String(upstream.rawIn(up), StandardCharsets.ISO_8859_1).contains("CN=9015"));

        JsonNode view = ok(HttpMethod.GET, "/api/v1/forward/targets/" + target, null).get("data");
        assertThat(view.get("linksUp").asInt()).isEqualTo(1);
        assertThat(view.get("lastConnectedAt").isNull()).isFalse();
        assertThat(forward.links()).anySatisfy(l -> {
            assertThat(l.category()).isEqualTo("forward");
            assertThat(l.id()).isEqualTo(String.valueOf(target));
            assertThat(l.state()).isEqualTo(LinkStatus.State.UP);
        });

        // ---- 上级断了：积压，恢复后按数据时间补发，2025 带 RF=1、用新 QN ----
        int port = upstream.port();
        upstream.close();
        awaitStatus(target, "DOWN");
        assertThat(forward.links()).anySatisfy(l -> {
            assertThat(l.id()).isEqualTo(String.valueOf(target));
            assertThat(l.state()).isEqualTo(LinkStatus.State.DOWN);
        });
        Instant h8 = Instant.parse("2026-06-01T00:00:00Z");
        Instant h9 = Instant.parse("2026-06-01T01:00:00Z");
        bus.publish(stat(dau, HubEvent.Period.HOUR, h9, "41.2"));
        bus.publish(stat(dau, HubEvent.Period.HOUR, h8, "40.1"));
        await().atMost(WAIT).until(() -> jdbc.queryForObject("select count(*) from eh_forward_outbox where "
                + "target_id = ? and status = 'PENDING' and refill = true", Long.class, target) == 2);
        forward.refreshCounts();
        assertThat(ok(HttpMethod.GET, "/api/v1/forward/targets/" + target, null).at("/data/backlog").asLong())
                .isEqualTo(2);
        JsonNode summary = ok(HttpMethod.GET, "/api/v1/forward/summary", null).get("data");
        assertThat(summary.toString()).contains("省级" + s).contains("DOWN");

        FakeUpstream again = upstream(port);
        again.passwords.put(up, "up-pass");
        again.keys.put(up, List.of(ascii(K1)));
        List<Hj212Packet> hours = await().atMost(WAIT).until(() -> again.received(up, "2061"), l -> l.size() == 2);
        assertThat(hours).extracting(x -> x.getParam("DataTime")).containsExactly("20260601080000", "20260601090000");
        assertThat(hours).allSatisfy(x -> {
            assertThat(x.isRefill()).isTrue();
            assertThat(x.isEncrypted()).isTrue();
        });
        assertThat(hours.getFirst().getFactors().get("w01018")).containsEntry("Avg", "40.1");
        awaitOutbox(target, "ACKED", 3);
        // 队列里存的数据段没有密码
        assertThat(jdbc.queryForList("select frame from eh_forward_outbox where target_id = ?", String.class, target))
                .allSatisfy(f -> assertThat(f).contains("PW=" + FrameMasks.MASKED_PW + ";").doesNotContain("up-pass"));
        long rowId = num(ok(HttpMethod.GET, "/api/v1/forward/outbox?targetId=" + target, null).at("/data/items/0/id"));
        JsonNode detail = ok(HttpMethod.GET, "/api/v1/forward/outbox/" + rowId, null).get("data");
        assertThat(detail.get("frame").asString()).contains("PW=******").doesNotContain("up-pass");
    }

    // ======================= 上级发来的请求、换钥 =======================

    @Test
    void upstreamExtractsHistoryAsksTimeAndRotatesKey() throws Exception {
        token = login();
        Dau dau = dau("2017", "123456", null, null);
        String up = "3703" + s + "00000000000002";
        FakeUpstream upstream = upstream(0);
        upstream.passwords.put(up, "up-pass");
        upstream.keys.put(up, List.of(ascii(K1)));
        long target = id(ok(HttpMethod.POST, "/api/v1/forward/targets", target("市级" + s, upstream.port(), "REBUILD",
                "2025", true, List.of("RTD"), true, 0)));
        long bindingId = id(ok(HttpMethod.POST, "/api/v1/forward/bindings", binding(target, dau.id(), up, "up-pass", K1,
                "32", null)));
        Instant h8 = Instant.parse("2026-06-01T00:00:00Z");
        Instant h9 = Instant.parse("2026-06-01T01:00:00Z");
        statStore.write(List.of(row(dau, h8, "w01018", "40.10"), row(dau, h8, "w21003", "1.5"),
                row(dau, h9, "w01018", "41.2")));
        awaitStatus(target, "CONNECTED");
        // 先有一条数据，上级那边才有这个 MN 的会话
        bus.publish(new HubEvent.RtdReported(dau.ref(), "2017", h9, false, values("w01018", "Rtd", "1"), Instant.now()));
        await().atMost(WAIT).until(() -> upstream.online(up));

        Hj212CommandSender.Result r = upstream.request(Hj212Request.of(up, "2061").param("BeginTime", "20260601080000")
                .param("EndTime", "20260601090000"));
        assertThat(r.qnRtn).isEqualTo(1);
        assertThat(r.exeRtn).isEqualTo(1);
        assertThat(r.data).hasSize(2);
        assertThat(r.data).allSatisfy(d -> {
            assertThat(d.isEncrypted()).isTrue();
            assertThat(d.needAck()).isFalse();
            assertThat(d.getQn()).isNotEqualTo(r.qn);
            assertThat(d.getMn()).isEqualTo(up);
        });
        assertThat(r.data.getFirst().getFactors().get("w01018")).containsEntry("Avg", "40.1");
        assertThat(r.data.getFirst().getFactors().get("w21003")).containsEntry("Avg", "1.5");

        Hj212CommandSender.Result none = upstream.request(Hj212Request.of(up, "2051")
                .param("BeginTime", "20200101000000").param("EndTime", "20200101010000"));
        assertThat(none.qnRtn).isEqualTo(1);
        assertThat(none.exeRtn).isEqualTo(100);

        Hj212CommandSender.Result time = upstream.request(Hj212Request.of(up, "1011"));
        assertThat(time.exeRtn).isEqualTo(1);
        assertThat(time.data).anySatisfy(d -> assertThat(d.getParam("SystemTime")).hasSize(14));

        Hj212CommandSender.Result rejected = upstream.request(Hj212Request.of(up, "3011"));
        assertThat(rejected.qnRtn).isEqualTo(2);

        // 时间段超过上限（小时数据 1 年）：条件错误，不去扫大段分表
        Hj212CommandSender.Result tooLong = upstream.request(Hj212Request.of(up, "2061")
                .param("BeginTime", "20200101000000").param("EndTime", "20260601090000"));
        assertThat(tooLong.qnRtn).isEqualTo(1);
        assertThat(tooLong.exeRtn).isEqualTo(3);
        assertThat(tooLong.data).isEmpty();

        // 上级下发新密钥：用旧密钥加密的 1014，本平台回 9011、保存、9012
        Hj212CommandSender.Result rotate = upstream.request(Hj212Request.of(up, "1014")
                .param("SKCreateTime", "20261211100000000").param("NewSK", K2));
        assertThat(rotate.qnRtn).isEqualTo(1);
        assertThat(rotate.exeRtn).isEqualTo(1);
        JsonNode b = ok(HttpMethod.GET, "/api/v1/forward/bindings/" + bindingId, null).get("data");
        assertThat(b.get("upstreamKeyFingerprint").asString()).isEqualTo(MasterKeyCipher.fingerprint(K2));
        assertThat(b.get("upstreamKeyCreatedAt").asString()).isEqualTo("20261211100000000");
        assertThat(jdbc.queryForObject("select upstream_key_enc from eh_forward_binding where id = ?", String.class,
                bindingId)).startsWith("enc:v2:").doesNotContain(K2);
        upstream.keys.put(up, List.of(ascii(K2), ascii(K1)));
        upstream.received.clear();
        bus.publish(new HubEvent.RtdReported(dau.ref(), "2017", h9.plusSeconds(30), false, values("w01018", "Rtd", "2"),
                Instant.now()));
        Hj212Packet next = await().atMost(WAIT).until(() -> upstream.received(up, "2011"), l -> !l.isEmpty()).getFirst();
        assertThat(next.getCipherKey()).isEqualTo(ascii(K2));
    }

    // ======================= 原样透传 =======================

    @Test
    void rawPassThroughKeepsBytesAndReEncrypts() throws Exception {
        token = login();
        Dau d2017 = dau("2017", "123456", null, null);
        Dau d2025 = dau("2025", "654321", "REQUIRED", K1);
        FakeUpstream upstream = upstream(0);
        upstream.passwords.put(d2017.mn(), "123456");
        upstream.passwords.put(d2025.mn(), "654321");
        upstream.keys.put(d2025.mn(), List.of(ascii(K1)));
        long target = id(ok(HttpMethod.POST, "/api/v1/forward/targets", target("园区" + s, upstream.port(), "RAW", null,
                false, List.of("RTD", "MINUTE"), true, 0)));
        JsonNode raw = ok(HttpMethod.POST, "/api/v1/forward/bindings", binding(target, d2017.id(), "IGNORED", "x", null,
                null, null));
        assertThat(raw.at("/data/upstreamMn").isNull()).isTrue();
        assertThat(raw.at("/data/hasPassword").asBoolean()).isFalse();
        ok(HttpMethod.POST, "/api/v1/forward/bindings", binding(target, d2025.id(), null, null, null, null, null));
        awaitStatus(target, "CONNECTED");
        assertThat(ok(HttpMethod.GET, "/api/v1/forward/targets/" + target, null).at("/data/linksTotal").asInt())
                .isEqualTo(2);

        String plain = "QN=20260601093000123;ST=32;CN=2011;PW=123456;MN=" + d2017.mn()
                + ";Flag=5;CP=&&DataTime=20260601093000;w01018-Rtd=25.6,w01018-Flag=N;w21003-Rtd=1.32,w21003-Flag=N&&";
        String original = Hj212Format.frame(plain);
        bus.publish(new HubEvent.RawFrame(d2017.ref(), "c1", HubEvent.Direction.UP,
                FrameMasks.maskPassword(original.trim()), true, false, Instant.now(), true));
        await().atMost(WAIT).until(() -> !upstream.received(d2017.mn(), "2011").isEmpty());
        assertThat(FakeUpstream.frames(upstream.rawIn(d2017.mn()))).anySatisfy(f ->
                assertThat(new String(f, StandardCharsets.UTF_8)).isEqualTo(original));

        String enc = "QN=20260601093100456;ST=31;CN=2051;PW=654321;MN=" + d2025.mn()
                + ";Flag=9;CP=&&DataTime=20260601093000;a21026-Avg=12.5,a21026-Flag=N;a34013-Avg=7.1,a34013-Flag=N&&";
        // 接入层给的是解密后的明文（标 decrypted）
        bus.publish(new HubEvent.RawFrame(d2025.ref(), "c2", HubEvent.Direction.UP,
                FrameMasks.maskPassword(Hj212Format.frame(enc).trim()), true, true, Instant.now(), true));
        // 心跳不是数据，不转
        bus.publish(new HubEvent.RawFrame(d2025.ref(), "c2", HubEvent.Direction.UP, FrameMasks.maskPassword(
                Hj212Format.frame("QN=1;ST=31;CN=9015;PW=654321;MN=" + d2025.mn() + ";Flag=9;CP=&&&&").trim()), true,
                false, Instant.now(), true));
        Hj212Packet p = await().atMost(WAIT).until(() -> upstream.received(d2025.mn(), "2051"), l -> !l.isEmpty())
                .getFirst();
        assertThat(p.isEncrypted()).isTrue();
        assertThat(p.getQn()).isEqualTo("20260601093100456");
        assertThat(p.getPw()).isEqualTo("654321");
        assertThat(FakeUpstream.frames(upstream.rawIn(d2025.mn()))).anySatisfy(f ->
                assertThat(f).isEqualTo(Hj212Format.frameBytes(enc, ascii(K1))));
        awaitOutbox(target, "ACKED", 2);
        assertThat(jdbc.queryForObject("select count(*) from eh_forward_outbox where target_id = ? and cn = '9015'",
                Long.class, target)).isZero();

        // 原样透传不能按时间段补发（库里没有原始报文）
        JsonNode bad = call(HttpMethod.POST, "/api/v1/forward/targets/" + target + "/replay", Map.of("dataTypes",
                List.of("MINUTE"), "begin", "2026-06-01T00:00:00Z", "end", "2026-06-01T02:00:00Z"), 400);
        assertThat(bad.get("code").asInt()).isEqualTo(40105);
    }

    // ======================= 重组：2025 → 2017，不等应答；按时间段补发 =======================

    @Test
    void rebuild2025To2017WithoutAckAndReplayFromDatabase() throws Exception {
        token = login();
        Dau dau = dau("2025", "654321", null, null);
        String up = "3704" + s + "00000000000003";
        FakeUpstream upstream = upstream(0);
        upstream.passwords.put(up, "pw17");
        long target = id(ok(HttpMethod.POST, "/api/v1/forward/targets", target("企业" + s, upstream.port(), "REBUILD",
                "2017", false, List.of("HOUR"), false, 0)));
        ok(HttpMethod.POST, "/api/v1/forward/bindings", binding(target, dau.id(), up, "pw17", null, "31", null));
        awaitStatus(target, "CONNECTED");

        Map<String, Map<String, String>> v = values("a21026", "Avg", "12.5", "a21026", "WcAvg", "13.0", "a21026",
                "Flag", "St", "a34013", "Avg", "7.1", "a34013", "Flag", "Td");
        bus.publish(new HubEvent.StatReported(dau.ref(), "2025", "2061", HubEvent.Period.HOUR,
                Instant.parse("2026-06-02T00:00:00Z"), false, false, null, v, Instant.now()));
        // 实时数据没选，不转
        bus.publish(new HubEvent.RtdReported(dau.ref(), "2025", Instant.now(), false, v, Instant.now()));
        Hj212Packet p = await().atMost(WAIT).until(() -> upstream.received(up, "2061"), l -> !l.isEmpty()).getFirst();
        assertThat(p.getFlag()).isEqualTo(4);
        assertThat(p.isEncrypted()).isFalse();
        assertThat(p.getFactors().get("a21026")).containsEntry("Flag", "F").doesNotContainKey("WcAvg");
        assertThat(p.getFactors().get("a34013")).containsEntry("Flag", "D");
        awaitOutbox(target, "SENT", 1);
        assertThat(upstream.received(up, "2011")).isEmpty();

        statStore.write(List.of(row(dau, Instant.parse("2026-05-01T00:00:00Z"), "a21026", "10"),
                row(dau, Instant.parse("2026-05-01T01:00:00Z"), "a21026", "11")));
        JsonNode queued = ok(HttpMethod.POST, "/api/v1/forward/targets/" + target + "/replay", Map.of(
                "dauIds", List.of(dau.id()), "dataTypes", List.of("HOUR"), "begin", "2026-05-01T00:00:00Z",
                "end", "2026-05-01T05:00:00Z"));
        assertThat(queued.at("/data/queued").asInt()).isEqualTo(2);
        List<Hj212Packet> replayed = await().atMost(WAIT).until(() -> upstream.received(up, "2061"), l -> l.size() == 3);
        assertThat(replayed.subList(1, 3)).extracting(x -> x.getParam("DataTime"))
                .containsExactly("20260501080000", "20260501090000");
        // 2017 没有 RF
        assertThat(replayed).noneMatch(Hj212Packet::isRefill);
        // 时间段有上限：实时、分钟 31 天
        call(HttpMethod.POST, "/api/v1/forward/targets/" + target + "/replay", Map.of("dataTypes", List.of("RTD"),
                "begin", "2026-01-01T00:00:00Z", "end", "2026-03-01T00:00:00Z"), 400);
    }

    // ======================= 等 9014 超时 =======================

    @Test
    void missingAckIsResentThenDeadThenRetriedManually() throws Exception {
        token = login();
        Dau dau = dau("2017", "123456", null, null);
        String up = "3705" + s + "00000000000004";
        FakeUpstream upstream = upstream(0);
        upstream.passwords.put(up, "up");
        upstream.ack = false;
        Map<String, Object> form = new LinkedHashMap<>(target("超时" + s, upstream.port(), "REBUILD", "2025", false,
                List.of("RTD"), true, 0));
        form.put("ackTimeoutSec", 1);
        form.put("resendCount", 1);
        form.put("maxAttempts", 1);
        long target = id(ok(HttpMethod.POST, "/api/v1/forward/targets", form));
        ok(HttpMethod.POST, "/api/v1/forward/bindings", binding(target, dau.id(), up, "up", null, "32", null));
        awaitStatus(target, "CONNECTED");
        bus.publish(new HubEvent.RtdReported(dau.ref(), "2017", Instant.now(), false, values("w01018", "Rtd", "1"),
                Instant.now()));
        awaitOutbox(target, "DEAD", 1);
        List<Hj212Packet> got = upstream.received(up, "2011");
        // 超时原样重发：同一 QN，不带 RF
        assertThat(got).hasSize(2);
        assertThat(got.get(0).getQn()).isEqualTo(got.get(1).getQn());
        assertThat(got).noneMatch(Hj212Packet::isRefill);
        JsonNode dead = ok(HttpMethod.GET, "/api/v1/forward/outbox?targetId=" + target + "&status=DEAD", null)
                .at("/data/items/0");
        assertThat(dead.get("attempts").asInt()).isEqualTo(1);
        assertThat(dead.get("lastError").asString()).contains("9014");
        // 按状态计数（页签上的数字）：五种状态都有，这个目标只有一条死信
        JsonNode counts = ok(HttpMethod.GET, "/api/v1/forward/outbox/counts?targetId=" + target, null).get("data");
        assertThat(counts.get("DEAD").asLong()).isEqualTo(1);
        assertThat(counts.get("PENDING").asLong()).isZero();
        assertThat(counts.get("SENT").asLong()).isZero();
        assertThat(counts.get("ACKED").asLong()).isZero();
        assertThat(counts.get("FAILED").asLong()).isZero();
        String otherDau = "&dauId=" + (dau.ref().dauId() + 999);
        assertThat(ok(HttpMethod.GET, "/api/v1/forward/outbox/counts?targetId=" + target + otherDau, null)
                .at("/data/DEAD").asLong()).isZero();

        upstream.ack = true;
        ok(HttpMethod.POST, "/api/v1/forward/outbox/" + num(dead.get("id")) + "/retry", null);
        awaitOutbox(target, "ACKED", 1);
        // 手动重发按补发处理：新 QN、RF=1
        Hj212Packet retried = upstream.received(up, "2011").getLast();
        assertThat(retried.isRefill()).isTrue();
        assertThat(retried.getQn()).isNotEqualTo(got.getFirst().getQn());
    }

    // ======================= 工具 =======================

    private record Dau(long id, String mn, long siteId) {
        DeviceRef ref() {
            return new DeviceRef(mn, id, siteId, "站点", 1L);
        }
    }

    private Dau dau(String version, String password, String encryptMode, String key) throws Exception {
        long site = id(ok(HttpMethod.POST, "/api/v1/sites", Map.of("orgId", 1, "name", "转发站点" + s + version
                + ThreadLocalRandom.current().nextInt(1000), "siteType", "WASTEWATER", "st", "32")));
        String mn = (version.equals("2025") ? "0100" : "5555") + s + String.format("%014d",
                ThreadLocalRandom.current().nextLong(1, 99_999_999_999_999L));
        Map<String, Object> form = new LinkedHashMap<>(Map.of("siteId", site, "mn", mn, "protocolVersion", version,
                "password", password, "st", version.equals("2025") ? "31" : "32"));
        if (encryptMode != null) {
            form.put("encryptMode", encryptMode);
        }
        if (key != null) {
            form.put("initialKey", key);
        }
        return new Dau(id(ok(HttpMethod.POST, "/api/v1/daus", form)), mn, site);
    }

    private static Map<String, Object> target(String name, int port, String mode, String version, boolean encrypt,
                                              List<String> types, boolean waitAck, int heartbeat) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("host", "127.0.0.1");
        m.put("port", port);
        m.put("mode", mode);
        m.put("targetVersion", version);
        m.put("encrypt", encrypt);
        m.put("dataTypes", types);
        m.put("waitAck", waitAck);
        m.put("heartbeatSec", heartbeat);
        m.put("ackTimeoutSec", 3);
        return m;
    }

    private static Map<String, Object> binding(long target, long dau, String mn, String pw, String key, String st,
                                               List<String> filter) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("targetId", target);
        m.put("dauId", dau);
        m.put("upstreamMn", mn);
        m.put("upstreamPassword", pw);
        m.put("upstreamKey", key);
        m.put("upstreamSt", st);
        m.put("factorFilter", filter);
        return m;
    }

    private static Map<String, Map<String, String>> values(String... kv) {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (int i = 0; i + 2 < kv.length; i += 3) {
            out.computeIfAbsent(kv[i], k -> new LinkedHashMap<>()).put(kv[i + 1], kv[i + 2]);
        }
        return out;
    }

    private static HubEvent.StatReported stat(Dau dau, HubEvent.Period period, Instant t, String avg) {
        return new HubEvent.StatReported(dau.ref(), "2017", "2061", period, t, false, false, null,
                values("w01018", "Avg", avg, "w01018", "Flag", "N"), Instant.now());
    }

    private static StatRow row(Dau dau, Instant t, String code, String avg) {
        BigDecimal[] v = new BigDecimal[StatRow.FIELDS.size()];
        v[StatRow.FIELDS.indexOf("Avg")] = StatRow.number(avg);
        return new StatRow(DataTables.Kind.HOUR, dau.id(), dau.siteId(), code, t, v, null, "N", null, false, "UPLOAD",
                null, Instant.now());
    }

    private static void assertEncryptedFrame(byte[] frame, String key) {
        int len = Integer.parseInt(new String(frame, 2, 4, StandardCharsets.US_ASCII));
        byte[] data = Arrays.copyOfRange(frame, 6, 6 + len);
        byte[] plain = Hj212Crypto.decrypt(data, ascii(key));
        assertThat(Hj212Crypto.looksLikeCiphertext(data)).isTrue();
        assertThat(plain.length).isEqualTo(len);
        assertThat(new String(frame, 6 + len, 4, StandardCharsets.US_ASCII))
                .isEqualTo(String.format("%04X", Checksums.crc16Hj212(plain)));
        Hj212Packet p = Hj212Format.parse(new String(plain, StandardCharsets.UTF_8));
        assertThat(p.getCn()).isEqualTo("2011");
    }

    private void awaitStatus(long target, String status) {
        await().atMost(WAIT).until(() -> ok(HttpMethod.GET, "/api/v1/forward/targets/" + target, null)
                .at("/data/status").asString(), status::equals);
    }

    private void awaitOutbox(long target, String status, int count) {
        await().atMost(WAIT).until(() -> jdbc.queryForObject("select count(*) from eh_forward_outbox where target_id = ? "
                + "and status = ?", Long.class, target, status), n -> n == count);
    }

    private FakeUpstream upstream(int port) throws InterruptedException {
        FakeUpstream u = new FakeUpstream().start(port);
        upstreams.add(u);
        return u;
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private String login() throws Exception {
        token = null;
        return call(HttpMethod.POST, "/api/v1/auth/login", Map.of("username", "admin", "password", "Admin12345"), 200)
                .at("/data/tokens/accessToken").asString();
    }

    /** 台账接口返回的 data 就是 ID，转发接口返回带 id 的对象；长整数按字符串输出。 */
    private static long id(JsonNode node) {
        JsonNode data = node.get("data");
        return num(data.isObject() ? data.get("id") : data);
    }

    private static long num(JsonNode n) {
        return n.isString() ? Long.parseLong(n.asString()) : n.asLong();
    }

    private JsonNode ok(HttpMethod method, String url, Object body) throws Exception {
        return call(method, url, body, 200);
    }

    private JsonNode call(HttpMethod method, String url, Object body, int expected) throws Exception {
        MockHttpServletRequestBuilder req = request(method, url).accept(MediaType.APPLICATION_JSON);
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        var response = mvc.perform(req).andReturn().getResponse();
        String text = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as("%s %s → %s", method, url, text).isEqualTo(expected);
        return json.readTree(text);
    }
}
