package io.github.xiaowuiot.env.ai.assist.diagnosis;

import io.github.xiaowuiot.env.ai.assist.Level;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 接入诊断规则：每类原因一个构造场景。
 */
class DiagnosisRulesTest {

    static final Instant NOW = Instant.parse("2026-12-11T02:00:00Z");
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final String MN = "010000A8900016F000169DC0";

    /** 事实的构造器：默认是一台登记好、在线、数据正常的 2017 版数采仪。 */
    static final class F {
        String status = "ACTIVE";
        String mn = MN;
        String version = "2017";
        String detected = "2017";
        String encrypt = "NONE";
        boolean password = true;
        Instant registeredAt = NOW.minus(Duration.ofDays(30));
        AccessFacts.StateFacts state = online(NOW.minus(Duration.ofSeconds(30)));
        List<AccessFacts.KeyFacts> keys = new ArrayList<>();
        FrameDigest.Stats frames = FrameDigest.Stats.none();
        List<AccessFacts.OnlineEvent> logs = new ArrayList<>(List.of(
                new AccessFacts.OnlineEvent(NOW.minus(Duration.ofDays(2)), null, null, "10.0.0.8:5000")));
        List<AccessFacts.CommandFacts> commands = new ArrayList<>();
        List<AccessFacts.PendingFacts> pending = new ArrayList<>();
        List<AccessFacts.FlagFacts> flags = new ArrayList<>();

        AccessFacts build() {
            return new AccessFacts(1L, mn, status, version, detected, encrypt, password, registeredAt, state, keys,
                    frames, logs, commands, pending, flags, "PENDING", 9212, 7, NOW);
        }

        DiagnosisRules.Diagnosis run() {
            return DiagnosisRules.diagnose(build(), ZONE);
        }
    }

    static AccessFacts.StateFacts online(Instant lastData) {
        return new AccessFacts.StateFacts(true, 1, NOW.minus(Duration.ofSeconds(10)), NOW.minus(Duration.ofDays(2)),
                "10.0.0.8:5000", "2017", false, lastData, lastData, NOW.minus(Duration.ofMinutes(50)), null, null,
                null, null);
    }

    static AccessFacts.StateFacts offline(Instant lastSeen) {
        return new AccessFacts.StateFacts(false, 0, lastSeen, lastSeen.minus(Duration.ofDays(1)), "10.0.0.8:5000",
                "2017", false, lastSeen, lastSeen, lastSeen, null, null, null, null);
    }

    static FrameDigest.Stats frames(int up, int crc, int decryptFailed, int unauth, int pwBad, int heartbeats,
                                    int data, Long offset, List<FrameDigest.SplitGap> gaps, int plaintext) {
        return new FrameDigest.Stats("MONITOR", up + 2, up, 2, crc, decryptFailed, unauth, pwBad, heartbeats, data, 0,
                NOW.minus(Duration.ofMinutes(1)), heartbeats > 0 ? NOW.minus(Duration.ofMinutes(1)) : null,
                data > 0 ? NOW.minus(Duration.ofMinutes(1)) : null, unauth > 0 ? NOW.minus(Duration.ofMinutes(2)) : null,
                offset, offset == null ? 0 : 10, gaps, List.of(), "2017", plaintext);
    }

    static List<String> codes(DiagnosisRules.Diagnosis d, Level level) {
        return d.causes().stream().filter(c -> c.level() == level).map(DiagnosisRules.Cause::code).toList();
    }

    static DiagnosisRules.Cause cause(DiagnosisRules.Diagnosis d, String code) {
        return d.causes().stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow();
    }

    static AccessFacts.KeyFacts key(String kind, String fp, String sk, Instant expires, Instant updated) {
        return new AccessFacts.KeyFacts(kind, fp, sk, expires, null, updated);
    }

    @Test
    void healthyUnitHasNoProblems() {
        DiagnosisRules.Diagnosis d = new F().run();
        assertThat(d.level()).isEqualTo(Level.OK);
        assertThat(codes(d, Level.OK)).contains("ONLINE");
        assertThat(d.verdict()).isNotBlank();
    }

    @Test
    void disabledAndNotActivatedAndNoPassword() {
        F f = new F();
        f.status = "DISABLED";
        f.password = false;
        f.state = offline(NOW.minus(Duration.ofHours(3)));
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.ERROR)).contains("DAU_DISABLED");
        assertThat(codes(d, Level.WARN)).contains("NO_PASSWORD");
        assertThat(d.causes().getFirst().level()).isEqualTo(Level.ERROR);

        F a = new F();
        a.status = "PENDING_ACTIVATION";
        a.mn = null;
        a.state = null;
        a.logs.clear();
        assertThat(codes(a.run(), Level.WARN)).contains("NOT_ACTIVATED");
    }

    @Test
    void neverSeenPointsToAddressPortAndMn() {
        F f = new F();
        f.state = null;
        f.logs.clear();
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.ERROR)).containsExactly("NEVER_SEEN");
        DiagnosisRules.Cause c = cause(d, "NEVER_SEEN");
        assertThat(c.suggestion()).contains("9212").contains(MN);
        assertThat(d.verdict()).isEqualTo(c.title());
    }

    @Test
    void wrongPassword() {
        F f = new F();
        f.state = null;
        f.logs.clear();
        f.frames = frames(3, 0, 0, 3, 3, 0, 0, null, List.of(), 0);
        f.commands.add(new AccessFacts.CommandFacts("1072", "TIMEOUT", null, null, NOW.minus(Duration.ofDays(1)),
                null, null));
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.ERROR)).containsExactly("PASSWORD_WRONG");
        assertThat(cause(d, "PASSWORD_WRONG").evidence()).hasSize(2);
        // 连上了但没通过校验（密码是对的，比如还没查到档案）
        F g = new F();
        g.state = null;
        g.logs.clear();
        g.frames = frames(2, 0, 0, 2, 0, 0, 0, null, List.of(), 0);
        assertThat(codes(g.run(), Level.WARN)).contains("NOT_AUTHENTICATED");
    }

    @Test
    void mnCaseMismatch() {
        F f = new F();
        f.state = null;
        f.logs.clear();
        f.pending.add(new AccessFacts.PendingFacts(MN.toLowerCase(), "NEW", NOW.minus(Duration.ofHours(5)),
                NOW.minus(Duration.ofMinutes(3)), 120, "10.0.0.9:6000"));
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.ERROR)).containsExactly("MN_CASE_MISMATCH");
    }

    @Test
    void offlineWithReasonAndFlapping() {
        F f = new F();
        f.state = offline(NOW.minus(Duration.ofMinutes(40)));
        f.logs.clear();
        for (int i = 0; i < 7; i++) {
            f.logs.add(new AccessFacts.OnlineEvent(NOW.minus(Duration.ofMinutes(50 - i * 5)),
                    NOW.minus(Duration.ofMinutes(48 - i * 5)), "超时断开", "10.0.0.8:5000"));
        }
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.ERROR)).contains("OFFLINE");
        assertThat(codes(d, Level.WARN)).contains("FLAPPING");
        assertThat(cause(d, "OFFLINE").suggestion()).contains("9015");
    }

    @Test
    void multipleConnections() {
        F f = new F();
        f.state = new AccessFacts.StateFacts(true, 2, NOW, NOW.minus(Duration.ofDays(1)), "10.0.0.8:5000", "2017",
                false, NOW, NOW, NOW.minus(Duration.ofMinutes(30)), null, null, null, null);
        assertThat(codes(f.run(), Level.WARN)).containsExactly("MULTI_CONNECTION");
    }

    @Test
    void ciphertextWithoutKey() {
        F f = new F();
        f.version = f.detected = "2025";
        f.frames = frames(5, 0, 5, 0, 0, 0, 0, null, List.of(), 0);
        assertThat(codes(f.run(), Level.ERROR)).containsExactly("NO_KEY");
    }

    @Test
    void keyRotationInterrupted() {
        F f = encrypted();
        f.commands.add(new AccessFacts.CommandFacts("1014", "TIMEOUT", 1, null, NOW.minus(Duration.ofHours(2)),
                NOW.minus(Duration.ofHours(2)), "等待执行结果超时"));
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.ERROR)).containsExactly("KEY_ROTATION_INTERRUPTED");
        assertThat(String.join("\n", cause(d, "KEY_ROTATION_INTERRUPTED").evidence())).contains("1014");
        // 还挂着没结果、发出去很久了，也算中断
        F g = encrypted();
        g.commands.add(new AccessFacts.CommandFacts("1014", "ACCEPTED", 1, null, NOW.minus(Duration.ofMinutes(30)),
                null, null));
        assertThat(codes(g.run(), Level.ERROR)).containsExactly("KEY_ROTATION_INTERRUPTED");
    }

    @Test
    void keyResetNotSyncedOnUnit() {
        F f = encrypted();
        f.keys.clear();
        f.keys.add(key("INITIAL", "AAAA1111", null, null, NOW.minus(Duration.ofDays(60))));
        f.keys.add(key("CURRENT", "AAAA1111", null, NOW.plus(Duration.ofDays(89)), NOW.minus(Duration.ofHours(1))));
        assertThat(codes(f.run(), Level.ERROR)).containsExactly("KEY_RESET_NOT_SYNCED");
    }

    @Test
    void initialKeyWrong() {
        F f = encrypted();
        f.keys.clear();
        Instant t = NOW.minus(Duration.ofDays(3));
        f.keys.add(key("INITIAL", "AAAA1111", null, null, t));
        f.keys.add(key("CURRENT", "AAAA1111", null, NOW.plus(Duration.ofDays(80)), t));
        f.state = new AccessFacts.StateFacts(true, 1, NOW, NOW.minus(Duration.ofHours(1)), "10.0.0.8:5000", "2025",
                false, null, null, null, null, null, null, NOW.minus(Duration.ofMinutes(1)));
        assertThat(codes(f.run(), Level.ERROR)).contains("INITIAL_KEY_WRONG");
    }

    @Test
    void keyOutOfSync() {
        F f = encrypted();
        f.commands.add(new AccessFacts.CommandFacts("1014", "SUCCESS", 1, 1, NOW.minus(Duration.ofDays(2)),
                NOW.minus(Duration.ofDays(2)), null));
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.ERROR)).containsExactly("KEY_OUT_OF_SYNC");
        assertThat(d.causes().stream().flatMap(c -> c.evidence().stream())).noneMatch(e -> e.contains("0000000000000000"));
    }

    /** 2025 加密设备：初始密钥换过一次，最近解不开密文。 */
    static F encrypted() {
        F f = new F();
        f.version = f.detected = "2025";
        f.encrypt = "REQUIRED";
        Instant t = NOW.minus(Duration.ofDays(40));
        f.keys.add(key("INITIAL", "AAAA1111", null, null, t));
        f.keys.add(key("CURRENT", "BBBB2222", "20261101000000000", NOW.plus(Duration.ofDays(50)),
                NOW.minus(Duration.ofDays(40))));
        f.state = new AccessFacts.StateFacts(true, 1, NOW, NOW.minus(Duration.ofDays(1)), "10.0.0.8:5000", "2025",
                true, NOW.minus(Duration.ofHours(3)), NOW.minus(Duration.ofHours(3)), NOW.minus(Duration.ofHours(4)),
                null, null, null, NOW.minus(Duration.ofMinutes(5)));
        return f;
    }

    @Test
    void keyExpiry() {
        F f = new F();
        f.keys.add(key("CURRENT", "BBBB2222", null, NOW.minus(Duration.ofDays(1)), NOW.minus(Duration.ofDays(91))));
        assertThat(codes(f.run(), Level.ERROR)).containsExactly("KEY_EXPIRED");
        F g = new F();
        g.keys.add(key("CURRENT", "BBBB2222", null, NOW.plus(Duration.ofDays(3)), NOW.minus(Duration.ofDays(87))));
        assertThat(codes(g.run(), Level.WARN)).containsExactly("KEY_EXPIRING");
    }

    @Test
    void plaintextWhenEncryptionRequired() {
        F f = new F();
        f.encrypt = "REQUIRED";
        f.frames = frames(5, 0, 0, 0, 0, 0, 5, null, List.of(), 5);
        assertThat(codes(f.run(), Level.WARN)).containsExactly("PLAINTEXT_WHEN_REQUIRED");
    }

    @Test
    void splitPacketsLost() {
        F f = new F();
        f.frames = frames(5, 0, 0, 0, 0, 0, 5, null, List.of(new FrameDigest.SplitGap("2061", "20261211080000", 3,
                List.of(1, 3), NOW.minus(Duration.ofMinutes(10)))), 0);
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.WARN)).containsExactly("SPLIT_LOST");
        assertThat(cause(d, "SPLIT_LOST").evidence().getFirst()).contains("2061").contains("1、3");
    }

    @Test
    void clockOffset() {
        F f = new F();
        f.state = new AccessFacts.StateFacts(true, 1, NOW, NOW.minus(Duration.ofDays(1)), "10.0.0.8:5000", "2017",
                false, NOW, NOW, NOW.minus(Duration.ofMinutes(30)), null, null, 420_000L, null);
        assertThat(codes(f.run(), Level.WARN)).containsExactly("CLOCK_OFFSET");
        F g = new F();
        g.frames = frames(10, 0, 0, 0, 0, 0, 10, -300_000L, List.of(), 0);
        assertThat(codes(g.run(), Level.WARN)).containsExactly("CLOCK_OFFSET");
        F ok = new F();
        ok.frames = frames(10, 0, 0, 0, 0, 0, 10, 30_000L, List.of(), 0);
        assertThat(codes(ok.run(), Level.WARN)).isEmpty();
    }

    /** 接入层发现 DataTime 不合理、数据没入库：报时钟异常（错误级），并带上那个 DataTime */
    @Test
    void clockAnomalyFromAccess() {
        F f = new F();
        f.state = new AccessFacts.StateFacts(true, 1, NOW, NOW.minus(Duration.ofDays(1)), "10.0.0.8:5000", "2017",
                false, NOW, NOW, NOW.minus(Duration.ofMinutes(30)), null, null, null, null,
                NOW.minus(Duration.ofMinutes(5)), "20991231000000");
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.ERROR)).contains("CLOCK_INVALID");
        assertThat(cause(d, "CLOCK_INVALID").evidence().getFirst()).contains("20991231000000");
        // 一天以前的不算
        F old = new F();
        old.state = new AccessFacts.StateFacts(true, 1, NOW, NOW.minus(Duration.ofDays(1)), "10.0.0.8:5000", "2017",
                false, NOW, NOW, NOW.minus(Duration.ofMinutes(30)), null, null, null, null,
                NOW.minus(Duration.ofDays(2)), "20991231000000");
        assertThat(codes(old.run(), Level.ERROR)).doesNotContain("CLOCK_INVALID");
    }

    @Test
    void heartbeatButNoData() {
        F f = new F();
        f.state = online(NOW.minus(Duration.ofHours(5)));
        f.state = new AccessFacts.StateFacts(true, 1, NOW, NOW.minus(Duration.ofDays(1)), "10.0.0.8:5000", "2025",
                false, NOW.minus(Duration.ofHours(5)), NOW.minus(Duration.ofHours(5)), NOW.minus(Duration.ofHours(6)),
                null, null, null, null);
        f.frames = frames(20, 0, 0, 0, 0, 20, 0, null, List.of(), 0);
        f.commands.add(new AccessFacts.CommandFacts("2012", "SUCCESS", null, null, NOW.minus(Duration.ofHours(5)),
                null, null));
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.WARN)).containsExactly("HEARTBEAT_NO_DATA");
        assertThat(cause(d, "HEARTBEAT_NO_DATA").evidence()).anyMatch(e -> e.contains("2012"));
    }

    @Test
    void hourlyDataStopped() {
        F f = new F();
        f.state = new AccessFacts.StateFacts(true, 1, NOW, NOW.minus(Duration.ofDays(1)), "10.0.0.8:5000", "2017",
                false, NOW.minus(Duration.ofMinutes(1)), NOW.minus(Duration.ofMinutes(1)),
                NOW.minus(Duration.ofHours(8)), null, null, null, null);
        assertThat(codes(f.run(), Level.WARN)).containsExactly("HOURLY_GAP");
    }

    @Test
    void flagsAbnormalForLong() {
        F f = new F();
        f.flags.add(new AccessFacts.FlagFacts("w01018", 20, Map.of("D", 18, "N", 2)));
        f.flags.add(new AccessFacts.FlagFacts("w21003", 20, Map.of("N", 19, "C", 1)));
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.WARN)).containsExactly("FLAG_ABNORMAL");
        assertThat(cause(d, "FLAG_ABNORMAL").evidence()).hasSize(1).first().asString().contains("w01018").contains("D");
    }

    @Test
    void crcErrorsAndVersionMismatchAndCommandTimeouts() {
        F f = new F();
        f.version = "2025";
        f.frames = frames(10, 4, 0, 0, 0, 0, 6, null, List.of(), 0);
        for (int i = 0; i < 4; i++) {
            f.commands.add(new AccessFacts.CommandFacts("3012", "TIMEOUT", null, null,
                    NOW.minus(Duration.ofHours(i + 1)), null, null));
        }
        DiagnosisRules.Diagnosis d = f.run();
        assertThat(codes(d, Level.WARN)).containsExactlyInAnyOrder("CRC_ERRORS", "VERSION_MISMATCH", "COMMANDS_TIMEOUT");
        assertThat(codes(d, Level.OK)).contains("FRAMES_SEEN");
    }
}
