package io.github.xiaowuiot.env.access.crypto;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.xiaowuiot.env.access.registry.JdbcDeviceStore;
import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.access.store.Db;
import io.github.xiaowuiot.env.access.store.IoThreads;
import io.github.xiaowuiot.env.access.store.LoadLimiter;
import io.github.xiaowuiot.env.access.store.RetryingWrites;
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
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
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
 *   写库交给写库线程；写库失败按退避一直重试并打错误日志，写成功之前新密钥钉在内存里，缓存过期、被失效都不会读回旧密钥</li>
 * </ul>
 * 台账接口改了密钥后经 {@link io.github.xiaowuiot.env.core.device.DeviceDirectory#secretsOverridden} 立即失效，
 * 钉住还没写进库的新密钥一并放掉（以管理员的改动为准）。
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
    private final ExecutorService loader = JdbcDeviceStore.loaderPool("eh-key-load");
    private final LoadLimiter limiter = new LoadLimiter(JdbcDeviceStore.LOADS_PER_SECOND);
    private final AsyncLoadingCache<String, Entry> cache;
    private final RetryingWrites retries;
    /**
     * 内存里已经换上、库里还没写成功的密钥：缓存过期回源、被失效时都以它为准，写成功后才放开，
     * 免得写库失败或排队期间读回旧密钥（现场机已经在用新密钥，读回旧的数据就解不开）。
     */
    private final Map<String, Entry> pinned = new ConcurrentHashMap<>();

    public JdbcKeyVault(JdbcTemplate jdbc, TransactionOperations tx, SecretFields secrets, Clock clock,
                        Duration validity, Duration grace, AsyncWriter writer) {
        this(jdbc, tx, secrets, clock, validity, grace, writer, new RetryingWrites(writer));
    }

    /** @param retries 写库失败时的重试（测试里用短间隔） */
    public JdbcKeyVault(JdbcTemplate jdbc, TransactionOperations tx, SecretFields secrets, Clock clock,
                        Duration validity, Duration grace, AsyncWriter writer, RetryingWrites retries) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.secrets = secrets;
        this.clock = clock;
        this.validity = validity;
        this.grace = grace;
        this.retries = retries;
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
        Entry p = pinned.get(mn);
        if (p != null) {
            // 刚失效、正在回源：钉住的新密钥就是答案，IO 线程上也不用当成"没有密钥"
            return p;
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
        Entry p = pinned.get(mn);
        if (p != null) {
            return p;
        }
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
     * 现场机下一条加密报文马上就要用），写库排在写库线程里；写库失败按退避重试，写成功之前内存里钉住新密钥。
     */
    @Override
    public void put(String mn, String key, String skCreateTime) {
        Instant now = clock.instant();
        String fp = MasterKeyCipher.fingerprint(key);
        Entry e = new Entry(bytes(key), null, null, new KeyInfo(fp, skCreateTime, now, now.plus(validity)));
        pin(mn, e);
        retries.submit("保存密钥", mn, () -> pinned.get(mn) == e, () -> {
            Long dauId = dauId(mn);
            if (dauId == null) {
                // 登记已经删了：不用再写，按库里的（没有密钥）为准
                log.warn("数采仪 {} 没有登记，密钥没有保存", mn);
                return;
            }
            tx.executeWithoutResult(s -> {
                if (pinned.get(mn) != e) {
                    return;
                }
                jdbc.update("delete from eh_dau_key where dau_id = ?", dauId);
                insert(dauId, "INITIAL", key, fp, skCreateTime, null, null, now);
                insert(dauId, "CURRENT", key, fp, skCreateTime, now.plus(validity), null, now);
            });
        }, () -> unpin(mn, e));
    }

    /**
     * 换钥成功：原 CURRENT 变成 PREVIOUS（过渡期后失效），新密钥成为 CURRENT。现场机回 9012 时在 IO 线程上回调：
     * 内存先换上，写库排在写库线程里；写库失败按退避重试，写成功之前内存里钉住新密钥。
     */
    @Override
    public void rotate(String mn, String newKey, String skCreateTime) {
        Instant now = clock.instant();
        String fp = MasterKeyCipher.fingerprint(newKey);
        Entry old = entry(mn);
        Entry e = new Entry(bytes(newKey), old.current(), now.plus(grace),
                new KeyInfo(fp, skCreateTime, now, now.plus(validity)));
        pin(mn, e);
        retries.submit("保存新密钥", mn, () -> pinned.get(mn) == e, () -> {
            Long dauId = dauId(mn);
            if (dauId == null) {
                log.warn("数采仪 {} 没有登记，新密钥没有保存", mn);
                return;
            }
            tx.executeWithoutResult(s -> {
                if (pinned.get(mn) != e) {
                    // 排队期间台账改了密钥：以台账为准
                    return;
                }
                // 上一次尝试其实已经提交（只是没收到成功）时不再换一遍，免得把新密钥挤成上一把
                Integer done = jdbc.queryForObject("select count(*) from eh_dau_key where dau_id = ? "
                        + "and kind = 'CURRENT' and fingerprint = ?", Integer.class, dauId, fp);
                if (done != null && done > 0) {
                    return;
                }
                jdbc.update("delete from eh_dau_key where dau_id = ? and kind = 'PREVIOUS'", dauId);
                jdbc.update("update eh_dau_key set kind = 'PREVIOUS', retired_at = ?, updated_at = ?, "
                        + "version = version + 1 where dau_id = ? and kind = 'CURRENT'", Db.toDb(now.plus(grace)),
                        Db.toDb(now), dauId);
                insert(dauId, "CURRENT", newKey, fp, skCreateTime, now.plus(validity), null, now);
            });
        }, () -> unpin(mn, e));
    }

    /** 内存换上新密钥，写库成功前不让回源覆盖。 */
    private void pin(String mn, Entry e) {
        pinned.put(mn, e);
        cache.put(mn, CompletableFuture.completedFuture(e));
    }

    /** 写库成功（或者不用再写）：放开钉住的值，以库里的为准（期间有过失效、重新读到旧值的话也纠正过来）。 */
    private void unpin(String mn, Entry e) {
        if (pinned.remove(mn, e)) {
            invalidate(mn);
        }
    }

    /**
     * 台账里管理员重置、改了密钥：以台账为准。钉住的新密钥放掉（重试中的写库下一次尝试前发现不需要了，不再写），缓存失效。
     */
    public void dropPending(String mn) {
        if (pinned.remove(mn) != null) {
            log.info("数采仪 {} 的密钥在台账里改过，以台账为准，不再保存现场机换的那把", mn);
        }
        invalidate(mn);
    }

    /** 还有几台的新密钥没写进库（含正在重试的）。 */
    public int pendingWrites() {
        return pinned.size();
    }

    /** 保存新密钥累计失败了多少次（含重试）。 */
    public long writeFailures() {
        return retries.failures();
    }

    @Override
    public void remove(String mn) {
        pinned.remove(mn);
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
        retries.close();
        loader.shutdownNow();
    }
}
