package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.platform.alarm.DataJudge.Limit;
import io.github.xiaowuiot.env.platform.alarm.DataJudge.Outcome;
import io.github.xiaowuiot.env.platform.alarm.DataJudge.Series;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 数据类规则的判断：连续次数、方向、折算值、不进判断的标记、恢复。
 */
class DataJudgeTest {

    private static Map<String, String> rtd(String v, String flag) {
        return flag == null ? Map.of("Rtd", v) : Map.of("Rtd", v, "Flag", flag);
    }

    @Test
    void overLimitNeedsConsecutiveHits() {
        Limit limit = new Limit(new BigDecimal("100"), new BigDecimal("10"), false, 2);
        Series s = new Series();
        assertThat(DataJudge.overLimit(s, rtd("120", "N"), "RTD", "2017", limit, "BOTH", 0).outcome())
                .isEqualTo(Outcome.SKIP);
        DataJudge.Result hit = DataJudge.overLimit(s, rtd("130.50", "N"), "RTD", "2017", limit, "BOTH", 0);
        assertThat(hit.outcome()).isEqualTo(Outcome.HIT);
        assertThat(hit.value()).isEqualTo("130.50");
        assertThat(hit.limit()).isEqualTo("100");
        // 停运、维护、故障的数据不判断，也不打断
        assertThat(DataJudge.overLimit(s, rtd("5", "F"), "RTD", "2017", limit, "BOTH", 0).outcome())
                .isEqualTo(Outcome.SKIP);
        assertThat(DataJudge.overLimit(s, rtd("5", "D"), "RTD", "2017", limit, "BOTH", 0).outcome())
                .isEqualTo(Outcome.SKIP);
        assertThat(DataJudge.overLimit(s, rtd("150", "N"), "RTD", "2017", limit, "BOTH", 0).outcome())
                .isEqualTo(Outcome.HIT);
        assertThat(DataJudge.overLimit(s, rtd("50", "N"), "RTD", "2017", limit, "BOTH", 0).outcome())
                .isEqualTo(Outcome.NORMAL);
        // 下限；规则指定连续 1 次
        DataJudge.Result low = DataJudge.overLimit(new Series(), rtd("5", "N"), "RTD", "2017", limit, "BOTH", 1);
        assertThat(low.outcome()).isEqualTo(Outcome.HIT);
        assertThat(low.limit()).isEqualTo("10");
        // 只看上限时低于下限算正常
        assertThat(DataJudge.overLimit(new Series(), rtd("5", "N"), "RTD", "2017", limit, "UPPER", 1).outcome())
                .isEqualTo(Outcome.NORMAL);
    }

    @Test
    void overLimitUsesCorrectedValueAndPeriodField() {
        Limit zs = new Limit(new BigDecimal("50"), null, true, 1);
        Map<String, String> hour = Map.of("Avg", "80", "ZsAvg", "40", "Flag", "N");
        assertThat(DataJudge.overLimit(new Series(), hour, "HOUR", "2017", zs, "BOTH", 0).outcome())
                .isEqualTo(Outcome.NORMAL);
        Limit raw = new Limit(new BigDecimal("50"), null, false, 1);
        assertThat(DataJudge.overLimit(new Series(), hour, "HOUR", "2017", raw, "BOTH", 0).outcome())
                .isEqualTo(Outcome.HIT);
        // 没配限值、没有值：不判断
        assertThat(DataJudge.overLimit(new Series(), hour, "HOUR", "2017", new Limit(null, null, false, 1), "BOTH",
                0).outcome()).isEqualTo(Outcome.SKIP);
        assertThat(DataJudge.overLimit(new Series(), Map.of("Flag", "N"), "RTD", "2017", raw, "BOTH", 0).outcome())
                .isEqualTo(Outcome.SKIP);
    }

    @Test
    void flagAbnormalByVersion() {
        Series s = new Series();
        assertThat(DataJudge.flagAbnormal(s, rtd("1", "D"), "2017", 2).outcome()).isEqualTo(Outcome.SKIP);
        // 维护标记不算异常、也不打断
        assertThat(DataJudge.flagAbnormal(s, rtd("1", "M"), "2017", 2).outcome()).isEqualTo(Outcome.SKIP);
        DataJudge.Result hit = DataJudge.flagAbnormal(s, rtd("1", "T"), "2017", 2);
        assertThat(hit.outcome()).isEqualTo(Outcome.HIT);
        assertThat(hit.value()).isEqualTo("T");
        assertThat(DataJudge.flagAbnormal(s, rtd("1", "N"), "2017", 2).outcome()).isEqualTo(Outcome.NORMAL);
        // 2025 的停炉 Sd 是停运类；2017 没有这个标记，按异常算
        assertThat(DataJudge.flagAbnormal(new Series(), rtd("1", "Sd"), "2025", 1).outcome()).isEqualTo(Outcome.SKIP);
        assertThat(DataJudge.flagAbnormal(new Series(), rtd("1", "Sd"), "2017", 1).outcome()).isEqualTo(Outcome.HIT);
    }

    @Test
    void constantAndRecovery() {
        Series s = new Series();
        assertThat(DataJudge.constant(s, rtd("7.10", "N"), "RTD", "2017", 3, true).outcome())
                .isEqualTo(Outcome.NORMAL);
        assertThat(DataJudge.constant(s, rtd("7.1", "N"), "RTD", "2017", 3, true).outcome()).isEqualTo(Outcome.SKIP);
        assertThat(DataJudge.constant(s, rtd("7.100", "N"), "RTD", "2017", 3, true).outcome())
                .isEqualTo(Outcome.HIT);
        assertThat(DataJudge.constant(s, rtd("7.1", "N"), "RTD", "2017", 3, true).outcome()).isEqualTo(Outcome.HIT);
        assertThat(DataJudge.constant(s, rtd("7.2", "N"), "RTD", "2017", 3, true).outcome())
                .isEqualTo(Outcome.NORMAL);
        // 0 不参与
        Series zero = new Series();
        for (int i = 0; i < 5; i++) {
            assertThat(DataJudge.constant(zero, rtd("0", "N"), "RTD", "2017", 3, true).outcome())
                    .isNotEqualTo(Outcome.HIT);
        }
        Series keep = new Series();
        for (int i = 0; i < 2; i++) {
            DataJudge.constant(keep, rtd("0", "N"), "RTD", "2017", 3, false);
        }
        assertThat(DataJudge.constant(keep, rtd("0", "N"), "RTD", "2017", 3, false).outcome())
                .isEqualTo(Outcome.HIT);
    }

    @Test
    void jumpByPercent() {
        Series s = new Series();
        BigDecimal pct = new BigDecimal("50");
        assertThat(DataJudge.jump(s, rtd("10", "N"), "RTD", "2017", pct, BigDecimal.ZERO).outcome())
                .isEqualTo(Outcome.SKIP);
        assertThat(DataJudge.jump(s, rtd("14", "N"), "RTD", "2017", pct, BigDecimal.ZERO).outcome())
                .isEqualTo(Outcome.NORMAL);
        DataJudge.Result hit = DataJudge.jump(s, rtd("30", "N"), "RTD", "2017", pct, BigDecimal.ZERO);
        assertThat(hit.outcome()).isEqualTo(Outcome.HIT);
        assertThat(hit.limit()).isEqualTo("50%");
        assertThat(DataJudge.jump(s, rtd("31", "N"), "RTD", "2017", pct, BigDecimal.ZERO).outcome())
                .isEqualTo(Outcome.NORMAL);
        // 上一个值太小（小于最小基数）不判断
        Series small = new Series();
        DataJudge.jump(small, rtd("0.01", "N"), "RTD", "2017", pct, BigDecimal.ONE);
        assertThat(DataJudge.jump(small, rtd("0.5", "N"), "RTD", "2017", pct, BigDecimal.ONE).outcome())
                .isEqualTo(Outcome.SKIP);
        // 校准时段的数据不判断
        assertThat(DataJudge.jump(s, rtd("100", "C"), "RTD", "2017", pct, BigDecimal.ZERO).outcome())
                .isEqualTo(Outcome.SKIP);
    }
}
