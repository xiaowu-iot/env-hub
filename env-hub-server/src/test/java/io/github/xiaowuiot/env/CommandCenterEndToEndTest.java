package io.github.xiaowuiot.env;

import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.access.registry.JdbcDeviceStore;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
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
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 命令中心端到端：全部角色、H2 台账，仓库自带的模拟器连上来。
 * <ul>
 *   <li>命令目录按版本开放（2017 有 3014、没有 2013；2025 有 CalibrationType），专门流程的命令标 dedicated，
 *   仪表、信息编码的选项按站点和版本给出</li>
 *   <li>下发校验：专门流程 400、版本不支持 400、范围 400、多余参数 400、时间格式 400、不在线 409</li>
 *   <li>1011：时间线 SENT → 9011 → 数据 → 9012，现场机和平台的时间差写进设备状态</li>
 *   <li>2061：时间按 ISO 收、按北京时间组包，回传数据逐条进时间线，入库时记上命令 ID；开放接口的指令令牌下发同样如此</li>
 *   <li>1000 / 1062 / 1064 执行成功后同步数采仪档案；命令记录按站点、命令、状态筛选</li>
 *   <li>改访问密码：9012 成功后台账更新、现场机用新密码照常上报；新密码不进命令记录、时间线、审计</li>
 *   <li>管理员在台账里改密钥：接入层收到以台账为准的通知</li>
 * </ul>
 */
@Import(IoThreadJdbcGuard.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eh.hj212.port=0",
        "eh.media.port=0",
        "eh.platform.security.bootstrap-admin-password=" + CommandCenterEndToEndTest.ADMIN_PASSWORD,
        "logging.file.name="
})
class CommandCenterEndToEndTest {

    static final String ADMIN_PASSWORD = "Cmd-Admin-12345";
    static final String MN_2017 = "5555555" + "0000000000000000" + "1";
    static final String MN_2025 = "010000A8900016F000160001";

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void dataDir(DynamicPropertyRegistry registry) {
        registry.add("eh.data-dir", () -> dataDir.toString());
    }

    @Value("${local.server.port}")
    int httpPort;
    @Autowired
    Hj212AccessService access;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JsonMapper json;
    @Autowired
    SecretFields secrets;
    @Autowired
    DeviceStore deviceStore;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<Simulator> simulators = new CopyOnWriteArrayList<>();
    private String token;

    @AfterEach
    void tearDown() {
        simulators.forEach(Simulator::close);
        assertThat(IoThreadJdbcGuard.VIOLATIONS).isEmpty();
    }

    @Test
    void catalogValidationTimelineSyncAndPassword() throws Exception {
        token = login();
        long siteId = id(ok("POST", "/api/v1/sites", Map.of("orgId", 1, "name", "命令站点", "siteType", "WASTEWATER")));
        ok("PUT", "/api/v1/sites/" + siteId + "/factors", List.of(Map.of("factorCode", "w01018"),
                Map.of("factorCode", "w21003")));
        long dau2017 = id(ok("POST", "/api/v1/daus", Map.of("siteId", siteId, "mn", MN_2017,
                "protocolVersion", "2017", "password", "123456")));
        long dau2025 = id(ok("POST", "/api/v1/daus", Map.of("siteId", siteId, "mn", MN_2025,
                "protocolVersion", "2025")));
        SimulatedDevice device = start(new SimulatorOptions().port(access.port()).version(2017).mnPrefix("5555555")
                .rtdIntervalSeconds(1).minuteIntervalSeconds(1));
        assertThat(device.mn()).isEqualTo(MN_2017);
        await().atMost(Duration.ofSeconds(20)).until(() -> ok("GET", "/api/v1/daus/" + dau2017 + "/state", null)
                .get("data").get("online").asBoolean());

        // ---- 目录 ----
        JsonNode catalog = ok("GET", "/api/v1/commands/catalog?dauId=" + dau2017, null).get("data");
        assertThat(catalog.get("version").asString()).isEqualTo("2017");
        assertThat(catalog.get("online").asBoolean()).isTrue();
        Map<String, JsonNode> byCn = byCn(catalog);
        assertThat(byCn).doesNotContainKeys("1001", "9015", "2111");
        assertThat(byCn.get("3014").get("available").asBoolean()).isTrue();
        assertThat(byCn.get("2013").get("available").asBoolean()).isFalse();
        assertThat(byCn.get("2013").get("unavailableReason").asString()).contains("2025");
        assertThat(byCn.get("1072").get("dedicated").asBoolean()).isTrue();
        assertThat(byCn.get("1072").get("dedicatedHint").asString()).isNotBlank();
        assertThat(byCn.get("2061").get("group").asString()).isEqualTo("DATA");
        assertThat(byCn.get("2061").get("name").asString()).isNotBlank();
        JsonNode rtd = field(byCn.get("1062"), "RtdInterval");
        assertThat(rtd.get("type").asString()).isEqualTo("NUMBER");
        assertThat(rtd.get("min").asLong()).isEqualTo(30);
        assertThat(rtd.get("max").asLong()).isEqualTo(3600);
        assertThat(field(byCn.get("1011"), "PolId").get("options").toString()).contains("w01018").contains("w21003");
        assertThat(field(byCn.get("1011"), "PolId").get("required").asBoolean()).isFalse();
        assertThat(field(byCn.get("3020"), "InfoId").get("options").toString()).contains("i11001").contains("i12001");
        assertThat(field(byCn.get("3021"), "InfoId").get("options").toString()).contains("i13").doesNotContain("i11001");
        assertThat(byCn.get("3011").get("fields").toString()).doesNotContain("CalibrationType");
        JsonNode catalog2025 = ok("GET", "/api/v1/commands/catalog?dauId=" + dau2025, null).get("data");
        Map<String, JsonNode> c2025 = byCn(catalog2025);
        assertThat(catalog2025.get("version").asString()).isEqualTo("2025");
        assertThat(catalog2025.get("online").asBoolean()).isFalse();
        assertThat(c2025.get("3014").get("available").asBoolean()).isFalse();
        assertThat(c2025.get("2013").get("available").asBoolean()).isTrue();
        assertThat(c2025.get("1014").get("dedicated").asBoolean()).isTrue();
        assertThat(field(c2025.get("3011"), "CalibrationType").get("options")).hasSize(2);
        assertThat(field(c2025.get("1062"), "RtdInterval").get("min").asLong()).isEqualTo(1);

        // ---- 下发校验 ----
        assertThat(send(dau2017, "1072", Map.of("NewPW", "654321")).statusCode()).isEqualTo(400);
        assertThat(send(dau2017, "1014", Map.of()).statusCode()).isEqualTo(400);
        assertThat(send(dau2017, "2013", Map.of("BeginTime", "2026-12-10T00:00:00+08:00",
                "EndTime", "2026-12-10T01:00:00+08:00")).statusCode()).isEqualTo(400);
        HttpResponse<String> range = send(dau2017, "1062", Map.of("RtdInterval", 10));
        assertThat(range.statusCode()).isEqualTo(400);
        assertThat(range.body()).contains("30").contains("3600");
        assertThat(send(dau2017, "1011", Map.of("NewPW", "1")).statusCode()).isEqualTo(400);
        assertThat(send(dau2017, "2061", Map.of("BeginTime", "20261210000000", "EndTime", "20261210010000"))
                .statusCode()).isEqualTo(400);
        assertThat(send(dau2017, "2061", Map.of("BeginTime", "2026-12-10T02:00:00Z",
                "EndTime", "2026-12-10T01:00:00Z")).statusCode()).isEqualTo(400);
        assertThat(send(dau2017, "1064", Map.of("MinInterval", "7")).statusCode()).isEqualTo(400);
        assertThat(send(dau2017, "9999", Map.of()).statusCode()).isEqualTo(400);
        assertThat(send(dau2025, "2011", Map.of()).statusCode()).isEqualTo(409);

        // ---- 1011：时间线、时间差 ----
        long getTime = commandId(ok(send(dau2017, "1011", Map.of())));
        JsonNode record = awaitCommand(getTime, "SUCCESS");
        List<String> kinds = kinds(record);
        assertThat(kinds).containsSubsequence("SENT", "QN_RTN", "DATA", "EXE_RTN");
        assertThat(record.get("siteId").asLong()).isEqualTo(siteId);
        assertThat(record.get("siteName").asString()).isEqualTo("命令站点");
        assertThat(record.get("params").isObject()).isTrue();
        assertThat(record.toString()).contains("SystemTime").contains("QnRtn=1").contains("ExeRtn=1");
        assertThat(record.get("events").get(1).get("text").asString()).contains("9011");
        await().atMost(Duration.ofSeconds(15)).until(() -> jdbc.queryForObject(
                "select clock_offset_ms from eh_device_state where dau_id = ?", Long.class, dau2017) != null);
        // 模拟器用的是本机时间：差在几秒以内
        assertThat(Math.abs(jdbc.queryForObject("select clock_offset_ms from eh_device_state where dau_id = ?",
                Long.class, dau2017))).isLessThan(5_000);

        // ---- 2061：ISO 时间按北京时间组包，回传逐条进时间线 ----
        Instant end = Instant.now().truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(1));
        Instant begin = end.minus(Duration.ofHours(2));
        long hours = commandId(ok(send(dau2017, "2061", Map.of("BeginTime", begin.atOffset(ZoneOffset.ofHours(8))
                .toString(), "EndTime", end.toString()))));
        JsonNode hourRecord = awaitCommand(hours, "SUCCESS");
        assertThat(hourRecord.get("params").get("BeginTime").asString())
                .isEqualTo(java.time.LocalDateTime.ofInstant(begin, ZoneOffset.ofHours(8))
                        .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss")));
        assertThat(kinds(hourRecord).stream().filter("DATA"::equals).count()).isEqualTo(3);
        assertThat(hourRecord.get("dataCount").asInt()).isEqualTo(3);
        assertThat(hourRecord.toString()).contains("DataTime=");
        // 回传的小时数据记上了这条命令：接入层按命令跟踪填的（手动下发不是补采任务，平台认领不到）
        await().atMost(Duration.ofSeconds(10)).until(() -> rowsOfCommand(hours, begin, end) >= 3);
        assertThat(jdbc.queryForList("select distinct source from eh_stat_hour_" + begin.atZone(ZoneOffset.UTC)
                .getYear() + " where command_id = ?", String.class, hours)).containsExactly("FETCH");

        // ---- 开放接口：指令令牌下发 2061，结果按 ID 查，回传同样记上命令 ----
        String openToken = ok("POST", "/api/v1/open-tokens", Map.of("name", "联调", "orgId", 1, "scope", "COMMAND"))
                .at("/data/token").asString();
        HttpResponse<String> openSent = open("POST", "/open/v1/commands", openToken, Map.of("mn", MN_2017,
                "cn", "2061", "params", Map.of("BeginTime", begin.toString(), "EndTime", end.toString())));
        assertThat(openSent.statusCode()).as(openSent.body()).isEqualTo(200);
        long openCommand = json.readTree(openSent.body()).at("/data/commandId").asLong();
        AtomicReference<JsonNode> openView = new AtomicReference<>();
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            HttpResponse<String> r = open("GET", "/open/v1/commands/" + openCommand, openToken, null);
            openView.set(json.readTree(r.body()).get("data"));
            return r.statusCode() == 200 && "SUCCESS".equals(openView.get().get("status").asString());
        });
        assertThat(openView.get().get("source").asString()).isEqualTo("API");
        assertThat(openView.get().get("operator").asString()).startsWith("openapi:");
        await().atMost(Duration.ofSeconds(10)).until(() -> rowsOfCommand(openCommand, begin, end) >= 3);
        assertThat(open("GET", "/open/v1/commands/" + openCommand, "eho_not-a-token", null).statusCode())
                .isEqualTo(401);

        // ---- 记录筛选 ----
        JsonNode filtered = ok("GET", "/api/v1/commands?siteId=" + siteId + "&cn=1011&status=SUCCESS&source=WEB",
                null).get("data");
        assertThat(filtered.get("total").asLong()).isEqualTo(1);
        assertThat(filtered.get("items").get(0).get("siteName").asString()).isEqualTo("命令站点");
        assertThat(ok("GET", "/api/v1/commands?cn=2061&begin=" + Instant.now().plusSeconds(60), null)
                .get("data").get("total").asLong()).isZero();

        // ---- 改访问密码 ----
        assertThat(send("POST", "/api/v1/daus/" + dau2017 + "/password", Map.of("newPassword", "toolong77"))
                .statusCode()).isEqualTo(400);
        assertThat(send("POST", "/api/v1/daus/" + dau2025 + "/password", Map.of("newPassword", "654321"))
                .statusCode()).isEqualTo(409);
        long acksBefore = device.dataAcks();
        long change = commandId(ok("POST", "/api/v1/daus/" + dau2017 + "/password", Map.of("newPassword", "654321")));
        JsonNode changed = awaitCommand(change, "SUCCESS");
        assertThat(changed.get("cn").asString()).isEqualTo("1072");
        assertThat(device.password()).isEqualTo("654321");
        await().atMost(Duration.ofSeconds(10)).until(() -> "654321".equals(secrets.open(SecretField.DAU_PASSWORD,
                dau2017, jdbc.queryForObject("select password_enc from eh_dau where id = ?", String.class, dau2017))));
        // 现场机用新密码上报，平台照收（数据应答还在涨）
        await().atMost(Duration.ofSeconds(15)).until(() -> device.dataAcks() > acksBefore + 3);
        assertThat(ok("GET", "/api/v1/daus/" + dau2017 + "/state", null).get("data").get("online").asBoolean())
                .isTrue();
        // 新密码不进命令记录、时间线、审计
        assertThat(changed.toString()).doesNotContain("654321");
        assertThat(jdbc.queryForList("select payload from eh_command_record where cn = '1072'", String.class))
                .isNotEmpty().allSatisfy(p -> assertThat(p).doesNotContain("654321"));
        assertThat(jdbc.queryForList("select coalesce(data, '') from eh_command_event", String.class))
                .allSatisfy(d -> assertThat(d).doesNotContain("654321"));
        // 审计异步写库
        await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForList("select action from eh_audit_log",
                String.class).containsAll(List.of("下发命令", "修改访问密码")));
        assertThat(jdbc.queryForList("select coalesce(target, '') from eh_audit_log", String.class))
                .allSatisfy(t -> assertThat(t).doesNotContain("654321"));

        // ---- 1000 / 1062 / 1064：成功后同步档案（放在改密码之后：模拟器收到 1062 后真的改成 60 秒上报一次） ----
        awaitCommand(commandId(ok(send(dau2017, "1000", Map.of("OverTime", 5, "ReCount", 2)))), "SUCCESS");
        awaitCommand(commandId(ok(send(dau2017, "1062", Map.of("RtdInterval", "60")))), "SUCCESS");
        awaitCommand(commandId(ok(send(dau2017, "1064", Map.of("MinInterval", "10")))), "SUCCESS");
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            JsonNode d = ok("GET", "/api/v1/daus/" + dau2017, null).get("data");
            return d.get("timeoutSec").asInt() == 5 && d.get("retries").asInt() == 2
                    && d.get("rtdInterval").asInt() == 60 && d.get("minInterval").asInt() == 10;
        });

        assertThat(device.rtdIntervalSeconds()).isEqualTo(60);
        assertThat(device.minuteIntervalSeconds()).isEqualTo(600);

        // 管理员在台账里改了密钥：通知到接入层（以台账为准，放掉接入层没写进库的新密钥、新密码）
        List<String> overridden = new CopyOnWriteArrayList<>();
        ((JdbcDeviceStore) deviceStore).onSecretsOverridden(overridden::add);
        ok("PUT", "/api/v1/daus/" + dau2017 + "/keys/initial", Map.of("key", "abcdefgh12345678"));
        await().atMost(Duration.ofSeconds(5)).until(() -> overridden.contains(MN_2017));
    }

    // ---------------- 工具 ----------------

    private static Map<String, JsonNode> byCn(JsonNode catalog) {
        Map<String, JsonNode> out = new HashMap<>();
        for (JsonNode c : catalog.get("commands")) {
            out.put(c.get("cn").asString(), c);
        }
        return out;
    }

    private static JsonNode field(JsonNode command, String key) {
        for (JsonNode f : command.get("fields")) {
            if (key.equals(f.get("key").asString())) {
                return f;
            }
        }
        throw new AssertionError("没有参数 " + key + "：" + command);
    }

    private static List<String> kinds(JsonNode record) {
        List<String> out = new ArrayList<>();
        for (JsonNode e : record.get("events")) {
            out.add(e.get("kind").asString());
        }
        return out;
    }

    private SimulatedDevice start(SimulatorOptions options) {
        Simulator sim = new Simulator(options);
        simulators.add(sim);
        sim.start();
        return sim.devices().getFirst();
    }

    private HttpResponse<String> send(long dauId, String cn, Map<String, Object> params) throws Exception {
        return send("POST", "/api/v1/commands", Map.of("dauId", dauId, "cn", cn, "params", params,
                "timeoutSec", 10));
    }

    /** 命令结束（状态是 expected）且时间线已经写完（最后一步落库有延迟）。 */
    /** 小时数据里记着这条命令的行数（时段可能跨年，两张表都查）。 */
    private long rowsOfCommand(long commandId, Instant begin, Instant end) {
        long n = 0;
        for (int year : new java.util.TreeSet<>(List.of(begin.atZone(ZoneOffset.UTC).getYear(),
                end.atZone(ZoneOffset.UTC).getYear()))) {
            try {
                Long c = jdbc.queryForObject("select count(*) from eh_stat_hour_" + year + " where command_id = ?",
                        Long.class, commandId);
                n += c == null ? 0 : c;
            } catch (org.springframework.dao.DataAccessException e) {
                // 这一年还没有数据表
            }
        }
        return n;
    }

    /** 带开放令牌调开放接口。 */
    private HttpResponse<String> open(String method, String path, String openToken, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + openToken);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode awaitCommand(long id, String expected) {
        AtomicReference<JsonNode> last = new AtomicReference<>();
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            HttpResponse<String> r = send("GET", "/api/v1/commands/" + id, null);
            if (r.statusCode() != 200) {
                return false;
            }
            JsonNode d = json.readTree(r.body()).get("data");
            last.set(d);
            return expected.equals(d.get("status").asString()) && kinds(d).contains("EXE_RTN");
        });
        return last.get();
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

    private JsonNode ok(HttpResponse<String> r) throws Exception {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return json.readTree(r.body());
    }

    private JsonNode ok(String method, String path, Object body) throws Exception {
        HttpResponse<String> r = send(method, path, body);
        assertThat(r.statusCode()).as(method + " " + path + " -> " + r.body()).isEqualTo(200);
        return json.readTree(r.body());
    }

    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort
                        + path.replace(" ", "%20").replace("+", "%2B")))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
