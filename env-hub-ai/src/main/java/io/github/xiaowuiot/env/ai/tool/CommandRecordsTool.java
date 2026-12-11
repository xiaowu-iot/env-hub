package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.command.CommandService;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * 命令记录：下发过的命令和结果（应答、执行结果、超时），新的在前。参数里的密码类字段由框架统一打码。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class CommandRecordsTool implements AgentTool {

    private static final JsonNode SCHEMA = Schemas.object()
            .id("dauId", "数采仪 ID")
            .id("siteId", "站点 ID")
            .string("cn", "命令编码，如 2011、3020", 4)
            .string("status", "状态，如 SUCCESS、FAILED、TIMEOUT、PENDING", 16)
            .string("begin", "按下发时间的开始，ISO-8601 带时区", 40)
            .string("end", "按下发时间的结束", 40)
            .integer("limit", "最多返回几条，默认 20", 1, 50)
            .build();

    private final CommandService commands;
    private final ZoneId zone;

    /**
     * @param qnRtn  请求应答（9011）结果，1 表示准备执行
     * @param exeRtn 执行结果（9012），1 表示成功
     */
    public record Command(long id, String mn, String siteName, String cn, String cnName, String status, Integer qnRtn,
                          Integer exeRtn, int attempts, int dataCount, String source, String operator, Instant sentAt,
                          Instant finishedAt, String error, Map<String, String> params) {
    }

    public record Result(long total, int returned, List<Command> commands) {
    }

    @Override
    public String name() {
        return "command_records";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.command_records.description");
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
        return "command:view";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        int limit = ToolArgs.limit(args, 20, 50);
        PageResult<CommandService.CommandView> page = commands.page(new CommandService.CommandQuery(
                ToolArgs.number(args, "dauId"), ToolArgs.number(args, "siteId"), ToolArgs.text(args, "cn"),
                ToolArgs.upper(args, "status"), null, ToolArgs.time(args, "begin", zone), ToolArgs.time(args, "end", zone)),
                PageQuery.of(1, limit));
        List<Command> list = page.items().stream().map(c -> new Command(c.id(), c.mn(), c.siteName(), c.cn(), c.cnName(),
                c.status(), c.qnRtn(), c.exeRtn(), c.attempts(), c.dataCount(), c.source(), c.operator(), c.sentAt(),
                c.finishedAt(), c.error(), c.params())).toList();
        return ToolResult.data(new Result(page.total(), list.size(), list),
                Messages.get("ai.tool.command_records.summary", page.total(), list.size()));
    }
}
