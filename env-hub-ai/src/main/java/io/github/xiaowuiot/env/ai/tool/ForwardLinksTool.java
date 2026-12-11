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
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * 转发链路状态：向上级 HJ 212 平台转发的每条链路（以及数据推送目标）现在通不通、有没有积压。
 * 读各模块登记的 {@link LinkStatusProvider}，本节点没启用互联角色时列表为空。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class ForwardLinksTool implements AgentTool {

    private static final JsonNode SCHEMA = Schemas.object()
            .enumeration("category", "forward 向上级 HJ 212 平台转发（默认）、push 数据推送、all 全部", "forward", "push", "all")
            .build();

    private final ObjectProvider<LinkStatusProvider> providers;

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
        List<LinkStatus> links = providers.orderedStream().flatMap(p -> p.links().stream())
                .filter(l -> "all".equals(wanted) || wanted.equals(l.category())).toList();
        int down = (int) links.stream().filter(l -> l.state() == LinkStatus.State.DOWN).count();
        return ToolResult.data(new Result(links.size(), down, links),
                Messages.get("ai.tool.forward_links.summary", links.size(), down));
    }
}
