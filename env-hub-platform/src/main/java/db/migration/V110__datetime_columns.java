package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.CRC32;

/**
 * 时间列从 TIMESTAMP(3) 改成 DATETIME(3)：MySQL 的 TIMESTAMP 只到 2038-01-19 03:14:07 UTC，
 * 密钥到期时间、设备寿命都可能越过这一天。约定不变：存 UTC 的本地时间。
 * <p>
 * MySQL 上 TIMESTAMP 转 DATETIME 时按会话时区换算一次；应用写入和这次迁移用同一个会话时区（连接参数
 * connectionTimeZone=UTC、forceConnectionTimeZoneToSession=true），库里的值原样保留。
 * <p>
 * MySQL 每张表一条 {@code ALTER TABLE ... MODIFY a, MODIFY b}：每条 ALTER 都可能整表重建，大表按列一条一条改要重建好几次。
 * H2 不支持一条 ALTER 里改多列，按列一条（H2 上两种类型本来就等价）。
 */
public class V110__datetime_columns extends BaseJavaMigration {

    /** 表 → 要改的列（列定义原样写进 MODIFY COLUMN），按表的创建顺序。 */
    static final Map<String, List<String>> COLUMNS = columns();

    private static Map<String, List<String>> columns() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("eh_org", List.of("created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_permission", List.of("created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_role", List.of("created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_user", List.of("locked_until DATETIME(3)", "last_login_at DATETIME(3)",
                "password_changed_at DATETIME(3)", "created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_auth_session", List.of("expires_at DATETIME(3) NOT NULL", "revoked_at DATETIME(3)",
                "last_used_at DATETIME(3)", "created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_login_log", List.of("created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_audit_log", List.of("created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_setting", List.of("created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_notify_channel", List.of("created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_notify_policy", List.of("created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_notify_record", List.of("sent_at DATETIME(3) NOT NULL", "created_at DATETIME(3) NOT NULL",
                "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_site", List.of("created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_dau", List.of("activated_at DATETIME(3)", "created_at DATETIME(3) NOT NULL",
                "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_dau_key", List.of("expires_at DATETIME(3)", "retired_at DATETIME(3)",
                "created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_instrument", List.of("installed_at DATETIME(3)", "created_at DATETIME(3) NOT NULL",
                "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_factor", List.of("created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_site_factor", List.of("created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_pending_device", List.of("first_seen DATETIME(3) NOT NULL", "last_seen DATETIME(3) NOT NULL",
                "created_at DATETIME(3) NOT NULL", "updated_at DATETIME(3) NOT NULL"));
        m.put("eh_device_state", List.of("last_seen DATETIME(3)", "connected_at DATETIME(3)",
                "last_rtd_at DATETIME(3)", "last_minute_at DATETIME(3)", "last_hour_at DATETIME(3)",
                "last_day_at DATETIME(3)", "key_expires_at DATETIME(3)", "boot_at DATETIME(3)",
                "updated_at DATETIME(3) NOT NULL", "decrypt_failed_at DATETIME(3)"));
        m.put("eh_online_log", List.of("online_at DATETIME(3) NOT NULL", "offline_at DATETIME(3)"));
        m.put("eh_command_record", List.of("sent_at DATETIME(3) NOT NULL", "accepted_at DATETIME(3)",
                "finished_at DATETIME(3)"));
        m.put("eh_raw_capture", List.of("started_at DATETIME(3) NOT NULL", "ends_at DATETIME(3) NOT NULL",
                "created_at DATETIME(3) NOT NULL"));
        m.put("eh_raw_frame", List.of("received_at DATETIME(3) NOT NULL"));
        return java.util.Collections.unmodifiableMap(m);
    }

    /**
     * 要执行的语句。
     *
     * @param mergePerTable true：每张表一条（MySQL）；false：每列一条（H2）
     */
    static List<String> statements(boolean mergePerTable) {
        List<String> out = new ArrayList<>();
        COLUMNS.forEach((table, cols) -> {
            if (mergePerTable) {
                StringBuilder sb = new StringBuilder("ALTER TABLE ").append(table);
                for (int i = 0; i < cols.size(); i++) {
                    sb.append(i == 0 ? " " : ", ").append("MODIFY COLUMN ").append(cols.get(i));
                }
                out.add(sb.toString());
            } else {
                cols.forEach(c -> out.add("ALTER TABLE " + table + " MODIFY COLUMN " + c));
            }
        });
        return out;
    }

    @Override
    public void migrate(Context context) throws SQLException {
        Connection c = context.getConnection();
        boolean h2 = c.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("h2");
        try (Statement st = c.createStatement()) {
            for (String sql : statements(!h2)) {
                st.execute(sql);
            }
        }
    }

    /** 按要改的列算校验和：以后改了这里，Flyway 校验能发现。 */
    @Override
    public Integer getChecksum() {
        CRC32 crc = new CRC32();
        crc.update(String.join("\n", statements(true)).getBytes(StandardCharsets.UTF_8));
        return (int) crc.getValue();
    }
}
