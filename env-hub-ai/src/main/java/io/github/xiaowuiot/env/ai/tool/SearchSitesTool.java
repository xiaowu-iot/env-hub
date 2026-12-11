package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.ledger.SiteService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * 查站点：按关键字（名称、编码、地址、排污许可证号）和站点类型，在当前用户的数据范围内。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class SearchSitesTool implements AgentTool {

    private static final JsonNode SCHEMA = Schemas.object()
            .string("keyword", "站点名称、编码、地址或排污许可证号的一部分，不填列出全部", 64)
            .enumeration("siteType", "站点类型：WASTEWATER 废水、WASTEGAS 废气、AIR 空气、WATER 地表水、NOISE 噪声、"
                    + "DUST 扬尘、OTHER 其他", "WASTEWATER", "WASTEGAS", "AIR", "WATER", "NOISE", "DUST", "OTHER")
            .integer("limit", "最多返回几个，默认 20", 1, 50)
            .build();

    private final SiteService sites;

    public record SiteBrief(long id, String name, String code, String siteType, String orgName, boolean online,
                            long dauCount, String address) {
    }

    /**
     * @param total    符合条件的总数
     * @param returned 这次返回的个数（超过 limit 时只返回前面的）
     */
    public record Result(long total, int returned, List<SiteBrief> sites) {
    }

    @Override
    public String name() {
        return "search_sites";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.search_sites.description");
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
        return "site:view";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        int limit = ToolArgs.limit(args, 20, 50);
        PageResult<SiteService.SiteView> page = sites.page(new SiteService.SiteQuery(ToolArgs.text(args, "keyword"),
                ToolArgs.upper(args, "siteType"), null), PageQuery.of(1, limit));
        List<SiteBrief> list = page.items().stream().map(s -> new SiteBrief(s.id(), s.name(), s.code(), s.siteType(),
                s.orgName(), s.online(), s.dauCount(), s.address())).toList();
        return ToolResult.data(new Result(page.total(), list.size(), list),
                Messages.get("ai.tool.search_sites.summary", page.total(), list.size()));
    }
}
