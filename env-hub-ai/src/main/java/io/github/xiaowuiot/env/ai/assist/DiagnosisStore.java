package io.github.xiaowuiot.env.ai.assist;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * 接入诊断、数据异常研判的结果存档（{@code eh_ai_diagnosis}）：存规则结论的 JSON 和讲解，按数据范围查。
 * 结论里没有密码、密钥（生成时就没放进去）。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class DiagnosisStore {

    public static final String ACCESS = "ACCESS";
    public static final String ANOMALY = "ANOMALY";

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final Clock clock;
    private final int retentionDays;

    public DiagnosisStore(JdbcTemplate jdbc, JsonMapper json, Clock clock,
                          @Value("${eh.ai.assist.diagnosis-retention-days:180}") int retentionDays) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.retentionDays = retentionDays;
    }

    /**
     * 一条存档。
     *
     * @param kind      ACCESS 接入诊断 / ANOMALY 数据异常研判
     * @param outcome   接入诊断是最严重的级别 OK / WARN / ERROR，异常研判是倾向 INSTRUMENT / PROCESS / UNCERTAIN
     * @param verdict   一句话结论
     * @param result    完整结论（同接口返回）
     * @param createdBy 谁做的
     */
    public record Record(long id, String kind, Long dauId, Long siteId, String factorCode, String outcome,
                        String verdict, JsonNode result, String narrative, boolean narrativeByModel, String createdBy,
                        Instant createdAt) {
    }

    /** 存一条，返回 ID。 */
    public long save(String kind, Long dauId, Long siteId, Long orgId, String factorCode, String outcome,
                     String verdict, Object result, String narrative, boolean byModel) {
        long id = Ids.next();
        jdbc.update("insert into eh_ai_diagnosis (id, kind, dau_id, site_id, org_id, factor_code, outcome, verdict, "
                        + "result, narrative, narrative_by_model, created_by, created_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", id, kind, dauId, siteId, orgId, factorCode,
                outcome, cut(verdict, 255), json.writeValueAsString(result), narrative, byModel,
                SecurityContexts.operatorName(), DbTimes.toDb(clock.instant()));
        return id;
    }

    /** 按数据范围分页查，新的在前。没挂组织的（数采仪没挂站点）只有不受限的用户能看。 */
    public PageResult<Record> page(DataScope scope, String kind, Long dauId, Long siteId, PageQuery page) {
        SqlConditions c = new SqlConditions().scope(scope, "org_id")
                .eq("kind", kind == null || kind.isBlank() ? null : kind.trim().toUpperCase(Locale.ROOT))
                .eq("dau_id", dauId).eq("site_id", siteId);
        Long total = jdbc.queryForObject("select count(*) from eh_ai_diagnosis" + c.where(), Long.class, c.args());
        List<Record> items = jdbc.query("select * from eh_ai_diagnosis" + c.where()
                + " order by created_at desc, id desc limit ? offset ?", (rs, n) -> new Record(rs.getLong("id"),
                rs.getString("kind"), rs.getObject("dau_id", Long.class), rs.getObject("site_id", Long.class),
                rs.getString("factor_code"), rs.getString("outcome"), rs.getString("verdict"),
                json.readTree(rs.getString("result")), rs.getString("narrative"), rs.getBoolean("narrative_by_model"),
                rs.getString("created_by"), DbTimes.get(rs, "created_at")), c.args(page.size(), page.offset()));
        return new PageResult<>(items, total == null ? 0 : total, page.page(), page.size());
    }

    /** 每天清理超过保留期的存档。 */
    @Scheduled(cron = "0 50 3 * * *")
    public void purge() {
        if (retentionDays <= 0) {
            return;
        }
        try {
            int n = jdbc.update("delete from eh_ai_diagnosis where created_at < ?",
                    DbTimes.toDb(clock.instant().minus(Duration.ofDays(retentionDays))));
            if (n > 0) {
                log.info("清理 {} 天前的诊断、研判记录 {} 条", retentionDays, n);
            }
        } catch (RuntimeException e) {
            log.warn("清理诊断、研判记录失败：{}", e.toString());
        }
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
