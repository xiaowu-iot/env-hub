package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.platform.common.PlatformError;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 通知渠道配置在库里的存法：整份配置是一列 JSON，其中的秘密字段（机器人 / Webhook 地址、加签密钥、请求头值）
 * 用主密钥加密成 {@code enc:v2:}，附加认证数据绑定渠道的行 ID，把密文挪到别的渠道解不开。
 * <p>
 * 早期版本存的是明文：读的时候照样能用，启动后由后台任务逐行加密（按「原值没变才更新」写回，和页面上的修改不互相覆盖）。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class NotifyChannelCodec {

    static final String ENC_PREFIX = "enc:v2:";
    private static final int BATCH = 200;

    private final JsonMapper json;
    private final SecretFields secrets;
    private final JdbcTemplate jdbc;

    public NotifyChannelCodec(JsonMapper json, SecretFields secrets, JdbcTemplate jdbc) {
        this.json = json;
        this.secrets = secrets;
        this.jdbc = jdbc;
    }

    /** 存库：秘密字段加密，绑定这个渠道的行 ID。 */
    public String write(ChannelConfig config, long channelId) {
        return json.writeValueAsString(config.mapSecrets(v -> v == null || v.isEmpty() ? v
                : secrets.seal(SecretField.NOTIFY_CHANNEL_SECRET, channelId, v)));
    }

    /** 读库：秘密字段解成明文（发送、改配置时用）；旧的明文原样返回。 */
    public ChannelConfig read(long channelId, String stored) {
        ChannelConfig raw;
        try {
            raw = json.readValue(stored, ChannelConfig.class);
        } catch (RuntimeException e) {
            throw BizException.i18n(PlatformError.NOTIFY_CHANNEL_INVALID, "platform.notify.configCorrupt");
        }
        return raw.mapSecrets(v -> v != null && v.startsWith(ENC_PREFIX)
                ? secrets.open(SecretField.NOTIFY_CHANNEL_SECRET, channelId, v) : v);
    }

    public ChannelConfig read(NotifyChannel c) {
        return read(c.getId(), c.getConfig());
    }

    /** 这份配置里还有没加密的秘密字段。 */
    boolean hasPlaintext(String stored) {
        ChannelConfig raw = json.readValue(stored, ChannelConfig.class);
        AtomicBoolean plain = new AtomicBoolean();
        raw.mapSecrets(v -> {
            if (v != null && !v.isEmpty() && !v.startsWith(ENC_PREFIX)) {
                plain.set(true);
            }
            return v;
        });
        return plain.get();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        Thread t = new Thread(() -> {
            try {
                upgrade();
            } catch (RuntimeException e) {
                log.warn("通知渠道明文配置加密失败：{}", e.toString());
            }
        }, "eh-notify-secret-upgrade");
        t.setDaemon(true);
        t.start();
    }

    private record Row(long id, String config) {
    }

    /** 把还存着明文秘密的渠道逐行加密，返回加密的行数。 */
    public int upgrade() {
        int done = 0;
        long after = Long.MIN_VALUE;
        while (true) {
            List<Row> rows = jdbc.query("select id, config from eh_notify_channel where id > ? order by id limit "
                    + BATCH, (rs, i) -> new Row(rs.getLong("id"), rs.getString("config")), after);
            for (Row r : rows) {
                after = r.id();
                try {
                    if (!hasPlaintext(r.config())) {
                        continue;
                    }
                    String sealed = write(read(r.id(), r.config()), r.id());
                    done += jdbc.update("update eh_notify_channel set config = ? where id = ? and config = ?",
                            sealed, r.id(), r.config());
                } catch (RuntimeException e) {
                    log.warn("通知渠道 {} 的配置无法加密，跳过：{}", r.id(), e.getMessage());
                }
            }
            if (rows.size() < BATCH) {
                break;
            }
        }
        if (done > 0) {
            log.info("已把 {} 个通知渠道配置里的明文地址、密钥加密存库", done);
        }
        return done;
    }
}
