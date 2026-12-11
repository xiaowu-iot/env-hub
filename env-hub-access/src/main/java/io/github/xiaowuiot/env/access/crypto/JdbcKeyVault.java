package io.github.xiaowuiot.env.access.crypto;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.xiaowuiot.env.access.registry.JdbcDeviceStore;
import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.access.store.Db;
import io.github.xiaowuiot.env.access.store.IoThreads;
import io.github.xiaowuiot.env.access.store.LoadLimiter;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.device.KeyVault;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * 数据库里的密钥（{@code eh_dau_key}）：INITIAL 初始密钥、CURRENT 当前密钥、PREVIOUS 上一把（换钥过渡期）。
 * 库里只有主密钥加密后的密文（绑定所在行）；不打日志、不进异常信息。
 * <p>
 * 每条加密报文都要取密钥，Netty IO 线程上不能等数据库，也不该每帧都做一次 AES-GCM：
 * <ul>
 *   <li>按 MN 缓存解开后的密钥字节（内存里本来就要用明文），最多 10 万台，满了淘汰最近最少用的；
 *   {@value #TTL_SECONDS} 秒后再读时先给旧值、后台刷新</li>
 *   <li>没命中时在单独的线程池里查库，同一 MN 同时没命中只查一次；IO 线程上不等（先当没有密钥）</li>
 *   <li>现场机换钥成功（IO 线程上回调 {@link #rotate}）、赋码成功登记初始密钥（{@link #put}）：内存先换上，
 *   写库交给写库线程</li>
 * </ul>
 * 台账接口改了密钥后经 {@link io.github.xiaowuiot.env.core.device.DeviceDirectory#invalidate} 立即失效。
 */
@Slf4j
public final class JdbcKeyVault implements KeyVault, AutoCloseable {

    static final int TTL_SECONDS = 30;

    /** 一台的密钥：解开后的字节。没有密钥时 current 为空。 */
    private record Entry(byte[] current, byte[] previous, Instant previousUntil, KeyInfo info) {

        static final Entry NONE = new Entry(null, null, null, null);
    }

    private final JdbcTemplate jdbc;
    private final TransactionOperations tx;
    private final SecretFields secrets;
    private final Clock clock;
    private final Duration validity;
    private final Duration grace;
    private final AsyncWriter writer;
    private final ExecutorService loader = JdbcDeviceStore.loaderPool("eh-key-load");
    private final LoadLimiter limiter = new LoadLimiter(JdbcDeviceStore.LOADS_PER_SECOND);
    private final AsyncLoadingCache<String, Entry> cache;

    public JdbcKeyVault(JdbcTemplate jdbc, TransactionOperations tx, SecretFields secrets, Clock clock,
                        Duration validity, Duration grace, AsyncWriter writer) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.secrets = secrets;
        this.clock = clock;
        this.validity = validity;
        this.grace = grace;
        this.writer = writer;
        this.cache = Caffeine.newBuilder().maximumSize(100_000)
                .refreshAfterWrite(Duration.ofSeconds(TTL_SECONDS))
                .expireAfterAccess(Duration.ofMinutes(30))
                .executor(loader)
                .buildAsync(this::load);
    }

    public void invalidate(String mn) {
        // 正在加载的那次结果不会再放回缓存，下次读重新查库
        cache.synchronous().invalidate(mn);
    }

    /** 这台的密钥在内存里已经有确定的结果。 */
    public boolean known(String mn) {
        CompletableFuture<Entry> f = cache.getIfPresent(mn);
        return f != null && f.isDone() && !f.isCompletedExceptionally();
    }

    /** 后台加载这台的密钥（已有的不重复加载）。 */
    public CompletableFuture<?> prefetch(String mn) {
        CompletableFuture<Entry> f = cache.get(mn);
        f.whenComplete((v, e) -> {
            if (e != null) {
                cache.asMap().remove(mn, f);
            }
        });
        return f;
    }

    private Entry entry(String mn) {
        CompletableFuture<Entry> f = cache.getIfPresent(mn);
        if (f != null && f.isDone() && !f.isCompletedExceptionally()) {
            return f.join();
        }
        if (IoThreads.current()) {
            if (f == null && limiter.tryAcquire()) {
                prefetch(mn);
            }
            return Entry.NONE;
        }
        return IoThreads.await(f != null ? f : cache.get(mn), Entry.NONE);
    }

    private Entry load(String mn) {
        byte[][] current = {null};
        byte[][] previous = {null};
        Instant[] until = {null};
        KeyInfo[] info = {null};
        jdbc.query("select k.id, k.kind, k.key_enc, k.fingerprint, k.sk_create_time, k.expires_at, k.retired_at, "
                + "k.updated_at from eh_dau_key k join eh_dau d on d.id = k.dau_id where d.mn = ?", rs -> {
            String kind = rs.getString("kind");
            if ("CURRENT".equals(kind)) {
                current[0] = bytes(secrets.open(SecretField.DAU_KEY, rs.getLong("id"), rs.getString("key_enc")));
                info[0] = new KeyInfo(rs.getString("fingerprint"), rs.getString("sk_create_time"),
                        Db.time(rs, "updated_at"), Db.time(rs, "expires_at"));
            } else if ("PREVIOUS".equals(kind)) {
                previous[0] = bytes(secrets.open(SecretField.DAU_KEY, rs.getLong("id"), rs.getString("key_enc")));
                until[0] = Db.time(rs, "retired_at");
            }
        }, mn);
        if (current[0] == null) {
            return Entry.NONE;
        }
        return new Entry(current[0], previous[0], until[0], info[0]);
    }

    private static byte[] bytes(String key) {
        return key.getBytes(StandardCharsets.US_ASCII);
    }

    @Override
    public List<byte[]> keys(String mn) {
        Entry e = entry(mn);
        if (e.current() == null) {
            return List.of();
        }
        List<byte[]> out = new ArrayList<>(2);
        out.add(e.current().clone());
        if (e.previous() != null && e.previousUntil() != null && clock.instant().isBefore(e.previousUntil())) {
            out.add(e.previous().clone());
        }
        return out;
    }

    /**
     * 登记初始密钥：INITIAL 和 CURRENT 都换成它，不保留上一把。内存先换上（赋码成功的回调在 IO 线程上，
     * 现场机下一条加密报文马上就要用），写库排在写库线程里。
     */
    @Override
    public void put(String mn, String key, String skCreateTime) {
        Instant now = clock.instant();
        String fp = MasterKeyCipher.fingerprint(key);
        cache.put(mn, CompletableFuture.completedFuture(new Entry(bytes(key), null, null,
                new KeyInfo(fp, skCreateTime, now, now.plus(validity)))));
        writer.submit("保存密钥", () -> {
            Long dauId = dauId(mn);
            if (dauId == null) {
                log.warn("数采仪 {} 没有登记，密钥没有保存", mn);
                invalidate(mn);
                return;
            }
            tx.executeWithoutResult(s -> {
                jdbc.update("delete from eh_dau_key where dau_id = ?", dauId);
                insert(dauId, "INITIAL", key, fp, skCreateTime, null, null, now);
                insert(dauId, "CURRENT", key, fp, skCreateTime, now.plus(validity), null, now);
            });
            // 写完以库里的为准（期间有过失效、重新读到旧值的话也纠正过来）
            invalidate(mn);
        });
    }

    /**
     * 换钥成功：原 CURRENT 变成 PREVIOUS（过渡期后失效），新密钥成为 CURRENT。现场机回 9012 时在 IO 线程上回调：
     * 内存先换上，写库排在写库线程里。
     */
    @Override
    public void rotate(String mn, String newKey, String skCreateTime) {
        Instant now = clock.instant();
        String fp = MasterKeyCipher.fingerprint(newKey);
        Entry old = entry(mn);
        cache.put(mn, CompletableFuture.completedFuture(new Entry(bytes(newKey), old.current(), now.plus(grace),
                new KeyInfo(fp, skCreateTime, now, now.plus(validity)))));
        writer.submit("保存新密钥", () -> {
            Long dauId = dauId(mn);
            if (dauId == null) {
                log.warn("数采仪 {} 没有登记，新密钥没有保存", mn);
                return;
            }
            tx.executeWithoutResult(s -> {
                jdbc.update("delete from eh_dau_key where dau_id = ? and kind = 'PREVIOUS'", dauId);
                jdbc.update("update eh_dau_key set kind = 'PREVIOUS', retired_at = ?, updated_at = ?, "
                        + "version = version + 1 where dau_id = ? and kind = 'CURRENT'", Db.toDb(now.plus(grace)),
                        Db.toDb(now), dauId);
                insert(dauId, "CURRENT", newKey, fp, skCreateTime, now.plus(validity), null, now);
            });
            invalidate(mn);
        });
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

    @Override
    public void close() {
        loader.shutdownNow();
    }
}
