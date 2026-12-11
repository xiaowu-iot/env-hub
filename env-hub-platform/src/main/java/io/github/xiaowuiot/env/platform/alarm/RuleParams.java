package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.platform.alarm.RuleType.ParamDef;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 规则参数：按 {@link RuleType} 的定义校验、补默认值，之后按类型取值。不可变。
 */
public final class RuleParams {

    private final Map<String, Object> values;

    private RuleParams(Map<String, Object> values) {
        this.values = Collections.unmodifiableMap(values);
    }

    /**
     * 校验并补全：不认识的参数、类型不对、超出范围、不在选项里的报 400；没给的用默认值。
     *
     * @param input 前端传来的（或库里存的）参数，可以为空
     */
    public static RuleParams normalize(RuleType type, Map<String, ?> input) {
        Map<String, ?> in = input == null ? Map.of() : input;
        for (String key : in.keySet()) {
            if (type.params().stream().noneMatch(p -> p.key().equals(key))) {
                throw BizException.i18n(CommonError.BAD_REQUEST, "platform.alarmRule.unknownParam", key);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (ParamDef p : type.params()) {
            Object v = in.get(p.key());
            out.put(p.key(), v == null ? p.defaultValue() : convert(p, v));
        }
        return new RuleParams(out);
    }

    /** 库里存的参数：读不出来（被手工改坏）时按默认值，不让一条坏规则拖垮整个规则簿。 */
    static RuleParams lenient(RuleType type, Map<String, ?> stored) {
        try {
            return normalize(type, stored);
        } catch (RuntimeException e) {
            return normalize(type, Map.of());
        }
    }

    private static Object convert(ParamDef p, Object v) {
        return switch (p.type()) {
            case NUMBER -> {
                BigDecimal n = number(v);
                if (n == null) {
                    throw bad("platform.alarmRule.paramNumber", p);
                }
                if (p.integer() && n.stripTrailingZeros().scale() > 0) {
                    throw bad("platform.alarmRule.paramInteger", p);
                }
                if (p.min() != null && n.compareTo(p.min()) < 0 || p.max() != null && n.compareTo(p.max()) > 0) {
                    throw BizException.i18n(CommonError.BAD_REQUEST, "platform.alarmRule.paramRange", p.label(),
                            p.min().toPlainString(), p.max().toPlainString());
                }
                yield p.integer() ? (Object) n.intValueExact() : n.stripTrailingZeros();
            }
            case BOOL -> {
                if (v instanceof Boolean b) {
                    yield b;
                }
                String s = String.valueOf(v).trim();
                if ("true".equalsIgnoreCase(s) || "false".equalsIgnoreCase(s)) {
                    yield Boolean.parseBoolean(s);
                }
                throw bad("platform.alarmRule.paramBool", p);
            }
            case SELECT, PERIOD -> {
                String s = String.valueOf(v).trim().toUpperCase(Locale.ROOT);
                if (!p.options().contains(s)) {
                    throw bad("platform.alarmRule.paramOption", p);
                }
                yield s;
            }
        };
    }

    private static BigDecimal number(Object v) {
        if (v instanceof BigDecimal b) {
            return b;
        }
        if (v instanceof Number || v instanceof String) {
            try {
                return new BigDecimal(String.valueOf(v).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static BizException bad(String key, ParamDef p) {
        return BizException.i18n(CommonError.BAD_REQUEST, key, p.label());
    }

    public Map<String, Object> asMap() {
        return values;
    }

    public int integer(String key) {
        return ((Number) values.get(key)).intValue();
    }

    public BigDecimal decimal(String key) {
        Object v = values.get(key);
        return v instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(v));
    }

    public boolean bool(String key) {
        return Boolean.TRUE.equals(values.get(key));
    }

    public String text(String key) {
        Object v = values.get(key);
        return v == null ? null : v.toString();
    }

    public boolean autoClose() {
        return bool("autoClose");
    }

    @Override
    public String toString() {
        return values.toString();
    }
}
