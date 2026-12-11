package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.time.Duration;

import static io.github.xiaowuiot.env.access.AccessHarness.readFrame;
import static io.github.xiaowuiot.env.access.AccessHarness.send;
import static io.github.xiaowuiot.env.access.AccessHarness.sendRaw;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * 平台主动换钥、改访问密码发给谁（真 TCP 连接）：PW 在包头里是明文，抓到一帧就能另开连接冒充、抢成「最近活跃」。
 * 换钥只发给用当前密钥加密上报过的连接；同一 MN 的连接来自不同地址时两样都拒绝
 */
class SecretCommandTargetTest {

    static final String MN = "010000A8900016F000169DC0";
    static final String KEY = "1234567890abcdef";
    static final String DATA = "QN=20261211120000000;ST=32;CN=2011;PW=123456;MN=" + MN
            + ";Flag=8;CP=&&DataTime=20261211120000;a21026-Rtd=1.0,a21026-Flag=N&&";
    static final String HEARTBEAT = "QN=20261211120000001;ST=32;CN=9015;PW=123456;MN=" + MN + ";Flag=8;CP=&&&&";

    @TempDir
    Path dir;
    private AccessHarness h;

    @AfterEach
    void tearDown() {
        if (h != null) {
            h.close();
        }
    }

    private void start() {
        h = new AccessHarness(dir, p -> {
        });
        // OPTIONAL：明文心跳也收，冒充的连接能上线
        h.registry.register(DeviceStore.Registration.of(MN, "123456", EncryptMode.OPTIONAL, null, false));
        h.vault.put(MN, KEY, null);
    }

    private Socket from(String localIp) throws Exception {
        Socket s = new Socket();
        s.bind(new InetSocketAddress(localIp, 0));
        s.connect(new InetSocketAddress("127.0.0.1", h.port()));
        s.setSoTimeout(5000);
        return s;
    }

    @Test
    void rotateGoesToConnectionThatUsedTheCurrentKey() throws Exception {
        start();
        Socket device = h.connect();
        sendRaw(device, Hj212Format.frameBytes(DATA, Hj212Crypto.key(KEY)));
        await().atMost(Duration.ofSeconds(3)).until(() -> h.access.sessions().sessionsOf(MN).size() == 1);
        Socket spoof = h.connect();
        Thread.sleep(20);
        send(spoof, HEARTBEAT);
        await().atMost(Duration.ofSeconds(3)).until(() -> h.access.sessions().sessionsOf(MN).size() == 2);
        // 冒充的连接是「最近活跃」的那条，但新密钥照样发给真设备
        assertThat(h.access.sessions().get(MN).getChannel().remoteAddress().toString())
                .isEqualTo(spoof.getLocalSocketAddress().toString());
        h.gateway.rotateKey(MN, CommandGateway.Origin.SYSTEM);
        assertThat(readFrame(device)).contains("CN=1014");
        spoof.setSoTimeout(800);
        assertThatThrownBy(() -> readFrame(spoof)).isInstanceOf(SocketTimeoutException.class);
    }

    @Test
    void rotateRefusedWithoutEncryptedConnection() throws Exception {
        start();
        Socket plain = h.connect();
        send(plain, HEARTBEAT);
        await().atMost(Duration.ofSeconds(3)).until(() -> h.access.sessions().get(MN) != null);
        assertThatThrownBy(() -> h.gateway.rotateKey(MN, CommandGateway.Origin.SYSTEM))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getError()).isEqualTo(CommonError.CONFLICT));
    }

    @Test
    void differentRemoteAddressesBlockPasswordAndKeyChanges() throws Exception {
        start();
        Socket device = from("127.0.0.1");
        sendRaw(device, Hj212Format.frameBytes(DATA, Hj212Crypto.key(KEY)));
        Socket other = from("127.0.0.2");
        send(other, HEARTBEAT);
        await().atMost(Duration.ofSeconds(3)).until(() -> h.access.sessions().sessionsOf(MN).size() == 2);
        assertThatThrownBy(() -> h.gateway.changePassword(MN, "654321", CommandGateway.Origin.SYSTEM))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getError()).isEqualTo(CommonError.CONFLICT));
        assertThatThrownBy(() -> h.gateway.rotateKey(MN, CommandGateway.Origin.SYSTEM))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getError()).isEqualTo(CommonError.CONFLICT));
        // 可疑连接断开后就能改
        other.close();
        await().atMost(Duration.ofSeconds(3)).until(() -> h.access.sessions().sessionsOf(MN).size() == 1);
        h.gateway.changePassword(MN, "654321", CommandGateway.Origin.SYSTEM);
        assertThat(readFrame(device)).contains("CN=1072");
    }
}
