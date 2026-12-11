package io.github.xiaowuiot.env.platform.data;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 监测数据各处要用的数采仪档案摘要（站点、组织、版本、未知因子策略、状态），带短时缓存：
 * 入库每条数据都要查，不能每条查库；台账改了最迟 30 秒生效。
 */
public class DauCatalog {

    /**
     * @param version 识别到的版本优先，没有用登记的；都没有（AUTO）为空
     * @param orgId   所在站点的组织，没挂站点为空
     */
    public record DauInfo(long id, String mn, Long siteId, Long orgId, String version, String unknownFactorPolicy,
                          String status, Instant createdAt) {

        public boolean active() {
            return "ACTIVE".equals(status);
        }

        /** 协议库的版本号（{@link Hj212Packet#VERSION_2017} 等），未知时按 2017。 */
        public int versionCode() {
            return DauCatalog.versionCode(version);
        }
    }

    /** 版本名 → 协议库的版本号，未知时按 2017。 */
    public static int versionCode(String version) {
        if (version == null) {
            return Hj212Packet.VERSION_2017;
        }
        return switch (version) {
            case "2005" -> Hj212Packet.VERSION_2005;
            case "2025" -> Hj212Packet.VERSION_2025;
            default -> Hj212Packet.VERSION_2017;
        };
    }

    static final String SELECT = "select d.id, d.mn, d.site_id, s.org_id, d.protocol_version, d.detected_version, "
            + "d.unknown_factor_policy, d.status, d.created_at from eh_dau d left join eh_site s on s.id = d.site_id";

    static final RowMapper<DauInfo> MAPPER = (rs, i) -> {
        String detected = rs.getString("detected_version");
        String configured = rs.getString("protocol_version");
        String version = detected != null && !detected.isBlank() ? detected
                : configured != null && !"AUTO".equals(configured) ? configured : null;
        return new DauInfo(rs.getLong("id"), rs.getString("mn"), rs.getObject("site_id", Long.class),
                rs.getObject("org_id", Long.class), version, rs.getString("unknown_factor_policy"),
                rs.getString("status"), DbTimes.get(rs, "created_at"));
    };

    private final JdbcTemplate jdbc;
    private final Cache<Long, Optional<DauInfo>> cache = Caffeine.newBuilder().maximumSize(100_000)
            .expireAfterWrite(Duration.ofSeconds(30)).build();

    public DauCatalog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 带缓存，入库用。 */
    public Optional<DauInfo> cached(long dauId) {
        return cache.get(dauId, id -> load(id));
    }

    /** 直接查库。 */
    public Optional<DauInfo> load(long dauId) {
        return jdbc.query(SELECT + " where d.id = ?", MAPPER, dauId).stream().findFirst();
    }

    /** 站点下的全部数采仪（不含待激活的）。 */
    public List<DauInfo> bySites(Collection<Long> siteIds) {
        if (siteIds.isEmpty()) {
            return List.of();
        }
        SqlConditions c = new SqlConditions().in("d.site_id", siteIds).raw("d.status <> 'PENDING_ACTIVATION'");
        return jdbc.query(SELECT + c.where() + " order by d.id", MAPPER, c.args());
    }

    /** 当前范围内的全部数采仪（挂在范围内站点下的；不受限时含没挂站点的），不含待激活的。 */
    public List<DauInfo> inScope(DataScope scope) {
        SqlConditions c = new SqlConditions().scope(scope, "s.org_id").raw("d.status <> 'PENDING_ACTIVATION'");
        return jdbc.query(SELECT + c.where() + " order by d.id", MAPPER, c.args());
    }

    /** 全部已启用的数采仪（后台任务用）。 */
    public List<DauInfo> active() {
        return jdbc.query(SELECT + " where d.status = 'ACTIVE' order by d.id", MAPPER);
    }
}
