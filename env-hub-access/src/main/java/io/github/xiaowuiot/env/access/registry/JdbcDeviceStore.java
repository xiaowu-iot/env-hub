package io.github.xiaowuiot.env.access.registry;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.access.store.Db;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 数据库台账的数采仪登记：读 {@code eh_dau}（连站点表取站点名、组织），写识别到的版本、自动建档、联网激活，
 * 未登记和待激活设备写 {@code eh_pending_device}。只依赖 JdbcTemplate，只开接入角色的节点也用它。
 * <p>
 * 每条上行报文都要查档案：按 MN 缓存（查不到的也缓存），{@value #TTL_SECONDS} 秒过期；台账接口改了之后调
 * {@link #invalidate} 立即失效（同一进程），分开部署的节点靠过期同步。访问密码在库里是密文，缓存里是明文、不打日志。
 * <p>
 * 未登记设备每来一帧都要计数：先在内存里攒着，每 {@value #FLUSH_SECONDS} 秒批量写一次，不让刷报文的连接把数据库拖垮。
 */
@Slf4j
public final class JdbcDeviceStore implements DeviceStore, AutoCloseable {

    static final int TTL_SECONDS = 30;
    static final int FLUSH_SECONDS = 5;
    private static final int MAX_CACHED = 100_000;
    private static final int MAX_FRAME_CHARS = 4096;
    /** eh_pending_device.mn 的列宽 */
    static final int MAX_MN_CHARS = 24;

    private static final String SELECT = "select d.id, d.mn, d.password_enc, d.encrypt_mode, d.site_id, s.name site_name, "
            + "s.org_id, d.detected_version, d.auto_created, d.status, d.hw_sn, d.created_at "
            + "from eh_dau d left join eh_site s on s.id = d.site_id ";

    private record Cached(Optional<DeviceProfile> profile, long expiresAt) {
    }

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
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    /** 失效的代数：每次 {@link #invalidate} 加一 */
    private final AtomicLong generation = new AtomicLong();
    private final Map<String, Seen> seen = new HashMap<>();
    private final Set<String> knownPending = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.ScheduledExecutorService flusher;
    private volatile boolean pendingLoaded;
    private final List<Consumer<String>> invalidationListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    public JdbcDeviceStore(JdbcTemplate jdbc, SecretFields secrets, Clock clock, AsyncWriter writer) {
        this.jdbc = jdbc;
        this.secrets = secrets;
        this.clock = clock;
        this.writer = writer;
        this.flusher = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "eh-pending-flush");
            t.setDaemon(true);
            return t;
        });
        flusher.scheduleWithFixedDelay(this::flushSeen, FLUSH_SECONDS, FLUSH_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** 失效时顺带通知别的缓存（密钥、抓包任务）。 */
    public void onInvalidate(Consumer<String> listener) {
        invalidationListeners.add(listener);
    }

    // ---------------- 档案 ----------------

    @Override
    public Optional<DeviceProfile> find(String mn) {
        if (mn == null || mn.isEmpty()) {
            return Optional.empty();
        }
        long now = System.nanoTime();
        Cached c = cache.get(mn);
        if (c != null && c.expiresAt - now > 0) {
            return c.profile;
        }
        long gen = generation.get();
        Optional<DeviceProfile> p = load(mn);
        if (cache.size() >= MAX_CACHED) {
            // 换着 MN 刷的话缓存会一直涨：满了整个清掉，代价只是多查几次库
            cache.clear();
        }
        cacheIfCurrent(mn, gen, new Cached(p, now + Duration.ofSeconds(TTL_SECONDS).toNanos()));
        return p;
    }

    /**
     * 读库期间有过失效（平台刚提交了修改）：这次读到的可能是改之前的，不放进缓存，否则旧档案（停用前的状态、
     * 旧密码）要等缓存过期才更新。和 {@link #invalidate} 先加代数、后删缓存配合，在同一个键的锁里判断。
     */
    private void cacheIfCurrent(String mn, long gen, Cached fresh) {
        cache.compute(mn, (k, old) -> generation.get() == gen ? fresh : old);
    }

    private Optional<DeviceProfile> load(String mn) {
        List<DeviceProfile> list = jdbc.query(SELECT + "where d.mn = ?", mapper(), mn);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    private RowMapper<DeviceProfile> mapper() {
        return (rs, i) -> new DeviceProfile(rs.getLong("id"), rs.getString("mn"),
                secrets.open(SecretField.DAU_PASSWORD, rs.getLong("id"), rs.getString("password_enc")), encrypt(rs.getString("encrypt_mode")),
                Db.longOrNull(rs, "site_id"), rs.getString("site_name"), Db.longOrNull(rs, "org_id"),
                rs.getString("detected_version"), rs.getBoolean("auto_created"), status(rs.getString("status")),
                rs.getString("hw_sn"), Db.time(rs, "created_at"));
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

    @Override
    public int count() {
        Integer n = jdbc.queryForObject("select count(*) from eh_dau where mn is not null", Integer.class);
        return n == null ? 0 : n;
    }

    @Override
    public int count(java.util.function.Predicate<Long> orgFilter) {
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
            generation.incrementAndGet();
            cache.remove(mn);
            for (Consumer<String> l : invalidationListeners) {
                l.accept(mn);
            }
        }
    }

    @Override
    public void detected(String mn, String version) {
        long gen = generation.get();
        Optional<DeviceProfile> p = find(mn);
        if (p.isEmpty() || version.equals(p.get().detectedVersion())) {
            return;
        }
        DeviceProfile updated = p.get().withDetectedVersion(version);
        cacheIfCurrent(mn, gen, new Cached(Optional.of(updated),
                System.nanoTime() + Duration.ofSeconds(TTL_SECONDS).toNanos()));
        writer.submit("记录识别到的版本", () -> jdbc.update(
                "update eh_dau set detected_version = ?, updated_at = ? where id = ?",
                version, Db.toDb(clock.instant()), updated.dauId()));
    }

    @Override
    public DeviceProfile register(Registration r) {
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
            jdbc.update("insert into eh_dau (id, site_id, mn, protocol_version, password_enc, encrypt_mode, status, "
                            + "unknown_factor_policy, auto_created, created_at, updated_at, version) "
                            + "values (?, ?, ?, 'AUTO', ?, ?, ?, 'KEEP', ?, ?, ?, 0)",
                    id, r.siteId(), r.mn(), pw, encrypt.name(), status.name(), r.auto(), Db.toDb(now),
                    Db.toDb(now));
        }
        jdbc.update("update eh_pending_device set status = 'REGISTERED', updated_at = ? "
                + "where kind = 'UNKNOWN' and mn = ?", Db.toDb(now), r.mn());
        invalidate(r.mn());
        return find(r.mn()).orElseThrow();
    }

    @Override
    public void restore(DeviceProfile p) {
        jdbc.update("update eh_dau set password_enc = ?, encrypt_mode = ?, site_id = ?, auto_created = ?, status = ?, "
                        + "hw_sn = ?, updated_at = ?, version = version + 1 where id = ?",
                p.password() == null || p.password().isEmpty() ? null
                        : secrets.seal(SecretField.DAU_PASSWORD, p.dauId(), p.password()),
                p.encrypt().name(), p.siteId(), p.autoCreated(), p.status().name(), p.hardwareSn(),
                Db.toDb(clock.instant()), p.dauId());
        invalidate(p.mn());
    }

    @Override
    public boolean remove(String mn) {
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
                pendingLoaded = true;
            }
        }
    }

    @Override
    public boolean acceptsUnknown(String mn) {
        loadPending();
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

    @Override
    public void activationRequested(CommandGateway.ActivationCandidate c) {
        if (c.hardwareSn() == null) {
            return;
        }
        writer.submit("记录待激活设备", () -> {
            Instant now = clock.instant();
            String mac = Db.cut(String.join(",", c.macs()), 128);
            // 激活过的设备又发 1001（被重置）：重新进待激活；忽略过的保持忽略
            int n = jdbc.update("update eh_pending_device set cpuid = ?, mac = ?, protocol_ver = ?, remote_addr = ?, "
                            + "connection_id = ?, last_seen = ?, frame_count = frame_count + 1, "
                            + "status = case when status = 'REGISTERED' then 'NEW' else status end, updated_at = ?, "
                            + "version = version + 1 where kind = 'ACTIVATION' and hw_sn = ?",
                    Db.cut(c.cpuId(), 64), mac, c.version(), Db.cut(c.remoteAddress(), 64), Db.cut(c.connectionId(), 128),
                    Db.toDb(now), Db.toDb(now), Db.cut(c.hardwareSn(), 64));
            if (n == 0) {
                jdbc.update("insert into eh_pending_device (id, kind, hw_sn, cpuid, mac, protocol_ver, remote_addr, "
                                + "connection_id, first_seen, last_seen, frame_count, status, created_at, updated_at, version) "
                                + "values (?, 'ACTIVATION', ?, ?, ?, ?, ?, ?, ?, ?, 1, 'NEW', ?, ?, 0)",
                        Ids.next(), Db.cut(c.hardwareSn(), 64), Db.cut(c.cpuId(), 64), mac, c.version(),
                        Db.cut(c.remoteAddress(), 64), Db.cut(c.connectionId(), 128), Db.toDb(now), Db.toDb(now), Db.toDb(now),
                        Db.toDb(now));
            }
        });
    }

    @Override
    public void activated(String mn, CommandGateway.ActivationCandidate c) {
        writer.submit("记录激活结果", () -> {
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
    }
}
