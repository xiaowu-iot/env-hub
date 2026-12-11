package io.github.xiaowuiot.env.platform.data.store;

import io.github.xiaowuiot.env.platform.data.DataFlags;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 统计数据（分钟 / 小时 / 日）的一行：一个因子一个时段。
 *
 * @param values  Min、Avg、Max、Cou、ZsMin、ZsAvg、ZsMax 七个数，没报的为 null
 * @param ext     其余字段和解析不成数字的原值（JSON），没有为 null
 * @param source  UPLOAD 主动上传 / FETCH 补采回包
 */
public record StatRow(DataTables.Kind period, long dauId, Long siteId, String factorCode, Instant dataTime,
                      BigDecimal[] values, String ext, String flag, String eflag, boolean refill, String source,
                      Long commandId, Instant receivedAt) {

    /** 数值字段在 {@link #values} 里的顺序。 */
    public static final List<String> FIELDS = List.of("Min", "Avg", "Max", "Cou", "ZsMin", "ZsAvg", "ZsMax");
    /** 对应的列名。 */
    public static final List<String> COLUMNS = List.of("v_min", "v_avg", "v_max", "v_cou", "zs_min", "zs_avg",
            "zs_max");

    /** DECIMAL(18,6) 能放下的上限（整数部分 12 位） */
    private static final BigDecimal LIMIT = new BigDecimal("1000000000000");

    public StatRow {
        values = values == null ? new BigDecimal[FIELDS.size()] : values.clone();
    }

    /** 和另一行比，数值、标记、扩展字段是不是都一样（一样的重复到达不算修改）。 */
    public boolean sameData(StatRow o) {
        for (int i = 0; i < values.length; i++) {
            BigDecimal a = values[i];
            BigDecimal b = o.values[i];
            if (a == null ? b != null : b == null || a.compareTo(b) != 0) {
                return false;
            }
        }
        return Objects.equals(ext, o.ext) && Objects.equals(flag, o.flag) && Objects.equals(eflag, o.eflag);
    }

    /**
     * 报文里的数字：原样字符串转成 DECIMAL(18,6) 能存的值；不是数字或超出范围的返回 null，由调用方放进 ext。
     */
    public static BigDecimal number(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            BigDecimal v = new BigDecimal(s.trim());
            if (v.abs().compareTo(LIMIT) >= 0) {
                return null;
            }
            return v.setScale(6, RoundingMode.HALF_UP);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 一个因子的「字段 → 值」拆成数值、标记和其余字段。
     *
     * @return [values, flag, eflag, ext]，ext 是「字段 → 原值」，空时为空 map
     */
    public static Parsed parse(Map<String, String> fields) {
        BigDecimal[] values = new BigDecimal[FIELDS.size()];
        Map<String, String> ext = new LinkedHashMap<>();
        String flag = null;
        String eflag = null;
        for (Map.Entry<String, String> e : fields.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            int idx = FIELDS.indexOf(k);
            if (idx >= 0) {
                BigDecimal n = number(v);
                if (n != null) {
                    values[idx] = n;
                } else if (v != null && !v.isBlank()) {
                    ext.put(k, v);
                }
            } else if ("Flag".equals(k)) {
                flag = DataFlags.safe(cut(v));
            } else if ("EFlag".equals(k)) {
                eflag = DataFlags.safe(cut(v));
            } else {
                ext.put(k, v);
            }
        }
        return new Parsed(values, flag, eflag, ext);
    }

    public record Parsed(BigDecimal[] values, String flag, String eflag, Map<String, String> ext) {
    }

    private static String cut(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.trim();
        return t.length() <= 3 ? t : t.substring(0, 3);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof StatRow r && period == r.period && dauId == r.dauId
                && factorCode.equals(r.factorCode) && dataTime.equals(r.dataTime) && sameData(r);
    }

    @Override
    public int hashCode() {
        return Objects.hash(period, dauId, factorCode, dataTime);
    }

    @Override
    public String toString() {
        return "StatRow[" + period + " " + dauId + " " + factorCode + " " + dataTime + " " + Arrays.toString(values)
                + " flag=" + flag + "]";
    }
}
