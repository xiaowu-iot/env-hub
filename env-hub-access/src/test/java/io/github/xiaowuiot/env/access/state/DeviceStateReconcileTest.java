package io.github.xiaowuiot.env.access.state;

import io.github.xiaowuiot.env.access.crypto.LocalKeyVault;
import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.event.LocalEventBus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 下线事件丢了（事件队列满）：设备状态会一直显示在线、连接数偏大，定时按真实连接数校正，并关掉没结束的上线记录
 */
class DeviceStateReconcileTest {

    @TempDir
    Path dir;

    @Test
    void lostOfflineEventIsCorrected() {
        List<String> sqls = new CopyOnWriteArrayList<>();
        List<Object[]> args = new CopyOnWriteArrayList<>();
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            public int update(String sql, Object... a) {
                sqls.add(sql);
                args.add(a);
                return 1;
            }
        };
        Clock clock = Clock.systemUTC();
        LocalKeyVault vault = new LocalKeyVault(dir.resolve("master.key"), clock, Duration.ofDays(90),
                Duration.ofHours(24));
        Map<Long, Integer>[] actual = new Map[]{Map.of(5L, 2)};
        try (AsyncWriter writer = new AsyncWriter("test-db"); LocalEventBus bus = new LocalEventBus();
             DeviceStateTracker tracker = new DeviceStateTracker(jdbc, writer, bus, vault, clock, Duration.ofDays(7))) {
            tracker.liveConnections(() -> actual[0]);
            DeviceRef ref = new DeviceRef("MN5", 5L, null, null, null);
            for (String c : new String[]{"c1", "c2"}) {
                tracker.onEvent(new HubEvent.SessionOnline(ref, new DeviceSession(c, "MN5", "2017", false, "0",
                        "127.0.0.1:1", Instant.now(), Instant.now()), Instant.now()));
            }
            // 两条连接都断了，但下线事件丢了：真实连接数是 0
            actual[0] = Map.of();
            tracker.reconcile();
            writer.flush();
        }
        int i = sqls.size() - 1;
        while (i >= 0 && !sqls.get(i).startsWith("update eh_device_state")) {
            i--;
        }
        assertThat(i).isGreaterThanOrEqualTo(0);
        // online、connection_count 是第 1、5 个参数
        assertThat(args.get(i)[0]).isEqualTo(false);
        assertThat(args.get(i)[4]).isEqualTo(0);
        assertThat(sqls).anySatisfy(s -> assertThat(s).startsWith("update eh_online_log set offline_at"));
        assertThat(args).anySatisfy(a -> assertThat(Arrays.asList(a)).contains("连接已断开（校正）", 5L));
    }
}
