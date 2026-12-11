package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.integration.IntegrationError;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * 订阅的过滤条件：对标准报文里某个字段做比较，多个条件之间是「并且」。
 * <p>
 * 刻意不用脚本引擎：表达能力够用（某个因子的值大于、报警类型在某几个里、报警级别大于等于），
 * 没有注入风险，而且编译成 {@link Predicate} 后每条事件只是几次 Map 查找和比较。
 *
 * @param field 标准报文里的字段路径，用点分隔，如 {@code data.values.w01018.Avg}、{@code data.alarmType}、{@code device.siteId}
 * @param op    比较方式
 * @param value 比较值；IN / NOT_IN 为数组；EXISTS / NOT_EXISTS 不用填
 */
public record FilterCondition(@NotBlank String field, @NotNull Operator op, Object value) {

    public enum Operator {
        EQ, NE, GT, GE, LT, LE, IN, NOT_IN, CONTAINS, EXISTS, NOT_EXISTS
    }

    /** 编译成谓词；条件本身不合法（比如 GT 配了非数字）时抛 {@code BizException}，保存时就能发现。 */
    public Predicate<Map<String, Object>> compile() {
        if (field == null || field.isBlank() || op == null) {
            throw invalid(Messages.get("push.filter.missing"));
        }
        String[] path = PayloadPath.split(field);
        return switch (op) {
            case EXISTS -> m -> PayloadPath.get(m, path) != null;
            case NOT_EXISTS -> m -> PayloadPath.get(m, path) == null;
            case EQ -> {
                Object expected = requireValue();
                yield m -> same(PayloadPath.get(m, path), expected);
            }
            case NE -> {
                Object expected = requireValue();
                yield m -> !same(PayloadPath.get(m, path), expected);
            }
            case GT, GE, LT, LE -> {
                BigDecimal bound = number(requireValue());
                if (bound == null) {
                    throw invalid(Messages.get("push.filter.numberRequired", field, String.valueOf(op)));
                }
                yield m -> {
                    BigDecimal actual = number(PayloadPath.get(m, path));
                    if (actual == null) {
                        return false;
                    }
                    int c = actual.compareTo(bound);
                    return switch (op) {
                        case GT -> c > 0;
                        case GE -> c >= 0;
                        case LT -> c < 0;
                        default -> c <= 0;
                    };
                };
            }
            case IN, NOT_IN -> {
                if (!(value instanceof Collection<?> options) || options.isEmpty()) {
                    throw invalid(Messages.get("push.filter.arrayRequired", field, String.valueOf(op)));
                }
                List<?> list = List.copyOf(options);
                boolean negate = op == Operator.NOT_IN;
                yield m -> {
                    Object actual = PayloadPath.get(m, path);
                    boolean hit = list.stream().anyMatch(o -> same(actual, o));
                    return negate != hit;
                };
            }
            case CONTAINS -> {
                Object needle = requireValue();
                yield m -> switch (PayloadPath.get(m, path)) {
                    case null -> false;
                    case Collection<?> c -> c.stream().anyMatch(o -> same(o, needle));
                    case Object o -> String.valueOf(o).contains(String.valueOf(needle));
                };
            }
        };
    }

    private Object requireValue() {
        if (value == null) {
            throw invalid(Messages.get("push.filter.valueRequired", field));
        }
        return value;
    }

    /** 数字按数值比（1 和 1.0 相等），其他按字符串比，JSON 里写 "2" 和 2 效果一样。 */
    static boolean same(Object actual, Object expected) {
        if (actual == null || expected == null) {
            return actual == expected;
        }
        BigDecimal a = number(actual);
        BigDecimal b = number(expected);
        if (a != null && b != null) {
            return a.compareTo(b) == 0;
        }
        return Objects.equals(String.valueOf(actual), String.valueOf(expected));
    }

    static BigDecimal number(Object o) {
        return switch (o) {
            case null -> null;
            case BigDecimal d -> d;
            case Integer i -> BigDecimal.valueOf(i);
            case Long l -> BigDecimal.valueOf(l);
            case Number n -> Double.isFinite(n.doubleValue()) ? BigDecimal.valueOf(n.doubleValue()) : null;
            case String s -> {
                try {
                    yield s.isBlank() ? null : new BigDecimal(s.trim());
                } catch (NumberFormatException e) {
                    yield null;
                }
            }
            default -> null;
        };
    }

    private static BizException invalid(String message) {
        return new BizException(IntegrationError.INVALID_CONFIG, message);
    }
}
