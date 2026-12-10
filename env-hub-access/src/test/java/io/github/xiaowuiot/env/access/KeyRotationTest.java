package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.activation.ActivationService;
import io.github.xiaowuiot.env.access.command.CommandStore;
import io.github.xiaowuiot.env.access.command.Hj212CommandGateway;
import io.github.xiaowuiot.env.access.crypto.LocalKeyVault;
import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.event.LocalEventBus;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 现场机请求换钥（1014）：只有用旧密钥加密的请求才下发新密钥
 */
class KeyRotationTest {

    static final String MN = "010000A8900016F000169DC0";
    static final String KEY = "1234567890abcdef";
    static final String REQUEST = "QN=20240601085857223;ST=32;CN=1014;PW=123456;MN=" + MN
            + ";Flag=9;CP=&&SKCreateTime=20240601085857223&&";

    @TempDir
    Path dir;

    private Hj212AccessService access;
    private final List<CommandStore.NewCommand> records = new CopyOnWriteArrayList<>();
    private LocalEventBus bus;
    private Hj212CommandGateway gateway;

    @AfterEach
    void tearDown() {
        if (access != null) {
            access.stop();
        }
        if (bus != null) {
            bus.close();
        }
    }

    private int start() {
        Clock clock = Clock.systemUTC();
        bus = new LocalEventBus();
        DeviceRegistry registry = new DeviceRegistry(clock);
        // OPTIONAL：明文 1014 能进来，看平台是否据此换钥
        registry.register(MN, "123456", EncryptMode.OPTIONAL, null, false);
        LocalKeyVault vault = new LocalKeyVault(dir.resolve("master.key"), clock, Duration.ofDays(90), Duration.ofHours(24));
        vault.put(MN, KEY, null);
        AccessProperties props = new AccessProperties();
        props.setPort(0);
        props.setBindAddress("127.0.0.1");
        ActivationService activation = new ActivationService(bus, registry, vault, clock);
        access = new Hj212AccessService(props, bus, registry, vault, activation,
                Optional.empty(), new ProtocolZone(ZoneId.of("Asia/Shanghai")), clock, null);
        // 现场机请求换钥由命令网关接上（生成新密钥、写命令记录）
        gateway = new Hj212CommandGateway(access, registry, vault, activation, bus, clock, new CommandStore() {
            @Override
            public void sent(NewCommand command) {
                records.add(command);
            }

            @Override
            public void finished(Finished result) {
            }
        }, Duration.ofSeconds(30), true);
        access.start();
        return access.port();
    }

    @Test
    void plaintextRequestDoesNotRotate() throws Exception {
        int port = start();
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(5000);
            send(s, Hj212Format.frame(REQUEST).getBytes(StandardCharsets.UTF_8));
            assertThat(readFrame(s)).contains("CN=9013");
            s.setSoTimeout(1500);
            assertThatThrownBy(() -> readFrame(s)).isInstanceOf(SocketTimeoutException.class);
        }
    }

    @Test
    void encryptedRequestRotates() throws Exception {
        int port = start();
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(5000);
            send(s, Hj212Format.frameBytes(REQUEST, Hj212Crypto.key(KEY)));
            assertThat(readFrame(s)).contains("CN=9013");
            // 平台下发的 1014 用旧密钥加密：包头是明文，CP 是密文
            String set = readFrame(s);
            assertThat(set).contains("CN=1014").doesNotContain("NewSK");
            // 命令记录里的新密钥打码
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> !records.isEmpty());
            assertThat(records).singleElement().satisfies(r -> {
                assertThat(r.cn()).isEqualTo("1014");
                assertThat(r.source()).isEqualTo("AUTO");
                assertThat(r.payload().get("NewSK")).isEqualTo("****************");
            });
        }
    }

    /**
     * 普通命令接口不能下发 1014（带着自选的 NewSK 换钥，调用方就知道了密钥）、1002（赋码只走联网激活）、
     * 1072（改密码不同步台账）
     */
    @Test
    void genericCommandCannotRotateSetMnOrPassword() {
        start();
        java.util.Map<String, java.util.Map<String, String>> blocked = java.util.Map.of(
                "1014", java.util.Map.of("SKCreateTime", "20240601085857223", "NewSK", "abcdefghijklmnop"),
                "1002", java.util.Map.of("i23005-Info", "HW1", "MN", "010000A8900016F000169DC1"),
                "1072", java.util.Map.of("NewPW", "654321"));
        blocked.forEach((cn, params) -> assertThatThrownBy(() -> gateway.submit(MN, cn, params, null,
                CommandGateway.Origin.SYSTEM))
                .as(cn)
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getError()).isEqualTo(CommonError.BAD_REQUEST)));
        assertThat(records).isEmpty();
    }

    private static void send(Socket s, byte[] frame) throws IOException {
        OutputStream out = s.getOutputStream();
        out.write(frame);
        out.flush();
    }

    /** 按长度字段读一帧（密文里可能有 \r\n，不能按行读），返回 ISO-8859-1 文本 */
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
