package io.github.xiaowuiot.env.core.ops;

import io.github.xiaowuiot.env.core.config.HubProperties;
import io.github.xiaowuiot.env.core.config.HubRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

import javax.sql.DataSource;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 节点心跳：每个进程（接入、平台分开部署时各是一个）定时把自己的节点号、角色、主密钥指纹写进 {@code eh_node}，
 * 平台监控据此列出各节点，主密钥指纹不一致时告警（一边写的密文另一边解不开）。
 * <p>
 * 用的是 JDK 自带的 JDBC，不依赖 Spring JDBC；没有数据库时不写。表由平台的迁移脚本建，还没建好（平台节点还没启动过）时
 * 静默跳过。
 */
public final class NodeHeartbeat implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(NodeHeartbeat.class);

    /** 多久写一次 */
    public static final Duration INTERVAL = Duration.ofSeconds(30);
    /** 多久没心跳算节点不在了（平台监控不再列出） */
    public static final Duration STALE = Duration.ofMinutes(2);
    /** 停了的节点留多久再删 */
    private static final Duration KEEP = Duration.ofDays(1);

    private final DataSource dataSource;
    private final Clock clock;
    private final int nodeId;
    private final String roles;
    private final String fingerprint;
    private final String hostName;
    private final long pid;
    private final String instanceId;
    private final Instant startedAt;
    private volatile ScheduledExecutorService scheduler;
    private volatile boolean warned;

    public NodeHeartbeat(DataSource dataSource, HubProperties hub, String masterKeyFingerprint, Clock clock) {
        this.dataSource = dataSource;
        this.clock = clock;
        this.nodeId = hub.getNodeId();
        List<HubRole> enabled = hub.getRoles().isEmpty() ? Arrays.asList(HubRole.values()) : hub.getRoles();
        this.roles = enabled.stream().map(Enum::name).collect(Collectors.joining(","));
        this.fingerprint = masterKeyFingerprint;
        this.hostName = hostName();
        this.pid = ProcessHandle.current().pid();
        this.instanceId = cut(hostName, 140) + ":" + pid;
        this.startedAt = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime());
    }

    /** 本进程在 {@code eh_node} 里的主键：主机名:进程号。 */
    public String instanceId() {
        return instanceId;
    }

    /** 写一次心跳（定时调用，测试里可以直接调）。 */
    public void beat() {
        if (dataSource == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        try (Connection c = dataSource.getConnection()) {
            int n;
            try (PreparedStatement ps = c.prepareStatement("update eh_node set node_id = ?, roles = ?, master_key_fp = ?, "
                    + "last_seen = ? where instance_id = ?")) {
                ps.setInt(1, nodeId);
                ps.setString(2, roles);
                ps.setString(3, fingerprint);
                ps.setObject(4, now);
                ps.setString(5, instanceId);
                n = ps.executeUpdate();
            }
            if (n == 0) {
                try (PreparedStatement ps = c.prepareStatement("insert into eh_node (instance_id, node_id, host_name, pid, "
                        + "roles, master_key_fp, started_at, last_seen) values (?, ?, ?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, instanceId);
                    ps.setInt(2, nodeId);
                    ps.setString(3, cut(hostName, 128));
                    ps.setLong(4, pid);
                    ps.setString(5, roles);
                    ps.setString(6, fingerprint);
                    ps.setObject(7, LocalDateTime.ofInstant(startedAt, ZoneOffset.UTC));
                    ps.setObject(8, now);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement("delete from eh_node where last_seen < ?")) {
                ps.setObject(1, now.minus(KEEP));
                ps.executeUpdate();
            }
        } catch (SQLException | RuntimeException e) {
            // 表还没建（只开了接入角色、平台还没启动过）或者数据库暂时连不上：下一轮再试
            if (!warned) {
                warned = true;
                log.info("写节点心跳失败（平台监控暂时看不到本节点）：{}", e.toString());
            }
        }
    }

    @Override
    public void start() {
        ScheduledExecutorService s = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "eh-node-heartbeat");
            t.setDaemon(true);
            return t;
        });
        s.scheduleWithFixedDelay(this::beat, 0, INTERVAL.toSeconds(), TimeUnit.SECONDS);
        scheduler = s;
    }

    @Override
    public void stop() {
        ScheduledExecutorService s = scheduler;
        if (s != null) {
            s.shutdownNow();
            scheduler = null;
        }
    }

    @Override
    public boolean isRunning() {
        return scheduler != null;
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "localhost";
        }
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
