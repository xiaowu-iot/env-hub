package io.github.xiaowuiot.env.platform.validity.rule;

import io.github.xiaowuiot.env.platform.validity.FlagRules.Status;

import java.math.BigDecimal;
import java.util.List;

/**
 * 关键生产工况参数数据组（附录 G.1 c）、G.4）：整小时内上传的所有数据，有效数据占应报数据总量 90% 以上（含 90%）
 * 时有效；数据组中任一数据不符合逻辑时整组无效。
 * <p>
 * 现在用于 2111 炉膛温度 5 min 均值（G.4 a），一小时应报 12 个，至少 11 个有效（10.8 向上取整）。
 * <p>
 * 取舍：G.4 c）的例子「炉膛温度出现 9 999℃ 或缺失」里的「缺失」理解为收到的记录里没有值；
 * 整条记录没收到按 90% 的比例算（否则 G.4 a）允许的 10% 缺报就没有意义了）。温度出现负值也按不符合逻辑处理。
 */
public final class ProcessJudge {

    /** 不符合逻辑的值：9 999 及以上（缺省数据类型的最大值，表示算不出或仪表故障） */
    static final BigDecimal ILLOGICAL = new BigDecimal("9999");

    /** 一个 5 分钟均值和它的标记。 */
    public record Sample(BigDecimal value, String flag) {
    }

    private ProcessJudge() {
    }

    /**
     * @param expected 应报数量（5 min 均值一小时 12 个）
     */
    public static HourJudge.Result judge(String code, List<Sample> samples, int expected) {
        if (samples.isEmpty()) {
            return HourJudge.Result.of(code, Status.MISSING, List.of("NO_DATA"), null, null, null);
        }
        if (samples.stream().allMatch(s -> FlagKind.of(s.flag()) == FlagKind.STOPPED)) {
            return HourJudge.Result.of(code, Status.STOPPED, List.of("FLAG:F"), null, null, "F");
        }
        int valid = 0;
        for (Sample s : samples) {
            if (s.value() == null || s.value().compareTo(ILLOGICAL) >= 0 || s.value().signum() < 0) {
                return HourJudge.Result.of(code, Status.INVALID, List.of("ILLOGICAL"), s.value(), null, s.flag());
            }
            if (FlagKind.of(s.flag()).dataValid()) {
                valid++;
            }
        }
        // 有效数 / 应报数 ≥ 90%
        if (valid * 10 >= expected * 9) {
            return HourJudge.Result.of(code, Status.VALID, List.of("PROCESS:" + valid + "/" + expected), null, null,
                    null);
        }
        return HourJudge.Result.of(code, Status.INVALID, List.of("PROCESS_LT_90:" + valid + "/" + expected), null,
                null, null);
    }
}
