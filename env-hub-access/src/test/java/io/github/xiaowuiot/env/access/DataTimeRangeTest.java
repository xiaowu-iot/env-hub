package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.codec.UplinkPublisher;
import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.access.state.DeviceStateTracker;
import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.event.LocalEventBus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.Socket;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static io.github.xiaowuiot.env.access.AccessHarness.readFrame;
import static io.github.xiaowuiot.env.access.AccessHarness.send;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 上行 DataTime 的合理范围（真 TCP 连接）：未来时间超过容差、早于下限的数据不入库（不发数据事件），照常应答，
 * 计数并回调时钟异常；补传的历史数据在范围内照收
 */
class DataTimeRangeTest {

    static final String MN = "88888880000001";
    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    @TempDir
    Path dir;
    private AccessHarness h;

    @AfterEach
    void tearDown() {
        if (h != null) {
            h.close();
        }
    }

    private static String at(Duration offset) {
        return LocalDateTime.now(ZoneId.of("Asia/Shanghai")).plus(offset).format(TIME);
    }

    private static String rtd(String dataTime) {
        // Flag=5：2017 版、要求应答
        return "QN=20261211120000000;ST=32;CN=2011;PW=123456;MN=" + MN + ";Flag=5;CP=&&DataTime=" + dataTime
                + ";w01018-Rtd=1.0,w01018-Flag=N&&";
    }

    @Test
    void outOfRangeDataTimeIsNotPublished() throws Exception {
        h = new AccessHarness(dir, p -> {
        });
        h.registry.register(DeviceStore.Registration.of(MN, "123456", EncryptMode.NONE, null, false));
        List<UplinkPublisher.ClockAnomaly> anomalies = new CopyOnWriteArrayList<>();
        h.access.onClockAnomaly(anomalies::add);
        Socket s = h.connect();

        send(s, rtd("20991231000000"));
        assertThat(readFrame(s)).contains("CN=9014");
        send(s, rtd("20000101000000"));
        assertThat(readFrame(s)).contains("CN=9014");
        // 比服务器快 5 分钟（容差 10 分钟以内）、两年前补传的：照收
        send(s, rtd(at(Duration.ofMinutes(5))));
        assertThat(readFrame(s)).contains("CN=9014");
        send(s, rtd(at(Duration.ofDays(-730))));
        assertThat(readFrame(s)).contains("CN=9014");

        await().atMost(Duration.ofSeconds(3)).until(() -> h.count(HubEvent.RtdReported.class) == 2);
        Thread.sleep(300);
        assertThat(h.count(HubEvent.RtdReported.class)).isEqualTo(2);
        assertThat(anomalies).extracting(UplinkPublisher.ClockAnomaly::dataTime)
                .containsExactly("20991231000000", "20000101000000");
        assertThat(anomalies).extracting(UplinkPublisher.ClockAnomaly::future).containsExactly(true, false);
        assertThat(h.meters.get("eh.access.data.time.rejected").tag("kind", "future").counter().count()).isEqualTo(1);
        assertThat(h.meters.get("eh.access.data.time.rejected").tag("kind", "past").counter().count()).isEqualTo(1);
    }

    @Test
    void toleranceIsConfigurable() throws Exception {
        h = new AccessHarness(dir, p -> {
            p.setDataTimeFutureTolerance(Duration.ofMinutes(1));
            p.setDataTimeMaxAge(Duration.ZERO);
        });
        h.registry.register(DeviceStore.Registration.of(MN, "123456", EncryptMode.NONE, null, false));
        Socket s = h.connect();
        send(s, rtd(at(Duration.ofMinutes(5))));
        assertThat(readFrame(s)).contains("CN=9014");
        // 下限设成 0：不查过去
        send(s, rtd("20000101000000"));
        assertThat(readFrame(s)).contains("CN=9014");
        await().atMost(Duration.ofSeconds(3)).until(() -> h.count(HubEvent.RtdReported.class) == 1);
        Thread.sleep(300);
        assertThat(h.count(HubEvent.RtdReported.class)).isEqualTo(1);
    }

    /** 设备状态记下时钟异常的时间和那个 DataTime（写进 eh_device_state 的两列） */
    @Test
    void deviceStateRecordsClockAnomaly() {
        List<Object[]> updates = new CopyOnWriteArrayList<>();
        List<String> sqls = new CopyOnWriteArrayList<>();
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            public int update(String sql, Object... args) {
                sqls.add(sql);
                updates.add(args);
                return 1;
            }
        };
        Instant now = Instant.now();
        try (AsyncWriter writer = new AsyncWriter("test-db"); LocalEventBus bus = new LocalEventBus();
             DeviceStateTracker tracker = new DeviceStateTracker(jdbc, writer, bus, null, Clock.systemUTC(),
                     Duration.ofDays(7))) {
            tracker.clockAnomaly(7L, "20991231000000", now);
            tracker.flush();
            writer.flush();
        }
        int i = sqls.size() - 1;
        while (i >= 0 && !sqls.get(i).contains("clock_anomaly_value")) {
            i--;
        }
        assertThat(i).isGreaterThanOrEqualTo(0);
        assertThat(java.util.Arrays.asList(updates.get(i))).contains("20991231000000", 7L);
    }
}
