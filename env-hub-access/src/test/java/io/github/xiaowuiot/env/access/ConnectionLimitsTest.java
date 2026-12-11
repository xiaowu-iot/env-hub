package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static io.github.xiaowuiot.env.access.AccessHarness.closedWithin;
import static io.github.xiaowuiot.env.access.AccessHarness.data;
import static io.github.xiaowuiot.env.access.AccessHarness.readFrame;
import static io.github.xiaowuiot.env.access.AccessHarness.send;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 公网接入端口的连接上限：总数、单 IP、同一 MN，以及连上不认证的连接按超时断开（真 TCP 连接）
 */
class ConnectionLimitsTest {

    static final String MN = "88888880000000000000001";

    @TempDir
    Path dir;
    private AccessHarness h;

    @AfterEach
    void tearDown() {
        if (h != null) {
            h.close();
        }
    }

    @Test
    void totalConnectionsAreCapped() throws Exception {
        h = new AccessHarness(dir, p -> {
            p.setMaxConnections(2);
            p.setAuthTimeout(Duration.ZERO);
        });
        Socket a = h.connect();
        awaitConnections(1);
        Socket b = h.connect();
        awaitConnections(2);
        Socket c = h.connect();
        assertThat(closedWithin(c, Duration.ofSeconds(3))).isTrue();
        assertThat(closedWithin(a, Duration.ofMillis(300))).isFalse();
        assertThat(closedWithin(b, Duration.ofMillis(300))).isFalse();
        assertThat(h.meters.get("eh.access.connections.rejected").functionCounter().count()).isEqualTo(1);
        // 断开一条就让出名额
        a.close();
        await().atMost(Duration.ofSeconds(3)).until(() ->
                h.meters.get("eh.access.tcp.connections").gauge().value() == 1);
        Socket d = h.connect();
        assertThat(closedWithin(d, Duration.ofMillis(500))).isFalse();
    }

    @Test
    void perIpConnectionsAreCapped() throws Exception {
        h = new AccessHarness(dir, p -> {
            p.setMaxConnectionsPerIp(1);
            p.setAuthTimeout(Duration.ZERO);
        });
        Socket a = h.connect();
        awaitConnections(1);
        Socket b = h.connect();
        assertThat(closedWithin(b, Duration.ofSeconds(3))).isTrue();
        assertThat(closedWithin(a, Duration.ofMillis(300))).isFalse();
    }

    /** 等服务端真的接受了这么多条连接（客户端 connect 返回时服务端可能还没 accept，顺序不定） */
    private void awaitConnections(int n) {
        await().atMost(Duration.ofSeconds(3)).until(() -> h.meters.get("eh.access.tcp.connections").gauge().value() == n);
    }

    @Test
    void silentConnectionIsClosedAfterAuthTimeoutButDeviceStays() throws Exception {
        h = new AccessHarness(dir, p -> p.setAuthTimeout(Duration.ofSeconds(1)));
        h.registry.register(io.github.xiaowuiot.env.access.registry.DeviceStore.Registration.of(MN, "123456",
                EncryptMode.NONE, null, false));
        Socket silent = h.connect();
        Socket wrongPassword = h.connect();
        send(wrongPassword, data(MN, "wrong", "2011", "DataTime=20240601085800;w01018-Rtd=1"));
        Socket device = h.connect();
        send(device, data(MN, "123456", "2011", "DataTime=20240601085800;w01018-Rtd=1"));
        Socket activating = h.connect();
        // 没激活的数采仪发了 1001，等管理员赋码，不按认证超时断开
        send(activating, "QN=20240601085857223;ST=32;CN=1001;PW=123456;MN=;Flag=9;CP=&&i23005-Info=HW0001&&");
        assertThat(readFrame(activating)).contains("CN=9013");
        assertThat(closedWithin(silent, Duration.ofSeconds(4))).isTrue();
        assertThat(closedWithin(wrongPassword, Duration.ofSeconds(2))).isTrue();
        assertThat(closedWithin(device, Duration.ofMillis(500))).isFalse();
        assertThat(closedWithin(activating, Duration.ofMillis(500))).isFalse();
        assertThat(h.meters.get("eh.access.auth.timeouts").functionCounter().count()).isEqualTo(2);
    }

    @Test
    void connectionsPerMnAreCappedOldestIsDropped() throws Exception {
        h = new AccessHarness(dir, p -> p.setMaxConnectionsPerMn(2));
        h.registry.register(io.github.xiaowuiot.env.access.registry.DeviceStore.Registration.of(MN, "123456",
                EncryptMode.NONE, null, false));
        List<Socket> list = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Socket s = h.connect();
            send(s, data(MN, "123456", "2011", "DataTime=20240601085800;w01018-Rtd=1"));
            list.add(s);
            int n = i + 1;
            await().atMost(Duration.ofSeconds(3)).until(() -> h.access.sessions().sessionsOf(MN).size() == Math.min(n, 2)
                    || n == 3);
            Thread.sleep(20);
        }
        assertThat(closedWithin(list.get(0), Duration.ofSeconds(3))).isTrue();
        assertThat(closedWithin(list.get(2), Duration.ofMillis(300))).isFalse();
        await().atMost(Duration.ofSeconds(3)).until(() -> h.access.sessions().sessionsOf(MN).size() == 2);
    }
}
