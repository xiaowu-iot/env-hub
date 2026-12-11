package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 启动后在后台把推送目标里早期格式的秘密（{@code enc:v1:}，用 {@code integration.key} 加密）逐行转成主密钥加密
 * （{@code enc:v2:}，绑定行 ID）。转完以后 {@code integration.key} 就用不到了。
 * <p>
 * 每行按「原值没变才更新」写回，和页面上的修改不互相覆盖；解不开的行（缺旧密钥文件）跳过并记日志，
 * 这个目标在页面上重新填写密码、密钥后也就换成新格式了。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.INTEGRATION)
public class PushSecretUpgrade {

    private static final int BATCH = 200;

    private final PushTargetCodec codec;
    private final JdbcTemplate jdbc;

    public PushSecretUpgrade(PushTargetCodec codec, JdbcTemplate jdbc) {
        this.codec = codec;
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        Thread t = new Thread(() -> {
            try {
                run();
            } catch (RuntimeException e) {
                log.warn("推送目标旧格式密文转换失败：{}", e.toString());
            }
        }, "eh-push-secret-upgrade");
        t.setDaemon(true);
        t.start();
    }

    private record Row(long id, String config) {
    }

    /** 转换全部旧格式，返回转换的行数。 */
    public int run() {
        int done = 0;
        int failed = 0;
        long after = Long.MIN_VALUE;
        while (true) {
            List<Row> rows = jdbc.query("select id, config from eh_push_target where id > ? and config like ? "
                            + "order by id limit " + BATCH, (rs, i) -> new Row(rs.getLong("id"), rs.getString("config")),
                    after, "%enc:v1:%");
            for (Row r : rows) {
                after = r.id();
                try {
                    PushTarget t = new PushTarget();
                    t.setId(r.id());
                    t.setConfig(r.config());
                    String sealed = codec.write(codec.read(t), r.id());
                    done += jdbc.update("update eh_push_target set config = ? where id = ? and config = ?", sealed,
                            r.id(), r.config());
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("推送目标 {} 的旧格式密文解不开，跳过：{}", r.id(), e.getMessage());
                }
            }
            if (rows.size() < BATCH) {
                break;
            }
        }
        if (done > 0) {
            log.info("已把 {} 个推送目标的旧格式密文转成主密钥加密", done);
        }
        if (done > 0 && failed == 0) {
            log.info("推送目标里已经没有旧格式密文，integration.key 可以移走（先确认备份里也不再需要它）");
        }
        return done;
    }
}
