package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 启动后在后台把旧格式的密文（{@code enc:v1:}，没有绑定行）逐行重新加密成 {@code enc:v2:}（绑定「表名|字段|行 ID」）。
 * <p>
 * 每行按「原值没变才更新」写回：接入节点、平台同时改了这一行的话以它们为准，多个节点同时跑也不会互相覆盖。
 * 解不开的行（主密钥不对、数据损坏）跳过并记日志，不影响其他行。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class SecretUpgradeJob {

    private static final int BATCH = 500;

    private final JdbcTemplate jdbc;
    private final SecretFields secrets;

    public SecretUpgradeJob(JdbcTemplate jdbc, SecretFields secrets) {
        this.jdbc = jdbc;
        this.secrets = secrets;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        Thread t = new Thread(() -> {
            try {
                run();
            } catch (RuntimeException e) {
                log.warn("旧格式密文转换失败：{}", e.toString());
            }
        }, "eh-secret-upgrade");
        t.setDaemon(true);
        t.start();
    }

    /** 转换全部旧格式密文，返回转换的行数。 */
    public int run() {
        int total = 0;
        for (SecretField f : SecretField.values()) {
            try {
                total += upgrade(f);
            } catch (DataAccessException e) {
                // 表不存在：这一项属于没有部署的模块（比如只装了平台、没有互联模块的转发表）
                log.debug("跳过 {}.{}：{}", f.table(), f.column(), e.getMessage());
            }
        }
        if (total > 0) {
            log.info("已把 {} 个旧格式密文重新加密成绑定行的新格式", total);
        }
        return total;
    }

    private record Row(long id, String value) {
    }

    private int upgrade(SecretField f) {
        int done = 0;
        long after = Long.MIN_VALUE;
        while (true) {
            List<Row> rows = jdbc.query("select id, " + f.column() + " v from " + f.table() + " where id > ? and "
                            + f.column() + " like 'enc:v1:%' order by id limit " + BATCH,
                    (rs, i) -> new Row(rs.getLong("id"), rs.getString("v")), after);
            for (Row r : rows) {
                after = r.id();
                try {
                    String sealed = secrets.seal(f, r.id(), secrets.open(f, r.id(), r.value()));
                    done += jdbc.update("update " + f.table() + " set " + f.column() + " = ? where id = ? and "
                            + f.column() + " = ?", sealed, r.id(), r.value());
                } catch (RuntimeException e) {
                    log.warn("{}.{} 第 {} 行的密文解不开，跳过：{}", f.table(), f.column(), r.id(), e.getMessage());
                }
            }
            if (rows.size() < BATCH) {
                return done;
            }
        }
    }
}
