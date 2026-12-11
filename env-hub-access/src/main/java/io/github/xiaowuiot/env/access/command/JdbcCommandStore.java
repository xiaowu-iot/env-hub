package io.github.xiaowuiot.env.access.command;

import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.access.store.Db;
import io.github.xiaowuiot.env.core.common.Ids;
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
    public void progress(Progress p) {
        writer.submit("更新命令进度", () -> jdbc.update(
                "update eh_command_record set qn = coalesce(?, qn), status = ?, qn_rtn = coalesce(?, qn_rtn), "
                        + "data_count = ?, accepted_at = coalesce(?, accepted_at) where id = ? "
                        + "and status in ('SENT', 'ACCEPTED', 'RECEIVING')",
                p.qn(), p.status(), p.qnRtn(), p.dataCount(), Db.toDb(p.acceptedAt()), p.id()));
    }

    @Override
    public void event(Event e) {
        writer.submit("写命令时间线", () -> jdbc.update(
                "insert into eh_command_event (id, command_id, at, kind, summary, data) values (?, ?, ?, ?, ?, ?)",
                Ids.next(), e.commandId(), Db.toDb(e.at()), e.kind(), Db.cut(e.summary(), 255),
                e.data() == null || e.data().isEmpty() ? null : json(e.data())));
    }

    /** 执行成功后同步台账：只改有值的字段，取值不是数字的不写。 */
    @Override
    public void applied(String mn, String cn, Map<String, String> params, Long clockOffsetMs) {
        writer.submit("同步数采仪档案", () -> {
            switch (cn) {
                case "1000" -> {
                    Integer over = number(params.get("OverTime"));
                    Integer re = number(params.get("ReCount"));
                    if (over != null && re != null) {
                        jdbc.update("update eh_dau set timeout_sec = ?, retries = ?, version = version + 1 where mn = ?",
                                over, re, mn);
                    }
                }
                case "1062" -> {
                    Integer v = number(params.get("RtdInterval"));
                    if (v != null) {
                        jdbc.update("update eh_dau set rtd_interval = ?, version = version + 1 where mn = ?", v, mn);
                    }
                }
                case "1064" -> {
                    Integer v = number(params.get("MinInterval"));
                    if (v != null) {
                        jdbc.update("update eh_dau set min_interval = ?, version = version + 1 where mn = ?", v, mn);
                    }
                }
                default -> {
                }
            }
            if (clockOffsetMs != null) {
                jdbc.update("update eh_device_state set clock_offset_ms = ? where dau_id in "
                        + "(select id from eh_dau where mn = ?)", clockOffsetMs, mn);
            }
        });
    }

    private static Integer number(String s) {
        try {
            return s == null ? null : Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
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
