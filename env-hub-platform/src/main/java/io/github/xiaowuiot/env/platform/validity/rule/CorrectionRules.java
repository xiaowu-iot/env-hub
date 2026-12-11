package io.github.xiaowuiot.env.platform.validity.rule;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;

/**
 * 负值、零值、超量程的修正（HJ 212—2025 8.1.1 b）、8.2.1 b）），由上位机做，原值保留。
 * <ul>
 *   <li>废气：因零点漂移导致的负值、零值，满足控制限（大于表 14 的控制限）时修正为表 14 的修正值；
 *   超出工作量程上限时以工作量程上限值作为有效数据（量程取监测设备台账的量程上限）。</li>
 *   <li>废水：零值、零点漂移限值内的负值、低于检出限的值，按 HJ 356 等规定修正。212 没有给出具体数值，
 *   这里不内置，由部署时按当地执行的规范配置（{@link Rule}）。</li>
 * </ul>
 * 取舍：
 * <ul>
 *   <li>负值超出控制限（如二氧化硫 -40 mg/m³）不是正常的零点漂移，原文没说怎么处理。这里判为无效，
 *   不拿它参与统计，原因写 BEYOND_CONTROL_LIMIT，由运维结合设备状态核查。</li>
 *   <li>表 14 的表注「未列明项目以相关技术规范规定检出限的一半修正」：检出限因仪器而异，平台不知道，
 *   没配置规则的项目不修正（值照原样参与判定）。</li>
 *   <li>8.2.1 没有超量程的修正规定，废水的超量程不修正。</li>
 * </ul>
 */
public final class CorrectionRules {

    /**
     * 一条修正规则：值落在（controlLimit, 0] 内、或低于检出限时，修正为 correctedValue。
     *
     * @param controlLimit   控制限（不含），为空表示不限
     * @param detectionLimit 检出限，低于它也修正；为空只修正负值、零值
     * @param correctedValue 修正值；为空时取检出限的一半
     */
    public record Rule(BigDecimal controlLimit, BigDecimal detectionLimit, BigDecimal correctedValue) {

        BigDecimal target() {
            if (correctedValue != null) {
                return correctedValue;
            }
            return detectionLimit == null ? null : detectionLimit.divide(BigDecimal.valueOf(2), 6,
                    RoundingMode.HALF_UP).stripTrailingZeros();
        }
    }

    /** 表 14 部分主要污染物修正规则（标干浓度，单位同附录 B 的缺省计量单位）。 */
    public static final Map<String, Rule> TABLE_14 = Map.of(
            "a21026", rule("-15", "0.5"),     // 二氧化硫
            "a21003", rule("-15", "0.5"),     // 一氧化氮
            "a21004", rule("-15", "1"),       // 二氧化氮
            "a05001", rule("-1.25", "0.015"), // 二氧化碳（%）
            "a21005", rule("-15", "0.5"),     // 一氧化碳
            "a21001", rule("-1.25", "0.5"),   // 氨（氨气）
            "a21024", rule("-15", "0.5"),     // 氯化氢
            "a34013", rule("-1.5", "0.5"),    // 颗粒物
            "a24088", rule("-10", "0.035")    // 非甲烷总烃
    );

    private static Rule rule(String control, String corrected) {
        return new Rule(new BigDecimal(control), null, new BigDecimal(corrected));
    }

    public enum Outcome {
        /** 不用修正 */
        NONE,
        /** 修正了 */
        CORRECTED,
        /** 负值超出控制限，不能按零点漂移修正，判无效 */
        INVALID
    }

    /**
     * @param value  修正后的值（NONE / INVALID 时为原值）
     * @param reason ZERO_DRIFT 负值零值修正 / BELOW_DETECTION 低于检出限修正 / OVER_RANGE 超量程修正 /
     *               BEYOND_CONTROL_LIMIT 超出控制限；NONE 时为空
     */
    public record Result(Outcome outcome, BigDecimal value, String reason) {

        static Result none(BigDecimal v) {
            return new Result(Outcome.NONE, v, null);
        }
    }

    private final Map<String, Rule> gas;
    private final Map<String, Rule> water;

    /**
     * @param gasExtra 废气补充规则（表 14 没列的项目，或覆盖表 14）
     * @param water    废水规则
     */
    public CorrectionRules(Map<String, Rule> gasExtra, Map<String, Rule> water) {
        Map<String, Rule> g = new HashMap<>(TABLE_14);
        g.putAll(gasExtra);
        this.gas = Map.copyOf(g);
        this.water = Map.copyOf(water);
    }

    /** 只有表 14。 */
    public static CorrectionRules standard() {
        return new CorrectionRules(Map.of(), Map.of());
    }

    public Rule rule(SourceKind kind, String code) {
        return switch (kind) {
            case GAS -> gas.get(code);
            case WATER -> water.get(code);
            case OTHER -> null;
        };
    }

    /**
     * 修正一个值。
     *
     * @param rangeUpper 工作量程上限（监测设备台账），不知道为空
     */
    public Result apply(SourceKind kind, String code, BigDecimal value, BigDecimal rangeUpper) {
        if (value == null || kind == SourceKind.OTHER) {
            return Result.none(value);
        }
        if (kind == SourceKind.GAS && rangeUpper != null && value.compareTo(rangeUpper) > 0) {
            return new Result(Outcome.CORRECTED, rangeUpper, "OVER_RANGE");
        }
        Rule r = rule(kind, code);
        if (r == null) {
            return Result.none(value);
        }
        boolean nonPositive = value.signum() <= 0;
        boolean belowDetection = r.detectionLimit() != null && value.compareTo(r.detectionLimit()) < 0;
        if (!nonPositive && !belowDetection) {
            return Result.none(value);
        }
        if (r.controlLimit() != null && value.compareTo(r.controlLimit()) <= 0) {
            return new Result(Outcome.INVALID, value, "BEYOND_CONTROL_LIMIT");
        }
        BigDecimal target = r.target();
        if (target == null) {
            return Result.none(value);
        }
        return new Result(Outcome.CORRECTED, target, nonPositive ? "ZERO_DRIFT" : "BELOW_DETECTION");
    }
}
