package io.github.xiaowuiot.env.ai.assist.anomaly;

import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 数据异常研判规则：恒值、整站冻结、停产恒值、尖峰、持续偏离和工况参数同步、标记、现场机信息、负值，以及正常数据。
 */
class AnomalyRulesTest {

    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final Instant T0 = Instant.parse("2026-12-10T00:00:00Z");

    /** 有小幅波动的正常数据（分钟数据） */
    static List<AnomalyRules.Point> noisy(int n, double base, double amp) {
        List<AnomalyRules.Point> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            double v = Math.round((base + amp * Math.sin(i * 0.7) + amp * 0.3 * Math.cos(i * 1.3)) * 100) / 100.0;
            out.add(new AnomalyRules.Point(T0.plus(Duration.ofMinutes(i)), v, "N"));
        }
        return out;
    }

    static AnomalyRules.Facts facts(List<AnomalyRules.Point> pts, Map<String, List<AnomalyRules.Point>> refs,
                                    List<AnomalyRules.Info> info) {
        return new AnomalyRules.Facts(1, "w01018", "化学需氧量", "mg/L", "MINUTE", Hj212Packet.VERSION_2017, T0,
                T0.plus(Duration.ofHours(2)), pts, refs, info, 500.0, 0.0);
    }

    static List<String> codes(AnomalyRules.Result r) {
        return r.reasons().stream().map(AnomalyRules.Reason::code).toList();
    }

    @Test
    void normalDataHasNoAnomaly() {
        AnomalyRules.Result r = AnomalyRules.analyze(facts(noisy(120, 50, 2), Map.of(), List.of()), ZONE);
        assertThat(r.tendency()).isEqualTo(AnomalyRules.Tendency.UNCERTAIN);
        assertThat(codes(r)).containsExactly("NO_ANOMALY");
        assertThat(r.episodes()).isEmpty();
    }

    @Test
    void tooFewPoints() {
        AnomalyRules.Result r = AnomalyRules.analyze(facts(noisy(2, 50, 2), Map.of(), List.of()), ZONE);
        assertThat(codes(r)).containsExactly("NO_DATA");
    }

    @Test
    void constantValueIsInstrument() {
        List<AnomalyRules.Point> pts = new ArrayList<>(noisy(120, 50, 2));
        for (int i = 40; i < 80; i++) {
            pts.set(i, new AnomalyRules.Point(pts.get(i).t(), 47.3, "N"));
        }
        AnomalyRules.Result r = AnomalyRules.analyze(facts(pts, Map.of("w00000", noisy(120, 20, 3)), List.of()), ZONE);
        assertThat(r.tendency()).isEqualTo(AnomalyRules.Tendency.INSTRUMENT);
        assertThat(codes(r)).contains("CONSTANT");
        assertThat(r.episodes()).extracting(AnomalyRules.Episode::kind).contains("CONSTANT");
    }

    @Test
    void wholeSiteFrozenIsStuckUnit() {
        List<AnomalyRules.Point> pts = new ArrayList<>();
        List<AnomalyRules.Point> flow = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            pts.add(new AnomalyRules.Point(T0.plus(Duration.ofMinutes(i)), 47.3, "N"));
            flow.add(new AnomalyRules.Point(T0.plus(Duration.ofMinutes(i)), 12.5, "N"));
        }
        AnomalyRules.Result r = AnomalyRules.analyze(facts(pts, Map.of("w00000", flow), List.of()), ZONE);
        assertThat(codes(r)).contains("ALL_FROZEN");
        assertThat(r.tendency()).isEqualTo(AnomalyRules.Tendency.INSTRUMENT);
    }

    @Test
    void constantWhileStoppedIsNotAnInstrumentFault() {
        List<AnomalyRules.Point> pts = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            pts.add(new AnomalyRules.Point(T0.plus(Duration.ofMinutes(i)), 0.0, "F"));
        }
        AnomalyRules.Result r = AnomalyRules.analyze(facts(pts, Map.of(), List.of()), ZONE);
        assertThat(codes(r)).contains("CONSTANT_STOPPED").doesNotContain("CONSTANT");
        assertThat(r.tendency()).isNotEqualTo(AnomalyRules.Tendency.INSTRUMENT);
    }

    @Test
    void spikeWithStableReferencesIsInstrument() {
        List<AnomalyRules.Point> pts = new ArrayList<>(noisy(120, 50, 2));
        pts.set(60, new AnomalyRules.Point(pts.get(60).t(), 480.0, "N"));
        AnomalyRules.Result r = AnomalyRules.analyze(facts(pts, Map.of("w00000", noisy(120, 20, 1)), List.of()), ZONE);
        assertThat(codes(r)).contains("SPIKE", "REFERENCE_STABLE");
        assertThat(r.tendency()).isEqualTo(AnomalyRules.Tendency.INSTRUMENT);
    }

    @Test
    void shiftTogetherWithFlowIsProcess() {
        List<AnomalyRules.Point> pts = new ArrayList<>(noisy(120, 50, 2));
        List<AnomalyRules.Point> flow = new ArrayList<>(noisy(120, 20, 1));
        for (int i = 70; i < 90; i++) {
            pts.set(i, new AnomalyRules.Point(pts.get(i).t(), pts.get(i).v() + 150, "N"));
            flow.set(i, new AnomalyRules.Point(flow.get(i).t(), flow.get(i).v() + 40, "N"));
        }
        AnomalyRules.Result r = AnomalyRules.analyze(facts(pts, Map.of("w00000", flow), List.of()), ZONE);
        assertThat(codes(r)).contains("REFERENCE_MOVED");
        assertThat(r.episodes()).extracting(AnomalyRules.Episode::kind).contains("SHIFT");
        assertThat(r.tendency()).isEqualTo(AnomalyRules.Tendency.PROCESS);
        assertThat(r.evidence()).anyMatch(e -> e.contains("w00000"));
    }

    @Test
    void flaggedCalibrationAndMaintenanceRecord() {
        List<AnomalyRules.Point> pts = new ArrayList<>(noisy(120, 50, 2));
        for (int i = 30; i < 36; i++) {
            pts.set(i, new AnomalyRules.Point(pts.get(i).t(), 300.0 + i, "C"));
        }
        List<AnomalyRules.Info> info = List.of(new AnomalyRules.Info(T0.plus(Duration.ofMinutes(29)), "w01018",
                "i12001", "3"), new AnomalyRules.Info(T0.plus(Duration.ofMinutes(28)), "w01018", "i11001",
                "//零点校准//"));
        AnomalyRules.Result r = AnomalyRules.analyze(facts(pts, Map.of(), info), ZONE);
        assertThat(codes(r)).contains("FLAGGED_EPISODE", "MAINTENANCE");
        assertThat(r.tendency()).isEqualTo(AnomalyRules.Tendency.INSTRUMENT);
        assertThat(r.evidence()).anyMatch(e -> e.contains("零点校准"));
    }

    @Test
    void negativeConcentration() {
        List<AnomalyRules.Point> pts = new ArrayList<>(noisy(120, 1, 0.5));
        pts.set(10, new AnomalyRules.Point(pts.get(10).t(), -3.0, "N"));
        AnomalyRules.Result r = AnomalyRules.analyze(facts(pts, Map.of(), List.of()), ZONE);
        assertThat(codes(r)).contains("NEGATIVE");
    }
}
