package io.github.xiaowuiot.env.platform.ops;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubProperties;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.core.ops.LinkStatusProvider;
import io.github.xiaowuiot.env.core.ops.NodeHeartbeat;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.File;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;
import java.lang.management.ThreadMXBean;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 平台监控：本节点的运行信息、数采仪接入、推送、事件总线、数据库连接池、对外链路状态。
 * 大多是读内存里的现成数据（磁盘空间是一次 statfs，各节点心跳是一次小查询），可以频繁刷新。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
public class OpsService {

    /**
     * @param nodes             最近有心跳的各节点（接入、平台分开部署时有多个），本节点在内
     * @param masterKeyMismatch 各节点的主密钥指纹不一致：一边写的密钥、密码密文另一边解不开，要把主密钥文件统一
     */
    public record Overview(Node node, Jvm jvm, Host host, Traffic traffic, List<LinkStatus> links, List<Node> nodes,
                           boolean masterKeyMismatch, Instant at) {
    }

    /**
     * @param roles                启用的角色；单机模式是全部
     * @param masterKeyFingerprint 主密钥指纹（SHA-256 前 8 位），各节点应当一致
     * @param lastSeen             最近一次心跳
     */
    public record Node(int nodeId, List<String> roles, String hostName, long pid, String version, String javaVersion,
                       Instant startedAt, long uptimeSeconds, boolean current, String masterKeyFingerprint,
                       Instant lastSeen) {
    }

    public record Jvm(long heapUsed, long heapCommitted, long heapMax, long nonHeapUsed, int threads, int peakThreads,
                      int daemonThreads, long gcCount, long gcTimeMs, long classesLoaded) {
    }

    /**
     * @param diskTotal 数据目录所在磁盘的总空间
     * @param diskFree  数据目录所在磁盘的可用空间
     */
    public record Host(int cores, double processCpu, double systemCpu, double loadAverage, long memoryTotal,
                       long memoryFree, long diskTotal, long diskFree, String dataDir) {
    }

    /**
     * 数采仪接入、推送、事件总线和数据库连接池的当前值；累计值是进程启动以来的。
     *
     * @param sessions     在线会话按协议版本分（2005 / 2017 / 2025）
     * @param busDropped   事件总线因订阅者处理不过来而丢弃的事件数（大于 0 要关注）
     * @param dataWritten  监测数据入库条数（按报文）
     * @param dataQueued   监测数据入库队列里排队的条数
     * @param dataDropped  监测数据入库队列满或写库失败丢弃的条数（大于 0 要关注）
     * @param pendingKeyWrites      接入层已换上、还没写进库的新密钥台数（写库失败在重试；持续大于 0 要查数据库）
     * @param pendingPasswordWrites 接入层已换上、还没写进库的新访问密码台数
     * @param accessWriteFailures   这两类写库累计失败次数（含重试）
     */
    public record Traffic(int connections, Map<String, Double> sessions, long rejectedConnections,
                          long messagesIn, long messagesOut, long bytesIn, long bytesOut, long decodeFailures,
                          long pushBacklog, long pushSuccess,
                          long pushFailure, long busQueued, long busDropped, int dbActive, int dbIdle, int dbMax,
                          long dataWritten, long dataQueued, long dataDropped, long pendingKeyWrites,
                          long pendingPasswordWrites, long accessWriteFailures) {
    }

    private final OpsMetrics metrics;
    private final HubProperties hub;
    private final ObjectProvider<LinkStatusProvider> linkProviders;
    private final ObjectProvider<BuildProperties> build;
    private final Clock clock;
    private final JdbcTemplate jdbc;
    private final NodeHeartbeat heartbeat;
    private final String fingerprint;
    private final String hostName = hostName();
    private final AtomicBoolean mismatchLogged = new AtomicBoolean();

    public OpsService(MeterRegistry registry, HubProperties hub, ObjectProvider<LinkStatusProvider> linkProviders,
                      ObjectProvider<BuildProperties> build, Clock clock, JdbcTemplate jdbc, NodeHeartbeat heartbeat,
                      MasterKeyCipher cipher) {
        this.metrics = new OpsMetrics(registry);
        this.hub = hub;
        this.linkProviders = linkProviders;
        this.build = build;
        this.clock = clock;
        this.jdbc = jdbc;
        this.heartbeat = heartbeat;
        this.fingerprint = cipher.masterFingerprint();
    }

    public Overview overview() {
        Node node = currentNode();
        List<Node> nodes = nodes(node);
        boolean mismatch = nodes.stream().map(Node::masterKeyFingerprint).filter(java.util.Objects::nonNull)
                .distinct().count() > 1;
        if (mismatch && mismatchLogged.compareAndSet(false, true)) {
            log.warn("各节点的主密钥指纹不一致：{}，一边写的密钥、密码密文另一边解不开，请让各节点使用同一个主密钥文件",
                    nodes.stream().map(n -> n.hostName() + "#" + n.nodeId() + "=" + n.masterKeyFingerprint()).toList());
        } else if (!mismatch) {
            mismatchLogged.set(false);
        }
        return new Overview(node, jvm(), host(), traffic(), links(), nodes, mismatch, clock.instant());
    }

    Node currentNode() {
        RuntimeMXBean rt = ManagementFactory.getRuntimeMXBean();
        List<String> roles = hub.getRoles().isEmpty()
                ? Arrays.stream(HubRole.values()).map(Enum::name).toList()
                : hub.getRoles().stream().map(Enum::name).toList();
        Instant started = Instant.ofEpochMilli(rt.getStartTime());
        return new Node(hub.getNodeId(), roles, hostName, rt.getPid(), version(), Runtime.version().toString(),
                started, Duration.between(started, clock.instant()).toSeconds(), true, fingerprint, clock.instant());
    }

    /** 最近有心跳的各节点（{@code eh_node}），本节点用实时的；读不到心跳表时只列本节点。 */
    private List<Node> nodes(Node current) {
        List<Node> out = new ArrayList<>();
        out.add(current);
        try {
            Instant now = clock.instant();
            jdbc.query("select instance_id, node_id, host_name, pid, roles, master_key_fp, started_at, last_seen "
                    + "from eh_node where last_seen > ? order by node_id, host_name", rs -> {
                if (heartbeat.instanceId().equals(rs.getString("instance_id"))) {
                    return;
                }
                Instant started = rs.getObject("started_at", LocalDateTime.class).toInstant(ZoneOffset.UTC);
                String roles = rs.getString("roles");
                out.add(new Node(rs.getInt("node_id"), roles == null || roles.isEmpty() ? List.of()
                        : List.of(roles.split(",")), rs.getString("host_name"), rs.getLong("pid"), null, null, started,
                        Duration.between(started, now).toSeconds(), false, rs.getString("master_key_fp"),
                        rs.getObject("last_seen", LocalDateTime.class).toInstant(ZoneOffset.UTC)));
            }, LocalDateTime.ofInstant(now.minus(NodeHeartbeat.STALE), ZoneOffset.UTC));
        } catch (RuntimeException e) {
            log.debug("读取节点心跳失败", e);
        }
        return out;
    }

    private String version() {
        BuildProperties props = build.getIfAvailable();
        if (props != null) {
            return props.getVersion();
        }
        String impl = OpsService.class.getPackage().getImplementationVersion();
        return impl == null ? "dev" : impl;
    }

    private static Jvm jvm() {
        var memory = ManagementFactory.getMemoryMXBean();
        var heap = memory.getHeapMemoryUsage();
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        long gcCount = 0;
        long gcTime = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            gcCount += Math.max(0, gc.getCollectionCount());
            gcTime += Math.max(0, gc.getCollectionTime());
        }
        return new Jvm(heap.getUsed(), heap.getCommitted(), heap.getMax(), memory.getNonHeapMemoryUsage().getUsed(),
                threads.getThreadCount(), threads.getPeakThreadCount(), threads.getDaemonThreadCount(), gcCount, gcTime,
                ManagementFactory.getClassLoadingMXBean().getLoadedClassCount());
    }

    private Host host() {
        HostStats h = HostStats.read();
        File dir = hub.getDataDir().toAbsolutePath().toFile();
        return new Host(h.cores(), h.processCpu(), h.systemCpu(), h.loadAverage(), h.memoryTotal(), h.memoryFree(),
                dir.getTotalSpace(), dir.getUsableSpace(), dir.getPath());
    }

    private Traffic traffic() {
        return new Traffic((int) metrics.sum("eh.access.connections"), metrics.sumBy("eh.access.sessions", "version"),
                (long) metrics.sum("eh.access.connections.rejected"),
                (long) metrics.sum("eh.access.messages", "direction", "up"),
                (long) metrics.sum("eh.access.messages", "direction", "down"),
                (long) metrics.sum("eh.access.bytes", "direction", "in"),
                (long) metrics.sum("eh.access.bytes", "direction", "out"),
                (long) metrics.sum("eh.access.decode.failures"),
                (long) metrics.sum("eh.push.backlog"),
                (long) metrics.sum("eh.push.messages", "result", "success"),
                (long) (metrics.sum("eh.push.messages", "result", "failure")
                        + metrics.sum("eh.push.messages", "result", "dead")),
                (long) metrics.sum("eh.bus.queued"), (long) metrics.sum("eh.bus.dropped"),
                (int) metrics.sum("hikaricp.connections.active"), (int) metrics.sum("hikaricp.connections.idle"),
                (int) metrics.sum("hikaricp.connections.max"),
                (long) metrics.sum("eh.data.written"), (long) metrics.sum("eh.data.queued"),
                (long) metrics.sum("eh.data.dropped"),
                (long) metrics.sum("eh.access.pending.writes", "kind", "key"),
                (long) metrics.sum("eh.access.pending.writes", "kind", "password"),
                (long) metrics.sum("eh.access.write.failures"));
    }

    /** 各模块的对外链路，异常的排前面。某个模块取状态出错只跳过它，不影响整个页面。 */
    private List<LinkStatus> links() {
        List<LinkStatus> out = new ArrayList<>();
        linkProviders.orderedStream().forEach(p -> {
            try {
                out.addAll(p.links());
            } catch (RuntimeException e) {
                log.warn("读取链路状态失败：{}", p.getClass().getSimpleName(), e);
            }
        });
        out.sort(Comparator.comparing((LinkStatus l) -> switch (l.state()) {
            case DOWN -> 0;
            case DEGRADED -> 1;
            case UP -> 2;
            case STOPPED -> 3;
        }).thenComparing(LinkStatus::category).thenComparing(l -> l.name() == null ? "" : l.name()));
        return out;
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "localhost";
        }
    }
}
