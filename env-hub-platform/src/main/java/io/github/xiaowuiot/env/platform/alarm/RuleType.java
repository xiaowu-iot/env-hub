package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.i18n.Messages;

import java.math.BigDecimal;
import java.util.List;

/**
 * 报警规则的类型和每种类型的参数定义。前端按 {@link #view()} 渲染参数表单（同命令目录的思路），
 * 后端按同一份定义校验和补默认值（{@link RuleParams#normalize}）。报警类型编码和规则类型相同。
 */
public enum RuleType {

    /** 超标：按站点因子配置的限值（实测 / 折算、上限 / 下限），连续 N 次超限才报 */
    OVER_LIMIT(List.of(
            ParamDef.period(),
            ParamDef.select("direction", "BOTH", "BOTH", "UPPER", "LOWER"),
            ParamDef.integer("consecutive", 0, 1000, 0),
            ParamDef.autoClose(false))),
    /** 离线：超过 N 分钟没上线（或没数据） */
    OFFLINE(List.of(
            ParamDef.integer("minutes", 1, 10080, 30),
            ParamDef.select("basis", "CONNECTION", "CONNECTION", "DATA"),
            ParamDef.autoClose(false))),
    /** 数据标记异常：非 N 标记连续 N 次（停运、维护、校准类标记不算） */
    FLAG_ABNORMAL(List.of(
            ParamDef.period(),
            ParamDef.integer("count", 1, 1000, 3),
            ParamDef.autoClose(false))),
    /** 恒值：同一因子连续 N 个值不变 */
    CONSTANT(List.of(
            ParamDef.period(),
            ParamDef.integer("count", 3, 1000, 10),
            ParamDef.bool("ignoreZero", true),
            ParamDef.autoClose(false))),
    /** 突变：相邻两个值变化超过 X% */
    JUMP(List.of(
            ParamDef.period(),
            ParamDef.number("percent", BigDecimal.ONE, new BigDecimal("100000"), new BigDecimal("100")),
            ParamDef.number("minBase", BigDecimal.ZERO, new BigDecimal("1000000000"), BigDecimal.ZERO),
            ParamDef.autoClose(false))),
    /** 密钥将到期：N 天内到期 */
    KEY_EXPIRING(List.of(
            ParamDef.integer("days", 1, 90, 7),
            ParamDef.autoClose(true))),
    /** 转发链路中断：断开超过 N 分钟 */
    FORWARD_DOWN(List.of(
            ParamDef.integer("minutes", 1, 1440, 10),
            ParamDef.autoClose(false))),
    /** 缺数：最近若干小时里完整性判为缺数的小时达到 N 个 */
    MISSING(List.of(
            ParamDef.integer("hours", 1, 48, 1),
            ParamDef.integer("windowHours", 1, 48, 24),
            ParamDef.autoClose(false)));

    /** 参数控件类型。 */
    public enum ParamType {
        /** 数字 */
        NUMBER,
        /** 下拉单选 */
        SELECT,
        /** 开关 */
        BOOL,
        /** 数据周期（单选）：RTD 实时 / MINUTE 分钟 / HOUR 小时 */
        PERIOD
    }

    /** 数据类规则判断的数据周期。 */
    public static final List<String> PERIODS = ParamDef.PERIODS;

    private final List<ParamDef> params;

    RuleType(List<ParamDef> params) {
        this.params = params;
    }

    public List<ParamDef> params() {
        return params;
    }

    /** 当前语言的类型名称（报警类型名称也用它）。 */
    public String label() {
        return Messages.getOrDefault("platform.alarm.type." + name(), name());
    }

    /** 按数据判断（实时、分钟、小时数据进来时判）的类型。 */
    public boolean dataDriven() {
        return this == OVER_LIMIT || this == FLAG_ABNORMAL || this == CONSTANT || this == JUMP;
    }

    public static RuleType of(String code) {
        if (code == null) {
            return null;
        }
        for (RuleType t : values()) {
            if (t.name().equalsIgnoreCase(code.trim())) {
                return t;
            }
        }
        return null;
    }

    /**
     * 一个参数的定义。
     *
     * @param integer 只能是整数（NUMBER 类型）
     */
    public record ParamDef(String key, ParamType type, BigDecimal min, BigDecimal max, List<String> options,
                           Object defaultValue, boolean integer) {

        /** 放在这里而不是外层枚举：枚举常量初始化时外层的静态字段还没赋值 */
        static final List<String> PERIODS = List.of("RTD", "MINUTE", "HOUR");

        static ParamDef integer(String key, int min, int max, int defaultValue) {
            return new ParamDef(key, ParamType.NUMBER, BigDecimal.valueOf(min), BigDecimal.valueOf(max), List.of(),
                    defaultValue, true);
        }

        static ParamDef number(String key, BigDecimal min, BigDecimal max, BigDecimal defaultValue) {
            return new ParamDef(key, ParamType.NUMBER, min, max, List.of(), defaultValue, false);
        }

        static ParamDef select(String key, String defaultValue, String... options) {
            return new ParamDef(key, ParamType.SELECT, null, null, List.of(options), defaultValue, false);
        }

        static ParamDef bool(String key, boolean defaultValue) {
            return new ParamDef(key, ParamType.BOOL, null, null, List.of(), defaultValue, false);
        }

        static ParamDef period() {
            return new ParamDef("period", ParamType.PERIOD, null, null, PERIODS, "RTD", false);
        }

        static ParamDef autoClose(boolean defaultValue) {
            return bool("autoClose", defaultValue);
        }

        String label() {
            return Messages.getOrDefault("platform.alarmRule.param." + key, key);
        }
    }

    // ---------------- 给前端的定义 ----------------

    /** 下拉选项。 */
    public record OptionView(String value, String label) {
    }

    /**
     * @param type         NUMBER / SELECT / BOOL / PERIOD
     * @param min          NUMBER 的下限，其他类型为空
     * @param max          NUMBER 的上限
     * @param options      SELECT / PERIOD 的选项
     * @param defaultValue 默认值
     * @param hint         说明，没有为空
     */
    public record ParamView(String key, String label, ParamType type, BigDecimal min, BigDecimal max,
                            List<OptionView> options, Object defaultValue, String hint) {
    }

    public record TypeView(String type, String name, String description, List<ParamView> params) {
    }

    public TypeView view() {
        List<ParamView> ps = params.stream().map(p -> new ParamView(p.key(), p.label(), p.type(), p.min(), p.max(),
                p.options().stream().map(o -> new OptionView(o, optionLabel(p, o))).toList(), p.defaultValue(),
                hint(p))).toList();
        return new TypeView(name(), label(), Messages.getOrDefault("platform.alarmRule.desc." + name(), ""), ps);
    }

    private static String optionLabel(ParamDef p, String option) {
        String group = p.type() == ParamType.PERIOD ? "period" : p.key();
        return Messages.getOrDefault("platform.alarmRule.option." + group + "." + option, option);
    }

    private String hint(ParamDef p) {
        String specific = Messages.getOrDefault("platform.alarmRule.hint." + name() + "." + p.key(), "");
        if (!specific.isEmpty()) {
            return specific;
        }
        String common = Messages.getOrDefault("platform.alarmRule.hint." + p.key(), "");
        return common.isEmpty() ? null : common;
    }

    public static List<TypeView> views() {
        return java.util.Arrays.stream(values()).map(RuleType::view).toList();
    }
}
