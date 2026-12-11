package io.github.xiaowuiot.env;

import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.simulator.Simulator;
import io.github.xiaowuiot.env.simulator.SimulatorOptions;
import io.github.xiaowuiot.protocol.codec.stats.RawMessageRecorder;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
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

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * HJ 212 转发端到端：仓库自带的模拟器（2017 明文、2025 加密）连接入层，平台把数据转给测试里的上级平台（协议库服务端）。
 * <ul>
 *   <li>原样透传：2017 设备的帧到上级时和设备发出的一字不差；2025 设备的密文用设备密钥重新加密，解开和设备的明文完全相同</li>
 *   <li>重组：2017 设备换成上级 MN、密码，按 2025 组包，用上级密钥加密</li>
 *   <li>平台监控里能看到转发链路</li>
 * </ul>
 */
@Import(IoThreadJdbcGuard.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eh.hj212.port=0",
        "eh.media.port=0",
        "eh.platform.security.bootstrap-admin-password=" + ForwardEndToEndTest.ADMIN_PASSWORD,
        "eh.integration.outbound.allow-loopback=true",
        "eh.integration.forward.reconnect-initial=200ms",
        "eh.integration.forward.reconnect-max=1s",
        "logging.file.name="
})
class ForwardEndToEndTest {

    static final String ADMIN_PASSWORD = "Fwd-Admin-12345";
    private static final String DEVICE_KEY = "Qw7eRt5yUi3oPa1s";
    private static final String UP_KEY = "Lk9jHg7fDs5aZx3c";
    private static final String UP_MN = "370200A1B2C3D4E5F6000901";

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
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JsonMapper json;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<Simulator> simulators = new CopyOnWriteArrayList<>();
    private final List<AutoCloseable> closers = new ArrayList<>();
    private String token;

    @AfterEach
    void tearDown() throws Exception {
        simulators.forEach(Simulator::close);
        for (AutoCloseable c : closers) {
            c.close();
        }
        assertThat(IoThreadJdbcGuard.VIOLATIONS).isEmpty();
    }

    @Test
    void simulatorDataReachesUpstreamRawAndRebuilt() throws Exception {
        token = login();
        long site = id(ok("POST", "/api/v1/sites", Map.of("orgId", 1, "name", "转发端到端", "siteType", "WASTEWATER",
                "st", "32")));
        SimulatorOptions o2017 = new SimulatorOptions().version(2017).mnPrefix("6666666").rtdIntervalSeconds(1)
                .minuteIntervalSeconds(1);
        SimulatorOptions o2025 = new SimulatorOptions().version(2025).mnPrefix("0200000000000000").encrypt(true)
                .key(DEVICE_KEY).rtdIntervalSeconds(1).minuteIntervalSeconds(60).heartbeatSeconds(60);
        String mn2017 = o2017.mnOf(0);
        String mn2025 = o2025.mnOf(0);
        long dau2017 = id(ok("POST", "/api/v1/daus", Map.of("siteId", site, "mn", mn2017, "protocolVersion", "2017",
                "password", "123456")));
        long dau2025 = id(ok("POST", "/api/v1/daus", Map.of("siteId", site, "mn", mn2025, "protocolVersion", "2025",
                "password", "123456", "encryptMode", "REQUIRED", "initialKey", DEVICE_KEY)));

        // 设备发来的原始报文（接入层发的事件，访问密码已打码）
        List<HubEvent.RawFrame> deviceFrames = new CopyOnWriteArrayList<>();
        EventBus.Subscription sub = bus.subscribe(EventBus.Spec.of("test-raw", EventType.RAW_FRAME), e -> {
            if (e instanceof HubEvent.RawFrame f && f.direction() == HubEvent.Direction.UP && f.authenticated()) {
                deviceFrames.add(f);
            }
        });
        closers.add(sub);

        // 上级平台
        Map<String, String> passwords = new ConcurrentHashMap<>(Map.of(mn2017, "123456", mn2025, "123456",
                UP_MN, "up-pass"));
        Map<String, List<byte[]>> keys = new ConcurrentHashMap<>(Map.of(mn2025, List.of(ascii(DEVICE_KEY)),
                UP_MN, List.of(ascii(UP_KEY))));
        List<Hj212Packet> received = new CopyOnWriteArrayList<>();
        Hj212Server upstream = Hj212Server.builder().port(0)
                .passwordChecker((mn, pw) -> pw != null && pw.equals(passwords.get(mn)))
                .keys(new Hj212Codecs.KeyLookup() {
                    @Override
                    public List<byte[]> keys(String mn) {
                        return keys.getOrDefault(mn, List.of());
                    }

                    @Override
                    public Mode mode(String mn) {
                        return keys.containsKey(mn) ? Mode.REQUIRED : Mode.NONE;
                    }
                })
                .listener((s, p) -> {
                    received.add(p);
                    return CompletableFuture.completedFuture(null);
                }).build();
        // 测试要看收到的原始字节（协议库 0.2.0 起 212 接入服务默认不记原始报文）
        upstream.getTcpServer().setRawRecording(true);
        upstream.start();
        closers.add(upstream::stop);
        int port = upstream.getTcpServer().getPort();

        long raw = id(ok("POST", "/api/v1/forward/targets", target("原样" , port, "RAW", null, false)));
        ok("POST", "/api/v1/forward/bindings", Map.of("targetId", raw, "dauId", dau2017));
        ok("POST", "/api/v1/forward/bindings", Map.of("targetId", raw, "dauId", dau2025));
        long rebuild = id(ok("POST", "/api/v1/forward/targets", target("重组", port, "REBUILD", "2025", true)));
        ok("POST", "/api/v1/forward/bindings", Map.of("targetId", rebuild, "dauId", dau2017, "upstreamMn", UP_MN,
                "upstreamPassword", "up-pass", "upstreamKey", UP_KEY, "upstreamSt", "32"));

        start(o2017.port(access.port()));
        start(o2025.port(access.port()));

        // ---- 原样透传 2017：一字不差 ----
        awaitReceived(received, mn2017);
        List<byte[]> up2017 = frames(rawIn(upstream, mn2017));
        List<byte[]> expected2017 = deviceFrames.stream().filter(f -> f.device().mn().equals(mn2017) && !f.decrypted())
                .map(f -> (f.frame().trim().replace("PW=******", "PW=123456") + "\r\n").getBytes(StandardCharsets.UTF_8))
                .toList();
        assertThat(up2017).isNotEmpty();
        assertThat(up2017).anySatisfy(f -> assertThat(expected2017).anySatisfy(e -> assertThat(f).isEqualTo(e)));

        // ---- 原样透传 2025 加密：用设备密钥重新加密，解开和设备的明文相同 ----
        awaitReceived(received, mn2025);
        Hj212Packet p2025 = received.stream().filter(p -> mn2025.equals(p.getMn()) && "2011".equals(p.getCn()))
                .findFirst().orElseThrow();
        assertThat(p2025.isEncrypted()).isTrue();
        assertThat(p2025.getCipherKey()).isEqualTo(ascii(DEVICE_KEY));
        List<String> plain2025 = new ArrayList<>();
        for (byte[] f : frames(rawIn(upstream, mn2025))) {
            int len = Integer.parseInt(new String(f, 2, 4, StandardCharsets.US_ASCII));
            byte[] data = Arrays.copyOfRange(f, 6, 6 + len);
            if (Hj212Crypto.looksLikeCiphertext(data)) {
                plain2025.add(new String(Hj212Crypto.decrypt(data, ascii(DEVICE_KEY)), StandardCharsets.UTF_8));
            }
        }
        List<String> expected2025 = deviceFrames.stream().filter(f -> f.device().mn().equals(mn2025) && f.decrypted())
                .map(f -> f.frame().trim().replace("PW=******", "PW=123456"))
                .map(t -> t.substring(6, t.length() - 4)).toList();
        assertThat(plain2025).isNotEmpty();
        assertThat(plain2025).anySatisfy(pl -> assertThat(expected2025).contains(pl));

        // 事件里的帧不管明文、解密后的都不带包尾，透传时补上
        assertThat(deviceFrames).allSatisfy(f -> assertThat(f.frame()).doesNotEndWith("\n").doesNotEndWith("\r"));
        assertThat(deviceFrames).anyMatch(HubEvent.RawFrame::decrypted).anyMatch(f -> !f.decrypted());

        // ---- 重组：上级 MN、密码，2025 版加密 ----
        await().atMost(Duration.ofSeconds(30)).until(() -> received.stream()
                .anyMatch(p -> UP_MN.equals(p.getMn()) && "2011".equals(p.getCn())));
        Hj212Packet rebuilt = received.stream().filter(p -> UP_MN.equals(p.getMn()) && "2011".equals(p.getCn()))
                .findFirst().orElseThrow();
        assertThat(rebuilt.isEncrypted()).isTrue();
        assertThat(rebuilt.getCipherKey()).isEqualTo(ascii(UP_KEY));
        assertThat(rebuilt.version()).isEqualTo(2);
        assertThat(rebuilt.getPw()).isEqualTo("up-pass");
        Hj212Packet original = received.stream().filter(p -> mn2017.equals(p.getMn()) && "2011".equals(p.getCn()))
                .findFirst().orElseThrow();
        assertThat(rebuilt.getFactors().keySet()).isEqualTo(original.getFactors().keySet());
        assertThat(Hj212Format.format(rebuilt)).doesNotContain("123456");

        // ---- 队列、平台监控 ----
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.queryForObject("select count(*) from eh_forward_outbox "
                + "where status = 'ACKED' and target_id = ?", Long.class, rebuild) > 0);
        JsonNode links = ok("GET", "/api/v1/ops/overview", null).get("data").get("links");
        List<String> forwardLinks = new ArrayList<>();
        links.forEach(l -> {
            if ("forward".equals(l.get("category").asString())) {
                forwardLinks.add(l.get("name").asString() + ":" + l.get("state").asString());
            }
        });
        assertThat(forwardLinks).contains("原样:UP", "重组:UP");
    }

    /** 等上级收到这个 MN 的实时数据；等不到时把队列状态带进失败信息，方便看卡在哪一步。 */
    private void awaitReceived(List<Hj212Packet> received, String mn) {
        try {
            await().atMost(Duration.ofSeconds(30)).until(() -> received.stream()
                    .anyMatch(p -> mn.equals(p.getMn()) && "2011".equals(p.getCn())));
        } catch (RuntimeException e) {
            throw new AssertionError("上级没收到 " + mn + " 的 2011，队列：" + jdbc.queryForList("select cn, status, "
                    + "attempts, last_error, refill from eh_forward_outbox where mn = ?", mn), e);
        }
    }

    private static Map<String, Object> target(String name, int port, String mode, String version, boolean encrypt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("host", "127.0.0.1");
        m.put("port", port);
        m.put("mode", mode);
        m.put("targetVersion", version);
        m.put("encrypt", encrypt);
        m.put("dataTypes", List.of("RTD", "MINUTE"));
        m.put("waitAck", true);
        m.put("heartbeatSec", 0);
        return m;
    }

    private static byte[] rawIn(Hj212Server server, String mn) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (RawMessageRecorder.Record r : server.getTcpServer().getRawRecorder().query(mn, 0, Long.MAX_VALUE)) {
            if ("IN".equals(r.direction)) {
                out.writeBytes(r.data);
            }
        }
        return out.toByteArray();
    }

    private static List<byte[]> frames(byte[] raw) {
        List<byte[]> out = new ArrayList<>();
        int i = 0;
        while (i + 12 <= raw.length) {
            if (raw[i] != '#' || raw[i + 1] != '#') {
                i++;
                continue;
            }
            int len = Integer.parseInt(new String(raw, i + 2, 4, StandardCharsets.US_ASCII));
            int end = i + 6 + len + 6;
            if (end > raw.length) {
                break;
            }
            out.add(Arrays.copyOfRange(raw, i, end));
            i = end;
        }
        return out;
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private void start(SimulatorOptions options) {
        Simulator sim = new Simulator(options);
        simulators.add(sim);
        sim.start();
    }

    private String login() throws Exception {
        HttpResponse<String> r = send("POST", "/api/v1/auth/login", Map.of("username", "admin", "password",
                ADMIN_PASSWORD));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return json.readTree(r.body()).get("data").get("tokens").get("accessToken").asString();
    }

    private static long id(JsonNode response) {
        JsonNode data = response.get("data");
        JsonNode id = data.isObject() ? data.get("id") : data;
        return id.isString() ? Long.parseLong(id.asString()) : id.asLong();
    }

    private JsonNode ok(String method, String path, Object body) throws Exception {
        HttpResponse<String> r = send(method, path, body);
        assertThat(r.statusCode()).as(method + " " + path + " -> " + r.body()).isEqualTo(200);
        return json.readTree(r.body());
    }

    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
