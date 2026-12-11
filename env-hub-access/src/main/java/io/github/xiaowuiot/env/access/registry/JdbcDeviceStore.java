package io.github.xiaowuiot.env.access.registry;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.access.store.Db;
import io.github.xiaowuiot.env.access.store.IoThreads;
import io.github.xiaowuiot.env.access.store.LoadLimiter;
import io.github.xiaowuiot.env.access.store.RetryingWrites;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 数据库台账的数采仪登记：读 {@code eh_dau}（连站点表取站点名、组织），写识别到的版本、自动建档、联网激活，
 * 未登记和待激活设备写 {@code eh_pending_device}。只依赖 JdbcTemplate，只开接入角色的节点也用它。
 * <p>
 * 每条上行报文都要查档案，Netty IO 线程上不能等数据库：
 * <ul>
 *   <li>按 MN 缓存（查不到的也缓存），最多 {@value #MAX_CACHED} 条，满了淘汰最近最少用的；{@value #TTL_SECONDS} 秒后
 *   再读时先给旧值、后台刷新</li>
 *   <li>没命中时在单独的线程池里查库，同一 MN 同时没命中只查一次；IO 线程上不等，先当"还没查到"
 *   （接入层的 {@link ProfileGate} 会把这条连接的报文先挂起，查到再放行）；别的线程上等查完</li>
 *   <li>IO 线程上触发的查库每秒有上限，换着 MN 刷报文的打不到数据库</li>
 *   <li>自动建档、赋码失败的回滚在 IO 线程上只改内存，写库交给写库线程</li>
 *   <li>现场机改了访问密码：新密码钉在内存里，写库失败按退避重试，写成功前回源也用新密码</li>
 * </ul>
 * 台账接口改了之后调 {@link #invalidate} 立即失效（同一进程），分开部署的节点靠刷新同步。
 * 访问密码在库里是密文，缓存里是明文、不打日志。
 * <p>
 * 未登记设备每来一帧都要计数：先在内存里攒着，每 {@value #FLUSH_SECONDS} 秒批量写一次，不让刷报文的连接把数据库拖垮。
 */
@Slf4j
public final class JdbcDeviceStore implements DeviceStore, AutoCloseable {

    static final int TTL_SECONDS = 30;
    static final int FLUSH_SECONDS = 5;
    static final int REFRESH_MINUTES = 10;
    static final int MAX_CACHED = 100_000;
    /** IO 线程上每秒最多触发多少次查库（缓存里没有的 MN） */
    public static final int LOADS_PER_SECOND = 200;
    private static final int MAX_FRAME_CHARS = 4096;
    /** eh_pending_device.mn 的列宽 */
    static final int MAX_MN_CHARS = 24;

    private static final String SELECT = "select d.id, d.mn, d.password_enc, d.encrypt_mode, d.site_id, s.name site_name, "
            + "s.org_id, d.detected_version, d.auto_created, d.status, d.hw_sn, d.created_at "
            + "from eh_dau d left join eh_site s on s.id = d.site_id ";

    /** 未登记设备在内存里攒着的计数，定时写库。 */
    private static final class Seen {
        String remote;
        String policy;
        Instant last;
        long count;
        String frame;
    }

    private final JdbcTemplate jdbc;
    private final SecretFields secrets;
    private final Clock clock;
    private final AsyncWriter writer;
    private final ExecutorService loader;
    private final AsyncLoadingCache<String, Optional<DeviceProfile>> cache;
    private final LoadLimiter limiter = new LoadLimiter(LOADS_PER_SECOND);
    private final Map<String, Seen> seen = new HashMap<>();
    private final Set<String> knownPending = ConcurrentHashMap.newKeySet();
    /** 待激活列表里已有的硬件序号（库里的 + 新来的），判断列表满没满用 */
    private final Set<String> knownActivations = ConcurrentHashMap.newKeySet();
    private final Map<String, ActivationSeen> activationSeen = new HashMap<>();
    private volatile int maxActivations = 10_000;
    /** 台账里自动建档的数采仪数（启动时、定时从库里读，自动建档时加一） */
    private final java.util.concurrent.atomic.AtomicInteger autoCreated = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.ScheduledExecutorService flusher;
    private volatile boolean pendingLoaded;
    private final List<Consumer<String>> invalidationListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<Consumer<String>> overrideListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final RetryingWrites retries;
    /**
     * 现场机已经改好、库里还没写成功的访问密码：回源读到的档案用它覆盖密码，写成功后才放开，
     * 免得缓存过期读回旧密码、现场机用新密码上报被拒。
     */
    private final Map<String, String> pinnedPasswords = new ConcurrentHashMap<>();

    public JdbcDeviceStore(JdbcTemplate jdbc, SecretFields secrets, Clock clock, AsyncWriter writer) {
        this(jdbc, secrets, clock, writer, new RetryingWrites(writer));
    }

    /** @param retries 写库失败时的重试（测试里用短间隔） */
    public JdbcDeviceStore(JdbcTemplate jdbc, SecretFields secrets, Clock clock, AsyncWriter writer,
                           RetryingWrites retries) {
        this.jdbc = jdbc;
        this.secrets = secrets;
        this.clock = clock;
        this.writer = writer;
        this.retries = retries;
        this.loader = loaderPool("eh-device-load");
        this.cache = Caffeine.newBuilder().maximumSize(MAX_CACHED)
                .refreshAfterWrite(Duration.ofSeconds(TTL_SECONDS))
                .expireAfterAccess(Duration.ofMinutes(30))
                .executor(loader)
                .buildAsync(this::load);
        this.flusher = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "eh-pending-flush");
            t.setDaemon(true);
            return t;
        });
        flusher.execute(this::loadPendingQuietly);
        flusher.scheduleWithFixedDelay(this::flushSeen, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS);
        // 平台按保留期删掉的未登记、待激活记录：定时按库里的重新对一遍，免得内存里的名单只增不减、一直按"满了"处理
        flusher.scheduleWithFixedDelay(this::refreshKnownQuietly, REFRESH_MINUTES, REFRESH_MINUTES, TimeUnit.MINUTES);
    }

    /** 查库用的线程池：几个线程、有界队列，排满了的加载直接失败（下一帧再试）。 */
    public static ExecutorService loaderPool(String name) {
        return new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(10_000), r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    /** 失效时顺带通知别的缓存（密钥、抓包任务）。 */
    public void onInvalidate(Consumer<String> listener) {
        invalidationListeners.add(listener);
    }

    /** 台账改了访问密码或密钥时顺带通知（密钥库丢掉没写进库的新密钥）。 */
    public void onSecretsOverridden(Consumer<String> listener) {
        overrideListeners.add(listener);
    }

    // ---------------- 档案 ----------------

    @Override
    public Optional<DeviceProfile> find(String mn) {
        if (mn == null || mn.isEmpty()) {
            return Optional.empty();
        }
        CompletableFuture<Optional<DeviceProfile>> f = cache.getIfPresent(mn);
        if (f != null && f.isDone() && !f.isCompletedExceptionally()) {
            return f.join();
        }
        if (IoThreads.current()) {
            // IO 线程上不等：后台加载（每秒有上限），这一次先当没查到
            if (f == null && limiter.tryAcquire()) {
                prefetch(mn);
            }
            return Optional.empty();
        }
        return IoThreads.await(f != null ? f : cache.get(mn), Optional.empty());
    }

    @Override
    public boolean known(String mn) {
        if (mn == null || mn.isEmpty()) {
            return true;
        }
        CompletableFuture<Optional<DeviceProfile>> f = cache.getIfPresent(mn);
        return f != null && f.isDone() && !f.isCompletedExceptionally();
    }

    @Override
    public CompletableFuture<?> prefetch(String mn) {
        CompletableFuture<Optional<DeviceProfile>> f = cache.get(mn);
        // 加载失败（数据库连不上、队列满）不留在缓存里，下一帧再试
        f.whenComplete((v, e) -> {
            if (e != null) {
                cache.asMap().remove(mn, f);
            }
        });
        return f;
    }

    /** 直接查库，不走缓存（非 IO 线程用，比如启动时预登记）。 */
    public Optional<DeviceProfile> loadNow(String mn) {
        return load(mn);
    }

    private Optional<DeviceProfile> load(String mn) {
        List<DeviceProfile> list = jdbc.query(SELECT + "where d.mn = ?", mapper(), mn);
        if (list.isEmpty()) {
            return Optional.empty();
        }
        String pw = pinnedPasswords.get(mn);
        return Optional.of(pw == null ? list.get(0) : list.get(0).withPassword(pw));
    }

    private RowMapper<DeviceProfile> mapper() {
        return (rs, i) -> new DeviceProfile(rs.getLong("id"), rs.getString("mn"),
                secrets.open(SecretField.DAU_PASSWORD, rs.getLong("id"), rs.getString("password_enc")),
                encrypt(rs.getString("encrypt_mode")), Db.longOrNull(rs, "site_id"), rs.getString("site_name"),
                Db.longOrNull(rs, "org_id"), rs.getString("detected_version"), rs.getBoolean("auto_created"),
                status(rs.getString("status")), rs.getString("hw_sn"), Db.time(rs, "created_at"));
    }

    private static EncryptMode encrypt(String s) {
        try {
            return s == null ? EncryptMode.NONE : EncryptMode.valueOf(s.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return EncryptMode.NONE;
        }
    }

    private static DauStatus status(String s) {
        try {
            return s == null ? DauStatus.ACTIVE : DauStatus.valueOf(s.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return DauStatus.ACTIVE;
        }
    }

    /** 缓存里换上新值（自动建档、回滚时 IO 线程上只改内存）。正在加载的、刚失效的都被覆盖。 */
    private void cachePut(String mn, Optional<DeviceProfile> profile) {
        cache.put(mn, CompletableFuture.completedFuture(profile));
    }

    @Override
    public int count() {
        Integer n = jdbc.queryForObject("select count(*) from eh_dau where mn is not null", Integer.class);
        return n == null ? 0 : n;
    }

    @Override
    public int count(Predicate<Long> orgFilter) {
        int[] total = {0};
        jdbc.query("select s.org_id, count(*) n from eh_dau d left join eh_site s on s.id = d.site_id "
                + "where d.mn is not null group by s.org_id", rs -> {
            if (orgFilter.test(Db.longOrNull(rs, "org_id"))) {
                total[0] += rs.getInt("n");
            }
        });
        return total[0];
    }

    @Override
    public void invalidate(String mn) {
        if (mn != null) {
            // 正在加载的那次结果不会再放回缓存（Caffeine 保证），下次读重新查库
            cache.synchronous().invalidate(mn);
            for (Consumer<String> l : invalidationListeners) {
                l.accept(mn);
            }
        }
    }

    /**
     * 台账里管理员改了访问密码或密钥：以台账为准。钉住的新密码放掉（重试中的写库下一次尝试前发现不需要了，不再写），
     * 密钥库同样处理，再失效缓存按库里的重新加载。
     */
    @Override
    public void secretsOverridden(String mn) {
        if (mn == null) {
            return;
        }
        if (pinnedPasswords.remove(mn) != null) {
            log.info("数采仪 {} 的访问密码在台账里改过，以台账为准，不再保存现场机改的那个", mn);
        }
        for (Consumer<String> l : overrideListeners) {
            l.accept(mn);
        }
        invalidate(mn);
    }

    @Override
    public void detected(String mn, String version) {
        Optional<DeviceProfile> p = find(mn);
        if (p.isEmpty() || version.equals(p.get().detectedVersion())) {
            return;
        }
        DeviceProfile updated = p.get().withDetectedVersion(version);
        // 只在缓存里还是这一份时替换（期间失效过就不动，下次读会重新查库）
        cache.asMap().computeIfPresent(mn, (k, old) -> old.isDone() && !old.isCompletedExceptionally()
                && old.join().filter(x -> x.dauId() == updated.dauId()).isPresent()
                ? CompletableFuture.completedFuture(Optional.of(updated)) : old);
        writer.submit("记录识别到的版本", () -> jdbc.update(
                "update eh_dau set detected_version = ?, updated_at = ? where id = ?",
                version, Db.toDb(clock.instant()), updated.dauId()));
    }

    @Override
    public DeviceProfile register(Registration r) {
        // 重新登记以这次给的密码为准
        pinnedPasswords.remove(r.mn());
        Instant now = clock.instant();
        Optional<DeviceProfile> old = load(r.mn());
        long id = old.map(DeviceProfile::dauId).orElseGet(Ids::next);
        String pw = r.password() == null || r.password().isEmpty() ? null
                : secrets.seal(SecretField.DAU_PASSWORD, id, r.password());
        EncryptMode encrypt = r.encrypt() == null ? EncryptMode.NONE : r.encrypt();
        DauStatus status = r.status() == null ? DauStatus.ACTIVE : r.status();
        if (old.isPresent()) {
            jdbc.update("update eh_dau set password_enc = ?, encrypt_mode = ?, site_id = coalesce(?, site_id), "
                            + "auto_created = ?, status = ?, updated_at = ?, version = version + 1 where id = ?",
                    pw, encrypt.name(), r.siteId(), r.auto(), status.name(), Db.toDb(now), id);
        } else {
            insert(id, r.mn(), r.siteId(), pw, encrypt, status, r.auto(), now);
        }
        registeredPending(r.mn(), now);
        invalidate(r.mn());
        return find(r.mn()).orElseThrow();
    }

    private void insert(long id, String mn, Long siteId, String sealedPassword, EncryptMode encrypt, DauStatus status,
                        boolean auto, Instant now) {
        jdbc.update("insert into eh_dau (id, site_id, mn, protocol_version, password_enc, encrypt_mode, status, "
                        + "unknown_factor_policy, auto_created, created_at, updated_at, version) "
                        + "values (?, ?, ?, 'AUTO', ?, ?, ?, 'KEEP', ?, ?, ?, 0)",
                id, siteId, mn, sealedPassword, encrypt.name(), status.name(), auto, Db.toDb(now), Db.toDb(now));
    }

    private void registeredPending(String mn, Instant now) {
        jdbc.update("update eh_pending_device set status = 'REGISTERED', updated_at = ? "
                + "where kind = 'UNKNOWN' and mn = ?", Db.toDb(now), mn);
        knownPending.remove(mn);
    }

    /**
     * 自动建档：内存里马上有档案（后面的报文直接通过），写库交给写库线程。写库失败（比如同时在台账里登记了同一个 MN）
     * 时让缓存失效，下次按库里的为准。
     */
    @Override
    public DeviceProfile autoCreate(String mn, String password) {
        Instant now = clock.instant();
        long id = Ids.next();
        DeviceProfile p = new DeviceProfile(id, mn, password, EncryptMode.NONE, null, null, null, null, true,
                DauStatus.ACTIVE, null, now);
        autoCreated.incrementAndGet();
        cachePut(mn, Optional.of(p));
        writer.submit("自动建档", () -> {
            try {
                insert(id, mn, null, password == null || password.isEmpty() ? null
                        : secrets.seal(SecretField.DAU_PASSWORD, id, password), EncryptMode.NONE, DauStatus.ACTIVE,
                        true, now);
                registeredPending(mn, now);
            } catch (RuntimeException e) {
                log.warn("自动建档 {} 写库失败，按库里的档案为准：{}", mn, e.toString());
                invalidate(mn);
            }
        });
        return p;
    }

    /**
     * 现场机的访问密码改好了：内存里马上换上新密码，写库排进写库线程。写库失败按退避一直重试（打错误日志），
     * 写成功之前新密码钉在内存里，缓存过期、被失效后回源读到的档案都用新密码。
     */
    @Override
    public void passwordChanged(String mn, String password) {
        if (mn == null || mn.isEmpty() || password == null || password.isEmpty()) {
            return;
        }
        pinnedPasswords.put(mn, password);
        cache.asMap().computeIfPresent(mn, (k, old) -> old.isDone() && !old.isCompletedExceptionally()
                && old.join().isPresent() ? CompletableFuture.completedFuture(old.join().map(p -> p.withPassword(password)))
                : old);
        retries.submit("保存新访问密码", mn, () -> password.equals(pinnedPasswords.get(mn)), () -> {
            List<Long> ids = jdbc.queryForList("select id from eh_dau where mn = ?", Long.class, mn);
            if (ids.isEmpty()) {
                // 登记已经删了或者 MN 改了：不用再写
                log.warn("数采仪 {} 已不在台账里，新访问密码没有保存", mn);
                return;
            }
            if (!password.equals(pinnedPasswords.get(mn))) {
                // 排队期间台账改了密码：以台账为准
                return;
            }
            long id = ids.get(0);
            jdbc.update("update eh_dau set password_enc = ?, updated_at = ?, version = version + 1 where id = ?",
                    secrets.seal(SecretField.DAU_PASSWORD, id, password), Db.toDb(clock.instant()), id);
        }, () -> {
            if (pinnedPasswords.remove(mn, password)) {
                invalidate(mn);
            }
        });
    }

    /** 还有几台的新访问密码没写进库（含正在重试的）。 */
    public int pendingPasswordWrites() {
        return pinnedPasswords.size();
    }

    /** 保存新访问密码累计失败了多少次（含重试）。 */
    public long passwordWriteFailures() {
        return retries.failures();
    }

    @Override
    public void restore(DeviceProfile p) {
        pinnedPasswords.remove(p.mn());
        Runnable write = () -> {
            jdbc.update("update eh_dau set password_enc = ?, encrypt_mode = ?, site_id = ?, auto_created = ?, "
                            + "status = ?, hw_sn = ?, updated_at = ?, version = version + 1 where id = ?",
                    p.password() == null || p.password().isEmpty() ? null
                            : secrets.seal(SecretField.DAU_PASSWORD, p.dauId(), p.password()),
                    p.encrypt().name(), p.siteId(), p.autoCreated(), p.status().name(), p.hardwareSn(),
                    Db.toDb(clock.instant()), p.dauId());
            invalidate(p.mn());
        };
        if (IoThreads.current()) {
            // 赋码失败的回滚在 IO 线程上（9012 在那里完成）：内存先恢复，写库排队
            cachePut(p.mn(), Optional.of(p));
            writer.submit("恢复登记", write);
        } else {
            write.run();
        }
    }

    @Override
    public boolean remove(String mn) {
        pinnedPasswords.remove(mn);
        if (IoThreads.current()) {
            cachePut(mn, Optional.empty());
            writer.submit("删除登记", () -> removeNow(mn));
            return true;
        }
        return removeNow(mn);
    }

    private boolean removeNow(String mn) {
        jdbc.update("delete from eh_dau_key where dau_id in (select id from eh_dau where mn = ?)", mn);
        int n = jdbc.update("delete from eh_dau where mn = ?", mn);
        invalidate(mn);
        return n > 0;
    }

    @Override
    public DeviceRef resolve(String mn) {
        return find(mn).map(JdbcDeviceStore::ref).orElseGet(() -> DeviceRef.unregistered(mn == null ? "" : mn));
    }

    @Override
    public Optional<DeviceRef> findByDau(long dauId) {
        List<DeviceProfile> list = jdbc.query(SELECT + "where d.id = ?", mapper(), dauId);
        return list.stream().filter(p -> p.mn() != null).findFirst().map(JdbcDeviceStore::ref);
    }

    private static DeviceRef ref(DeviceProfile p) {
        return new DeviceRef(p.mn(), p.dauId(), p.siteId(), p.siteName(), p.orgId());
    }

    // ---------------- 未登记设备 ----------------

    private void loadPending() {
        if (pendingLoaded) {
            return;
        }
        synchronized (knownPending) {
            if (!pendingLoaded) {
                knownPending.addAll(jdbc.queryForList(
                        "select mn from eh_pending_device where kind = 'UNKNOWN' and mn is not null", String.class));
                knownActivations.addAll(jdbc.queryForList(
                        "select hw_sn from eh_pending_device where kind = 'ACTIVATION' and hw_sn is not null", String.class));
                autoCreated.set(countAutoCreated());
                pendingLoaded = true;
            }
        }
    }

    /** 按库里的未登记、待激活记录重新对一遍内存名单（还攒着没写库的保留）。 */
    void refreshKnown() {
        Set<String> unknown = new java.util.HashSet<>(jdbc.queryForList(
                "select mn from eh_pending_device where kind = 'UNKNOWN' and mn is not null", String.class));
        Set<String> activations = new java.util.HashSet<>(jdbc.queryForList(
                "select hw_sn from eh_pending_device where kind = 'ACTIVATION' and hw_sn is not null", String.class));
        synchronized (seen) {
            unknown.addAll(seen.keySet());
        }
        synchronized (activationSeen) {
            activations.addAll(activationSeen.keySet());
        }
        knownPending.retainAll(unknown);
        knownActivations.retainAll(activations);
        autoCreated.set(countAutoCreated());
    }

    private int countAutoCreated() {
        try {
            Integer n = jdbc.queryForObject("select count(*) from eh_dau where auto_created = true", Integer.class);
            return n == null ? 0 : n;
        } catch (RuntimeException e) {
            log.warn("读取自动建档数失败：{}", e.toString());
            return autoCreated.get();
        }
    }

    @Override
    public int autoCreatedCount() {
        return autoCreated.get();
    }

    private void refreshKnownQuietly() {
        try {
            refreshKnown();
        } catch (RuntimeException e) {
            log.warn("刷新未登记、待激活名单失败：{}", e.toString());
        }
    }

    private void loadPendingQuietly() {
        try {
            loadPending();
        } catch (RuntimeException e) {
            log.warn("读取未登记设备列表失败：{}", e.toString());
        }
    }

    @Override
    public boolean acceptsUnknown(String mn) {
        if (!pendingLoaded && !IoThreads.current()) {
            // 启动时已经在后台读了；IO 线程上不等，用已经读到的（还没读完时按列表未满算）
            loadPending();
        }
        return knownPending.contains(mn) || knownPending.size() < MAX_PENDING;
    }

    @Override
    public boolean seenUnknown(String mn, String remoteAddress, String policy, String lastFrame) {
        if (mn == null || mn.length() > MAX_MN_CHARS || !acceptsUnknown(mn)) {
            // 超过库里 MN 列宽的写不进去（标准里 MN 最长 24 位），不记
            return false;
        }
        boolean first = knownPending.add(mn);
        synchronized (seen) {
            Seen s = seen.computeIfAbsent(mn, k -> new Seen());
            s.remote = remoteAddress != null ? remoteAddress : s.remote;
            s.policy = policy;
            s.last = clock.instant();
            s.count++;
            if (lastFrame != null) {
                s.frame = lastFrame.length() > MAX_FRAME_CHARS ? lastFrame.substring(0, MAX_FRAME_CHARS) : lastFrame;
            }
        }
        return first;
    }

    /** 把攒着的未登记设备计数写库（定时调用，测试里可以直接调）。 */
    public void flushSeen() {
        flushActivations();
        Map<String, Seen> batch;
        synchronized (seen) {
            if (seen.isEmpty()) {
                return;
            }
            batch = new HashMap<>(seen);
            seen.clear();
        }
        writer.submit("记录未登记设备", () -> batch.forEach((mn, s) -> {
            try {
                writeSeen(mn, s);
            } catch (RuntimeException e) {
                // 一台写失败不影响同一批的其他设备
                log.warn("记录未登记设备 {} 失败：{}", mn, e.toString());
            }
        }));
    }

    private void writeSeen(String mn, Seen s) {
        int n = jdbc.update("update eh_pending_device set remote_addr = coalesce(?, remote_addr), policy = ?, "
                        + "last_seen = ?, frame_count = frame_count + ?, last_frame = coalesce(?, last_frame), "
                        + "updated_at = ?, version = version + 1 where kind = 'UNKNOWN' and mn = ?",
                Db.cut(s.remote, 64), s.policy, Db.toDb(s.last), s.count, s.frame, Db.toDb(s.last), mn);
        if (n == 0) {
            jdbc.update("insert into eh_pending_device (id, kind, mn, remote_addr, policy, first_seen, last_seen, "
                            + "frame_count, last_frame, status, created_at, updated_at, version) "
                            + "values (?, 'UNKNOWN', ?, ?, ?, ?, ?, ?, ?, 'NEW', ?, ?, 0)",
                    Ids.next(), mn, Db.cut(s.remote, 64), s.policy, Db.toDb(s.last), Db.toDb(s.last), s.count,
                    s.frame, Db.toDb(s.last), Db.toDb(s.last));
        }
    }

    @Override
    public List<PendingDevice> pending() {
        return jdbc.query("select mn, remote_addr, policy, first_seen, last_seen, frame_count from eh_pending_device "
                        + "where kind = 'UNKNOWN' and status = 'NEW' order by first_seen limit 1000",
                (rs, i) -> new PendingDevice(rs.getString("mn"), rs.getString("remote_addr"), rs.getString("policy"),
                        Db.time(rs, "first_seen"), Db.time(rs, "last_seen"), rs.getLong("frame_count")));
    }

    // ---------------- 待激活 ----------------

    /** 待激活列表最多记多少个硬件序号，0 表示不限。 */
    public void setMaxPendingActivations(int max) {
        this.maxActivations = Math.max(0, max);
    }

    /**
     * 现场机发来 1001：内存里攒着（同一硬件序号只留最新一条、累计次数），和未登记设备一起每 {@value #FLUSH_SECONDS} 秒写一次库，
     * 不让刷 1001 的连接每帧排一次写库。列表满了、又是新的硬件序号时不记。
     */
    @Override
    public boolean activationRequested(CommandGateway.ActivationCandidate c) {
        if (c.hardwareSn() == null) {
            return false;
        }
        String sn = Db.cut(c.hardwareSn(), 64);
        if (!knownActivations.contains(sn) && maxActivations > 0 && knownActivations.size() >= maxActivations) {
            return false;
        }
        knownActivations.add(sn);
        synchronized (activationSeen) {
            ActivationSeen a = activationSeen.computeIfAbsent(sn, k -> new ActivationSeen());
            a.candidate = c;
            a.count++;
        }
        return true;
    }

    /** 攒着的一个硬件序号：最新一次的 1001 和累计次数。 */
    private static final class ActivationSeen {
        CommandGateway.ActivationCandidate candidate;
        long count;
    }

    private void flushActivations() {
        Map<String, ActivationSeen> batch;
        synchronized (activationSeen) {
            if (activationSeen.isEmpty()) {
                return;
            }
            batch = new HashMap<>(activationSeen);
            activationSeen.clear();
        }
        writer.submit("记录待激活设备", () -> batch.forEach((sn, a) -> {
            try {
                writeActivation(a.candidate, a.count);
            } catch (RuntimeException e) {
                log.warn("记录待激活设备 {} 失败：{}", sn, e.toString());
            }
        }));
    }

    private void writeActivation(CommandGateway.ActivationCandidate c, long count) {
        Instant now = clock.instant();
        String mac = Db.cut(String.join(",", c.macs()), 128);
        // 激活过的设备又发 1001（被重置）：重新进待激活；忽略过的保持忽略
        int n = jdbc.update("update eh_pending_device set cpuid = ?, mac = ?, protocol_ver = ?, remote_addr = ?, "
                        + "connection_id = ?, last_seen = ?, frame_count = frame_count + ?, "
                        + "status = case when status = 'REGISTERED' then 'NEW' else status end, updated_at = ?, "
                        + "version = version + 1 where kind = 'ACTIVATION' and hw_sn = ?",
                Db.cut(c.cpuId(), 64), mac, c.version(), Db.cut(c.remoteAddress(), 64), Db.cut(c.connectionId(), 128),
                Db.toDb(now), count, Db.toDb(now), Db.cut(c.hardwareSn(), 64));
        if (n == 0) {
            jdbc.update("insert into eh_pending_device (id, kind, hw_sn, cpuid, mac, protocol_ver, remote_addr, "
                            + "connection_id, first_seen, last_seen, frame_count, status, created_at, updated_at, version) "
                            + "values (?, 'ACTIVATION', ?, ?, ?, ?, ?, ?, ?, ?, ?, 'NEW', ?, ?, 0)",
                    Ids.next(), Db.cut(c.hardwareSn(), 64), Db.cut(c.cpuId(), 64), mac, c.version(),
                    Db.cut(c.remoteAddress(), 64), Db.cut(c.connectionId(), 128), Db.toDb(now), Db.toDb(now), count,
                    Db.toDb(now), Db.toDb(now));
        }
    }

    @Override
    public void activated(String mn, CommandGateway.ActivationCandidate c) {
        // 还攒着没写的 1001 先写（同一个写库任务里、标为已登记之前），免得之后批量写时又把状态改回 NEW
        ActivationSeen unflushed;
        synchronized (activationSeen) {
            unflushed = c.hardwareSn() == null ? null : activationSeen.remove(Db.cut(c.hardwareSn(), 64));
        }
        writer.submit("记录激活结果", () -> {
            if (unflushed != null) {
                writeActivation(unflushed.candidate, unflushed.count);
            }
            Instant now = clock.instant();
            // 联网激活只有 2025 版；通信方式、超时、重发没填的按表 1 的 4G 默认值（10 秒、3 次）
            jdbc.update("update eh_dau set hw_sn = ?, cpuid = ?, mac = ?, activated_at = ?, status = 'ACTIVE', "
                            + "protocol_version = '2025', comm_type = coalesce(comm_type, '4G'), "
                            + "timeout_sec = coalesce(timeout_sec, 10), retries = coalesce(retries, 3), "
                            + "updated_at = ?, version = version + 1 where mn = ?",
                    Db.cut(c.hardwareSn(), 64), Db.cut(c.cpuId(), 64), Db.cut(String.join(",", c.macs()), 128),
                    Db.toDb(now), Db.toDb(now), mn);
            if (c.hardwareSn() != null) {
                jdbc.update("update eh_pending_device set status = 'REGISTERED', mn = null, updated_at = ? "
                        + "where kind = 'ACTIVATION' and hw_sn = ?", Db.toDb(now), c.hardwareSn());
            }
            invalidate(mn);
        });
    }

    @Override
    public void close() {
        flushSeen();
        flusher.shutdownNow();
        loader.shutdownNow();
        retries.close();
    }
}
