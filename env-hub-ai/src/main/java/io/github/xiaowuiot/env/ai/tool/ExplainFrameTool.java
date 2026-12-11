package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.ai.assist.frame.FrameExplainService;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 报文解读：用户贴一条 HJ 212 报文，用协议库逐段拆开并做校验（版本、长度、CRC、分隔符、DataTime 语义……）。
 * 不接收密钥：加密报文只能给出结构和提示，要解密请用户到报文工具里自己填密钥。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class ExplainFrameTool implements AgentTool {

    private static final JsonNode SCHEMA = Schemas.object()
            .string("frame", "完整报文（## 开头），或者只有数据段", 10_000)
            .enumeration("version", "协议版本，不填按报文自动判断", "2005", "2017", "2025")
            .require("frame")
            .build();

    private final FrameExplainService explainer;

    @Override
    public String name() {
        return "explain_frame";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.explain_frame.description");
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
        // 和报文工具同一个权限点
        return "tool:use";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        FrameExplainService.Explanation e = explainer.explain(ToolArgs.text(args, "frame"),
                ToolArgs.text(args, "version"), null);
        return ToolResult.data(e, Messages.get("ai.tool.explain_frame.summary", e.level()));
    }
}
