package io.github.xiaowuiot.env.platform.data.store;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 现场机信息（{@code eh_site_info}）：3020 日志 / 状态 / 参数一项一行，3019 设备唯一标识一个因子一行。
 * 同一数采仪、CN、监测因子、编码、时间重复到达（比如重新提取了一遍日志）时更新原行，不重复插入。
 * <p>
 * 3019 顺便补全监测设备台账的 sn：同一数采仪 + 因子还没有监测设备时新建；有但 sn 为空时补上；
 * 已有不同的 sn 时只记日志，不覆盖（换了分析仪要人工确认）。
 */
@Slf4j
public class SiteInfoStore {

    /**
     * @param infoType LOG / STATE / PARAM / SN / OTHER
     */
    public record Row(long dauId, Long siteId, String cn, String infoType, String polId, String infoId, String value,
                      Instant dataTime, Instant receivedAt) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public SiteInfoStore(JdbcTemplate jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    /** i 编码第 3 位：1 日志、2 状态、3 参数（附录 B 表 B.9，两版相同）。 */
    public static String infoType(String infoId) {
        if (infoId == null || infoId.length() < 3 || infoId.charAt(0) != 'i') {
            return "OTHER";
        }
        return switch (infoId.charAt(2)) {
            case '1' -> "LOG";
            case '2' -> "STATE";
            case '3' -> "PARAM";
            default -> "OTHER";
        };
    }

    public void write(List<Row> rows) {
        for (int i = 0; i < rows.size(); i += 200) {
            List<Row> chunk = rows.subList(i, Math.min(rows.size(), i + 200));
            tx.executeWithoutResult(s -> writeChunk(chunk));
        }
        for (Row r : rows) {
            if ("SN".equals(r.infoType())) {
                try {
                    tx.executeWithoutResult(s -> instrument(r));
                } catch (RuntimeException e) {
                    log.warn("数采仪 {} 因子 {} 补全设备标识失败：{}", r.dauId(), r.polId(), e.toString());
                }
            }
        }
    }

    private void writeChunk(List<Row> chunk) {
        Set<Long> daus = new LinkedHashSet<>();
        Set<Instant> times = new LinkedHashSet<>();
        chunk.forEach(r -> {
            daus.add(r.dauId());
            times.add(r.dataTime());
        });
        List<Object> args = new ArrayList<>(daus);
        times.forEach(t -> args.add(DbTimes.toDb(t)));
        Map<String, Object[]> current = new LinkedHashMap<>();
        jdbc.query("select id, dau_id, cn, pol_id, info_id, data_time, info_value from eh_site_info where dau_id in ("
                + StatStore.marks(daus.size()) + ") and data_time in (" + StatStore.marks(times.size()) + ")", rs -> {
            current.put(key(rs.getLong("dau_id"), rs.getString("cn"), rs.getString("pol_id"), rs.getString("info_id"),
                    DbTimes.get(rs, "data_time")), new Object[]{rs.getLong("id"), rs.getString("info_value")});
        }, args.toArray());
        List<Object[]> inserts = new ArrayList<>();
        List<Object[]> updates = new ArrayList<>();
        for (Row r : chunk) {
            String key = key(r.dauId(), r.cn(), r.polId(), r.infoId(), r.dataTime());
            Object[] e = current.get(key);
            String value = cut(r.value(), 2000);
            if (e == null) {
                long id = Ids.next();
                inserts.add(new Object[]{id, r.dauId(), r.siteId(), r.cn(), r.infoType(), cut(r.polId(), 16),
                        cut(r.infoId(), 16), value, DbTimes.toDb(r.dataTime()), DbTimes.toDb(r.receivedAt())});
                current.put(key, new Object[]{id, value});
            } else if (!Objects.equals(e[1], value)) {
                updates.add(new Object[]{value, DbTimes.toDb(r.receivedAt()), e[0]});
                e[1] = value;
            }
        }
        if (!inserts.isEmpty()) {
            jdbc.batchUpdate("insert into eh_site_info (id, dau_id, site_id, cn, info_type, pol_id, info_id, info_value, "
                    + "data_time, received_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", inserts);
        }
        if (!updates.isEmpty()) {
            jdbc.batchUpdate("update eh_site_info set info_value = ?, received_at = ? where id = ?", updates);
        }
    }

    /** 3019：补全监测设备台账的 sn。 */
    private void instrument(Row r) {
        String sn = r.value() == null ? null : r.value().trim();
        String factor = r.polId();
        if (sn == null || sn.isEmpty() || sn.length() > 24 || factor == null || factor.isEmpty()) {
            return;
        }
        List<Object[]> same = jdbc.query("select id, sn from eh_instrument where dau_id = ? and factor_code = ?",
                (rs, i) -> new Object[]{rs.getLong(1), rs.getString(2)}, r.dauId(), factor);
        for (Object[] row : same) {
            if (sn.equals(row[1])) {
                return;
            }
        }
        Long taken = jdbc.query("select dau_id from eh_instrument where sn = ?", rs -> rs.next() ? rs.getLong(1) : null,
                sn);
        if (taken != null) {
            log.warn("数采仪 {} 因子 {} 上传的设备标识 {} 已登记在别的监测设备上，不自动补全", r.dauId(), factor, sn);
            return;
        }
        java.time.LocalDateTime now = DbTimes.toDb(r.receivedAt());
        if (same.isEmpty()) {
            jdbc.update("insert into eh_instrument (id, dau_id, sn, factor_code, created_at, updated_at, version) "
                    + "values (?, ?, ?, ?, ?, ?, 0)", Ids.next(), r.dauId(), sn, factor, now, now);
            log.info("数采仪 {} 因子 {} 按上传的设备标识新建监测设备 {}", r.dauId(), factor, sn);
            return;
        }
        for (Object[] row : same) {
            String existing = (String) row[1];
            if (existing == null || existing.isBlank()) {
                jdbc.update("update eh_instrument set sn = ?, updated_at = ?, version = version + 1 where id = ?", sn,
                        now, row[0]);
                return;
            }
        }
        log.warn("数采仪 {} 因子 {} 上传的设备标识 {} 和台账里的 {} 不同，没有覆盖", r.dauId(), factor, sn, same.getFirst()[1]);
    }

    private static String key(long dauId, String cn, String polId, String infoId, Instant time) {
        return dauId + "|" + cn + "|" + polId + "|" + infoId + "|" + time.toEpochMilli();
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
