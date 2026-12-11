package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.core.ops.LinkStatusProvider;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * 转发链路状态：向上级 HJ 212 平台转发的每条链路（以及数据推送目标）现在通不通、有没有积压。
 * 读各模块登记的 {@link LinkStatusProvider}，本节点没启用互联角色时列表为空。推送链路要有 push:view；
 * 受组织范围限制的用户只拿到状态和数字，不给链路名称和说明。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class ForwardLinksTool implements AgentTool {

    private static final JsonNode SCHEMA = Schemas.object()
            .enumeration("category", "forward 向上级 HJ 212 平台转发（默认）、push 数据推送、all 全部", "forward", "push", "all")
            .build();

    private final ObjectProvider<LinkStatusProvider> providers;
    private final AccessGuard guard;

    /**
     * @param state UP 正常 / DEGRADED 有重试或积压 / DOWN 断开 / STOPPED 已停用
     */
    public record Result(int total, int down, List<LinkStatus> links) {
    }

    @Override
    public String name() {
        return "forward_links";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.forward_links.description");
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
        return "forward:view";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        String category = ToolArgs.text(args, "category");
        String wanted = category == null ? "forward" : category;
        // 推送链路要有 push:view；forward:view 只看转发
        boolean push = guard.hasPermission("push:view") || guard.hasPermission("push:manage");
        if ("push".equals(wanted) && !push) {
            return ToolResult.error(Messages.get("ai.tool.forward_links.noPush"));
        }
        List<LinkStatus> links = providers.orderedStream().flatMap(p -> p.links().stream())
                .filter(l -> "all".equals(wanted) ? push || !"push".equals(l.category()) : wanted.equals(l.category()))
                .toList();
        if (!guard.unrestricted()) {
            // 链路是全平台共用的配置：受组织范围限制的用户只给状态和数字，不给名称和说明（说明里有对端地址、错误）
            links = links.stream().map(l -> new LinkStatus(l.category(), l.id(), null, l.state(), null, l.since()))
                    .toList();
        }
        int down = (int) links.stream().filter(l -> l.state() == LinkStatus.State.DOWN).count();
        return ToolResult.data(new Result(links.size(), down, links),
                Messages.get("ai.tool.forward_links.summary", links.size(), down));
    }
}
