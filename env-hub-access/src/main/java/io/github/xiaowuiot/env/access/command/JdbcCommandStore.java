package io.github.xiaowuiot.env.access.command;

import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.access.store.Db;
import io.netty.util.concurrent.FastThreadLocalThread;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 命令记录写 {@code eh_command_record}。写库排在接入层的写库队列里，保证先插入、后更新；
 * 从接口线程下发时等插入完成再返回，接口返回的命令 ID 马上就能查到。
 */
@Slf4j
public final class JdbcCommandStore implements CommandStore {

    private final JdbcTemplate jdbc;
    private final AsyncWriter writer;

    public JdbcCommandStore(JdbcTemplate jdbc, AsyncWriter writer) {
        this.jdbc = jdbc;
        this.writer = writer;
    }

    @Override
    public void sent(NewCommand c) {
        Future<?> f = writer.submit("写命令记录", () -> jdbc.update(
                "insert into eh_command_record (id, dau_id, mn, cn, std_version, payload, status, attempts, data_count, "
                        + "source, operator, sent_at) values (?, ?, ?, ?, ?, ?, 'SENT', 0, 0, ?, ?, ?)",
                c.id(), c.dauId(), c.mn(), c.cn(), c.version(), json(c.payload()), c.source(),
                Db.cut(c.operator(), 64), Db.toDb(c.sentAt())));
        if (!(Thread.currentThread() instanceof FastThreadLocalThread)) {
            // 不在 Netty IO 线程里（接口、定时任务）：等插入完成
            try {
                f.get(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException e) {
                log.warn("等命令记录写库超时：{}", e.toString());
            }
        }
    }

    @Override
    public void finished(Finished r) {
        writer.submit("更新命令记录", () -> jdbc.update(
                "update eh_command_record set qn = ?, status = ?, qn_rtn = ?, exe_rtn = ?, attempts = ?, data_count = ?, "
                        + "error = ?, accepted_at = ?, finished_at = ? where id = ?",
                r.qn(), r.status(), r.qnRtn(), r.exeRtn(), r.attempts(), r.dataCount(), Db.cut(r.error(), 500),
                Db.toDb(r.acceptedAt()), Db.toDb(r.finishedAt()), r.id()));
    }

    /** 参数是「字段 → 字符串」，自己拼 JSON，不为这点事引 JSON 库。 */
    static String json(Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder("{");
        params.forEach((k, v) -> {
            if (sb.length() > 1) {
                sb.append(',');
            }
            quote(sb, k);
            sb.append(':');
            if (v == null) {
                sb.append("null");
            } else {
                quote(sb, v);
            }
        });
        return sb.append('}').toString();
    }

    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
