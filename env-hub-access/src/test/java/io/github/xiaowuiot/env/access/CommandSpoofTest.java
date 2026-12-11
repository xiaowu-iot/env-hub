package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.github.xiaowuiot.env.access.AccessHarness.data;
import static io.github.xiaowuiot.env.access.AccessHarness.readFrame;
import static io.github.xiaowuiot.env.access.AccessHarness.send;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 命令时间线只认命令发出的那条连接（真 TCP 连接）：别的连接用错误密码伪造同 QN 的 9011 和回包，不进命令记录
 */
class CommandSpoofTest {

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
    void forgedAcksFromAnotherConnectionAreNotRecorded() throws Exception {
        h = new AccessHarness(dir, p -> {
        });
        h.registry.register(DeviceStore.Registration.of(MN, "123456", EncryptMode.NONE, null, false));
        Socket device = h.connect();
        send(device, data(MN, "123456", "2011", "DataTime=20261211120000;w01018-Rtd=1"));
        await().atMost(Duration.ofSeconds(3)).until(() -> h.access.sessions().get(MN) != null);
        CommandGateway.Submitted s = h.gateway.submit(MN, "1011", Map.of(), Duration.ofSeconds(5),
                new CommandGateway.Origin(CommandGateway.Source.API, "test"));
        String down = readFrame(device);
        Matcher m = Pattern.compile("QN=(\\d+)").matcher(down);
        assertThat(m.find()).isTrue();
        String qn = m.group(1);

        Socket attacker = h.connect();
        for (int i = 0; i < 5; i++) {
            send(attacker, "QN=" + qn + ";ST=91;CN=9011;PW=wrong;MN=" + MN + ";Flag=4;CP=&&QnRtn=1&&");
            send(attacker, "QN=" + qn + ";ST=32;CN=1011;PW=wrong;MN=" + MN + ";Flag=4;CP=&&SystemTime=20990101000000&&");
        }
        Thread.sleep(800);
        assertThat(h.records).doesNotContain("event QN_RTN", "progress ACCEPTED", "progress RECEIVING", "event DATA");
        assertThat(s.result()).isNotDone();

        // 真设备回的照常记
        send(device, "QN=" + qn + ";ST=91;CN=9011;PW=123456;MN=" + MN + ";Flag=4;CP=&&QnRtn=1&&");
        await().atMost(Duration.ofSeconds(3)).until(() -> h.records.contains("event QN_RTN"));
        assertThat(h.records.stream().filter("event QN_RTN"::equals).count()).isEqualTo(1);
    }
}
