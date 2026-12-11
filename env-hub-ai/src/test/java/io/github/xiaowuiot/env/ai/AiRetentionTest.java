package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.RetentionJob;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AI 的调用日志、对话、已处理的待确认动作由平台的保留期任务按表名清理（平台不依赖 AI 模块）。
 */
class AiRetentionTest extends AiIntegrationTestSupport {

    @Autowired
    RetentionJob retention;

    private LocalDateTime ago(int days) {
        return DbTimes.toDb(clock.instant().minus(Duration.ofDays(days)));
    }

    private boolean exists(String table, long id) {
        return jdbc.queryForObject("select count(*) from " + table + " where id = ?", Integer.class, id) > 0;
    }

    private void callLog(long id, LocalDateTime at) {
        jdbc.update("insert into eh_ai_call_log (id, purpose, streamed, success, duration_ms, input_tokens, "
                + "output_tokens, occurred_at, created_at, updated_at, version) values (?, 'CHAT', false, true, 1, 1, 1, "
                + "?, ?, ?, 0)", id, at, at, at);
    }

    private void conversation(long id, LocalDateTime at) {
        jdbc.update("insert into eh_ai_conversation (id, user_id, title, message_count, input_tokens, output_tokens, "
                + "last_active_at, created_at, updated_at, version) values (?, 1, 't', 1, 0, 0, ?, ?, ?, 0)", id, at, at,
                at);
        jdbc.update("insert into eh_ai_message (id, conversation_id, seq, role, content, created_at, updated_at, "
                + "version) values (?, ?, 1, 'user', 'x', ?, ?, 0)", Ids.next(), id, at, at);
    }

    private void action(long id, String status, LocalDateTime at) {
        jdbc.update("insert into eh_ai_pending_action (id, tool, title, payload, permission, status, source, "
                + "expires_at, created_at, updated_at, version) values (?, 't', 't', '{}', 'x', ?, 'AGENT', ?, ?, ?, 0)",
                id, status, at, at, at);
    }

    @Test
    void oldAiRowsArePurgedByThePlatform() {
        long oldLog = Ids.next();
        long newLog = Ids.next();
        callLog(oldLog, ago(40));
        callLog(newLog, ago(1));
        long oldConversation = Ids.next();
        long newConversation = Ids.next();
        conversation(oldConversation, ago(200));
        conversation(newConversation, ago(1));
        long oldDone = Ids.next();
        long oldPending = Ids.next();
        action(oldDone, "EXPIRED", ago(100));
        action(oldPending, "PENDING", ago(100));

        retention.purgeAll();

        assertThat(exists("eh_ai_call_log", oldLog)).isFalse();
        assertThat(exists("eh_ai_call_log", newLog)).isTrue();
        assertThat(exists("eh_ai_conversation", oldConversation)).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from eh_ai_message where conversation_id = ?", Integer.class,
                oldConversation)).isZero();
        assertThat(exists("eh_ai_conversation", newConversation)).isTrue();
        assertThat(exists("eh_ai_pending_action", oldDone)).isFalse();
        assertThat(exists("eh_ai_pending_action", oldPending)).isTrue();
        jdbc.update("delete from eh_ai_pending_action where id = ?", oldPending);
        jdbc.update("delete from eh_ai_message where conversation_id = ?", newConversation);
        jdbc.update("delete from eh_ai_conversation where id = ?", newConversation);
    }
}
