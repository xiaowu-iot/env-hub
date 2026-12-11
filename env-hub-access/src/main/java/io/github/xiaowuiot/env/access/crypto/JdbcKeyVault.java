package io.github.xiaowuiot.env.access.crypto;

import io.github.xiaowuiot.env.access.store.Db;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.device.KeyVault;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 数据库里的密钥（{@code eh_dau_key}）：INITIAL 初始密钥、CURRENT 当前密钥、PREVIOUS 上一把（换钥过渡期）。
 * 库里只有主密钥加密后的密文，取用时才解开；不打日志、不进异常信息。
 * <p>
 * 每条加密报文都要取密钥：按 MN 缓存密文（{@value #TTL_SECONDS} 秒），台账接口改了密钥后经
 * {@link io.github.xiaowuiot.env.core.device.DeviceDirectory#invalidate} 立即失效。
 */
public final class JdbcKeyVault implements KeyVault {

    static final int TTL_SECONDS = 30;

    /** 缓存的是密文和所在行的 ID（解密时校验行）。 */
    private record Entry(String current, long currentId, String previous, long previousId, Instant previousUntil,
                         KeyInfo info, long expiresAt) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionOperations tx;
    private final SecretFields secrets;
    private final Clock clock;
    private final Duration validity;
    private final Duration grace;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();
    /** 失效的代数：每次 {@link #invalidate} 加一 */
    private final AtomicLong generation = new AtomicLong();

    public JdbcKeyVault(JdbcTemplate jdbc, TransactionOperations tx, SecretFields secrets, Clock clock,
                        Duration validity, Duration grace) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.secrets = secrets;
        this.clock = clock;
        this.validity = validity;
        this.grace = grace;
    }

    public void invalidate(String mn) {
        generation.incrementAndGet();
        cache.remove(mn);
    }

    private Entry entry(String mn) {
        long now = System.nanoTime();
        Entry e = cache.get(mn);
        if (e != null && e.expiresAt - now > 0) {
            return e;
        }
        long gen = generation.get();
        Entry fresh = load(mn, now + Duration.ofSeconds(TTL_SECONDS).toNanos());
        if (cache.size() > 100_000) {
            cache.clear();
        }
        // 读库期间有过失效（台账刚重置 / 登记了密钥）：读到的可能是旧密钥，不放进缓存，否则要等过期才用上新密钥，
        // 这段时间里现场机按新密钥发的数据都解不开
        cache.compute(mn, (k, old) -> generation.get() == gen ? fresh : old);
        return fresh;
    }

    private Entry load(String mn, long expiresAt) {
        String[] current = {null};
        String[] previous = {null};
        long[] ids = {0, 0};
        Instant[] until = {null};
        KeyInfo[] info = {null};
        jdbc.query("select k.id, k.kind, k.key_enc, k.fingerprint, k.sk_create_time, k.expires_at, k.retired_at, k.updated_at "
                + "from eh_dau_key k join eh_dau d on d.id = k.dau_id where d.mn = ?", rs -> {
            String kind = rs.getString("kind");
            if ("CURRENT".equals(kind)) {
                current[0] = rs.getString("key_enc");
                ids[0] = rs.getLong("id");
                info[0] = new KeyInfo(rs.getString("fingerprint"), rs.getString("sk_create_time"),
                        Db.time(rs, "updated_at"), Db.time(rs, "expires_at"));
            } else if ("PREVIOUS".equals(kind)) {
                previous[0] = rs.getString("key_enc");
                ids[1] = rs.getLong("id");
                until[0] = Db.time(rs, "retired_at");
            }
        }, mn);
        if (current[0] == null) {
            return new Entry(null, 0, null, 0, null, null, expiresAt);
        }
        return new Entry(current[0], ids[0], previous[0], ids[1], until[0], info[0], expiresAt);
    }

    @Override
    public List<byte[]> keys(String mn) {
        Entry e = entry(mn);
        if (e.current() == null) {
            return List.of();
        }
        List<byte[]> out = new ArrayList<>(2);
        out.add(secrets.open(SecretField.DAU_KEY, e.currentId(), e.current()).getBytes(StandardCharsets.US_ASCII));
        if (e.previous() != null && e.previousUntil() != null && clock.instant().isBefore(e.previousUntil())) {
            out.add(secrets.open(SecretField.DAU_KEY, e.previousId(), e.previous()).getBytes(StandardCharsets.US_ASCII));
        }
        return out;
    }

    /** 登记初始密钥：INITIAL 和 CURRENT 都换成它，不保留上一把。 */
    @Override
    public void put(String mn, String key, String skCreateTime) {
        Long dauId = dauId(mn);
        if (dauId == null) {
            throw new IllegalStateException("数采仪 " + mn + " 没有登记，不能保存密钥");
        }
        Instant now = clock.instant();
        String fp = MasterKeyCipher.fingerprint(key);
        tx.executeWithoutResult(s -> {
            jdbc.update("delete from eh_dau_key where dau_id = ?", dauId);
            insert(dauId, "INITIAL", key, fp, skCreateTime, null, null, now);
            insert(dauId, "CURRENT", key, fp, skCreateTime, now.plus(validity), null, now);
        });
        invalidate(mn);
    }

    /** 换钥成功：原 CURRENT 变成 PREVIOUS（过渡期后失效），新密钥成为 CURRENT。 */
    @Override
    public void rotate(String mn, String newKey, String skCreateTime) {
        Long dauId = dauId(mn);
        if (dauId == null) {
            throw new IllegalStateException("数采仪 " + mn + " 没有登记，不能保存密钥");
        }
        Instant now = clock.instant();
        String fp = MasterKeyCipher.fingerprint(newKey);
        tx.executeWithoutResult(s -> {
            jdbc.update("delete from eh_dau_key where dau_id = ? and kind = 'PREVIOUS'", dauId);
            jdbc.update("update eh_dau_key set kind = 'PREVIOUS', retired_at = ?, updated_at = ?, version = version + 1 "
                    + "where dau_id = ? and kind = 'CURRENT'", Db.toDb(now.plus(grace)), Db.toDb(now), dauId);
            insert(dauId, "CURRENT", newKey, fp, skCreateTime, now.plus(validity), null, now);
        });
        invalidate(mn);
    }

    @Override
    public void remove(String mn) {
        Long dauId = dauId(mn);
        if (dauId != null) {
            jdbc.update("delete from eh_dau_key where dau_id = ?", dauId);
        }
        invalidate(mn);
    }

    @Override
    public Optional<KeyInfo> info(String mn) {
        return Optional.ofNullable(entry(mn).info());
    }

    private void insert(long dauId, String kind, String key, String fingerprint, String skCreateTime,
                        Instant expiresAt, Instant retiredAt, Instant now) {
        long id = Ids.next();
        String sealed = secrets.seal(SecretField.DAU_KEY, id, key);
        jdbc.update("insert into eh_dau_key (id, dau_id, kind, key_enc, fingerprint, sk_create_time, expires_at, "
                        + "retired_at, created_by, created_at, updated_at, version) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)",
                id, dauId, kind, sealed, fingerprint, skCreateTime, Db.toDb(expiresAt), Db.toDb(retiredAt),
                "system", Db.toDb(now), Db.toDb(now));
    }

    private Long dauId(String mn) {
        List<Long> ids = jdbc.queryForList("select id from eh_dau where mn = ?", Long.class, mn);
        return ids.isEmpty() ? null : ids.get(0);
    }
}
