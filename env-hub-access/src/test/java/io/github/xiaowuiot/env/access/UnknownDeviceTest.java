package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.access.AccessProperties.UnknownDevicePolicy;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static io.github.xiaowuiot.env.access.AccessHarness.closedWithin;
import static io.github.xiaowuiot.env.access.AccessHarness.data;
import static io.github.xiaowuiot.env.access.AccessHarness.send;
import static io.github.xiaowuiot.env.access.AccessHarness.sendRaw;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 未登记设备和自动建档的防刷（真 TCP 连接）：事件只在 MN 第一次出现时发；不合法的 MN、一条连接换着好几个未登记 MN 的断开；
 * 自动建档有格式、速率、总量限制，已上线的连接上不再建新档
 */
class UnknownDeviceTest {

    static final String A = "99999990000001";
    static final String B = "99999990000002";
    static final String C = "99999990000003";

    @TempDir
    Path dir;
    private AccessHarness h;

    @AfterEach
    void tearDown() {
        if (h != null) {
            h.close();
        }
    }

    private static byte[] frames(List<String> mns, int n) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < n; i++) {
            out.writeBytes(Hj212Format.frame(data(mns.get(i % mns.size()), "x", "2011",
                    "DataTime=20261211120000;w01018-Rtd=1")).getBytes(StandardCharsets.US_ASCII));
        }
        return out.toByteArray();
    }

    private static void quietly(Socket s, byte[] bytes) {
        try {
            sendRaw(s, bytes);
        } catch (IOException e) {
            // 被服务端断开
        }
    }

    @Test
    void alternatingUnknownMnsNotifyOncePerMn() throws Exception {
        h = new AccessHarness(dir, p -> p.setAuthTimeout(Duration.ZERO));
        Socket s = h.connect();
        sendRaw(s, frames(List.of(A, B), 2000));
        await().atMost(Duration.ofSeconds(5)).until(() -> h.registry.pending().size() == 2);
        Thread.sleep(500);
        assertThat(h.count(HubEvent.UnknownDeviceSeen.class)).isEqualTo(2);
        assertThat(h.registry.pending()).allSatisfy(p -> assertThat(p.frameCount()).isGreaterThan(1));
        assertThat(closedWithin(s, Duration.ofMillis(300))).isFalse();
    }

    @Test
    void tooManyUnknownMnsOnOneConnectionIsCutOff() throws Exception {
        h = new AccessHarness(dir, p -> p.setAuthTimeout(Duration.ZERO));
        Socket s = h.connect();
        quietly(s, frames(List.of(A, B, C, "99999990000004", "99999990000005"), 500));
        assertThat(closedWithin(s, Duration.ofSeconds(3))).isTrue();
        assertThat(h.count(HubEvent.UnknownDeviceSeen.class)).isLessThanOrEqualTo(2);
    }

    @Test
    void invalidMnIsCutOffAndNotRecorded() throws Exception {
        h = new AccessHarness(dir, p -> p.setAuthTimeout(Duration.ZERO));
        Socket longMn = h.connect();
        quietly(longMn, frames(List.of("9999999000000000000000000001"), 10));
        assertThat(closedWithin(longMn, Duration.ofSeconds(3))).isTrue();
        Socket oddMn = h.connect();
        quietly(oddMn, frames(List.of("9999<script>"), 10));
        assertThat(closedWithin(oddMn, Duration.ofSeconds(3))).isTrue();
        assertThat(h.registry.pending()).isEmpty();
        assertThat(h.count(HubEvent.UnknownDeviceSeen.class)).isZero();
    }

    /** 自动建档：一条连接上第一个 MN 建档上线，之后换的 MN 不再建 */
    @Test
    void autoCreateOnlyForFirstMnOfConnection() throws Exception {
        h = new AccessHarness(dir, p -> p.setUnknownDevice(UnknownDevicePolicy.AUTO_CREATE));
        Socket s = h.connect();
        send(s, data(A, "123456", "2011", "DataTime=20261211120000;w01018-Rtd=1"));
        await().atMost(Duration.ofSeconds(3)).until(() -> h.registry.find(A).isPresent());
        try {
            for (int i = 10; i < 60; i++) {
                send(s, data("999999900000" + i, "123456", "2011", "DataTime=20261211120000;w01018-Rtd=1"));
            }
        } catch (IOException e) {
            // 一条连接换着多个 MN，服务端可能先把连接断了
        }
        Thread.sleep(500);
        assertThat(h.registry.autoCreatedCount()).isEqualTo(1);
        assertThat(h.registry.find("99999990000010")).isEmpty();
    }

    /** 自动建档每分钟有上限：超了的按未登记处理；不合法的 MN 不建 */
    @Test
    void autoCreateIsRateLimitedAndChecksMnFormat() throws Exception {
        h = new AccessHarness(dir, p -> {
            p.setUnknownDevice(UnknownDevicePolicy.AUTO_CREATE);
            p.setAutoCreatePerMinute(3);
        });
        for (int i = 0; i < 5; i++) {
            Socket s = h.connect();
            send(s, data("9999999000010" + i, "123456", "2011", "DataTime=20261211120000;w01018-Rtd=1"));
        }
        await().atMost(Duration.ofSeconds(5)).until(() -> h.registry.pending().size() == 2);
        assertThat(h.registry.autoCreatedCount()).isEqualTo(3);
        Socket bad = h.connect();
        quietly(bad, frames(List.of("9999999000000000000000000009"), 1));
        assertThat(closedWithin(bad, Duration.ofSeconds(3))).isTrue();
        assertThat(h.registry.autoCreatedCount()).isEqualTo(3);
    }

    /** 自动建档总量到上限就不再建 */
    @Test
    void autoCreateTotalIsCapped() throws Exception {
        h = new AccessHarness(dir, p -> {
            p.setUnknownDevice(UnknownDevicePolicy.AUTO_CREATE);
            p.setMaxAutoCreated(2);
        });
        for (int i = 0; i < 4; i++) {
            Socket s = h.connect();
            send(s, data("9999999000020" + i, "123456", "2011", "DataTime=20261211120000;w01018-Rtd=1"));
            int n = Math.min(i + 1, 2);
            await().atMost(Duration.ofSeconds(3)).until(() -> h.registry.autoCreatedCount() == n);
        }
        await().atMost(Duration.ofSeconds(5)).until(() -> h.registry.pending().size() == 2);
        assertThat(h.registry.autoCreatedCount()).isEqualTo(2);
    }
}
