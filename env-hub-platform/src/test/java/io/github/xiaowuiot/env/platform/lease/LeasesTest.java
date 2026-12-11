package io.github.xiaowuiot.env.platform.lease;

import io.github.xiaowuiot.env.TestApplication;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 租约：两个节点抢同一个租约只有一个拿到；持有者失联（不再续约、连不上库）到期后另一个接管；正常停机时释放。
 * 两个节点用各自的时钟（不碰测试共用的可拨时钟），共用同一个库。
 */
class LeasesTest extends IntegrationTestSupport {

    private static final Duration TTL = Duration.ofSeconds(30);
    private static final Duration RENEW = Duration.ofSeconds(10);

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    DataSource dataSource;

    @Test
    void twoNodesOnlyOneHoldsAndTakeoverAfterHolderGone() {
        String name = "test-" + suffix();
        TestApplication.MutableClock time = new TestApplication.MutableClock(Instant.parse("2026-12-11T00:00:00Z"));
        Leases a = new Leases(jdbc, time, "node-a", TTL, RENEW, true);
        Leases b = new Leases(jdbc, time, "node-b", TTL, RENEW, true);
        List<String> events = new CopyOnWriteArrayList<>();
        a.register(name, held -> events.add("a:" + held));
        b.register(name, held -> events.add("b:" + held));

        // 先到先得
        assertThat(a.holds(name)).isTrue();
        assertThat(b.holds(name)).isFalse();
        assertThat(events).containsExactly("a:true");
        assertThat(holder(name)).isEqualTo("node-a");

        // 持有者按时续约：一直是它
        for (int i = 0; i < 5; i++) {
            time.advance(RENEW);
            a.renewNow();
            b.renewNow();
            assertThat(a.holds(name)).isTrue();
            assertThat(b.holds(name)).isFalse();
        }

        // a 失联（进程没了，不再续约）：没到期之前 b 接不了
        time.advance(Duration.ofSeconds(20));
        b.renewNow();
        assertThat(b.holds(name)).isFalse();
        // 到期后 b 接管
        time.advance(Duration.ofSeconds(11));
        b.renewNow();
        assertThat(b.holds(name)).isTrue();
        assertThat(holder(name)).isEqualTo("node-b");
        assertThat(events).containsExactly("a:true", "b:true");
        // a 回来了：发现已经被接管，放手
        assertThat(a.holds(name)).isFalse();
        a.renewNow();
        assertThat(events).containsExactly("a:true", "b:true", "a:false");

        // b 正常停机：释放，a 下一次续约就接上
        b.releaseAll();
        assertThat(b.holds(name)).isFalse();
        a.renewNow();
        assertThat(a.holds(name)).isTrue();
        assertThat(events).containsExactly("a:true", "b:true", "a:false", "b:false", "a:true");
        a.releaseAll();
    }

    @Test
    void holderLosingDatabaseLetsGoAtExpiryAndOtherTakesOver() {
        String name = "test-" + suffix();
        TestApplication.MutableClock time = new TestApplication.MutableClock(Instant.parse("2026-12-11T00:00:00Z"));
        Switchable broken = new Switchable(dataSource);
        Leases a = new Leases(new JdbcTemplate(broken), time, "node-a", TTL, RENEW, true);
        Leases b = new Leases(jdbc, time, "node-b", TTL, RENEW, true);
        assertThat(a.holds(name)).isTrue();
        assertThat(b.holds(name)).isFalse();

        // a 连不上库：续不了约，本地到期前还当自己持有（不会马上放手），到期后放手
        broken.down = true;
        time.advance(RENEW);
        a.renewNow();
        assertThat(a.holds(name)).isTrue();
        time.advance(Duration.ofSeconds(16));
        assertThat(a.holds(name)).as("本地到期（扣掉余量）就放手").isFalse();
        // 库里还没到期：b 还不能接，两边都不跑，不会重叠
        b.renewNow();
        assertThat(b.holds(name)).isFalse();
        time.advance(Duration.ofSeconds(5));
        b.renewNow();
        assertThat(b.holds(name)).isTrue();

        // a 恢复后发现被接管
        broken.down = false;
        a.renewNow();
        assertThat(a.holds(name)).isFalse();
        b.releaseAll();
        a.releaseAll();
    }

    @Test
    void sameHolderAfterRestartTakesBackAtOnceAndDisabledAlwaysHolds() {
        String name = "test-" + suffix();
        TestApplication.MutableClock time = new TestApplication.MutableClock(Instant.parse("2026-12-11T00:00:00Z"));
        Leases before = new Leases(jdbc, time, "node-a", TTL, RENEW, true);
        assertThat(before.holds(name)).isTrue();
        // 进程挂了没释放；同一台机器（同一标识）重启后不用等到期
        Leases after = new Leases(jdbc, time, "node-a", TTL, RENEW, true);
        assertThat(after.holds(name)).isTrue();
        after.releaseAll();

        Leases off = new Leases(jdbc, time, "node-x", TTL, RENEW, false);
        List<Boolean> seen = new CopyOnWriteArrayList<>();
        off.register(name, seen::add);
        assertThat(off.holds(name)).isTrue();
        assertThat(seen).containsExactly(true);
        assertThat(Leases.alwaysHeld().holds(name)).isTrue();
    }

    private String holder(String name) {
        return jdbc.queryForObject("select holder from eh_lease where name = ?", String.class, name);
    }

    /** 可以拔掉的数据源：模拟节点连不上库。 */
    static final class Switchable extends DelegatingDataSource {
        volatile boolean down;

        Switchable(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            if (down) {
                throw new SQLException("模拟断开");
            }
            return super.getConnection();
        }
    }
}
