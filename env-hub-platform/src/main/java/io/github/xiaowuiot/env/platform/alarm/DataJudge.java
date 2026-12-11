package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.platform.data.store.StatRow;
import io.github.xiaowuiot.env.platform.validity.FlagRules;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Map;

/**
 * 数据类规则（超标、标记异常、恒值、突变）的判断，纯逻辑、可单测。
 * <p>
 * 每条规则 × 数采仪 × 因子一份 {@link Series}，记连续次数和上一个值；同一数采仪的数据在同一个线程里按顺序到达
 * （总线按 MN 分区），所以不用加锁。
 */
final class DataJudge {

    private DataJudge() {
    }

    /** 判断结果。 */
    enum Outcome {
        /** 触发（新产生或累计） */
        HIT,
        /** 回到正常 */
        NORMAL,
        /** 不判断（停运、维护等标记的数据，没值），不改变状态 */
        SKIP
    }

    /**
     * @param value 触发时的值（原样或标记）
     * @param limit 限值说明
     */
    record Result(Outcome outcome, String value, String limit) {
        static final Result SKIP = new Result(Outcome.SKIP, null, null);
        static final Result NORMAL = new Result(Outcome.NORMAL, null, null);

        static Result hit(String value, String limit) {
            return new Result(Outcome.HIT, value, limit);
        }
    }

    /** 一条规则 × 数采仪 × 因子的判断记忆。 */
    static final class Series {
        int run;
        BigDecimal last;
    }

    /** 站点因子的限值配置。 */
    record Limit(BigDecimal upper, BigDecimal lower, boolean zs, int consecutive) {
    }

    /**
     * 停运、维护、校准类（按版本）和故障（D）标记的数据不进报警判断。
     */
    static boolean excluded(String flag, String version) {
        return "D".equals(flag) || FlagRules.of(flag, version) == FlagRules.Status.STOPPED;
    }

    /** 周期对应的值字段：实时 Rtd，分钟 / 小时 Avg；折算加 Zs 前缀。 */
    static String field(String period, boolean zs) {
        String f = "RTD".equals(period) ? "Rtd" : "Avg";
        return zs ? "Zs" + f : f;
    }

    static Result overLimit(Series s, Map<String, String> fields, String period, String version, Limit limit,
                            String direction, int consecutive) {
        String flag = fields.get("Flag");
        if (excluded(flag, version) || limit == null) {
            return Result.SKIP;
        }
        boolean checkUpper = !"LOWER".equals(direction) && limit.upper() != null;
        boolean checkLower = !"UPPER".equals(direction) && limit.lower() != null;
        if (!checkUpper && !checkLower) {
            return Result.SKIP;
        }
        String raw = fields.get(field(period, limit.zs()));
        BigDecimal v = StatRow.number(raw);
        if (v == null) {
            return Result.SKIP;
        }
        BigDecimal crossed = checkUpper && v.compareTo(limit.upper()) > 0 ? limit.upper()
                : checkLower && v.compareTo(limit.lower()) < 0 ? limit.lower() : null;
        if (crossed == null) {
            s.run = 0;
            return Result.NORMAL;
        }
        s.run++;
        int need = consecutive > 0 ? consecutive : Math.max(1, limit.consecutive());
        return s.run >= need ? Result.hit(raw.trim(), crossed.stripTrailingZeros().toPlainString()) : Result.SKIP;
    }

    static Result flagAbnormal(Series s, Map<String, String> fields, String version, int count) {
        String flag = fields.get("Flag");
        if (flag == null || flag.isBlank() || "N".equals(flag)) {
            s.run = 0;
            return Result.NORMAL;
        }
        if (FlagRules.of(flag, version) == FlagRules.Status.STOPPED) {
            // 停运、维护、校准是正常的运行安排，不算异常，也不打断计数
            return Result.SKIP;
        }
        s.run++;
        return s.run >= count ? Result.hit(flag, String.valueOf(count)) : Result.SKIP;
    }

    static Result constant(Series s, Map<String, String> fields, String period, String version, int count,
                           boolean ignoreZero) {
        if (excluded(fields.get("Flag"), version)) {
            return Result.SKIP;
        }
        String raw = fields.get(field(period, false));
        BigDecimal v = StatRow.number(raw);
        if (v == null) {
            return Result.SKIP;
        }
        if (ignoreZero && v.signum() == 0) {
            // 0 不参与：很多因子停排、夜间本来就是 0
            s.last = null;
            s.run = 0;
            return Result.NORMAL;
        }
        if (s.last != null && s.last.compareTo(v) == 0) {
            s.run++;
        } else {
            s.last = v;
            s.run = 1;
        }
        if (s.run >= count) {
            return Result.hit(raw.trim(), String.valueOf(count));
        }
        return s.run == 1 ? Result.NORMAL : Result.SKIP;
    }

    static Result jump(Series s, Map<String, String> fields, String period, String version, BigDecimal percent,
                       BigDecimal minBase) {
        if (excluded(fields.get("Flag"), version)) {
            return Result.SKIP;
        }
        String raw = fields.get(field(period, false));
        BigDecimal v = StatRow.number(raw);
        if (v == null) {
            return Result.SKIP;
        }
        BigDecimal prev = s.last;
        s.last = v;
        if (prev == null || prev.signum() == 0 || prev.abs().compareTo(minBase) < 0) {
            return Result.SKIP;
        }
        BigDecimal change = v.subtract(prev).abs().multiply(BigDecimal.valueOf(100))
                .divide(prev.abs(), MathContext.DECIMAL64);
        if (change.compareTo(percent) > 0) {
            return Result.hit(raw.trim(), percent.stripTrailingZeros().toPlainString() + "%");
        }
        return Result.NORMAL;
    }
}
