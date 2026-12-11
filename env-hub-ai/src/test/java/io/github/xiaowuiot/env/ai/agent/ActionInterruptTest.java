package io.github.xiaowuiot.env.ai.agent;

import io.github.xiaowuiot.env.ai.AiIntegrationTestSupport;
import io.github.xiaowuiot.env.ai.agent.action.ActionService;
import io.github.xiaowuiot.env.core.common.Ids;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 进程重启后卡在执行中的待确认动作：启动时标成失败（执行中断），不重新执行；本进程里正在执行的不动。
 */
class ActionInterruptTest extends AiIntegrationTestSupport {

    @Autowired
    ActionService actions;

    @Test
    void executingActionsLeftByPreviousProcessAreFailed() {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        long stale = insert("EXECUTING", now.minusDays(1));
        long running = insert("EXECUTING", now.plusDays(1));
        long pending = insert("PENDING", now.minusDays(1));
        int sentBefore = gateway.sent.size();

        actions.failInterrupted();

        Map<String, Object> s = row(stale);
        assertThat(s.get("status")).isEqualTo("FAILED");
        assertThat(s.get("success")).isEqualTo(false);
        assertThat(s.get("decided_at")).isNotNull();
        JsonNode result = json.readTree((String) s.get("result"));
        assertThat(result.get("message").asString()).startsWith("执行中断");
        assertThat(row(running).get("status")).isEqualTo("EXECUTING");
        assertThat(row(pending).get("status")).isEqualTo("PENDING");
        // 没有工具被重新执行
        assertThat(gateway.sent).hasSize(sentBefore);

        // 再跑一遍不再变
        Object version = row(stale).get("version");
        actions.failInterrupted();
        assertThat(row(stale).get("version")).isEqualTo(version);
        jdbc.update("delete from eh_ai_pending_action where id in (?, ?, ?)", stale, running, pending);
    }

    private long insert(String status, LocalDateTime updatedAt) {
        long id = Ids.next();
        jdbc.update("insert into eh_ai_pending_action (id, tool, title, payload, permission, status, source, user_id, "
                        + "username, expires_at, created_at, updated_at, version) "
                        + "values (?, 'send_command', '下发命令', '{}', 'command:send', ?, 'AGENT', 1, 'admin', ?, ?, ?, 0)",
                id, status, updatedAt.plusDays(3), updatedAt, updatedAt);
        return id;
    }

    private Map<String, Object> row(long id) {
        return jdbc.queryForMap("select status, success, result, decided_at, version from eh_ai_pending_action "
                + "where id = ?", id);
    }
}
