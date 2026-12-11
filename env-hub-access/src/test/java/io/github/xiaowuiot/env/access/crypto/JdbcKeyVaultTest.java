package io.github.xiaowuiot.env.access.crypto;

import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.transaction.support.TransactionOperations;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 密钥缓存：读库期间台账改了密钥（提交后失效），这次读到的旧密钥不能留在缓存里
 */
class JdbcKeyVaultTest {

    static final String MN = "010000A8900016F000169DC0";
    static final String OLD = "1234567890abcdef";
    static final String NEW = "abcdefghijklmnop";

    @TempDir
    Path dir;

    @Test
    void keyReadDuringInvalidationIsNotCached() {
        SecretFields secrets = new SecretFields(new MasterKeyCipher(dir.resolve("master.key")));
        // 模拟的行 ID 是 0（ResultSet.getLong 的默认值）
        String[] stored = {secrets.seal(SecretField.DAU_KEY, 0, OLD)};
        Runnable[] duringLoad = {null};
        AtomicInteger loads = new AtomicInteger();
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            public void query(String sql, RowCallbackHandler rch, Object... args) throws DataAccessException {
                loads.incrementAndGet();
                String seen = stored[0];
                Runnable r = duringLoad[0];
                duringLoad[0] = null;
                if (r != null) {
                    // 这次查询读到旧行之后，平台提交了新密钥并让缓存失效
                    r.run();
                }
                try {
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getString("kind")).thenReturn("CURRENT");
                    when(rs.getString("key_enc")).thenReturn(seen);
                    when(rs.getString("fingerprint")).thenReturn("00000000");
                    rch.processRow(rs);
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        JdbcKeyVault vault = new JdbcKeyVault(jdbc, TransactionOperations.withoutTransaction(), secrets,
                Clock.systemUTC(), Duration.ofDays(90), Duration.ofHours(24), new AsyncWriter("test-db"));
        duringLoad[0] = () -> {
            stored[0] = secrets.seal(SecretField.DAU_KEY, 0, NEW);
            vault.invalidate(MN);
        };

        assertThat(first(vault)).isEqualTo(OLD);
        assertThat(first(vault)).isEqualTo(NEW);
        assertThat(first(vault)).isEqualTo(NEW);
        // 第二次重新读库，第三次才走缓存
        assertThat(loads).hasValue(2);
    }

    private static String first(JdbcKeyVault vault) {
        return new String(vault.keys(MN).get(0), StandardCharsets.US_ASCII);
    }
}
