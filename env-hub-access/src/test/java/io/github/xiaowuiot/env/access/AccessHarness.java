package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.access.activation.ActivationService;
import io.github.xiaowuiot.env.access.command.CommandStore;
import io.github.xiaowuiot.env.access.command.Hj212CommandGateway;
import io.github.xiaowuiot.env.access.crypto.LocalKeyVault;
import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.event.LocalEventBus;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.function.Consumer;

/**
 * 测试装置：真的监听随机端口的接入服务（内存登记、本地密钥库、进程内总线）加命令网关，测试用真 TCP 连接打它。
 */
final class AccessHarness implements AutoCloseable {

    final Clock clock;
    final LocalEventBus bus = new LocalEventBus();
    final DeviceStore registry;
    final LocalKeyVault vault;
    final ActivationService activation;
    final Hj212AccessService access;
    final Hj212CommandGateway gateway;
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final List<HubEvent> events = new CopyOnWriteArrayList<>();
    final List<String> records = new CopyOnWriteArrayList<>();
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();

    AccessHarness(Path dir, Consumer<AccessProperties> config) {
        this(dir, config, null, Clock.systemUTC());
    }

    /** @param store 设备登记，null 用内存登记 */
    AccessHarness(Path dir, Consumer<AccessProperties> config, DeviceStore store, Clock clock) {
        this.clock = clock;
        this.registry = store != null ? store : new DeviceRegistry(clock);
        this.vault = new LocalKeyVault(dir.resolve("master.key"), clock, Duration.ofDays(90), Duration.ofHours(24));
        AccessProperties props = new AccessProperties();
        props.setPort(0);
        props.setBindAddress("127.0.0.1");
        config.accept(props);
        bus.subscribe(EventBus.Spec.of("harness"), events::add);
        activation = new ActivationService(bus, registry, vault, clock);
        access = new Hj212AccessService(props, bus, registry, vault, activation, Optional.empty(),
                new ProtocolZone(ZoneId.of("Asia/Shanghai")), clock, meters);
        gateway = new Hj212CommandGateway(access, registry, vault, activation, bus, clock, new CommandStore() {
            @Override
            public void sent(NewCommand c) {
                records.add("sent " + c.cn());
            }

            @Override
            public void progress(Progress p) {
                records.add("progress " + p.status());
            }

            @Override
            public void event(Event e) {
                records.add("event " + e.kind());
            }

            @Override
            public void finished(Finished f) {
                records.add("finished " + f.status());
            }
        }, Duration.ofSeconds(5), true);
        access.start();
    }

    int port() {
        return access.port();
    }

    long count(Class<? extends HubEvent> type) {
        return events.stream().filter(type::isInstance).count();
    }

    Socket connect() throws IOException {
        Socket s = new Socket("127.0.0.1", port());
        s.setSoTimeout(5000);
        sockets.add(s);
        return s;
    }

    static void send(Socket s, String data) throws IOException {
        sendRaw(s, Hj212Format.frame(data).getBytes(StandardCharsets.UTF_8));
    }

    static void sendRaw(Socket s, byte[] bytes) throws IOException {
        OutputStream out = s.getOutputStream();
        out.write(bytes);
        out.flush();
    }

    /** 按长度字段读一帧，返回 ISO-8859-1 文本。 */
    static String readFrame(Socket s) throws IOException {
        DataInputStream in = new DataInputStream(s.getInputStream());
        byte[] head = new byte[6];
        in.readFully(head);
        int len = Integer.parseInt(new String(head, 2, 4, StandardCharsets.US_ASCII));
        byte[] rest = new byte[len + 6];
        in.readFully(rest);
        return new String(head, StandardCharsets.ISO_8859_1) + new String(rest, StandardCharsets.ISO_8859_1);
    }

    /** 等对端关掉连接（读到流结束或连接被重置）：在 timeout 内关了返回 true。 */
    static boolean closedWithin(Socket s, Duration timeout) throws IOException {
        s.setSoTimeout((int) timeout.toMillis());
        InputStream in = s.getInputStream();
        byte[] buf = new byte[4096];
        try {
            while (true) {
                if (in.read(buf) < 0) {
                    return true;
                }
            }
        } catch (SocketTimeoutException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    static String data(String mn, String pw, String cn, String cp) {
        return "QN=20240601085857223;ST=32;CN=" + cn + ";PW=" + pw + ";MN=" + mn + ";Flag=4;CP=&&" + cp + "&&";
    }

    @Override
    public void close() {
        for (Socket s : sockets) {
            try {
                s.close();
            } catch (IOException ignored) {
                // 测试收尾
            }
        }
        access.stop();
        bus.close();
    }
}
