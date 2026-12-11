package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.ai.assist.diagnosis.DiagnosisService;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.ledger.DauService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 接入诊断：这台数采仪为什么不上数、为什么解不开密文、为什么分包丢了。结论由规则和协议库得出（不靠模型猜），
 * 每条原因带证据和处理建议；诊断记录同样存档。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class DiagnoseAccessTool implements AgentTool {

    private static final JsonNode SCHEMA = Schemas.object()
            .id("dauId", "数采仪 ID")
            .string("mn", "数采仪 MN（不知道 ID 时用）", 32)
            .build();

    private final DauService daus;
    private final DiagnosisService diagnosis;

    @Override
    public String name() {
        return "diagnose_access";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.diagnose_access.description");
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
        return "dau:view";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        DauService.DauView d = ToolArgs.dau(daus, args);
        DiagnosisService.Result r = diagnosis.diagnose(d.id());
        return ToolResult.data(r, Messages.get("ai.tool.diagnose_access.summary", d.mn(), r.verdict()));
    }
}
