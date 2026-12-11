package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.integration.forward.ForwardTypes.DataType;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.data.store.StatRow;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从本地库读历史数据，给按时间段补发、上级提取历史数据（2051 / 2061 / 2031）用。
 * <p>
 * 实时数据、其他数据存的是报文原样的「因子 → 字段 → 值」；分钟、小时、日数据按因子一行存成数值列，这里拼回报文的写法，
 * 数值去掉末尾多余的 0（库里是 DECIMAL(18,6)，报文里的 {@code 40.10} 读回来是 {@code 40.1}），其余字段和标记原样。
 */
public class HistoryReader {

    private static final TypeReference<LinkedHashMap<String, Map<String, String>>> VALUES = new TypeReference<>() {
    };
    private static final TypeReference<LinkedHashMap<String, String>> EXT = new TypeReference<>() {
    };
    /** 拼回报文时字段的顺序（附录 C 示例的写法） */
    private static final String[] STAT_ORDER = {"Cou", "Min", "Avg", "Max", "ZsMin", "ZsAvg", "ZsMax"};

    private final JdbcTemplate jdbc;
    private final DataTables tables;
    private final JsonMapper json;

    public HistoryReader(JdbcTemplate jdbc, DataTables tables, JsonMapper json) {
        this.jdbc = jdbc;
        this.tables = tables;
        this.json = json;
    }

    /**
     * 一个时刻的一条数据。
     *
     * @param values 因子 → 字段 → 值；其他数据的参数在空编码下
     */
    public record Record(String cn, DataType type, Instant dataTime, Map<String, Map<String, String>> values,
                         boolean refill) {
    }

    /** [begin, end] 内的数据，按时间先后，最多 limit 个时刻。 */
    public List<Record> read(long dauId, DataType type, Instant begin, Instant end, int limit) {
        return switch (type) {
            case RTD -> rtd(dauId, begin, end, limit);
            case MINUTE -> stat(DataTables.Kind.MINUTE, type, dauId, begin, end, limit);
            case HOUR -> stat(DataTables.Kind.HOUR, type, dauId, begin, end, limit);
            case DAY -> stat(DataTables.Kind.DAY, type, dauId, begin, end, limit);
            case OTHER -> other(dauId, begin, end, limit);
        };
    }

    private List<Record> rtd(long dauId, Instant begin, Instant end, int limit) {
        List<Record> out = new ArrayList<>();
        for (String table : tables.tablesBetween(DataTables.Kind.RTD, begin, end)) {
            if (out.size() >= limit) {
                break;
            }
            jdbc.query("select data_time, data_json, refill from " + table + " where dau_id = ? and data_time >= ? "
                    + "and data_time <= ? order by data_time limit ?", rs -> {
                out.add(new Record("2011", DataType.RTD, DbTimes.get(rs, "data_time"),
                        json.readValue(rs.getString("data_json"), VALUES), rs.getBoolean("refill")));
            }, dauId, DbTimes.toDb(begin), DbTimes.toDb(end), limit - out.size());
        }
        return out;
    }

    private List<Record> other(long dauId, Instant begin, Instant end, int limit) {
        List<Record> out = new ArrayList<>();
        jdbc.query("select cn, data_time, data_json, refill from eh_other_data where dau_id = ? and data_time >= ? "
                + "and data_time <= ? order by data_time, cn limit ?", rs -> {
            out.add(new Record(rs.getString("cn"), DataType.OTHER, DbTimes.get(rs, "data_time"),
                    json.readValue(rs.getString("data_json"), VALUES), rs.getBoolean("refill")));
        }, dauId, DbTimes.toDb(begin), DbTimes.toDb(end), limit);
        return out;
    }

    private List<Record> stat(DataTables.Kind kind, DataType type, long dauId, Instant begin, Instant end, int limit) {
        Map<Instant, Record> byTime = new LinkedHashMap<>();
        for (String table : tables.tablesBetween(kind, begin, end)) {
            if (byTime.size() >= limit) {
                break;
            }
            // 先取这张表里前 N 个时刻，再只读到最后那个时刻为止：一个时刻一行一个因子，不加限制的 select *
            // 会把整段（一个月的分钟数据几十万行）读进内存
            List<Instant> times = jdbc.query("select distinct data_time from " + table + " where dau_id = ? "
                            + "and data_time >= ? and data_time <= ? order by data_time limit ?",
                    (rs, i) -> DbTimes.get(rs, "data_time"), dauId, DbTimes.toDb(begin), DbTimes.toDb(end),
                    limit - byTime.size());
            if (times.isEmpty()) {
                continue;
            }
            Instant last = times.getLast();
            jdbc.query("select * from " + table + " where dau_id = ? and data_time >= ? and data_time <= ? "
                    + "order by data_time, factor_code", rs -> {
                Instant t = DbTimes.get(rs, "data_time");
                Record r = byTime.get(t);
                if (r == null) {
                    if (byTime.size() >= limit) {
                        return;
                    }
                    r = new Record(type.statCn(), type, t, new LinkedHashMap<>(), false);
                    byTime.put(t, r);
                }
                Map<String, String> fields = new LinkedHashMap<>();
                for (String f : STAT_ORDER) {
                    BigDecimal v = rs.getBigDecimal(StatRow.COLUMNS.get(StatRow.FIELDS.indexOf(f)));
                    if (v != null) {
                        fields.put(f, plain(v));
                    }
                }
                String ext = rs.getString("ext");
                if (ext != null && !ext.isBlank()) {
                    fields.putAll(json.readValue(ext, EXT));
                }
                if (rs.getString("flag") != null) {
                    fields.put("Flag", rs.getString("flag"));
                }
                if (rs.getString("eflag") != null) {
                    fields.put("EFlag", rs.getString("eflag"));
                }
                r.values().put(rs.getString("factor_code"), fields);
                if (rs.getBoolean("refill") && !r.refill()) {
                    byTime.put(t, new Record(r.cn(), r.type(), t, r.values(), true));
                }
            }, dauId, DbTimes.toDb(begin), DbTimes.toDb(last));
        }
        return new ArrayList<>(byTime.values());
    }

    static String plain(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        return (s.scale() < 0 ? s.setScale(0) : s).toPlainString();
    }
}
