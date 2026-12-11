package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.platform.common.SqlConditions;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 站点因子配置（限值、单位、是否启用）和设备状态的批量读取，监测数据各接口共用。
 */
public class SiteFactors {

    /**
     * @param limitType RAW 实测 / ZS 折算
     */
    public record Config(long siteId, String factorCode, String unit, Integer decimals, BigDecimal upperLimit,
                         BigDecimal lowerLimit, String limitType, boolean enabled) {

        /** 值超出限值（上限或下限）。 */
        public boolean over(BigDecimal v) {
            return v != null && (upperLimit != null && v.compareTo(upperLimit) > 0
                    || lowerLimit != null && v.compareTo(lowerLimit) < 0);
        }

        public boolean zs() {
            return "ZS".equals(limitType);
        }
    }

    /** 设备状态里列表要用的几项。 */
    public record State(long dauId, boolean online, boolean encrypted, String protocolVersion, boolean keyExpiring) {
    }

    private final JdbcTemplate jdbc;

    public SiteFactors(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 站点 → 因子 → 配置，按因子编码排序。 */
    public Map<Long, Map<String, Config>> bySites(Collection<Long> siteIds) {
        Map<Long, Map<String, Config>> out = new LinkedHashMap<>();
        if (siteIds.isEmpty()) {
            return out;
        }
        SqlConditions c = new SqlConditions().in("site_id", siteIds);
        jdbc.query("select site_id, factor_code, unit, decimals, upper_limit, lower_limit, limit_type, enabled "
                + "from eh_site_factor" + c.where() + " order by site_id, factor_code", rs -> {
            Config cfg = new Config(rs.getLong("site_id"), rs.getString("factor_code"), rs.getString("unit"),
                    rs.getObject("decimals", Integer.class), rs.getBigDecimal("upper_limit"),
                    rs.getBigDecimal("lower_limit"), rs.getString("limit_type"), rs.getBoolean("enabled"));
            out.computeIfAbsent(cfg.siteId(), k -> new LinkedHashMap<>()).put(cfg.factorCode(), cfg);
        }, c.args());
        return out;
    }

    public Map<String, Config> of(long siteId) {
        return bySites(List.of(siteId)).getOrDefault(siteId, Map.of());
    }

    public Map<Long, State> states(Collection<Long> dauIds) {
        Map<Long, State> out = new LinkedHashMap<>();
        if (dauIds.isEmpty()) {
            return out;
        }
        SqlConditions c = new SqlConditions().in("dau_id", dauIds);
        jdbc.query("select dau_id, online, encrypted, protocol_version, key_expiring from eh_device_state" + c.where(),
                rs -> {
                    out.put(rs.getLong("dau_id"), new State(rs.getLong("dau_id"), rs.getBoolean("online"),
                            rs.getBoolean("encrypted"), rs.getString("protocol_version"),
                            rs.getBoolean("key_expiring")));
                }, c.args());
        return out;
    }
}
