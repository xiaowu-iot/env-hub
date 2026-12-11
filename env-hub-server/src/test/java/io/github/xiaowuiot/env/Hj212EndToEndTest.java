package io.github.xiaowuiot.env;

import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.access.raw.RecentFrames;
import io.github.xiaowuiot.env.access.state.AccessBackground;
import io.github.xiaowuiot.env.access.state.DeviceStateTracker;
import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.simulator.SimulatedDevice;
import io.github.xiaowuiot.env.simulator.Simulator;
import io.github.xiaowuiot.env.simulator.SimulatorOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 端到端：全部角色、H2 数据库台账（随机端口），用仓库自带的模拟器连上来。
 * <ul>
 *   <li>接口登记站点和 2017 版数采仪 → 设备上线，实时、分钟数据带着站点进总线，平台按 Flag 回 9014</li>
 *   <li>2025 版（SM4 加密）：MN 为空发 1001 → 待激活列表 → 赋码（已登记的 MN 不带 reactivate 拒绝）→ 1002 成功 →
 *   新 MN 上线，加密数据解开进总线；库里的密钥是密文，接口只给指纹</li>
 *   <li>平台主动换钥：1014 下发、9012 成功后换上新密钥，之后的加密数据照常解开；命令记录里新密钥打码</li>
 *   <li>命令记录落库（1002、1014、1011），设备状态落库，最近帧上下行都有</li>
 *   <li>未登记的一台：进未登记列表（带最近一帧），数据不进总线</li>
 * </ul>
 */
@Import(IoThreadJdbcGuard.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eh.hj212.port=0",
        "eh.media.port=0",
        "eh.platform.security.bootstrap-admin-password=" + Hj212EndToEndTest.ADMIN_PASSWORD,
        "logging.file.name="
})
class Hj212EndToEndTest {

    static final String MN_2017 = "8888888" + "0000000000000000" + "1";
    static final String NEW_MN_2025 = "010000A8900016F000169DC0";
    static final String KEY = "1234567890abcdef";
    static final String ADMIN_PASSWORD = "E2e-Admin-12345";
    static final String UNKNOWN_MN = "7777777" + "0000000000000000" + "1";
    static final String GONE_MN = "6666666" + "0000000000000000" + "1";
    static final String LOCAL_ADDR = "127\\.0\\.0\\.1:\\d+";

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void dataDir(DynamicPropertyRegistry registry) {
        registry.add("eh.data-dir", () -> dataDir.toString());
    }

    @Value("${local.server.port}")
    int httpPort;
    @Autowired
    EventBus bus;
    @Autowired
    Hj212AccessService access;
    @Autowired
    CommandGateway commands;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JsonMapper json;
    @Autowired
    AccessBackground background;
    @Autowired
    RecentFrames recentFrames;
    @Autowired
    AsyncWriter accessWriter;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<HubEvent> events = new CopyOnWriteArrayList<>();
    private final List<Simulator> simulators = new CopyOnWriteArrayList<>();
    private EventBus.Subscription subscription;
    private String token;

    @AfterEach
    void tearDown() {
        simulators.forEach(Simulator::close);
        if (subscription != null) {
            subscription.close();
        }
        // 整个过程（上线、加密、激活、换钥、未登记、命令）Netty IO 线程上一次都没有碰数据库
        assertThat(IoThreadJdbcGuard.VIOLATIONS).isEmpty();
    }

    @Test
    void ledgerDevicesActivationKeysCommandsAndFrames() throws Exception {
        subscription = bus.subscribe(EventBus.Spec.of("e2e-test"), events::add);
        assertThat(send("GET", "/api/v1/sites", null).statusCode()).isEqualTo(401);
        token = login();

        // 台账：站点、2017 版数采仪
        long siteId = id(ok("POST", "/api/v1/sites", Map.of("orgId", 1, "name", "1 号排口", "siteType", "WASTEWATER",
                "phone", "13800138000")));
        long dau2017 = id(ok("POST", "/api/v1/daus", Map.of("siteId", siteId, "mn", MN_2017,
                "protocolVersion", "2017", "password", "123456")));
        assertThat(ok("GET", "/api/v1/sites?keyword=1 号", null).toString()).contains("138****8000")
                .doesNotContain("13800138000");

        int port = access.port();
        SimulatedDevice d2017 = start(new SimulatorOptions().port(port).version(2017).mnPrefix("8888888")
                .rtdIntervalSeconds(1).minuteIntervalSeconds(1));
        SimulatedDevice d2025 = start(new SimulatorOptions().port(port).version(2025)
                .medium(SimulatorOptions.Medium.GAS).encrypt(true).key(KEY).activate(true)
                .rtdIntervalSeconds(1).minuteIntervalSeconds(1).heartbeatSeconds(1));
        start(new SimulatorOptions().port(port).version(2017).mnPrefix("7777777").rtdIntervalSeconds(1));
        assertThat(d2017.mn()).isEqualTo(MN_2017);

        // 2017：上线，实时和分钟数据带着台账里的站点进总线，平台按 Flag 回 9014
        awaitEvent(e -> e instanceof HubEvent.SessionOnline s && s.device().mn().equals(MN_2017)
                && "2017".equals(s.session().protocolVersion()));
        HubEvent.RtdReported rtd = (HubEvent.RtdReported) awaitEvent(e -> e instanceof HubEvent.RtdReported r
                && r.device().mn().equals(MN_2017));
        assertThat(rtd.device().dauId()).isEqualTo(dau2017);
        assertThat(rtd.device().siteId()).isEqualTo(siteId);
        assertThat(rtd.device().siteName()).isEqualTo("1 号排口");
        assertThat(rtd.device().orgId()).isEqualTo(1L);
        assertThat(rtd.values()).containsKeys("w01018", "w21003", "w01001", "w00000");
        awaitEvent(e -> e instanceof HubEvent.StatReported s && s.device().mn().equals(MN_2017)
                && s.period() == HubEvent.Period.MINUTE && s.values().get("w00000").containsKey("Cou"));
        await().atMost(Duration.ofSeconds(20)).until(() -> d2017.dataAcks() >= 2);
        assertThat(ok("GET", "/api/v1/daus/" + dau2017 + "/state", null).get("data").get("online").asBoolean())
                .isTrue();

        // 2025：1001 → 待激活列表 → 赋码 → 1002 → 新 MN 上线
        awaitEvent(e -> e instanceof HubEvent.ActivationRequested);
        AtomicReference<JsonNode> activation = new AtomicReference<>();
        await().atMost(Duration.ofSeconds(20)).until(() -> {
            for (JsonNode a : ok("GET", "/api/v1/activations", null).get("data")) {
                if (d2025.hardwareSn().equals(a.get("hwSn").asString())) {
                    activation.set(a);
                    return true;
                }
            }
            return false;
        });
        // 远端地址统一写成 host:port，没有 InetSocketAddress.toString 的前导斜杠
        assertThat(activation.get().get("remoteAddr").asString()).matches(LOCAL_ADDR);
        assertThat(activation.get().get("connections")).hasSize(1);
        assertThat(activation.get().at("/connections/0/remoteAddr").asString()).matches(LOCAL_ADDR);
        assertThat(activation.get().get("conflict").asBoolean()).isFalse();
        String approve = "/api/v1/activations/" + activation.get().get("id").asString() + "/approve";
        // MN 不是 24 位 0~9、A~F：400；已登记的 MN（2017 那台）不带 reactivate：409，不下发 1002
        assertThat(send("POST", approve, Map.of("siteId", siteId, "mn", "XYZ")).statusCode()).isEqualTo(400);
        HttpResponse<String> taken = send("POST", approve, Map.of("siteId", siteId, "mn", MN_2017));
        assertThat(taken.statusCode()).as(taken.body()).isEqualTo(409);
        assertThat(d2025.mn()).isEmpty();
        long activateCmd = commandId(ok("POST", approve, Map.of("siteId", siteId, "mn", NEW_MN_2025,
                "initialKey", KEY, "checklist", List.of("F.1", "F.2"))));
        awaitCommand(activateCmd, "SUCCESS");
        assertThat(d2025.mn()).isEqualTo(NEW_MN_2025);
        awaitEvent(e -> e instanceof HubEvent.SessionOnline s && s.device().mn().equals(NEW_MN_2025));
        HubEvent.RtdReported encrypted = (HubEvent.RtdReported) awaitEvent(e -> e instanceof HubEvent.RtdReported r
                && r.device().mn().equals(NEW_MN_2025));
        assertThat(encrypted.version()).isEqualTo("2025");
        assertThat(encrypted.device().siteId()).isEqualTo(siteId);
        assertThat(encrypted.values()).containsKeys("a21026", "a19001");

        // 台账里的 2025 数采仪：激活后状态 ACTIVE、记下硬件序号；密钥只给指纹，库里是密文
        JsonNode dau2025 = ok("GET", "/api/v1/daus?keyword=" + NEW_MN_2025, null).get("data").get("items").get(0);
        long dau2025Id = Long.parseLong(dau2025.get("id").asString());
        await().atMost(Duration.ofSeconds(10)).until(() -> "ACTIVE".equals(
                ok("GET", "/api/v1/daus/" + dau2025Id, null).get("data").get("status").asString()));
        JsonNode activated = ok("GET", "/api/v1/daus/" + dau2025Id, null).get("data");
        assertThat(activated.get("hwSn").asString()).isEqualTo(d2025.hardwareSn());
        // 联网激活只有 2025 版；通信方式、超时、重发按表 1 的 4G 默认值
        assertThat(activated.get("protocolVersion").asString()).isEqualTo("2025");
        assertThat(activated.get("commType").asString()).isEqualTo("4G");
        assertThat(activated.get("timeoutSec").asInt()).isEqualTo(10);
        assertThat(activated.get("retries").asInt()).isEqualTo(3);
        JsonNode state2025 = ok("GET", "/api/v1/daus/" + dau2025Id + "/state", null).get("data");
        assertThat(state2025.get("online").asBoolean()).isTrue();
        assertThat(state2025.get("encrypted").asBoolean()).isTrue();
        assertThat(state2025.get("remoteAddr").asString()).matches(LOCAL_ADDR);
        assertThat(state2025.get("decryptFailed").asBoolean()).isFalse();
        assertThat(state2025.get("keyDaysLeft").asLong()).isEqualTo(90);
        String fp = MasterKeyCipher.fingerprint(KEY);
        JsonNode keys = ok("GET", "/api/v1/daus/" + dau2025Id + "/keys", null);
        assertThat(keys.toString()).contains(fp).doesNotContain(KEY);
        assertThat(jdbc.queryForList("select key_enc from eh_dau_key", String.class))
                .isNotEmpty().allSatisfy(k -> assertThat(k).startsWith("enc:v2:").doesNotContain(KEY));
        assertThat(jdbc.queryForList("select password_enc from eh_dau where password_enc is not null", String.class))
                .isNotEmpty().allSatisfy(p -> assertThat(p).startsWith("enc:v2:").doesNotContain("123456"));

        // 平台主动换钥：1014 → 9012 成功 → 新密钥生效，之后的加密数据照常解开
        long rotateCmd = commandId(ok("POST", "/api/v1/daus/" + dau2025Id + "/keys/rotate", null));
        awaitCommand(rotateCmd, "SUCCESS");
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            JsonNode list = ok("GET", "/api/v1/daus/" + dau2025Id + "/keys", null).get("data");
            List<String> kinds = new ArrayList<>();
            String current = null;
            for (JsonNode k : list) {
                kinds.add(k.get("kind").asString());
                if ("CURRENT".equals(k.get("kind").asString())) {
                    current = k.get("fingerprint").asString();
                }
            }
            return kinds.containsAll(List.of("INITIAL", "CURRENT", "PREVIOUS")) && !fp.equals(current);
        });
        Instant rotated = Instant.now();
        awaitEvent(e -> e instanceof HubEvent.KeyEvent k && k.action() == HubEvent.KeyAction.ROTATED
                && k.device().mn().equals(NEW_MN_2025));
        awaitEvent(e -> e instanceof HubEvent.RtdReported r && r.device().mn().equals(NEW_MN_2025)
                && r.occurredAt().isAfter(rotated.plusMillis(500)));
        JsonNode rotateRecord = ok("GET", "/api/v1/commands/" + rotateCmd, null).get("data");
        assertThat(rotateRecord.get("cn").asString()).isEqualTo("1014");
        assertThat(rotateRecord.get("source").asString()).isEqualTo("WEB");
        assertThat(rotateRecord.get("operator").asString()).isEqualTo("admin");
        assertThat(rotateRecord.get("payload").asString()).contains("NewSK").contains("****************");

        // 命令网关下发 1011：命令记录落库
        CommandGateway.CommandResult r = commands.send(MN_2017, "1011", Map.of(), Duration.ofSeconds(10))
                .get(30, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(r.status()).isEqualTo("SUCCESS");
        assertThat(r.data()).anySatisfy(d -> assertThat(d).containsKey("SystemTime"));
        awaitCommand(r.commandId(), "SUCCESS");
        JsonNode records = ok("GET", "/api/v1/commands?dauId=" + dau2017, null).get("data").get("items");
        assertThat(records.toString()).contains("\"cn\":\"1011\"").contains("\"qnRtn\":1").contains("\"exeRtn\":1");

        // 运维接口：1014 不能当普通命令下发；别的组织的用户看不到这几台的连接、也不能给它们下发命令
        assertThat(send("POST", "/api/v1/access/commands", Map.of("mn", NEW_MN_2025, "cn", "1014",
                "params", Map.of("NewSK", "abcdefghijklmnop"))).statusCode()).isEqualTo(400);
        assertThat(ok("GET", "/api/v1/access/sessions", null).toString()).contains(MN_2017);
        JsonNode all = ok("GET", "/api/v1/access/overview", null).get("data");
        assertThat(all.get("devices").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(all.get("connections").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(all.get("pending").isNull()).isFalse();
        long otherOrg = id(ok("POST", "/api/v1/orgs", Map.of("name", "别的组织", "parentId", 1)));
        long opsRole = id(ok("POST", "/api/v1/roles", Map.of("code", "ops-e2e", "name", "运维",
                "permissions", List.of("dau:view", "monitor:view", "command:send"))));
        ok("POST", "/api/v1/users", Map.of("username", "ops-e2e", "displayName", "ops", "password", "Passw0rd1",
                "orgId", otherOrg, "roleIds", List.of(opsRole)));
        String adminToken = token;
        token = null;
        HttpResponse<String> other = send("POST", "/api/v1/auth/login",
                Map.of("username", "ops-e2e", "password", "Passw0rd1"));
        token = json.readTree(other.body()).get("data").get("tokens").get("accessToken").asString();
        assertThat(ok("GET", "/api/v1/access/sessions", null).toString()).doesNotContain(MN_2017)
                .doesNotContain(NEW_MN_2025);
        // 接入概况：受限用户只数自己范围内的，未登记、待激活数不给
        JsonNode scoped = ok("GET", "/api/v1/access/overview", null).get("data");
        assertThat(scoped.get("devices").asInt()).isZero();
        assertThat(scoped.get("connections").asInt()).isZero();
        assertThat(scoped.get("pending").isNull()).isTrue();
        assertThat(scoped.get("pendingActivations").isNull()).isTrue();
        assertThat(send("POST", "/api/v1/access/commands", Map.of("mn", MN_2017, "cn", "1011")).statusCode())
                .isEqualTo(403);
        token = adminToken;

        // 最近帧：上下行都有，加密报文给明文并标注
        JsonNode frames = ok("GET", "/api/v1/daus/" + dau2017 + "/frames?limit=200", null).get("data");
        assertThat(frames.toString()).contains("\"direction\":\"UP\"").contains("\"direction\":\"DOWN\"")
                .contains("CN=9014").contains("CN=1011");
        // 都来自通过了密码校验的连接
        assertThat(frames.toString()).contains("\"authenticated\":true").doesNotContain("\"authenticated\":false");
        JsonNode frames2025 = ok("GET", "/api/v1/daus/" + dau2025Id + "/frames?limit=200", null).get("data");
        assertThat(frames2025.toString()).contains("\"decrypted\":true").contains("CN=1014")
                .doesNotContain(KEY);
        // 报文监视里的帧不带包尾：明文帧、解密后重新组的帧、平台发出的帧写法一样
        for (JsonNode f : frames) {
            assertThat(f.get("frame").asString()).doesNotEndWith("\n").doesNotEndWith("\r");
        }
        for (JsonNode f : frames2025) {
            assertThat(f.get("frame").asString()).doesNotEndWith("\n").doesNotEndWith("\r");
        }

        // 设备状态落库
        await().atMost(Duration.ofSeconds(20)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject(
                "select online from eh_device_state where dau_id = ?", Boolean.class, dau2025Id)));
        assertThat(ok("GET", "/api/v1/daus?online=true", null).toString()).contains(MN_2017).contains(NEW_MN_2025);

        // 未登记：进列表（带最近一帧），数据不进总线
        awaitEvent(e -> e instanceof HubEvent.UnknownDeviceSeen u && u.device().mn().equals(UNKNOWN_MN)
                && "PENDING".equals(u.policy()));
        await().atMost(Duration.ofSeconds(20)).until(() -> ok("GET", "/api/v1/pending-devices", null).toString()
                .contains(UNKNOWN_MN));
        assertThat(ok("GET", "/api/v1/pending-devices", null).toString()).contains("lastFrame").contains("CN=2011");
        assertThat(events).noneMatch(e -> e instanceof HubEvent.RtdReported x && x.device().mn().equals(UNKNOWN_MN));

        // 密钥不同步：平台重置为初始密钥，现场机还在用换过的那把 → 密文解不开，不当数据交出；
        // 最近帧里按密文给出（十六进制）并标 decryptFailed，发一次 DECRYPT_FAILED，设备状态里标出
        ok("POST", "/api/v1/daus/" + dau2025Id + "/keys/reset", null);
        HubEvent failed = awaitEvent(e -> e instanceof HubEvent.KeyEvent k
                && k.action() == HubEvent.KeyAction.DECRYPT_FAILED && k.device().mn().equals(NEW_MN_2025));
        await().atMost(Duration.ofSeconds(10)).until(() -> ok("GET", "/api/v1/daus/" + dau2025Id + "/frames?limit=5",
                null).toString().contains("\"decryptFailed\":true"));
        JsonNode stale = null;
        for (JsonNode f : ok("GET", "/api/v1/daus/" + dau2025Id + "/frames?limit=20", null).get("data")) {
            if (f.get("decryptFailed").asBoolean()) {
                stale = f;
                break;
            }
        }
        assertThat(stale).isNotNull();
        assertThat(stale.get("decrypted").asBoolean()).isFalse();
        assertThat(stale.get("frame").asString()).matches("(?s)##\\d{4}QN=.*;CP=&&[0-9A-F]+&&[0-9A-F]{4}");
        Instant afterFailure = failed.occurredAt().plusSeconds(2);
        await().atMost(Duration.ofSeconds(5)).until(() -> Instant.now().isAfter(afterFailure));
        assertThat(events).noneMatch(e -> e instanceof HubEvent.RtdReported x && x.device().mn().equals(NEW_MN_2025)
                && x.occurredAt().isAfter(afterFailure));
        await().atMost(Duration.ofSeconds(15)).until(() -> ok("GET", "/api/v1/daus/" + dau2025Id + "/state", null)
                .get("data").get("decryptFailed").asBoolean());
    }

    /**
     * 抓包同一台同时只能一个任务；删除数采仪：进行中的抓包结束、内存里的最近帧清掉、设备状态行删除且不会被写回
     */
    @Test
    void deletingDauCleansUpCaptureFramesAndState() throws Exception {
        token = login();
        long dau = id(ok("POST", "/api/v1/daus", Map.of("mn", GONE_MN)));
        DeviceStateTracker tracker = background.states();
        tracker.markKeyExpiring(dau, null, false);
        tracker.flush();
        accessWriter.flush();
        assertThat(jdbc.queryForObject("select count(*) from eh_device_state where dau_id = ?", Integer.class, dau))
                .isEqualTo(1);
        recentFrames.add(GONE_MN, new FrameMonitor.Frame(Instant.now(), "UP", "##0001x", true, false, false, "2011",
                true));
        assertThat(recentFrames.recent(GONE_MN, 10)).hasSize(1);

        long capture = id(ok("POST", "/api/v1/raw-captures", Map.of("dauId", dau)));
        HttpResponse<String> again = send("POST", "/api/v1/raw-captures", Map.of("dauId", dau, "minutes", 5));
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(json.readTree(again.body()).get("data").asString()).isEqualTo(String.valueOf(capture));
        assertThat(send("POST", "/api/v1/raw-captures", Map.of("dauId", dau, "maxFrames", 10_001)).statusCode())
                .isEqualTo(400);

        ok("DELETE", "/api/v1/daus/" + dau, null);
        assertThat(jdbc.queryForObject("select count(*) from eh_raw_capture where id = ? and ends_at > ?",
                Integer.class, capture, java.time.LocalDateTime.now(java.time.ZoneOffset.UTC))).isZero();
        await().atMost(Duration.ofSeconds(5)).until(() -> recentFrames.recent(GONE_MN, 10).isEmpty());
        // 删除前内存里还有这台的状态，之后又变了：写库时不能把状态行写回去
        tracker.markKeyExpiring(dau, null, true);
        tracker.flush();
        accessWriter.flush();
        assertThat(jdbc.queryForObject("select count(*) from eh_device_state where dau_id = ?", Integer.class, dau))
                .isZero();
    }

    private SimulatedDevice start(SimulatorOptions options) {
        Simulator sim = new Simulator(options);
        simulators.add(sim);
        sim.start();
        return sim.devices().getFirst();
    }

    private HubEvent awaitEvent(Predicate<HubEvent> match) {
        await().atMost(Duration.ofSeconds(30)).until(() -> events.stream().anyMatch(match));
        return events.stream().filter(match).findFirst().orElseThrow();
    }

    private void awaitCommand(long id, String status) {
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            HttpResponse<String> r = send("GET", "/api/v1/commands/" + id, null);
            return r.statusCode() == 200 && status.equals(json.readTree(r.body()).get("data").get("status").asString());
        });
    }

    private String login() throws Exception {
        HttpResponse<String> r = send("POST", "/api/v1/auth/login",
                Map.of("username", "admin", "password", ADMIN_PASSWORD));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return json.readTree(r.body()).get("data").get("tokens").get("accessToken").asString();
    }

    private static long id(JsonNode response) {
        return Long.parseLong(response.get("data").asString());
    }

    private static long commandId(JsonNode response) {
        return Long.parseLong(response.get("data").get("commandId").asString());
    }

    private JsonNode ok(String method, String path, Object body) throws Exception {
        HttpResponse<String> r = send(method, path, body);
        assertThat(r.statusCode()).as(method + " " + path + " -> " + r.body()).isEqualTo(200);
        return json.readTree(r.body());
    }

    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort
                        + path.replace(" ", "%20")))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
