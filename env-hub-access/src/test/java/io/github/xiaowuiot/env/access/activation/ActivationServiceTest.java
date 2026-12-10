package io.github.xiaowuiot.env.access.activation;

import io.github.xiaowuiot.env.access.AccessProperties;
import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.access.crypto.LocalKeyVault;
import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.event.LocalEventBus;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * 联网激活赋码：同一硬件序号多条连接拒绝、已登记 MN 要显式确认、1002 失败回滚登记和密钥
 */
class ActivationServiceTest {

    static final String SN = "6970000000001ABCDEFG1234";
    static final String HW = "QN=20240601085857223;ST=32;CN=1001;PW=123456;MN=;Flag=9;CP=&&i23005-Info=" + SN
            + ";i23006-Info=A800200A8C6D&&";
    static final String NEW_MN = "010000A8900016F000169DC0";
    static final String EXISTING_MN = "010000A8900016F000169DC9";
    static final String KEY = "1234567890abcdef";

    @TempDir
    Path dir;

    private LocalEventBus bus;
    private DeviceRegistry registry;
    private LocalKeyVault vault;
    private ActivationService activation;
    private Hj212AccessService access;
    private final List<HubEvent> events = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() {
        Clock clock = Clock.systemUTC();
        bus = new LocalEventBus();
        bus.subscribe(EventBus.Spec.of("test"), events::add);
        registry = new DeviceRegistry(clock);
        registry.register(EXISTING_MN, "old", EncryptMode.NONE, "原有站点", false);
        vault = new LocalKeyVault(dir.resolve("master.key"), clock, Duration.ofDays(90), Duration.ofHours(24));
        activation = new ActivationService(bus, registry, vault, clock);
        AccessProperties props = new AccessProperties();
        props.setPort(0);
        props.setBindAddress("127.0.0.1");
        access = new Hj212AccessService(props, bus, registry, vault, activation, Optional.empty(),
                new ProtocolZone(ZoneId.of("Asia/Shanghai")), clock, null);
        access.start();
    }

    @AfterEach
    void stop() {
        access.stop();
        bus.close();
    }

    @Test
    void sameHardwareSnOnTwoConnectionsIsRejected() throws Exception {
        try (Socket a = connect(); Socket b = connect()) {
            send(a, HW);
            send(b, HW);
            await().atMost(Duration.ofSeconds(5)).until(() -> activation.pending().size() == 2);
            assertThat(activation.pending()).allSatisfy(p -> assertThat(p.remoteAddress()).contains("127.0.0.1"));
            assertThatThrownBy(() -> activation.approve(SN, new ActivationService.Approval(NEW_MN, null, null, KEY, null)))
                    .isInstanceOfSatisfying(BizException.class,
                            e -> assertThat(e.getError()).isEqualTo(CommonError.CONFLICT));
            assertThat(registry.find(NEW_MN)).isEmpty();

            // 冒充的那条断开后就可以赋码
            b.close();
            await().atMost(Duration.ofSeconds(5)).until(() -> activation.pending().size() == 1);
            CompletableFuture<Hj212CommandSender.Result> f = activation.approve(SN,
                    new ActivationService.Approval(NEW_MN, null, null, KEY, null));
            assertThat(readFrame(a)).contains("CN=9013");
            assertThat(readFrame(a)).contains("CN=1002");
            assertThat(f).isNotDone();
        }
        await().atMost(Duration.ofSeconds(5)).until(() -> events.stream().anyMatch(
                e -> e instanceof HubEvent.ActivationRequested r && r.remoteAddress() != null
                        && r.remoteAddress().contains("127.0.0.1")));
    }

    @Test
    void registeredMnNeedsReactivateAndFailureRollsBack() throws Exception {
        try (Socket a = connect()) {
            send(a, HW);
            assertThat(readFrame(a)).contains("CN=9013");
            await().atMost(Duration.ofSeconds(5)).until(() -> activation.pending().size() == 1);

            assertThatThrownBy(() -> activation.approve(SN,
                    new ActivationService.Approval(EXISTING_MN, null, null, KEY, null)))
                    .isInstanceOfSatisfying(BizException.class,
                            e -> assertThat(e.getError()).isEqualTo(CommonError.CONFLICT));
            assertThat(registry.find(EXISTING_MN)).hasValueSatisfying(p -> assertThat(p.password()).isEqualTo("old"));

            // 显式重新激活：现场机拒绝 → 原登记恢复、密钥不登记
            CompletableFuture<Hj212CommandSender.Result> f = activation.approve(SN,
                    new ActivationService.Approval(EXISTING_MN, null, EncryptMode.REQUIRED, KEY, null, true));
            String set = readFrame(a);
            assertThat(set).contains("CN=1002").contains("MN=" + EXISTING_MN);
            send(a, "QN=" + qn(set) + ";ST=91;CN=9011;PW=123456;MN=" + EXISTING_MN + ";Flag=8;CP=&&QnRtn=2&&");
            assertThat(f.get(5, TimeUnit.SECONDS).isSuccess()).isFalse();
            assertThat(registry.find(EXISTING_MN)).hasValueSatisfying(p -> {
                assertThat(p.password()).isEqualTo("old");
                assertThat(p.encrypt()).isEqualTo(EncryptMode.NONE);
                assertThat(p.siteName()).isEqualTo("原有站点");
            });
            assertThat(vault.keys(EXISTING_MN)).isEmpty();
        }
        // 新 MN 失败：登记删掉（换一条连接：上一条已经以回 9011 的 MN 上线了）
        try (Socket b = connect()) {
            send(b, HW);
            assertThat(readFrame(b)).contains("CN=9013");
            await().atMost(Duration.ofSeconds(5)).until(() -> activation.pending().size() == 1);
            CompletableFuture<Hj212CommandSender.Result> g = activation.approve(SN,
                    new ActivationService.Approval(NEW_MN, null, null, KEY, null));
            String set = readFrame(b);
            send(b, "QN=" + qn(set) + ";ST=91;CN=9011;PW=123456;MN=" + NEW_MN + ";Flag=8;CP=&&QnRtn=2&&");
            assertThat(g.get(5, TimeUnit.SECONDS).isSuccess()).isFalse();
            assertThat(registry.find(NEW_MN)).isEmpty();
            assertThat(vault.keys(NEW_MN)).isEmpty();
        }
    }

    @Test
    void successRegistersKey() throws Exception {
        try (Socket a = connect()) {
            send(a, HW);
            assertThat(readFrame(a)).contains("CN=9013");
            await().atMost(Duration.ofSeconds(5)).until(() -> activation.pending().size() == 1);
            CompletableFuture<Hj212CommandSender.Result> f = activation.approve(SN,
                    new ActivationService.Approval(NEW_MN, null, null, KEY, null));
            String set = readFrame(a);
            assertThat(vault.keys(NEW_MN)).isEmpty();
            send(a, "QN=" + qn(set) + ";ST=91;CN=9011;PW=123456;MN=" + NEW_MN + ";Flag=8;CP=&&QnRtn=1&&");
            send(a, "QN=" + qn(set) + ";ST=91;CN=9012;PW=123456;MN=" + NEW_MN + ";Flag=8;CP=&&ExeRtn=1&&");
            assertThat(f.get(5, TimeUnit.SECONDS).isSuccess()).isTrue();
            assertThat(registry.find(NEW_MN)).hasValueSatisfying(p -> assertThat(p.encrypt()).isEqualTo(EncryptMode.REQUIRED));
            assertThat(vault.keys(NEW_MN)).hasSize(1);
        }
    }

    private Socket connect() throws IOException {
        Socket s = new Socket("127.0.0.1", access.port());
        s.setSoTimeout(5000);
        return s;
    }

    private static String qn(String frame) {
        Matcher m = Pattern.compile("QN=(\\d+);").matcher(frame);
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private static void send(Socket s, String data) throws IOException {
        OutputStream out = s.getOutputStream();
        out.write(Hj212Format.frame(data).getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static String readFrame(Socket s) throws IOException {
        DataInputStream in = new DataInputStream(s.getInputStream());
        byte[] head = new byte[6];
        in.readFully(head);
        int len = Integer.parseInt(new String(head, 2, 4, StandardCharsets.US_ASCII));
        byte[] rest = new byte[len + 6];
        in.readFully(rest);
        return new String(head, StandardCharsets.ISO_8859_1) + new String(rest, StandardCharsets.ISO_8859_1);
    }
}
