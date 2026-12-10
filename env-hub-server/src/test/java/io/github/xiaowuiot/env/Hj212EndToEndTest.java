package io.github.xiaowuiot.env;

import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.device.SessionRegistry;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 端到端：只开接入角色（随机端口），用仓库自带的模拟器连上来。
 * <ul>
 *   <li>2017 版一台（配置里预先登记）：实时、分钟数据进总线，平台按 Flag 回 9014；下发 1011 拿到 9012 成功</li>
 *   <li>2025 版一台（SM4 加密）：MN 为空发 1001 → 待激活 → 调接口赋码 → 下发 1002 → 新 MN 上线，加密数据解开进总线</li>
 *   <li>未登记的一台：按默认策略进待审核列表并发事件，数据不进总线</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eh.roles=access",
        "eh.access.admin-token=" + Hj212EndToEndTest.ADMIN_TOKEN,
        "eh.hj212.port=0",
        "eh.media.port=0",
        "eh.hj212.devices[0].mn=" + Hj212EndToEndTest.MN_2017,
        "eh.hj212.devices[0].password=123456",
        "eh.hj212.devices[0].site-name=1 号排口",
        "logging.file.name="
})
class Hj212EndToEndTest {

    static final String MN_2017 = "8888888" + "0000000000000000" + "1";
    static final String NEW_MN_2025 = "010000A8900016F000169DC0";
    static final String KEY = "1234567890abcdef";
    static final String ADMIN_TOKEN = "e2e-admin-token";
    static final String UNKNOWN_MN = "7777777" + "0000000000000000" + "1";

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
    SessionRegistry sessions;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<HubEvent> events = new CopyOnWriteArrayList<>();
    private final List<Simulator> simulators = new CopyOnWriteArrayList<>();
    private EventBus.Subscription subscription;

    @AfterEach
    void tearDown() {
        simulators.forEach(Simulator::close);
        if (subscription != null) {
            subscription.close();
        }
    }

    @Test
    void devicesConnectReportActivateAndTakeCommands() throws Exception {
        subscription = bus.subscribe(EventBus.Spec.of("e2e-test"), events::add);
        int port = access.port();

        SimulatedDevice d2017 = start(new SimulatorOptions().port(port).version(2017).mnPrefix("8888888")
                .rtdIntervalSeconds(1).minuteIntervalSeconds(1));
        SimulatedDevice d2025 = start(new SimulatorOptions().port(port).version(2025)
                .medium(SimulatorOptions.Medium.GAS).encrypt(true).key(KEY).activate(true)
                .rtdIntervalSeconds(1).minuteIntervalSeconds(1).heartbeatSeconds(1));
        start(new SimulatorOptions().port(port).version(2017).mnPrefix("7777777").rtdIntervalSeconds(1));
        assertThat(d2017.mn()).isEqualTo(MN_2017);

        // 2017：上线、实时和分钟数据进总线，平台按 Flag 回 9014
        awaitEvent(e -> e instanceof HubEvent.SessionOnline s && s.device().mn().equals(MN_2017)
                && "2017".equals(s.session().protocolVersion()));
        HubEvent.RtdReported rtd = (HubEvent.RtdReported) awaitEvent(e -> e instanceof HubEvent.RtdReported r
                && r.device().mn().equals(MN_2017));
        assertThat(rtd.device().registered()).isTrue();
        assertThat(rtd.device().siteName()).isEqualTo("1 号排口");
        assertThat(rtd.version()).isEqualTo("2017");
        assertThat(rtd.values()).containsKeys("w01018", "w21003", "w01001", "w00000");
        assertThat(rtd.values().get("w01018")).containsKeys("Rtd", "Flag");
        awaitEvent(e -> e instanceof HubEvent.StatReported s && s.device().mn().equals(MN_2017)
                && s.period() == HubEvent.Period.MINUTE && s.values().get("w00000").containsKey("Cou"));
        await().atMost(Duration.ofSeconds(20)).until(() -> d2017.dataAcks() >= 2);

        // 2025：1001 → 待激活 → 赋码 → 1002 → 新 MN 上线
        HubEvent.ActivationRequested req = (HubEvent.ActivationRequested) awaitEvent(
                e -> e instanceof HubEvent.ActivationRequested);
        assertThat(req.hardware()).containsEntry("i23005", d2025.hardwareSn());
        assertThat(req.remoteAddress()).contains("127.0.0.1");
        // 只开接入角色：管理接口必须带内部令牌
        HttpResponse<String> anonymous = http.send(HttpRequest.newBuilder(uri("/api/v1/access/activations")).GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(anonymous.statusCode()).isEqualTo(401);
        HttpResponse<String> wrongToken = http.send(HttpRequest.newBuilder(uri("/api/v1/access/devices"))
                .header("X-Admin-Token", "wrong").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(wrongToken.statusCode()).isEqualTo(401);
        assertThat(get("/api/v1/access/activations")).contains(d2025.hardwareSn()).contains("remoteAddress");
        // MN 已登记（这里用 2017 那台的 MN）：不带 reactivate 拒绝，不下发 1002
        HttpResponse<String> taken = post("/api/v1/access/activations/" + d2025.hardwareSn() + "/approve",
                "{\"mn\":\"" + MN_2017 + "\"}");
        assertThat(taken.statusCode()).as(taken.body()).isEqualTo(409);
        assertThat(d2025.mn()).isEmpty();
        HttpResponse<String> approved = post("/api/v1/access/activations/" + d2025.hardwareSn() + "/approve",
                "{\"mn\":\"" + NEW_MN_2025 + "\",\"key\":\"" + KEY + "\",\"siteName\":\"2 号烟囱\"}");
        assertThat(approved.statusCode()).as(approved.body()).isEqualTo(200);
        assertThat(approved.body()).contains("\"success\":true");
        assertThat(d2025.mn()).isEqualTo(NEW_MN_2025);
        awaitEvent(e -> e instanceof HubEvent.SessionOnline s && s.device().mn().equals(NEW_MN_2025));

        // 加密的实时数据解开后进总线，会话标记为加密；平台回 9014
        HubEvent.RtdReported encrypted = (HubEvent.RtdReported) awaitEvent(e -> e instanceof HubEvent.RtdReported r
                && r.device().mn().equals(NEW_MN_2025));
        assertThat(encrypted.version()).isEqualTo("2025");
        assertThat(encrypted.values()).containsKeys("a21026", "a19001");
        await().atMost(Duration.ofSeconds(20)).until(() -> sessions.find(NEW_MN_2025).stream()
                .anyMatch(DeviceSession::encrypted));
        await().atMost(Duration.ofSeconds(20)).until(() -> d2025.dataAcks() >= 2 && d2025.notifyAcks() >= 1);

        // 下发 1011 提取现场机时间：9011 → 1011 数据 → 9012 成功
        CommandGateway.CommandResult r = commands.send(MN_2017, "1011", Map.of(), Duration.ofSeconds(10))
                .get(30, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(r.status()).isEqualTo("SUCCESS");
        assertThat(r.qnRtn()).isEqualTo(1);
        assertThat(r.exeRtn()).isEqualTo(1);
        assertThat(r.data()).anySatisfy(d -> assertThat(d).containsKey("SystemTime"));
        awaitEvent(e -> e instanceof HubEvent.CommandUpdated c && c.commandId() == r.commandId()
                && "SUCCESS".equals(c.status()));

        // 未登记：进待审核列表、发事件，数据不进总线
        awaitEvent(e -> e instanceof HubEvent.UnknownDeviceSeen u && u.device().mn().equals(UNKNOWN_MN)
                && "PENDING".equals(u.policy()));
        assertThat(get("/api/v1/access/pending-devices")).contains(UNKNOWN_MN);
        assertThat(events).noneMatch(e -> e instanceof HubEvent.RtdReported x && x.device().mn().equals(UNKNOWN_MN));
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

    private String get(String path) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(uri(path)).header("X-Admin-Token", ADMIN_TOKEN)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return r.body();
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).header("X-Admin-Token", ADMIN_TOKEN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + httpPort + path);
    }
}
