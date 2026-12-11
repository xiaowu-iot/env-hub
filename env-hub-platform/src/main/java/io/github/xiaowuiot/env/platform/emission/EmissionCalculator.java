package io.github.xiaowuiot.env.platform.emission;

import io.github.xiaowuiot.env.platform.validity.FlagRules.Status;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 排放量计算（HJ 212—2025 附录 D），不依赖 Spring 和数据库，可以单独测。
 * <p>
 * 废水（D.1，规范性）：
 * <ul>
 *   <li>D.1~D.3 小时废水排放量 Vh（m³）：现场机按 5 s 瞬时流量累加出来的就是小时数据的 w00000-Cou，有它就用它；
 *   没报累计值时用小时平均流量乘一小时（相当于 D.1 里每个时间段的流量都等于平均流量）。</li>
 *   <li>D.5 小时排放量 mh = ρh × Vh × 10⁻³（ρh 是有效小时浓度，修正过的用修正值）。</li>
 *   <li>D.4 / D.6 日排水量、日排放量：当日有效小时的累加。</li>
 *   <li>D.7 日均值 ρd = Σ(ρh × Vh) / Σ Vh，按水量加权。</li>
 * </ul>
 * 废气（D.2 只写「参见 HJ 75、HJ 76」，212 本身没有公式）：小时排放量按「标干浓度 × 标干流量」算
 * （a00000 是标干流量，热态的是 WcAvg），日排放量为有效小时累加；日均值按表 5「大气污染源未明确平均值计算方法时
 * 按算术平均」取有效小时的算术平均。具体以当地执行的 HJ 75 / HJ 76 为准，这里的值用来和上报值核对。
 * <p>
 * 单位按附录 B 的缺省计量单位换算：mg/L × m³ = g、mg/m³ × m³ = mg，再换成排放量单位（kg、g）。
 * 所以 mg/L → kg 正好是 D.5 的 ×10⁻³，μg/L → g（六价铬）也是 ×10⁻³，mg/m³ → kg 是 ×10⁻⁶。
 * 认不出的单位不算（返回空）。
 */
public final class EmissionCalculator {

    private static final MathContext MC = MathContext.DECIMAL64;
    /** 存库的小数位（DECIMAL(18,6)） */
    public static final int SCALE = 6;

    /** 浓度单位 → 1 个单位浓度 × 1 m³ 是多少克。 */
    private static final Map<String, BigDecimal> GRAMS_PER_M3 = Map.of(
            "g/l", new BigDecimal("1000"),
            "mg/l", BigDecimal.ONE,
            "ug/l", new BigDecimal("0.001"),
            "ng/l", new BigDecimal("0.000001"),
            "g/m3", BigDecimal.ONE,
            "mg/m3", new BigDecimal("0.001"),
            "ug/m3", new BigDecimal("0.000001"),
            "ng/m3", new BigDecimal("0.000000001"));
    /** 质量单位 → 克。 */
    private static final Map<String, BigDecimal> GRAMS = Map.of(
            "t", new BigDecimal("1000000"),
            "kg", new BigDecimal("1000"),
            "g", BigDecimal.ONE,
            "mg", new BigDecimal("0.001"),
            "ug", new BigDecimal("0.000001"));
    /** 流量单位 → 1 个单位流量持续一小时是多少 m³。 */
    private static final Map<String, BigDecimal> M3_PER_HOUR = Map.of(
            "l/s", new BigDecimal("3.6"),
            "m3/s", new BigDecimal("3600"),
            "m3/min", new BigDecimal("60"),
            "m3/h", BigDecimal.ONE,
            "l/h", new BigDecimal("0.001"),
            "l/min", new BigDecimal("0.06"));

    private EmissionCalculator() {
    }

    /** 单位写法归一：小写，³ → 3，μ / µ → u，去空格。 */
    static String unit(String u) {
        if (u == null) {
            return null;
        }
        return u.trim().toLowerCase(Locale.ROOT).replace("³", "3").replace("μ", "u").replace("µ", "u")
                .replace(" ", "");
    }

    private static BigDecimal lookup(Map<String, BigDecimal> table, String u) {
        String key = unit(u);
        return key == null ? null : table.get(key);
    }

    /**
     * 小时排水量 / 排气量。
     *
     * @param method COU 用上报的小时累计值 / AVG 用平均流量 × 1 小时；都没有时为空
     */
    public record Volume(BigDecimal m3, String method) {
    }

    public static Volume hourVolume(BigDecimal flowAvg, BigDecimal flowCou, String flowUnit) {
        if (flowCou != null) {
            return new Volume(flowCou, "COU");
        }
        BigDecimal v = volumeFromAvg(flowAvg, flowUnit);
        return v == null ? new Volume(null, null) : new Volume(v, "AVG");
    }

    /** 平均流量 × 1 小时（m³），单位认不出为空。 */
    public static BigDecimal volumeFromAvg(BigDecimal flowAvg, String flowUnit) {
        BigDecimal k = lookup(M3_PER_HOUR, flowUnit);
        if (flowAvg == null || k == null) {
            return null;
        }
        return scale(flowAvg.multiply(k, MC));
    }

    /**
     * 小时排放量：浓度 × 体积，换成排放量单位。
     *
     * @param concUnit 浓度单位（mg/L、mg/m³ 等）
     * @param couUnit  排放量单位（kg、g）
     * @return 单位认不出或缺值时为空
     */
    public static BigDecimal hourEmission(BigDecimal conc, String concUnit, BigDecimal volumeM3, String couUnit) {
        BigDecimal perM3 = lookup(GRAMS_PER_M3, concUnit);
        BigDecimal mass = lookup(GRAMS, couUnit);
        if (conc == null || volumeM3 == null || perM3 == null || mass == null) {
            return null;
        }
        return scale(conc.multiply(volumeM3, MC).multiply(perM3, MC).divide(mass, MC));
    }

    /** 浓度单位和排放量单位能不能换算。 */
    public static boolean supported(String concUnit, String couUnit) {
        return lookup(GRAMS_PER_M3, concUnit) != null && lookup(GRAMS, couUnit) != null;
    }

    /**
     * 一个小时的计算结果，日汇总的输入。
     *
     * @param conc     有效小时浓度（修正后），流量因子为小时平均流量
     * @param volume   小时排水 / 排气量 m³
     * @param emission 小时排放量（流量因子为小时排水 / 排气量）
     * @param status   这一小时的有效性
     */
    public record HourPoint(BigDecimal conc, BigDecimal volume, BigDecimal emission, Status status) {
    }

    /**
     * @param avg           日均值
     * @param emission      日排放量（流量因子为日排水 / 排气量）
     * @param volume        参与计算的小时水量 / 气量之和
     * @param hours         参与计算的小时数 n
     * @param fromValidData 用的是有效小时；false 表示当天没有有效小时，按 8.1.1 e）/ 8.2.1 d）用全部无效数据算的
     * @param method        D.7 加权 / MEAN 算术平均
     */
    public record DayResult(BigDecimal avg, BigDecimal emission, BigDecimal volume, int hours,
                            boolean fromValidData, String method) {
    }

    /**
     * 日汇总。停运 / 停排、流量为零（STOPPED）和缺数的小时不参与；有有效小时只用有效小时，
     * 一个有效小时都没有时用全部无效小时（结果标为不是有效数据算的）。
     *
     * @param weighted 日均值按水量加权（废水污染物，D.7）；否则算术平均
     * @return 没有可用的小时为空
     */
    public static DayResult day(List<HourPoint> hours, boolean weighted) {
        List<HourPoint> pick = hours.stream().filter(h -> h.status() != null && h.status().valid()).toList();
        boolean fromValid = !pick.isEmpty();
        if (!fromValid) {
            pick = hours.stream().filter(h -> h.status() == Status.INVALID).toList();
        }
        if (pick.isEmpty()) {
            return null;
        }
        BigDecimal emission = null;
        BigDecimal volume = null;
        BigDecimal weightedSum = BigDecimal.ZERO;
        BigDecimal weightSum = BigDecimal.ZERO;
        BigDecimal concSum = BigDecimal.ZERO;
        int concN = 0;
        for (HourPoint h : pick) {
            if (h.emission() != null) {
                emission = emission == null ? h.emission() : emission.add(h.emission());
            }
            if (h.volume() != null) {
                volume = volume == null ? h.volume() : volume.add(h.volume());
            }
            if (h.conc() != null) {
                concSum = concSum.add(h.conc());
                concN++;
                if (h.volume() != null) {
                    weightedSum = weightedSum.add(h.conc().multiply(h.volume(), MC));
                    weightSum = weightSum.add(h.volume());
                }
            }
        }
        BigDecimal avg;
        String method;
        if (weighted) {
            method = "D.7";
            avg = weightSum.signum() == 0 ? null : scale(weightedSum.divide(weightSum, MC));
        } else {
            method = "MEAN";
            avg = concN == 0 ? null : scale(concSum.divide(BigDecimal.valueOf(concN), MC));
        }
        return new DayResult(avg, emission == null ? null : scale(emission), volume == null ? null : scale(volume),
                pick.size(), fromValid, method);
    }

    static BigDecimal scale(BigDecimal v) {
        return v == null ? null : v.setScale(SCALE, RoundingMode.HALF_UP);
    }
}
