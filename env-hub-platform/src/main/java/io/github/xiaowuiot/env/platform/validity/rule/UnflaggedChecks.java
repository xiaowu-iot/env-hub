package io.github.xiaowuiot.env.platform.validity.rule;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 未标记数据的自动判定（附录 G.2 b）表 G.1、G.3 c）表 G.2 里针对单个监测项目的数值条件）。
 * <p>
 * 取舍：原文说「未标记的自动监测数据」由上位机判定。表 10 规定数据默认自动标记为「数据有效（N）」，
 * 现场机几乎总是带 N 上传，只对完全不带标记的数据判定的话这几条规则基本用不上；pH ≥ 14、氧含量 &gt; 25% 这类值
 * 本身就不可能是正常测量结果，所以这里对没有标记和标记为 N 的数据都做判定（带其他标记的按标记处理）。
 * <p>
 * 判定用哪个值：有平均值看平均值；没有平均值（如 2025 版 pH 的小时数据只报最小、最大值）看最小值和最大值。
 * 废水流量为零、废气流量参数无效、主要污染物的日数据 75% 这几条不是单个值的条件，在 {@link HourJudge}、
 * {@link DayJudge} 里处理。
 */
public final class UnflaggedChecks {

    private static final BigDecimal WATER_TEMP_MIN = new BigDecimal("-6");
    private static final BigDecimal WATER_TEMP_MAX = new BigDecimal("50");
    private static final BigDecimal PH_MAX = new BigDecimal("14");
    private static final BigDecimal OXYGEN_MAX = new BigDecimal("25");
    private static final BigDecimal GAS_TEMP_MIN = new BigDecimal("-40");
    private static final BigDecimal GAS_TEMP_MAX = new BigDecimal("1800");
    private static final BigDecimal HUMIDITY_MAX = new BigDecimal("100");

    private UnflaggedChecks() {
    }

    /**
     * @param oxygenEnriched 富氧燃烧（表 G.2 的氧含量条件只适用于非富氧燃烧）
     * @return 无效的原因代码，有效返回 null
     */
    public static String invalidReason(SourceKind kind, String code, BigDecimal min, BigDecimal avg,
                                       BigDecimal max, boolean oxygenEnriched) {
        List<BigDecimal> vs = new ArrayList<>(2);
        if (avg != null) {
            vs.add(avg);
        } else {
            if (min != null) {
                vs.add(min);
            }
            if (max != null) {
                vs.add(max);
            }
        }
        if (vs.isEmpty()) {
            return null;
        }
        if (kind == SourceKind.WATER) {
            if (SourceKind.WATER_TEMP.equals(code)
                    && vs.stream().anyMatch(v -> v.compareTo(WATER_TEMP_MIN) < 0 || v.compareTo(WATER_TEMP_MAX) > 0)) {
                return "WATER_TEMP_RANGE";
            }
            if (SourceKind.PH.equals(code)
                    && vs.stream().anyMatch(v -> v.signum() <= 0 || v.compareTo(PH_MAX) >= 0)) {
                return "PH_RANGE";
            }
        } else if (kind == SourceKind.GAS) {
            if (SourceKind.OXYGEN.equals(code) && !oxygenEnriched
                    && vs.stream().anyMatch(v -> v.compareTo(OXYGEN_MAX) > 0)) {
                return "OXYGEN_RANGE";
            }
            if (SourceKind.GAS_TEMP.equals(code)
                    && vs.stream().anyMatch(v -> v.compareTo(GAS_TEMP_MIN) < 0 || v.compareTo(GAS_TEMP_MAX) > 0)) {
                return "GAS_TEMP_RANGE";
            }
            if (SourceKind.GAS_HUMIDITY.equals(code)
                    && vs.stream().anyMatch(v -> v.signum() < 0 || v.compareTo(HUMIDITY_MAX) > 0)) {
                return "HUMIDITY_RANGE";
            }
        }
        return null;
    }
}
