package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static io.github.xiaowuiot.env.access.AccessHarness.data;
import static io.github.xiaowuiot.env.access.AccessHarness.readFrame;
import static io.github.xiaowuiot.env.access.AccessHarness.send;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * 普通命令（接入运维接口 /api/v1/access/commands 也走这里）：参数带分隔符、控制字符的拒绝，不能拼出别的命令；
 * 版本不适用的命令拒绝（真 TCP 连接）
 */
class CommandParamTest {

    static final String MN = "88888880000001";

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
    void injectedParamsAndWrongVersionAreRejected() throws Exception {
        h = new AccessHarness(dir, p -> {
        });
        h.registry.register(DeviceStore.Registration.of(MN, "123456", EncryptMode.NONE, null, false));
        Socket device = h.connect();
        send(device, data(MN, "123456", "2011", "DataTime=20261211120000;w01018-Rtd=1"));
        await().atMost(Duration.ofSeconds(3)).until(() -> h.access.sessions().get(MN) != null);

        String injected = "10&&XXXX\r\n##0058QN=20261211120000000;ST=32;CN=1072;PW=123456;MN=" + MN
                + ";Flag=5;CP=&&NewPW=abc&&";
        for (Map<String, String> bad : new Map[]{Map.of("OverTime", injected), Map.of("OverTime", "10;ReCount=1"),
                Map.of("Over=Time", "10"), Map.of("OverTime", "1,2")}) {
            assertThatThrownBy(() -> h.gateway.submit(MN, "1000", bad, null, CommandGateway.Origin.SYSTEM))
                    .isInstanceOfSatisfying(BizException.class, e -> {
                        assertThat(e.getError()).isEqualTo(CommonError.BAD_REQUEST);
                        assertThat(e.getMessage()).doesNotContain("NewPW");
                    });
        }
        // 2013 只有 2025 版有，这台是 2017 版
        assertThatThrownBy(() -> h.gateway.submit(MN, "2013", Map.of("BeginTime", "20261211000000",
                "EndTime", "20261211010000"), null, CommandGateway.Origin.SYSTEM))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getError()).isEqualTo(CommonError.COMMAND_UNSUPPORTED));
        // 上面这些一条也没发出去
        device.setSoTimeout(500);
        assertThatThrownBy(() -> readFrame(device)).isInstanceOf(SocketTimeoutException.class);
        assertThat(h.records).isEmpty();

        // 正常参数照常下发
        device.setSoTimeout(5000);
        h.gateway.submit(MN, "1000", Map.of("OverTime", "10", "ReCount", "3"), null, CommandGateway.Origin.SYSTEM);
        assertThat(readFrame(device)).contains("CN=1000").contains("OverTime=10");
    }
}
