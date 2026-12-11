package io.github.xiaowuiot.env.access.crypto;

import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.access.store.RetryingWrites;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.transaction.support.TransactionOperations;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 换钥后写库失败：按退避重试；写成功之前缓存过期、被失效都读不回旧密钥；库恢复后写进去，再以库里的为准。
 */
class KeyWriteRetryTest {

    static final String MN = "010000A8900016F000169DC0";
    static final String OLD = "1234567890abcdef";
    static final String NEW = "abcdefghijklmnop";

    @TempDir
    Path dir;

    /** 假的 eh_dau_key：kind → (行 ID, 密文, 指纹)。 */
    record Row(long id, String keyEnc, String fingerprint) {
    }

    @Test
    void rotatedKeyStaysPinnedUntilWritten() {
        SecretFields secrets = new SecretFields(new MasterKeyCipher(dir.resolve("master.key")));
        Map<String, Row> rows = new ConcurrentHashMap<>();
        rows.put("CURRENT", new Row(10, secrets.seal(SecretField.DAU_KEY, 10, OLD), MasterKeyCipher.fingerprint(OLD)));
        AtomicBoolean failing = new AtomicBoolean();
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            public void query(String sql, RowCallbackHandler rch, Object... args) throws DataAccessException {
                for (Map.Entry<String, Row> e : rows.entrySet()) {
                    try {
                        ResultSet rs = mock(ResultSet.class);
                        when(rs.getString("kind")).thenReturn(e.getKey());
                        when(rs.getLong("id")).thenReturn(e.getValue().id());
                        when(rs.getString("key_enc")).thenReturn(e.getValue().keyEnc());
                        when(rs.getString("fingerprint")).thenReturn(e.getValue().fingerprint());
                        rch.processRow(rs);
                    } catch (SQLException ex) {
                        throw new IllegalStateException(ex);
                    }
                }
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
                return (List<T>) List.of(1L);
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
                Row current = rows.get("CURRENT");
                return (T) Integer.valueOf(current != null && current.fingerprint().equals(args[1]) ? 1 : 0);
            }

            @Override
            public int update(String sql, Object... args) {
                if (failing.get()) {
                    throw new DataAccessResourceFailureException("数据库连不上");
                }
                if (sql.startsWith("delete from eh_dau_key where dau_id = ? and kind = 'PREVIOUS'")) {
                    rows.remove("PREVIOUS");
                } else if (sql.startsWith("update eh_dau_key set kind = 'PREVIOUS'")) {
                    Row current = rows.remove("CURRENT");
                    if (current != null) {
                        rows.put("PREVIOUS", current);
                    }
                } else if (sql.startsWith("insert into eh_dau_key")) {
                    rows.put((String) args[2], new Row((Long) args[0], (String) args[3], (String) args[4]));
                }
                return 1;
            }
        };
        try (AsyncWriter writer = new AsyncWriter("test-db");
             RetryingWrites retries = new RetryingWrites(writer, Duration.ofMillis(20), Duration.ofMillis(80));
             JdbcKeyVault vault = new JdbcKeyVault(jdbc, TransactionOperations.withoutTransaction(), secrets,
                     Clock.systemUTC(), Duration.ofDays(90), Duration.ofHours(24), writer, retries)) {
            assertThat(first(vault)).isEqualTo(OLD);

            failing.set(true);
            vault.rotate(MN, NEW, "20261211080000000");
            assertThat(first(vault)).isEqualTo(NEW);
            await().atMost(Duration.ofSeconds(5)).until(() -> retries.failures() >= 3);
            // 缓存过期回源 / 台账失效：库里还是旧密钥，但新密钥钉在内存里
            vault.invalidate(MN);
            assertThat(first(vault)).isEqualTo(NEW);
            assertThat(vault.keys(MN)).hasSize(2);
            assertThat(open(secrets, rows.get("CURRENT"))).isEqualTo(OLD);
            assertThat(vault.pendingWrites()).isEqualTo(1);

            // 库恢复：重试写进去，放开钉住的值，再读就是库里的
            failing.set(false);
            await().atMost(Duration.ofSeconds(5)).until(() -> vault.pendingWrites() == 0);
            assertThat(open(secrets, rows.get("CURRENT"))).isEqualTo(NEW);
            assertThat(open(secrets, rows.get("PREVIOUS"))).isEqualTo(OLD);
            assertThat(retries.pending()).isZero();
            vault.invalidate(MN);
            assertThat(first(vault)).isEqualTo(NEW);
        }
    }

    /** 初始密钥（赋码后登记）：同样钉住、重试。 */
    @Test
    void initialKeyRetriedUntilWritten() {
        SecretFields secrets = new SecretFields(new MasterKeyCipher(dir.resolve("master.key")));
        Map<String, Row> rows = new ConcurrentHashMap<>();
        AtomicBoolean failing = new AtomicBoolean(true);
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            public void query(String sql, RowCallbackHandler rch, Object... args) throws DataAccessException {
                for (Map.Entry<String, Row> e : rows.entrySet()) {
                    try {
                        ResultSet rs = mock(ResultSet.class);
                        when(rs.getString("kind")).thenReturn(e.getKey());
                        when(rs.getLong("id")).thenReturn(e.getValue().id());
                        when(rs.getString("key_enc")).thenReturn(e.getValue().keyEnc());
                        rch.processRow(rs);
                    } catch (SQLException ex) {
                        throw new IllegalStateException(ex);
                    }
                }
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
                return (List<T>) List.of(1L);
            }

            @Override
            public int update(String sql, Object... args) {
                if (failing.get()) {
                    throw new DataAccessResourceFailureException("数据库连不上");
                }
                if (sql.startsWith("delete from eh_dau_key where dau_id = ?")) {
                    rows.clear();
                } else if (sql.startsWith("insert into eh_dau_key")) {
                    rows.put((String) args[2], new Row((Long) args[0], (String) args[3], (String) args[4]));
                }
                return 1;
            }
        };
        try (AsyncWriter writer = new AsyncWriter("test-db");
             RetryingWrites retries = new RetryingWrites(writer, Duration.ofMillis(20), Duration.ofMillis(80));
             JdbcKeyVault vault = new JdbcKeyVault(jdbc, TransactionOperations.withoutTransaction(), secrets,
                     Clock.systemUTC(), Duration.ofDays(90), Duration.ofHours(24), writer, retries)) {
            vault.put(MN, NEW, null);
            await().atMost(Duration.ofSeconds(5)).until(() -> retries.failures() >= 2);
            vault.invalidate(MN);
            assertThat(first(vault)).isEqualTo(NEW);
            failing.set(false);
            await().atMost(Duration.ofSeconds(5)).until(() -> vault.pendingWrites() == 0);
            assertThat(open(secrets, rows.get("CURRENT"))).isEqualTo(NEW);
            assertThat(open(secrets, rows.get("INITIAL"))).isEqualTo(NEW);
        }
    }

    private static String open(SecretFields secrets, Row row) {
        return secrets.open(SecretField.DAU_KEY, row.id(), row.keyEnc());
    }

    private static String first(JdbcKeyVault vault) {
        return new String(vault.keys(MN).get(0), StandardCharsets.US_ASCII);
    }

    /** 钉住期间管理员在台账里重置了密钥：以台账为准，放掉钉住的新密钥，库恢复后也不再写回去。 */
    @Test
    void ledgerResetWinsOverPendingRotation() {
        SecretFields secrets = new SecretFields(new MasterKeyCipher(dir.resolve("master.key")));
        Map<String, Row> rows = new ConcurrentHashMap<>();
        rows.put("CURRENT", new Row(10, secrets.seal(SecretField.DAU_KEY, 10, OLD), MasterKeyCipher.fingerprint(OLD)));
        AtomicBoolean failing = new AtomicBoolean(true);
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            public void query(String sql, RowCallbackHandler rch, Object... args) throws DataAccessException {
                for (Map.Entry<String, Row> e : rows.entrySet()) {
                    try {
                        ResultSet rs = mock(ResultSet.class);
                        when(rs.getString("kind")).thenReturn(e.getKey());
                        when(rs.getLong("id")).thenReturn(e.getValue().id());
                        when(rs.getString("key_enc")).thenReturn(e.getValue().keyEnc());
                        when(rs.getString("fingerprint")).thenReturn(e.getValue().fingerprint());
                        rch.processRow(rs);
                    } catch (SQLException ex) {
                        throw new IllegalStateException(ex);
                    }
                }
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
                return (List<T>) List.of(1L);
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
                Row current = rows.get("CURRENT");
                return (T) Integer.valueOf(current != null && current.fingerprint().equals(args[1]) ? 1 : 0);
            }

            @Override
            public int update(String sql, Object... args) {
                if (failing.get()) {
                    throw new DataAccessResourceFailureException("数据库连不上");
                }
                if (sql.startsWith("delete from eh_dau_key where dau_id = ? and kind = 'PREVIOUS'")) {
                    rows.remove("PREVIOUS");
                } else if (sql.startsWith("update eh_dau_key set kind = 'PREVIOUS'")) {
                    Row current = rows.remove("CURRENT");
                    if (current != null) {
                        rows.put("PREVIOUS", current);
                    }
                } else if (sql.startsWith("insert into eh_dau_key")) {
                    rows.put((String) args[2], new Row((Long) args[0], (String) args[3], (String) args[4]));
                }
                return 1;
            }
        };
        try (AsyncWriter writer = new AsyncWriter("test-db");
             RetryingWrites retries = new RetryingWrites(writer, Duration.ofMillis(20), Duration.ofMillis(80));
             JdbcKeyVault vault = new JdbcKeyVault(jdbc, TransactionOperations.withoutTransaction(), secrets,
                     Clock.systemUTC(), Duration.ofDays(90), Duration.ofHours(24), writer, retries)) {
            vault.rotate(MN, NEW, "20261211080000000");
            await().atMost(Duration.ofSeconds(5)).until(() -> retries.failures() >= 2);
            assertThat(vault.pendingWrites()).isEqualTo(1);

            // 管理员在台账里把当前密钥重置成初始密钥（平台写库、事务提交后通知接入层）
            rows.clear();
            rows.put("CURRENT", new Row(20, secrets.seal(SecretField.DAU_KEY, 20, OLD),
                    MasterKeyCipher.fingerprint(OLD)));
            vault.dropPending(MN);
            assertThat(vault.pendingWrites()).isZero();
            assertThat(first(vault)).isEqualTo(OLD);

            failing.set(false);
            await().atMost(Duration.ofSeconds(5)).until(() -> retries.pending() == 0);
            assertThat(rows).containsOnlyKeys("CURRENT");
            assertThat(open(secrets, rows.get("CURRENT"))).isEqualTo(OLD);
            vault.invalidate(MN);
            assertThat(first(vault)).isEqualTo(OLD);
        }
    }
}
