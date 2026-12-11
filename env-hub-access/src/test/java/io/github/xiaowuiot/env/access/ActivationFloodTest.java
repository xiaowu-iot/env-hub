package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;

import static io.github.xiaowuiot.env.access.AccessHarness.closedWithin;
import static io.github.xiaowuiot.env.access.AccessHarness.sendRaw;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * MN 为空的 1001 不校验密码：一条连接刷不同的硬件序号会被断开；同一个硬件序号反复发只记一次事件（真 TCP 连接）
 */
class ActivationFloodTest {

    @TempDir
    Path dir;
    private AccessHarness h;

    @AfterEach
    void tearDown() {
        if (h != null) {
            h.close();
        }
    }

    private static byte[] frames(int n, boolean distinct) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < n; i++) {
            String sn = distinct ? String.format("SN%06d", i) : "SN000000";
            out.writeBytes(Hj212Format.frame("QN=20261211120000" + String.format("%03d", i % 1000)
                    + ";ST=91;CN=1001;PW=x;MN=;Flag=9;CP=&&i23005-Info=" + sn + "&&").getBytes(StandardCharsets.US_ASCII));
        }
        return out.toByteArray();
    }

    @Test
    void manyHardwareSnsOnOneConnectionAreCutOff() throws Exception {
        h = new AccessHarness(dir, p -> p.setMaxHardwareSnPerConnection(2));
        Socket s = h.connect();
        try {
            sendRaw(s, frames(3000, true));
        } catch (java.io.IOException e) {
            // 写到一半被服务端断开，正是要的结果
        }
        assertThat(closedWithin(s, Duration.ofSeconds(5))).isTrue();
        Thread.sleep(300);
        assertThat(h.count(HubEvent.ActivationRequested.class)).isLessThanOrEqualTo(2);
        assertThat(h.activation.pending()).hasSizeLessThanOrEqualTo(2);
    }

    @Test
    void sameHardwareSnRepeatedNotifiesOnce() throws Exception {
        h = new AccessHarness(dir, p -> {
        });
        Socket s = h.connect();
        sendRaw(s, frames(500, false));
        await().atMost(Duration.ofSeconds(5)).until(() -> h.count(HubEvent.ActivationRequested.class) >= 1);
        Thread.sleep(500);
        assertThat(h.count(HubEvent.ActivationRequested.class)).isEqualTo(1);
        assertThat(h.activation.pending()).hasSize(1);
        assertThat(closedWithin(s, Duration.ofMillis(300))).isFalse();
    }
}
