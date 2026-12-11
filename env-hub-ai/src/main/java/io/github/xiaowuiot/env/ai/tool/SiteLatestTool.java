package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.data.DataQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 站点最新值：每个站点最近一条实时数据（没有时用分钟均值）、是否超限、站点状态。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class SiteLatestTool implements AgentTool {

    private static final int MAX_SITES = 10;

    private static final JsonNode SCHEMA = Schemas.object()
            .id("siteId", "站点 ID（先用 search_sites 查）")
            .string("keyword", "不知道 ID 时按站点名称、编码或数采仪 MN 找", 64)
            .build();

    private final DataQueryService query;

    public record Factor(String code, String name, String unit, String value, String zsValue, String flag,
                         boolean overLimit, BigDecimal upperLimit, BigDecimal lowerLimit, String limitType,
                         Instant dataTime) {
    }

    public record Dau(String mn, String version, boolean online, boolean encrypted) {
    }

    /**
     * @param state OK 正常 / OVER 有超限 / FLAG 有非正常标记 / OFFLINE 数采仪都不在线
     */
    public record Site(long siteId, String siteName, String siteType, String state, boolean online, Instant lastDataAt,
                       List<Dau> daus, List<Factor> factors) {
    }

    /**
     * @param matched 符合条件的站点数（超过 10 个只返回前 10 个）
     */
    public record Result(int matched, List<Site> sites) {
    }

    @Override
    public String name() {
        return "site_latest";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.site_latest.description");
    }

    @Override
    public JsonNode inputSchema() {
        return SCHEMA;
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    @Override
    public String permission() {
        return "monitor:view";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        Long siteId = ToolArgs.number(args, "siteId");
        String keyword = ToolArgs.text(args, "keyword");
        if (siteId == null && keyword == null) {
            return ToolResult.error(Messages.get("ai.tool.site_latest.needTarget"));
        }
        List<DataQueryService.LatestSite> all = query.latest(new DataQueryService.LatestQuery(
                siteId == null ? null : List.of(siteId), null, null, keyword));
        List<Site> sites = all.stream().limit(MAX_SITES).map(s -> new Site(s.siteId(), s.siteName(), s.siteType(),
                s.state(), s.online(), s.lastDataAt(),
                s.daus().stream().map(d -> new Dau(d.mn(), d.version(), d.online(), d.encrypted())).toList(),
                s.factors().stream().map(f -> new Factor(f.factorCode(), f.name(), f.unit(), f.value(), f.zsValue(),
                        f.flag(), f.overLimit(), f.upperLimit(), f.lowerLimit(), f.limitType(), f.dataTime())).toList()))
                .toList();
        return ToolResult.data(new Result(all.size(), sites), Messages.get("ai.tool.site_latest.summary", all.size()));
    }
}
