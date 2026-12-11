package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.Redactor;
import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.device.FrameMasks;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.ledger.DauService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;

/**
 * 最近报文：内存里这台数采仪最近收发的报文，新的在前。访问密码、新密码、新密钥一律打码——
 * 不管当前用户有没有看原文的权限，给模型的都是打过码的。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class RecentFramesTool implements AgentTool {

    private static final JsonNode SCHEMA = Schemas.object()
            .id("dauId", "数采仪 ID")
            .string("mn", "数采仪 MN（不知道 ID 时用）", 32)
            .integer("limit", "最多几帧，默认 20", 1, 50)
            .build();

    private final DauService daus;

    /**
     * @param direction UP 上行 / DOWN 下行
     */
    public record Frame(Instant time, String direction, String cn, String frame, boolean crcOk, boolean decrypted,
                        boolean decryptFailed, boolean authenticated) {
    }

    public record Result(String mn, int returned, List<Frame> frames) {
    }

    @Override
    public String name() {
        return "recent_frames";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.recent_frames.description");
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
        return "raw:view";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        DauService.DauView d = ToolArgs.dau(daus, args);
        List<FrameMonitor.Frame> raw = daus.frames(d.id(), ToolArgs.limit(args, 20, 50));
        List<Frame> frames = raw.stream().map(f -> new Frame(f.time(), f.direction(), f.cn(),
                Redactor.text(FrameMasks.maskPassword(f.frame())), f.crcOk(), f.decrypted(), f.decryptFailed(),
                f.authenticated())).toList();
        return ToolResult.data(new Result(d.mn(), frames.size(), frames),
                Messages.get("ai.tool.recent_frames.summary", d.mn(), frames.size()));
    }
}
