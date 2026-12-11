package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.integration.IntegrationError;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * 推送报文模板：让推出去的报文直接符合接收方已有的格式，接收方不用再写一层转换。两部分都可选：
 * <ul>
 *   <li>{@link Format 报文格式}：小数位数、时间格式、字段命名风格。作用于整条报文。</li>
 *   <li>{@link FieldMapping 字段映射}：从标准报文里挑字段、改名、调整层级，加固定值字段，单个字段可以单独定小数位。
 *       不配置时输出整条标准报文。</li>
 * </ul>
 * 例：{@code fields: [{source: "device.mn", target: "mn"}, {source: "data.values.w01018.Avg", target: "cod"},
 * {target: "platform", value: "eh"}]} 得到 {@code {"id": "...", "mn": "...", "cod": "25.6", "platform": "eh"}}。
 * 监测值在标准报文里是报文原样的字符串（不丢精度），小数位设置只对数字字段生效。
 * <p>
 * 不管模板怎么写，输出里一定有 {@code id}（接收方靠它幂等）；如果字段映射没有输出 id，自动放在第一个。
 * 过滤条件始终按标准报文判断，和模板无关。
 *
 * @param fields 字段映射，按顺序输出；空表示输出整条标准报文
 * @param format 报文格式，空表示和标准报文一致
 */
public record PushTemplate(@Size(max = 200) List<@Valid FieldMapping> fields, @Valid Format format) {

    /**
     * @param source 标准报文里的字段路径；和 value 二选一
     * @param target 输出字段路径，点表示嵌套；空表示沿用源路径的最后一段
     * @param value  固定值（文字、数字、布尔），用于接收方要求的平台编码、版本号等；配置了 source 时忽略
     * @param scale  这个字段保留几位小数，覆盖报文格式里的设置；只对数字生效
     */
    public record FieldMapping(String source, String target, Object value, @Min(0) @Max(8) Integer scale) {

        public FieldMapping(String source, String target) {
            this(source, target, null, null);
        }

        boolean isConstant() {
            return (source == null || source.isBlank()) && value != null;
        }
    }

    /**
     * 报文格式。每一项为空都表示和标准报文一致。
     *
     * @param numberScale 小数保留几位，整数不受影响
     * @param timeFormat  时间字段的格式
     * @param timeZone    格式化时间用的时区，如 {@code Asia/Shanghai}；空表示平台的业务时区
     * @param naming      字段命名风格；只作用于标准报文自带的字段名，字段映射里自己写的名字不改
     */
    public record Format(@Min(0) @Max(6) Integer numberScale, TimeFormat timeFormat, @Size(max = 64) String timeZone,
                         Naming naming) {

        public static final Format STANDARD = new Format(null, null, null, null);

        public Format {
            timeFormat = timeFormat == null ? TimeFormat.ISO_UTC : timeFormat;
            timeZone = timeZone == null || timeZone.isBlank() ? null : timeZone.trim();
            naming = naming == null ? Naming.CAMEL : naming;
        }

        boolean isStandard() {
            return numberScale == null && timeFormat == TimeFormat.ISO_UTC && naming == Naming.CAMEL;
        }
    }

    /** 时间格式。 */
    public enum TimeFormat {
        /** ISO 8601 UTC：{@code 2026-12-05T02:30:00Z}（标准报文的格式） */
        ISO_UTC,
        /** ISO 8601 带时区偏移：{@code 2026-12-05T10:30:00+08:00} */
        ISO_OFFSET,
        /** {@code 2026-12-05 10:30:00}，按时区换算 */
        DATETIME,
        /** 毫秒时间戳，数字 */
        EPOCH_MILLIS,
        /** 秒时间戳，数字 */
        EPOCH_SECONDS
    }

    /** 字段命名风格。 */
    public enum Naming {
        /** 小驼峰 {@code siteName}（标准报文的风格） */
        CAMEL,
        /** 下划线 {@code site_name} */
        SNAKE,
        /** 大驼峰 {@code SiteName} */
        PASCAL
    }

    private static final DateTimeFormatter DATETIME_PATTERN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public PushTemplate {
        fields = fields == null ? List.of() : List.copyOf(fields);
        format = format == null ? Format.STANDARD : format;
    }

    /** 只有字段映射的写法。 */
    public PushTemplate(List<FieldMapping> fields) {
        this(fields, null);
    }

    public boolean isStandard() {
        return fields.isEmpty() && format.isStandard();
    }

    /** 时间按 UTC 格式化，用于只校验配置、不真正推送的场合。 */
    public UnaryOperator<Map<String, Object>> compile() {
        return compile(ZoneOffset.UTC);
    }

    /**
     * 编译成渲染函数：配置错误（时区写错、字段映射缺源字段）在这里报出来。渲染时不修改传入的标准报文
     * （同一条标准报文要给多个订阅用），总是返回新的 Map。
     *
     * @param businessZone 平台业务时区，模板没写时区时用它格式化时间
     */
    public UnaryOperator<Map<String, Object>> compile(ZoneId businessZone) {
        if (isStandard()) {
            return UnaryOperator.identity();
        }
        Formatter formatter = new Formatter(format, zone(businessZone));
        if (fields.isEmpty()) {
            return standard -> formatter.apply(standard, true);
        }
        record Step(String[] from, String[] to, Object constant, Integer scale) {
        }
        List<Step> steps = new ArrayList<>(fields.size());
        for (FieldMapping f : fields) {
            if (f == null) {
                continue;
            }
            if (f.isConstant()) {
                if (f.target() == null || f.target().isBlank()) {
                    throw BizException.i18n(IntegrationError.INVALID_CONFIG, "push.template.constantNeedsTarget");
                }
                checkConstant(f.value());
                steps.add(new Step(null, PayloadPath.split(f.target()), f.value(), f.scale()));
                continue;
            }
            if (f.source() == null || f.source().isBlank()) {
                throw BizException.i18n(IntegrationError.INVALID_CONFIG, "push.template.mappingNeedsSource");
            }
            String[] from = PayloadPath.split(f.source());
            String[] to = f.target() == null || f.target().isBlank()
                    ? new String[]{from[from.length - 1]} : PayloadPath.split(f.target());
            steps.add(new Step(from, to, null, f.scale()));
        }
        boolean mapsId = steps.stream().anyMatch(s -> s.to.length == 1 && s.to[0].equals("id"));
        return standard -> {
            // 先整体格式化（精度、时间），再挑字段；输出字段名用用户写的，不套命名风格
            Map<String, Object> formatted = formatter.apply(standard, false);
            Map<String, Object> out = new LinkedHashMap<>();
            if (!mapsId) {
                out.put("id", formatted.get("id"));
            }
            for (Step s : steps) {
                Object v = s.constant != null ? s.constant : PayloadPath.get(formatted, s.from);
                if (v != null) {
                    PayloadPath.put(out, s.to, s.scale == null ? v : Formatter.roundAny(v, s.scale));
                }
            }
            return out;
        };
    }

    private ZoneId zone(ZoneId businessZone) {
        if (format.timeZone() == null) {
            return businessZone;
        }
        try {
            return ZoneId.of(format.timeZone());
        } catch (DateTimeException e) {
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "push.template.badTimeZone", format.timeZone());
        }
    }

    private static void checkConstant(Object value) {
        if (!(value instanceof String || value instanceof Number || value instanceof Boolean)) {
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "push.template.constantType");
        }
    }

    /**
     * 对整条报文做格式化的深拷贝。时间按「字段名以 At / Time 结尾、值是 ISO 时间」识别，标准报文的时间都满足。
     * 因子编码（{@code values} 下的 w01018 之类）不是字段名，不套命名风格。
     */
    private record Formatter(Format format, ZoneId zone) {

        Map<String, Object> apply(Map<String, Object> map, boolean rename) {
            return apply(map, rename, true);
        }

        @SuppressWarnings("unchecked")
        private Map<String, Object> apply(Map<String, Object> map, boolean rename, boolean renameKeys) {
            Map<String, Object> out = LinkedHashMap.newLinkedHashMap(map.size());
            for (Map.Entry<String, Object> e : map.entrySet()) {
                String key = e.getKey();
                // values 下一层是因子编码，再下一层是报文字段名（Rtd、Avg、Flag），都原样保留
                boolean childRename = renameKeys && !key.equals("values") && !key.equals("hardware");
                Object value = e.getValue() instanceof Map<?, ?> m
                        ? apply((Map<String, Object>) m, rename, childRename)
                        : value(key, e.getValue());
                out.put(rename && renameKeys ? rename(key) : key, value);
            }
            return out;
        }

        private Object value(String key, Object value) {
            return switch (value) {
                case null -> null;
                case List<?> list -> list.stream().map(v -> value(key, v)).toList();
                case Double d -> number(d);
                case Float f -> number(f.doubleValue());
                case BigDecimal b -> format.numberScale() == null ? b : roundDecimal(b, format.numberScale());
                case String s when isTimeKey(key) -> time(s);
                default -> value;
            };
        }

        private Object number(double v) {
            return format.numberScale() == null || !Double.isFinite(v) ? v : roundDouble(v, format.numberScale());
        }

        private Object time(String text) {
            if (format.timeFormat() == TimeFormat.ISO_UTC) {
                return text;
            }
            Instant t;
            try {
                t = Instant.parse(text);
            } catch (DateTimeParseException e) {
                return text;
            }
            return switch (format.timeFormat()) {
                case ISO_UTC -> text;
                case ISO_OFFSET -> t.atZone(zone).toOffsetDateTime().toString();
                case DATETIME -> DATETIME_PATTERN.format(t.atZone(zone));
                case EPOCH_MILLIS -> t.toEpochMilli();
                case EPOCH_SECONDS -> t.getEpochSecond();
            };
        }

        private String rename(String key) {
            return switch (format.naming()) {
                case CAMEL -> key;
                case SNAKE -> snake(key);
                case PASCAL -> key.isEmpty() ? key : Character.toUpperCase(key.charAt(0)) + key.substring(1);
            };
        }

        private static boolean isTimeKey(String key) {
            return key.endsWith("At") || key.endsWith("Time");
        }

        private static String snake(String key) {
            StringBuilder sb = new StringBuilder(key.length() + 4);
            for (int i = 0; i < key.length(); i++) {
                char c = key.charAt(i);
                if (Character.isUpperCase(c)) {
                    if (i > 0 && !Character.isUpperCase(key.charAt(i - 1))) {
                        sb.append('_');
                    }
                    sb.append(Character.toLowerCase(c));
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        /** 数字四舍五入到 scale 位，0 位时输出整数；能解析成数字的字符串（监测值）也按数字处理；其他原样返回。 */
        static Object roundAny(Object v, int scale) {
            return switch (v) {
                case Double d when Double.isFinite(d) -> roundDouble(d, scale);
                case Float f when Float.isFinite(f) -> roundDouble(f.doubleValue(), scale);
                case BigDecimal b -> roundDecimal(b, scale);
                case String s -> {
                    try {
                        yield roundDecimal(new BigDecimal(s.trim()), scale);
                    } catch (NumberFormatException e) {
                        yield s;
                    }
                }
                default -> v;
            };
        }

        private static Object roundDouble(double v, int scale) {
            return roundDecimal(BigDecimal.valueOf(v), scale);
        }

        private static Object roundDecimal(BigDecimal v, int scale) {
            BigDecimal r = v.setScale(scale, RoundingMode.HALF_UP);
            return scale == 0 ? (Object) r.longValue() : (Object) r.doubleValue();
        }
    }
}
