package io.github.xiaowuiot.env.access.registry;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.access.store.RetryingWrites;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 改访问密码后写库失败：按退避重试；写成功之前缓存过期、被失效都读不回旧密码；库恢复后写进去，再以库里的为准。
 */
class PasswordWriteRetryTest {

    static final String MN = "88888880000000000000000002";

    @TempDir
    Path dir;

    @Test
    void newPasswordStaysPinnedUntilWritten() {
        SecretFields secrets = new SecretFields(new MasterKeyCipher(dir.resolve("master.key")));
        AtomicReference<String> stored = new AtomicReference<>("123456");
        AtomicBoolean failing = new AtomicBoolean();
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
                return (List<T>) List.of(new DeviceProfile(1L, MN, stored.get(), EncryptMode.NONE, null, null, null,
                        null, false, DauStatus.ACTIVE, null, Instant.now()));
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
                return (List<T>) List.of(1L);
            }

            @Override
            public <T> List<T> queryForList(String sql, Class<T> elementType) {
                return List.of();
            }

            @Override
            public int update(String sql, Object... args) {
                if (failing.get()) {
                    throw new DataAccessResourceFailureException("数据库连不上");
                }
                if (sql.startsWith("update eh_dau set password_enc")) {
                    stored.set(secrets.open(SecretField.DAU_PASSWORD, 1L, (String) args[0]));
                }
                return 1;
            }
        };
        try (AsyncWriter writer = new AsyncWriter("test-db");
             RetryingWrites retries = new RetryingWrites(writer, Duration.ofMillis(20), Duration.ofMillis(80));
             JdbcDeviceStore store = new JdbcDeviceStore(jdbc, secrets, Clock.systemUTC(), writer, retries)) {
            assertThat(store.find(MN).orElseThrow().password()).isEqualTo("123456");

            failing.set(true);
            store.passwordChanged(MN, "654321");
            assertThat(store.find(MN).orElseThrow().password()).isEqualTo("654321");
            await().atMost(Duration.ofSeconds(5)).until(() -> retries.failures() >= 3);
            // 缓存过期回源 / 台账失效：库里还是旧密码，但新密码钉在内存里
            store.invalidate(MN);
            assertThat(store.find(MN).orElseThrow().password()).isEqualTo("654321");
            assertThat(stored.get()).isEqualTo("123456");
            assertThat(store.pendingPasswordWrites()).isEqualTo(1);

            failing.set(false);
            await().atMost(Duration.ofSeconds(5)).until(() -> store.pendingPasswordWrites() == 0);
            assertThat(stored.get()).isEqualTo("654321");
            store.invalidate(MN);
            assertThat(store.find(MN).orElseThrow().password()).isEqualTo("654321");
        }
    }

    /** 写库期间又改了一次：只写最后一次的密码，前一次的不再重试。 */
    @Test
    void laterChangeSupersedesPendingWrite() {
        SecretFields secrets = new SecretFields(new MasterKeyCipher(dir.resolve("master.key")));
        AtomicReference<String> stored = new AtomicReference<>("123456");
        AtomicBoolean failing = new AtomicBoolean(true);
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
                return (List<T>) List.of(new DeviceProfile(1L, MN, stored.get(), EncryptMode.NONE, null, null, null,
                        null, false, DauStatus.ACTIVE, null, Instant.now()));
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
                return (List<T>) List.of(1L);
            }

            @Override
            public <T> List<T> queryForList(String sql, Class<T> elementType) {
                return List.of();
            }

            @Override
            public int update(String sql, Object... args) {
                if (failing.get()) {
                    throw new DataAccessResourceFailureException("数据库连不上");
                }
                if (sql.startsWith("update eh_dau set password_enc")) {
                    stored.set(secrets.open(SecretField.DAU_PASSWORD, 1L, (String) args[0]));
                }
                return 1;
            }
        };
        try (AsyncWriter writer = new AsyncWriter("test-db");
             RetryingWrites retries = new RetryingWrites(writer, Duration.ofMillis(20), Duration.ofMillis(80));
             JdbcDeviceStore store = new JdbcDeviceStore(jdbc, secrets, Clock.systemUTC(), writer, retries)) {
            store.passwordChanged(MN, "111111");
            await().atMost(Duration.ofSeconds(5)).until(() -> retries.failures() >= 1);
            store.passwordChanged(MN, "222222");
            failing.set(false);
            await().atMost(Duration.ofSeconds(5)).until(() -> retries.pending() == 0);
            assertThat(stored.get()).isEqualTo("222222");
            assertThat(store.find(MN).orElseThrow().password()).isEqualTo("222222");
        }
    }

    /**
     * 钉住期间管理员在台账里重置了密码：以台账为准，接入层放掉钉住的值，库恢复后也不再把现场机改的那个写回去。
     */
    @Test
    void ledgerResetWinsOverPendingWrite() {
        SecretFields secrets = new SecretFields(new MasterKeyCipher(dir.resolve("master.key")));
        AtomicReference<String> stored = new AtomicReference<>("123456");
        AtomicBoolean failing = new AtomicBoolean(true);
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
                return (List<T>) List.of(new DeviceProfile(1L, MN, stored.get(), EncryptMode.NONE, null, null, null,
                        null, false, DauStatus.ACTIVE, null, Instant.now()));
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
                return (List<T>) List.of(1L);
            }

            @Override
            public <T> List<T> queryForList(String sql, Class<T> elementType) {
                return List.of();
            }

            @Override
            public int update(String sql, Object... args) {
                if (failing.get()) {
                    throw new DataAccessResourceFailureException("数据库连不上");
                }
                if (sql.startsWith("update eh_dau set password_enc")) {
                    stored.set(secrets.open(SecretField.DAU_PASSWORD, 1L, (String) args[0]));
                }
                return 1;
            }
        };
        List<String> overridden = new java.util.concurrent.CopyOnWriteArrayList<>();
        try (AsyncWriter writer = new AsyncWriter("test-db");
             RetryingWrites retries = new RetryingWrites(writer, Duration.ofMillis(20), Duration.ofMillis(80));
             JdbcDeviceStore store = new JdbcDeviceStore(jdbc, secrets, Clock.systemUTC(), writer, retries)) {
            store.onSecretsOverridden(overridden::add);
            store.passwordChanged(MN, "654321");
            await().atMost(Duration.ofSeconds(5)).until(() -> retries.failures() >= 2);
            assertThat(store.pendingPasswordWrites()).isEqualTo(1);

            // 管理员在台账里把密码改成了 999999（平台写库成功、事务提交后通知接入层）
            stored.set("999999");
            store.secretsOverridden(MN);
            assertThat(store.pendingPasswordWrites()).isZero();
            assertThat(overridden).containsExactly(MN);
            assertThat(store.find(MN).orElseThrow().password()).isEqualTo("999999");

            failing.set(false);
            await().atMost(Duration.ofSeconds(5)).until(() -> retries.pending() == 0);
            assertThat(stored.get()).isEqualTo("999999");
            store.invalidate(MN);
            assertThat(store.find(MN).orElseThrow().password()).isEqualTo("999999");
        }
    }
}
