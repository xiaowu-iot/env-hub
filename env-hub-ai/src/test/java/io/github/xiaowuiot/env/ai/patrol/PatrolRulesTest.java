package io.github.xiaowuiot.env.ai.patrol;

import io.github.xiaowuiot.env.ai.assist.Level;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 运维值守规则：在线率、离线、从没上线、密钥、解不开、时钟、缺数、转发、报警、待激活 / 未登记，同类太多时合并。
 */
class PatrolRulesTest {

    static final Instant NOW = Instant.parse("2026-12-11T00:30:00Z");
    static final PatrolRules.Thresholds T = new PatrolRules.Thresholds(30, 90, 3, 1000, 7, 120, 100);

    static PatrolRules.Dau dau(long id, Long org, boolean online, Instant lastSeen, Instant registered) {
        return new PatrolRules.Dau(id, "MN" + id, 10L + id, "站点" + id, org, registered, online, lastSeen, null, null,
                null, 0, 0);
    }

    static List<String> kinds(List<PatrolRules.Finding> fs) {
        return fs.stream().map(PatrolRules.Finding::kind).toList();
    }

    static PatrolRules.Finding first(List<PatrolRules.Finding> fs, String kind) {
        return fs.stream().filter(f -> f.kind().equals(kind)).findFirst().orElseThrow();
    }

    @Test
    void everythingHealthyHasNoFindings() {
        PatrolRules.Snapshot s = new PatrolRules.Snapshot(NOW, List.of(
                new PatrolRules.Dau(1, "MN1", 11L, "站点1", 1L, NOW.minus(Duration.ofDays(9)), true, NOW, null, null,
                        null, 24, 24)), List.of(new PatrolRules.Org(1, "总部")), List.of(), List.of(), List.of());
        assertThat(PatrolRules.evaluate(s, T)).isEmpty();
        assertThat(PatrolRules.online(s)).containsExactly(new PatrolRules.OrgOnline(1L, 1, 1));
    }

    @Test
    void allKinds() {
        Instant old = NOW.minus(Duration.ofDays(10));
        List<PatrolRules.Dau> daus = List.of(
                dau(1, 1L, true, NOW, old),
                dau(2, 1L, false, NOW.minus(Duration.ofHours(2)), old),
                dau(3, 1L, false, null, NOW.minus(Duration.ofDays(2))),
                new PatrolRules.Dau(4, "MN4", 14L, "站点4", 2L, old, true, NOW, NOW.plus(Duration.ofDays(3)), null, null,
                        24, 24),
                new PatrolRules.Dau(5, "MN5", 15L, "站点5", 2L, old, true, NOW, NOW.minus(Duration.ofDays(1)),
                        NOW.minus(Duration.ofHours(1)), 300_000L, 24, 10),
                // 离线的不再报缺数
                new PatrolRules.Dau(6, "MN6", 16L, "站点6", 2L, old, false, NOW.minus(Duration.ofDays(3)), null, null,
                        null, 24, 0));
        List<PatrolRules.Forward> forwards = List.of(
                new PatrolRules.Forward("7", "省平台", LinkStatus.State.DOWN, "连接被拒绝", 2000, 3),
                new PatrolRules.Forward("8", "市平台", LinkStatus.State.DEGRADED, "1/2 条连接", 0, 0),
                new PatrolRules.Forward("9", "区平台", LinkStatus.State.UP, null, 0, 0));
        List<PatrolRules.OrgAlarms> alarms = List.of(new PatrolRules.OrgAlarms(1L, 5, 1, NOW.minus(Duration.ofHours(30))),
                new PatrolRules.OrgAlarms(2L, 2, 0, NOW.minus(Duration.ofMinutes(20))));
        List<PatrolRules.Pending> pending = List.of(
                new PatrolRules.Pending(20, "ACTIVATION", null, "6970000000001ABCDEFG1234", NOW, "10.0.0.1:1"),
                new PatrolRules.Pending(21, "UNKNOWN", "010000a8900016f000169dc0", null, NOW, "10.0.0.2:2"));
        PatrolRules.Snapshot s = new PatrolRules.Snapshot(NOW, daus, List.of(new PatrolRules.Org(1, "一厂"),
                new PatrolRules.Org(2, "二厂")), forwards, alarms, pending);
        List<PatrolRules.Finding> fs = PatrolRules.evaluate(s, T);
        assertThat(kinds(fs)).contains("ONLINE_RATE", "DAU_OFFLINE", "DAU_NEVER_ONLINE", "KEY_EXPIRING", "KEY_EXPIRED",
                "KEY_MISMATCH", "CLOCK_OFFSET", "DATA_MISSING", "FORWARD_DOWN", "FORWARD_DEGRADED", "FORWARD_BACKLOG",
                "FORWARD_DEAD", "OPEN_ALARMS", "PENDING_ACTIVATION", "UNREGISTERED");
        assertThat(fs.getFirst().level()).isEqualTo(Level.ERROR);
        // 一厂 1/3 在线，低于设定值的一半，严重
        PatrolRules.Finding rate = fs.stream().filter(f -> f.kind().equals("ONLINE_RATE") && f.orgId() == 1L)
                .findFirst().orElseThrow();
        assertThat(rate.level()).isEqualTo(Level.ERROR);
        assertThat(rate.params()).contains("一厂", "33.3");
        assertThat(fs.stream().filter(f -> f.kind().equals("DATA_MISSING")).map(PatrolRules.Finding::targetId))
                .containsExactly(5L);
        assertThat(fs.stream().filter(f -> f.kind().equals("DAU_OFFLINE") && f.targetId() == 2L).findFirst()
                .orElseThrow().orgId()).isEqualTo(1L);
        assertThat(first(fs, "DAU_OFFLINE").targetType()).isEqualTo("DAU");
        assertThat(fs.stream().filter(f -> f.kind().equals("DAU_OFFLINE")).map(PatrolRules.Finding::targetId))
                .containsExactlyInAnyOrder(2L, 6L);
        assertThat(fs.stream().filter(f -> f.kind().equals("DAU_OFFLINE") && f.targetId() == 6L).findFirst()
                .orElseThrow().level()).isEqualTo(Level.ERROR);
        PatrolRules.Finding alarm = fs.stream().filter(f -> f.kind().equals("OPEN_ALARMS") && f.orgId() == 1L)
                .findFirst().orElseThrow();
        assertThat(alarm.level()).isEqualTo(Level.ERROR);
        assertThat(first(fs, "FORWARD_DOWN").orgId()).isNull();
        assertThat(first(fs, "FORWARD_DOWN").targetId()).isEqualTo(7L);
        assertThat(first(fs, "UNREGISTERED").orgId()).isNull();
    }

    @Test
    void tooManyOfAKindAreMerged() {
        List<PatrolRules.Dau> daus = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            daus.add(dau(i, 1L, false, NOW.minus(Duration.ofHours(1 + i)), NOW.minus(Duration.ofDays(5))));
        }
        PatrolRules.Thresholds two = new PatrolRules.Thresholds(30, 0, 3, 1000, 7, 120, 2);
        List<PatrolRules.Finding> fs = PatrolRules.evaluate(new PatrolRules.Snapshot(NOW, daus, List.of(), List.of(),
                List.of(), List.of()), two);
        assertThat(fs.stream().filter(f -> f.kind().equals("DAU_OFFLINE"))).hasSize(2);
        PatrolRules.Finding more = first(fs, "MORE");
        assertThat(more.params()).containsExactly("DAU_OFFLINE", "3");
        assertThat(more.orgId()).isNull();
    }

    @Test
    void recentlyRegisteredIsNotReportedYet() {
        List<PatrolRules.Finding> fs = PatrolRules.evaluate(new PatrolRules.Snapshot(NOW, List.of(
                dau(1, 1L, false, null, NOW.minus(Duration.ofMinutes(5)))), List.of(), List.of(), List.of(),
                List.of()), new PatrolRules.Thresholds(30, 0, 3, 1000, 7, 120, 100));
        assertThat(fs).isEmpty();
    }
}
