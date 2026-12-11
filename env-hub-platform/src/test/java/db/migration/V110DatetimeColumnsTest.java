package db.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V110 时间列改类型：MySQL 每张表一条 ALTER（多个 MODIFY），H2 每列一条；在 H2 上跑完整迁移，历史表里是 Java 迁移。
 */
class V110DatetimeColumnsTest {

    @Test
    void mysqlMergesColumnsPerTable() {
        List<String> merged = V110__datetime_columns.statements(true);
        assertThat(merged).hasSize(V110__datetime_columns.COLUMNS.size());
        assertThat(merged).contains("ALTER TABLE eh_org MODIFY COLUMN created_at DATETIME(3) NOT NULL, "
                + "MODIFY COLUMN updated_at DATETIME(3) NOT NULL");
        String state = merged.stream().filter(s -> s.startsWith("ALTER TABLE eh_device_state ")).findFirst()
                .orElseThrow();
        assertThat(state.split("MODIFY COLUMN", -1)).hasSize(11);
        assertThat(state).contains("decrypt_failed_at DATETIME(3)");
        // 和原来逐列的写法覆盖同样的 68 列
        int columns = V110__datetime_columns.COLUMNS.values().stream().mapToInt(List::size).sum();
        assertThat(columns).isEqualTo(68);
        assertThat(V110__datetime_columns.statements(false)).hasSize(68)
                .allSatisfy(s -> assertThat(s).doesNotContain(","));
    }

    @Test
    void checksumIsStable() {
        assertThat(new V110__datetime_columns().getChecksum()).isEqualTo(new V110__datetime_columns().getChecksum())
                .isNotNull();
    }

    @Test
    void runsOnH2() {
        DriverManagerDataSource ds = new DriverManagerDataSource("jdbc:h2:mem:v110-test;MODE=MySQL;"
                + "DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").outOfOrder(true).load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Map<String, Object> row = jdbc.queryForMap("select \"type\", \"success\", \"checksum\" "
                + "from \"flyway_schema_history\" where \"version\" = '110'");
        assertThat(row.get("type")).isEqualTo("JDBC");
        assertThat(row.get("success")).isEqualTo(Boolean.TRUE);
        assertThat(row.get("checksum")).isEqualTo(new V110__datetime_columns().getChecksum());
        // 改过的列照常可写
        jdbc.update("update eh_dau set updated_at = ? where 1 = 0", java.time.LocalDateTime.of(2100, 1, 1, 0, 0));
    }
}
