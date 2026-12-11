package io.github.xiaowuiot.env.platform.validity.rule;

import io.github.xiaowuiot.env.platform.validity.FlagRules.Status;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 有效性算法：按 HJ 212—2025 第 8 章、附录 G 的条文和例子逐条核对。
 */
class AnnexGTest {

    private final HourJudge judge = new HourJudge();

    private static BigDecimal d(String s) {
        return s == null ? null : new BigDecimal(s);
    }

    private static HourJudge.Value avg(String avg, String flag) {
        return new HourJudge.Value(null, d(avg), null, null, null, flag);
    }

    /** 组一小时的输入：values 是「因子, 值, 标记」三个一组。 */
    private static Builder hour(String version, SourceKind kind) {
        return new Builder(version, kind);
    }

    private static final class Builder {
        final String version;
        final SourceKind kind;
        final Map<String, HourJudge.Value> values = new LinkedHashMap<>();
        final Set<String> codes = new LinkedHashSet<>();
        final Map<String, BigDecimal> range = new HashMap<>();
        Map<String, Integer> minutes;
        final Map<String, List<ProcessJudge.Sample>> five = new HashMap<>();

        Builder(String version, SourceKind kind) {
            this.version = version;
            this.kind = kind;
        }

        Builder v(String code, String avg, String flag) {
            return v(code, avg(avg, flag));
        }

        Builder v(String code, HourJudge.Value v) {
            values.put(code, v);
            codes.add(code);
            return this;
        }

        /** 配置了但没报。 */
        Builder expect(String code) {
            codes.add(code);
            return this;
        }

        Builder range(String code, String upper) {
            range.put(code, d(upper));
            return this;
        }

        Builder minutes(String code, int n) {
            if (minutes == null) {
                minutes = new HashMap<>();
            }
            minutes.put(code, n);
            return this;
        }

        HourJudge.Input input() {
            return new HourJudge.Input(version, kind, values, codes, kind.mainPollutants(), range, minutes, five);
        }

        Map<String, HourJudge.Result> judge(HourJudge j) {
            return j.judge(input());
        }
    }

    // ---------------- 8.1.1 b）表 14 修正 ----------------

    @Test
    void table14CorrectsNegativeAndZeroWithinControlLimit() {
        CorrectionRules r = CorrectionRules.standard();
        // 课程例子：二氧化硫 -3.2 mg/m³ 在控制限内，修正为 0.5
        assertCorrected(r, "a21026", "-3.2", "0.5");
        assertCorrected(r, "a21026", "0", "0.5");
        assertCorrected(r, "a21026", "-14.99", "0.5");
        // 控制限是「＞-15」，等于 -15 和更小的不是零点漂移
        assertThat(r.apply(SourceKind.GAS, "a21026", d("-15"), null).outcome())
                .isEqualTo(CorrectionRules.Outcome.INVALID);
        assertThat(r.apply(SourceKind.GAS, "a21026", d("-40"), null).reason()).isEqualTo("BEYOND_CONTROL_LIMIT");
        // 表 14 逐行
        assertCorrected(r, "a21003", "-1", "0.5");
        assertCorrected(r, "a21004", "-1", "1");
        assertCorrected(r, "a05001", "-1.2", "0.015");
        assertThat(r.apply(SourceKind.GAS, "a05001", d("-1.25"), null).outcome())
                .isEqualTo(CorrectionRules.Outcome.INVALID);
        assertCorrected(r, "a21005", "-2", "0.5");
        assertCorrected(r, "a21001", "-1", "0.5");
        assertThat(r.apply(SourceKind.GAS, "a21001", d("-1.3"), null).outcome())
                .isEqualTo(CorrectionRules.Outcome.INVALID);
        assertCorrected(r, "a21024", "-5", "0.5");
        assertCorrected(r, "a34013", "-1.4", "0.5");
        assertThat(r.apply(SourceKind.GAS, "a34013", d("-1.5"), null).outcome())
                .isEqualTo(CorrectionRules.Outcome.INVALID);
        assertCorrected(r, "a24088", "-9", "0.035");
        // 正值不修正；表里没列、也没配置的项目不修正
        assertThat(r.apply(SourceKind.GAS, "a21026", d("12.3"), null).outcome())
                .isEqualTo(CorrectionRules.Outcome.NONE);
        assertThat(r.apply(SourceKind.GAS, "a21002", d("-3"), null).outcome())
                .isEqualTo(CorrectionRules.Outcome.NONE);
    }

    private static void assertCorrected(CorrectionRules r, String code, String value, String expected) {
        CorrectionRules.Result c = r.apply(SourceKind.GAS, code, d(value), null);
        assertThat(c.outcome()).as(code + " " + value).isEqualTo(CorrectionRules.Outcome.CORRECTED);
        assertThat(c.value()).as(code + " " + value).isEqualByComparingTo(expected);
        assertThat(c.reason()).isEqualTo("ZERO_DRIFT");
    }

    @Test
    void overRangeIsCorrectedToRangeUpperForGasOnly() {
        CorrectionRules r = CorrectionRules.standard();
        // 8.1.1 b）超出工作量程上限时以量程上限值作为有效数据
        CorrectionRules.Result c = r.apply(SourceKind.GAS, "a21026", d("612.5"), d("500"));
        assertThat(c.outcome()).isEqualTo(CorrectionRules.Outcome.CORRECTED);
        assertThat(c.value()).isEqualByComparingTo("500");
        assertThat(c.reason()).isEqualTo("OVER_RANGE");
        assertThat(r.apply(SourceKind.GAS, "a21026", d("500"), d("500")).outcome())
                .isEqualTo(CorrectionRules.Outcome.NONE);
        // 8.2.1 没有超量程修正
        assertThat(r.apply(SourceKind.WATER, "w01018", d("612.5"), d("500")).outcome())
                .isEqualTo(CorrectionRules.Outcome.NONE);
    }

    @Test
    void waterCorrectionNeedsConfiguredRule() {
        // 8.2.1 b）废水按 HJ 356 修正，212 没给数值：没配置不修正
        assertThat(CorrectionRules.standard().apply(SourceKind.WATER, "w01018", d("0"), null).outcome())
                .isEqualTo(CorrectionRules.Outcome.NONE);
        // 配置了检出限 4、零漂控制限 -5：零值、限值内负值、低于检出限修正为检出限一半
        CorrectionRules r = new CorrectionRules(Map.of(), Map.of("w01018",
                new CorrectionRules.Rule(d("-5"), d("4"), null)));
        CorrectionRules.Result below = r.apply(SourceKind.WATER, "w01018", d("2.5"), null);
        assertThat(below.value()).isEqualByComparingTo("2");
        assertThat(below.reason()).isEqualTo("BELOW_DETECTION");
        assertThat(r.apply(SourceKind.WATER, "w01018", d("-4"), null).reason()).isEqualTo("ZERO_DRIFT");
        assertThat(r.apply(SourceKind.WATER, "w01018", d("-5"), null).outcome())
                .isEqualTo(CorrectionRules.Outcome.INVALID);
        assertThat(r.apply(SourceKind.WATER, "w01018", d("4"), null).outcome())
                .isEqualTo(CorrectionRules.Outcome.NONE);
    }

    @Test
    void correctedHourKeepsOriginalAndCorrectedValue() {
        Map<String, HourJudge.Result> r = hour("2025", SourceKind.GAS).v("a21026", "-3.2", "N")
                .v("a21002", "40.1", "N").judge(judge);
        HourJudge.Result so2 = r.get("a21026");
        assertThat(so2.status()).isEqualTo(Status.CORRECTED);
        assertThat(so2.originalValue()).isEqualByComparingTo("-3.2");
        assertThat(so2.correctedValue()).isEqualByComparingTo("0.5");
        assertThat(so2.value()).isEqualByComparingTo("0.5");
        assertThat(so2.reason()).isEqualTo("ZERO_DRIFT");
        assertThat(r.get("a21002").status()).isEqualTo(Status.VALID);
        assertThat(r.get("a21002").correctedValue()).isNull();
    }

    // ---------------- 表 10、表 11 标记 ----------------

    @Test
    void flagsFollowTable10AndTable11() {
        Map<String, HourJudge.Result> r = hour("2025", SourceKind.GAS)
                .v("a21026", "10", "D").v("a21002", "10", "C").v("a21005", "10", "M").v("a34013", "10", "Td")
                .v("a21024", "10", "F").v("a21003", "10", "Sd").v("a21004", "10", "B").v("a05001", "10", "St")
                .v("a21001", "10", "Sr").v("a24088", "10", "S").judge(judge);
        // 表 10 设备标记：数据无效
        for (String c : List.of("a21026", "a21002", "a21005", "a34013")) {
            assertThat(r.get(c).status()).as(c).isEqualTo(Status.INVALID);
        }
        assertThat(r.get("a21026").reason()).isEqualTo("FLAG:D");
        // 停运：不参与统计
        assertThat(r.get("a21024").status()).isEqualTo(Status.STOPPED);
        // 表 11 生产工况标记：仪器正常，数据有效，原因里留着标记
        for (String c : List.of("a21003", "a21004", "a05001", "a21001")) {
            assertThat(r.get(c).status()).as(c).isEqualTo(Status.VALID);
        }
        assertThat(r.get("a21003").reason()).isEqualTo("FLAG:Sd");
        // 2025 版没有 S
        assertThat(r.get("a24088").status()).isEqualTo(Status.INVALID);
        assertThat(r.get("a24088").reason()).isEqualTo("FLAG_UNKNOWN:S");
    }

    @Test
    void overRangeFlagIsCorrectedWhenRangeIsKnown() {
        Map<String, HourJudge.Result> r = hour("2025", SourceKind.GAS).v("a21026", "500", "T")
                .v("a21002", "300", "T").range("a21026", "500").judge(judge);
        assertThat(r.get("a21026").status()).isEqualTo(Status.CORRECTED);
        assertThat(r.get("a21026").correctedValue()).isEqualByComparingTo("500");
        assertThat(r.get("a21026").reason()).isEqualTo("FLAG:T;OVER_RANGE");
        // 不知道量程：没法修正
        assertThat(r.get("a21002").status()).isEqualTo(Status.INVALID);
        // 废水的超量程不修正
        assertThat(hour("2025", SourceKind.WATER).v("w01018", "500", "T").range("w01018", "500").judge(judge)
                .get("w01018").status()).isEqualTo(Status.INVALID);
    }

    @Test
    void version2017UsesSimpleRule() {
        Map<String, HourJudge.Result> r = hour("2017", SourceKind.WATER).v("w01018", "-3", "N")
                .v("w21003", "1", "M").v("w01001", "15", "N").expect("w21011").judge(judge);
        // 2017 版没有附录 G：只看标记，不修正、不判数值
        assertThat(r.get("w01018").status()).isEqualTo(Status.VALID);
        assertThat(r.get("w01018").reason()).isEqualTo("SIMPLE_RULE");
        assertThat(r.get("w01001").status()).isEqualTo(Status.VALID);
        assertThat(r.get("w21003").status()).isEqualTo(Status.STOPPED);
        assertThat(r.get("w21003").reason()).isEqualTo("SIMPLE_RULE;FLAG:M");
        assertThat(r.get("w21011").status()).isEqualTo(Status.MISSING);
        // 2025 版设备挂在环境空气等站点上：附录 G 不适用
        assertThat(hour("2025", SourceKind.OTHER).v("a21026", "-3", "C").judge(judge).get("a21026").reason())
                .isEqualTo("SIMPLE_RULE;FLAG:C");
    }

    // ---------------- 表 G.1 废水 ----------------

    @Test
    void tableG1WaterChecks() {
        Map<String, HourJudge.Result> r = hour("2025", SourceKind.WATER)
                .v("w01001", new HourJudge.Value(d("7.1"), null, d("7.8"), null, null, "N"))
                .v("w01010", "50", "N").judge(judge);
        assertThat(r.get("w01001").status()).isEqualTo(Status.VALID);
        assertThat(r.get("w01010").status()).isEqualTo(Status.VALID);
        // pH ≤ 0 或 ≥ 14 无效（2025 版 pH 小时数据只有最小、最大值）
        assertPh("0", "7", Status.INVALID);
        assertPh("0.01", "13.99", Status.VALID);
        assertPh("7", "14", Status.INVALID);
        // 水温 < -6 或 > 50 无效
        assertThat(waterTemp("-6")).isEqualTo(Status.VALID);
        assertThat(waterTemp("-6.1")).isEqualTo(Status.INVALID);
        assertThat(waterTemp("50.1")).isEqualTo(Status.INVALID);
        // 没有标记的数据同样判
        assertThat(hour("2025", SourceKind.WATER).v("w01010", "51", null).judge(judge).get("w01010").reason())
                .isEqualTo("WATER_TEMP_RANGE");
    }

    private void assertPh(String min, String max, Status expected) {
        assertThat(hour("2025", SourceKind.WATER)
                .v("w01001", new HourJudge.Value(d(min), null, d(max), null, null, "N")).judge(judge)
                .get("w01001").status()).as("pH " + min + "~" + max).isEqualTo(expected);
    }

    private Status waterTemp(String v) {
        return hour("2025", SourceKind.WATER).v("w01010", v, "N").judge(judge).get("w01010").status();
    }

    @Test
    void zeroFlowHourIsNotCounted() {
        // 表 G.1 流量为零时数据无效；8.2.1 f）g）污染物浓度、排放量不参与统计，也不算当日应获得的数据
        Map<String, HourJudge.Result> r = hour("2025", SourceKind.WATER)
                .v("w00000", new HourJudge.Value(d("0"), d("0"), d("0"), d("0"), null, "N"))
                .v("w01018", "40.1", "N").expect("w21003").judge(judge);
        assertThat(r.get("w00000").status()).isEqualTo(Status.STOPPED);
        assertThat(r.get("w00000").reason()).isEqualTo("ZERO_FLOW");
        assertThat(r.get("w01018").status()).isEqualTo(Status.STOPPED);
        // 停排时分析仪不采样，没数据也不算缺数
        assertThat(r.get("w21003").status()).isEqualTo(Status.STOPPED);
    }

    // ---------------- G.1 b）数据组 ----------------

    @Test
    void mainPollutantGroupNeedsValidFlow() {
        // 课程例子：化学需氧量有效、流量无效，这一小时的数据组无效
        Map<String, HourJudge.Result> r = hour("2025", SourceKind.WATER).v("w00000", "17.5", "D")
                .v("w01018", "40.1", "N").v("w01001", "7.5", "N").judge(judge);
        assertThat(r.get("w00000").status()).isEqualTo(Status.INVALID);
        assertThat(r.get("w01018").status()).isEqualTo(Status.INVALID);
        assertThat(r.get("w01018").reason()).isEqualTo("GROUP_FLOW_INVALID");
        // pH 不是主要污染物，不按数据组判
        assertThat(r.get("w01001").status()).isEqualTo(Status.VALID);
        // G.2 a）数据组中存在数据缺失则无效
        r = hour("2025", SourceKind.WATER).expect("w00000").v("w01018", "40.1", "N").judge(judge);
        assertThat(r.get("w01018").reason()).isEqualTo("GROUP_FLOW_MISSING");
        // 都有效
        r = hour("2025", SourceKind.WATER)
                .v("w00000", new HourJudge.Value(d("16.4"), d("17.5"), d("20.1"), d("63.0"), null, "N"))
                .v("w01018", "40.1", "N").judge(judge);
        assertThat(r.get("w01018").status()).isEqualTo(Status.VALID);
        // 站点没配置流量：组不成数据组，按浓度自身判
        assertThat(hour("2025", SourceKind.WATER).v("w01018", "40.1", "N").judge(judge).get("w01018").status())
                .isEqualTo(Status.VALID);
    }

    // ---------------- 表 G.2、G.3 废气 ----------------

    @Test
    void tableG2GasChecks() {
        assertThat(gas(SourceKind.OXYGEN, "25")).isEqualTo(Status.VALID);
        assertThat(gas(SourceKind.OXYGEN, "25.1")).isEqualTo(Status.INVALID);
        assertThat(new HourJudge(CorrectionRules.standard(), 45, true).judge(hour("2025", SourceKind.GAS)
                .v(SourceKind.OXYGEN, "30", "N").input()).get(SourceKind.OXYGEN).status()).isEqualTo(Status.VALID);
        assertThat(gas(SourceKind.GAS_TEMP, "-40")).isEqualTo(Status.VALID);
        assertThat(gas(SourceKind.GAS_TEMP, "1800")).isEqualTo(Status.VALID);
        assertThat(gas(SourceKind.GAS_TEMP, "-40.1")).isEqualTo(Status.INVALID);
        assertThat(gas(SourceKind.GAS_TEMP, "1800.1")).isEqualTo(Status.INVALID);
        assertThat(gas(SourceKind.GAS_HUMIDITY, "0")).isEqualTo(Status.VALID);
        assertThat(gas(SourceKind.GAS_HUMIDITY, "100")).isEqualTo(Status.VALID);
        assertThat(gas(SourceKind.GAS_HUMIDITY, "-0.1")).isEqualTo(Status.INVALID);
        assertThat(gas(SourceKind.GAS_HUMIDITY, "100.1")).isEqualTo(Status.INVALID);
    }

    private Status gas(String code, String v) {
        return hour("2025", SourceKind.GAS).v(code, v, "N").judge(judge).get(code).status();
    }

    @Test
    void gasFlowNeedsValidFlowParameters() {
        // 表 G.2：废气流速、废气压力等参与流量计算的参数任一无效时流量无效
        Map<String, HourJudge.Result> r = hour("2025", SourceKind.GAS).v("a00000", "17.5", "N")
                .v("a01011", "1.35", "D").v("a01012", "90", "N").v("a21026", "35", "N").judge(judge);
        assertThat(r.get("a00000").status()).isEqualTo(Status.INVALID);
        assertThat(r.get("a00000").reason()).isEqualTo("FLOW_PARAM_INVALID:a01011");
        assertThat(r.get("a21026").reason()).isEqualTo("GROUP_FLOW_INVALID");
        // 配置了压力却没报：流量算不出来
        r = hour("2025", SourceKind.GAS).v("a00000", "17.5", "N").expect("a01013").judge(judge);
        assertThat(r.get("a00000").reason()).isEqualTo("FLOW_PARAM_INVALID:a01013");
        // 温度超出 -40~1800：温度无效，流量也无效
        r = hour("2025", SourceKind.GAS).v("a00000", "17.5", "N").v("a01012", "2000", "N").judge(judge);
        assertThat(r.get("a00000").status()).isEqualTo(Status.INVALID);
    }

    @Test
    void gasHourNeedsFortyFiveValidMinutes() {
        // G.3 b）参与小时数据计算的有效分钟数据应不少于 45 个。
        // 课程练习：8:00~9:00 里 8:10~8:20 校准（10 个分钟数据标 C），有效 50 个，小时有效
        assertThat(minutes(50)).isEqualTo(Status.VALID);
        assertThat(minutes(45)).isEqualTo(Status.VALID);
        // 校准一直做到 8:30：有效 40 个，小时数据组无效
        assertThat(minutes(40)).isEqualTo(Status.INVALID);
        assertThat(minutes(44)).isEqualTo(Status.INVALID);
        Map<String, HourJudge.Result> r = hour("2025", SourceKind.GAS).v("a21026", "35", "N")
                .v("a00000", "17.5", "N").minutes("a21026", 50).minutes("a00000", 30).judge(judge);
        // 流量的分钟数据不够，流量无效，二氧化硫所在的数据组也无效
        assertThat(r.get("a00000").reason()).isEqualTo("MINUTES:30");
        assertThat(r.get("a21026").reason()).isEqualTo("GROUP_FLOW_INVALID");
        // 整个小时都在校准：小时数据本身带 C（8.1.1 e）用全部无效数据算），无效
        assertThat(hour("2025", SourceKind.GAS).v("a21026", "35", "C").minutes("a21026", 0).judge(judge)
                .get("a21026").reason()).isEqualTo("FLAG:C");
        // 停运期间不看分钟数（G.3 a）「非停运期间」）
        assertThat(hour("2025", SourceKind.GAS).v("a21026", "35", "F").minutes("a21026", 0).judge(judge)
                .get("a21026").status()).isEqualTo(Status.STOPPED);
        // 不是主要污染物、不是流量的不看分钟数
        assertThat(hour("2025", SourceKind.GAS).v(SourceKind.OXYGEN, "10.5", "N").minutes("a21026", 0)
                .judge(judge).get(SourceKind.OXYGEN).status()).isEqualTo(Status.VALID);
    }

    private Status minutes(int n) {
        return hour("2025", SourceKind.GAS).v("a21026", "35", "N").minutes("a21026", n).judge(judge)
                .get("a21026").status();
    }

    @Test
    void zsNeedsComputableOxygen() {
        // 8.1.1 d）氧含量 ≥ 21% 时算不出折算浓度，按缺省数据类型最大值（如 9 999.99）传，这个数不能当真
        Map<String, HourJudge.Result> r = hour("2025", SourceKind.GAS)
                .v("a21002", new HourJudge.Value(null, d("12.3"), null, null, d("9999.99"), "N"))
                .v(SourceKind.OXYGEN, "21.0", "N").judge(judge);
        assertThat(r.get("a21002").status()).isEqualTo(Status.INVALID);
        assertThat(r.get("a21002").reason()).isEqualTo("ZS_NOT_COMPUTABLE");
        // 课程例子：二氧化硫 35.0、氧含量 10.5、折算 50.0，有效
        r = hour("2025", SourceKind.GAS)
                .v("a21026", new HourJudge.Value(d("33.8"), d("35.0"), d("36.4"), null, d("50.0"), "N"))
                .v(SourceKind.OXYGEN, "10.5", "N").judge(judge);
        assertThat(r.get("a21026").status()).isEqualTo(Status.VALID);
        // 氧含量无效：折算浓度跟着无效
        r = hour("2025", SourceKind.GAS)
                .v("a21026", new HourJudge.Value(null, d("35.0"), null, null, d("50.0"), "N"))
                .v(SourceKind.OXYGEN, "10.5", "D").judge(judge);
        assertThat(r.get("a21026").reason()).isEqualTo("GROUP_OXYGEN_INVALID");
    }

    // ---------------- G.1 c）、G.4 关键生产工况参数 ----------------

    @Test
    void furnaceTemperatureNeedsNinetyPercent() {
        // G.4 a）实收 5 min 炉温均值数量小于 90% 时无效：一小时应收 12 个，11 个够，10 个不够
        assertThat(furnace(11, "868").status()).isEqualTo(Status.VALID);
        assertThat(furnace(12, "868").status()).isEqualTo(Status.VALID);
        HourJudge.Result ten = furnace(10, "868");
        assertThat(ten.status()).isEqualTo(Status.INVALID);
        assertThat(ten.reason()).isEqualTo("PROCESS_LT_90:10/12");
        // G.4 c）出现 9 999℃ 或缺失：整组无效
        assertThat(furnace(12, "9999").reason()).isEqualTo("ILLOGICAL");
        assertThat(furnace(12, null).reason()).isEqualTo("ILLOGICAL");
        assertThat(furnace(0, "868").status()).isEqualTo(Status.MISSING);
        // 带 Td（关键工况参数故障）的不算有效：11 个里 2 个 Td，只剩 9 个
        List<ProcessJudge.Sample> s = new ArrayList<>(Collections.nCopies(9, new ProcessJudge.Sample(d("868"), null)));
        s.add(new ProcessJudge.Sample(d("0"), "Td"));
        s.add(new ProcessJudge.Sample(d("0"), "Td"));
        assertThat(ProcessJudge.judge("a01901", s, 12).status()).isEqualTo(Status.INVALID);
        // 经 HourJudge：有 5 min 均值的按 G.4 判，不看小时数据
        Builder b = hour("2025", SourceKind.GAS).v("a01901", "868", "N");
        b.five.put("a01901", Collections.nCopies(10, new ProcessJudge.Sample(d("868"), "N")));
        assertThat(b.judge(judge).get("a01901").status()).isEqualTo(Status.INVALID);
    }

    private static HourJudge.Result furnace(int n, String v) {
        return ProcessJudge.judge("a01901", Collections.nCopies(n, new ProcessJudge.Sample(d(v), "N")), 12);
    }

    // ---------------- 日数据（表 G.1、G.2 第一行） ----------------

    @Test
    void dayNeedsSeventyFivePercentOfExpectedHours() {
        assertThat(day(18, 6, 0).status()).isEqualTo(Status.VALID);
        assertThat(day(17, 7, 0).status()).isEqualTo(Status.INVALID);
        // 课程例子：非连续排放，只有 4 个小时在排水，其余 20 小时流量为零，不算应获得：4/4 有效
        DayJudge.Result r = day(4, 0, 20);
        assertThat(r.status()).isEqualTo(Status.VALID);
        assertThat(r.expectedHours()).isEqualTo(4);
        // 缺数的小时算应获得
        List<Status> hours = new ArrayList<>(Collections.nCopies(17, Status.VALID));
        hours.addAll(Collections.nCopies(7, Status.MISSING));
        assertThat(DayJudge.judge(hours).status()).isEqualTo(Status.INVALID);
        // 修正过的算有效
        hours = new ArrayList<>(Collections.nCopies(18, Status.CORRECTED));
        hours.addAll(Collections.nCopies(6, Status.INVALID));
        assertThat(DayJudge.judge(hours).status()).isEqualTo(Status.VALID);
        assertThat(day(0, 0, 24).status()).isEqualTo(Status.STOPPED);
    }

    private static DayJudge.Result day(int valid, int invalid, int stopped) {
        List<Status> hours = new ArrayList<>(Collections.nCopies(valid, Status.VALID));
        hours.addAll(Collections.nCopies(invalid, Status.INVALID));
        hours.addAll(Collections.nCopies(stopped, Status.STOPPED));
        return DayJudge.judge(hours);
    }

    // ---------------- 停用区间 ----------------

    @Test
    void disabledIntervalsComeFromStatusLog() {
        Instant h = Instant.parse("2026-03-15T01:00:00Z");
        DauActivity a = new DauActivity(false, List.of(
                new DauActivity.Change(h.plus(Duration.ofMinutes(30)), false),
                new DauActivity.Change(h.plus(Duration.ofHours(3)), true),
                new DauActivity.Change(h.plus(Duration.ofHours(5).plusMinutes(10)), false)));
        // 第一条是停用：之前在用；停用之前的小时照常记缺数
        assertThat(a.activeThroughout(h.minus(Duration.ofHours(1)))).isTrue();
        // 小时中间停用的那一小时不算
        assertThat(a.activeThroughout(h)).isFalse();
        assertThat(a.activeThroughout(h.plus(Duration.ofHours(1)))).isFalse();
        // 整点重新启用：从这一小时起算
        assertThat(a.activeThroughout(h.plus(Duration.ofHours(3)))).isTrue();
        assertThat(a.activeThroughout(h.plus(Duration.ofHours(4)))).isTrue();
        assertThat(a.activeThroughout(h.plus(Duration.ofHours(5)))).isFalse();
        assertThat(a.activeThroughout(h.plus(Duration.ofHours(6)))).isFalse();
        // 小时中间才启用的那一小时也不算
        DauActivity b = new DauActivity(true, List.of(new DauActivity.Change(h.plus(Duration.ofMinutes(20)), true)));
        assertThat(b.activeThroughout(h)).isFalse();
        assertThat(b.activeThroughout(h.plus(Duration.ofHours(1)))).isTrue();
        // 没有记录：按当前状态
        assertThat(new DauActivity(true, List.of()).activeThroughout(h)).isTrue();
        assertThat(new DauActivity(false, List.of()).activeThroughout(h)).isFalse();
    }
}
