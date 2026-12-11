package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.ledger.DauService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;

/**
 * 数采仪状态：在线、协议版本、加密、密钥到期、最近几次上线 / 离线。密钥只给指纹，访问密码只说有没有设。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class DeviceStatusTool implements AgentTool {

    private static final int SESSIONS = 5;

    private static final JsonNode SCHEMA = Schemas.object()
            .id("dauId", "数采仪 ID")
            .string("mn", "数采仪 MN（不知道 ID 时用）", 32)
            .build();

    private final DauService daus;
    private final JdbcTemplate jdbc;

    /**
     * @param keyFingerprint 当前密钥的指纹（不是密钥本身）
     */
    public record Dau(long id, String mn, Long siteId, String siteName, String protocolVersion, String detectedVersion,
                      String encryptMode, String status, boolean hasPassword, String keyFingerprint,
                      Instant keyExpiresAt, Long keyDaysLeft, boolean keyExpiring) {
    }

    /** 一次连接：上线时间、离线时间（还在线为空）、离线原因。 */
    public record Session(Instant onlineAt, Instant offlineAt, String reason, String remoteAddr) {
    }

    public record Result(Dau dau, DauService.StateView state, List<Session> recentSessions) {
    }

    @Override
    public String name() {
        return "device_status";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.device_status.description");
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
        DauService.StateView state = daus.state(d.id());
        List<Session> sessions = jdbc.query("select online_at, offline_at, reason, remote_addr from eh_online_log "
                        + "where dau_id = ? order by online_at desc limit " + SESSIONS,
                (rs, i) -> new Session(DbTimes.get(rs, "online_at"), DbTimes.get(rs, "offline_at"),
                        rs.getString("reason"), rs.getString("remote_addr")), d.id());
        Dau dau = new Dau(d.id(), d.mn(), d.siteId(), d.siteName(), d.protocolVersion(), d.detectedVersion(),
                d.encryptMode(), d.status(), d.hasPassword(), d.keyFingerprint(), d.keyExpiresAt(), d.keyDaysLeft(),
                d.keyExpiring());
        return ToolResult.data(new Result(dau, state, sessions), Messages.get(state.online()
                ? "ai.tool.device_status.online" : "ai.tool.device_status.offline", d.mn()));
    }
}
