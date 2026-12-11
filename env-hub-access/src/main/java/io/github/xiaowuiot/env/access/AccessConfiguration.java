package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.activation.ActivationService;
import io.github.xiaowuiot.env.access.command.CommandStore;
import io.github.xiaowuiot.env.access.command.Hj212CommandGateway;
import io.github.xiaowuiot.env.access.command.JdbcCommandStore;
import io.github.xiaowuiot.env.access.crypto.JdbcKeyVault;
import io.github.xiaowuiot.env.access.crypto.KeyExpiryReminder;
import io.github.xiaowuiot.env.access.crypto.LocalKeyVault;
import io.github.xiaowuiot.env.access.raw.FrameTap;
import io.github.xiaowuiot.env.access.raw.RawCaptureWriter;
import io.github.xiaowuiot.env.access.raw.RecentFrames;
import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.access.registry.JdbcDeviceStore;
import io.github.xiaowuiot.env.access.registry.ProfileGate;
import io.github.xiaowuiot.env.access.session.Hj212SessionRegistry;
import io.github.xiaowuiot.env.access.state.AccessBackground;
import io.github.xiaowuiot.env.access.state.DeviceStateTracker;
import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubProperties;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.config.RuntimeSettings;
import io.github.xiaowuiot.env.core.crypto.KeyLimits;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.device.KeyVault;
import io.github.xiaowuiot.env.core.device.SessionRegistry;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * 接入模块主配置：只在启用 {@code access} 角色时装配。
 * <p>
 * 有数据库（JdbcTemplate）时用数据库台账：数采仪登记、密钥、未登记 / 待激活设备、设备状态、命令记录、抓包都读写库，
 * 只开接入角色的节点也连同一个库（只用 JdbcTemplate，不依赖平台模块）。没有数据库时退回内存实现
 * （{@code eh.hj212.devices} 预登记），只给测试和临时联调用。
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.ACCESS)
@EnableConfigurationProperties({AccessProperties.class, MediaProperties.class})
public class AccessConfiguration {

    @Bean(destroyMethod = "close")
    AsyncWriter accessWriter() {
        return new AsyncWriter("eh-access-db");
    }

    @Bean
    KeyVault keyVault(AccessProperties props, HubProperties hub, Clock clock, ObjectProvider<JdbcTemplate> jdbc,
                      ObjectProvider<PlatformTransactionManager> tx, SecretFields secrets, AsyncWriter writer) {
        AccessProperties.Key k = props.getKey();
        Duration validity = Duration.ofDays(KeyLimits.validDays(k.getValidDays()));
        Duration grace = Duration.ofHours(KeyLimits.graceHours(k.getPreviousKeyGraceHours()));
        JdbcTemplate template = jdbc.getIfAvailable();
        if (template != null) {
            PlatformTransactionManager manager = tx.getIfAvailable();
            TransactionOperations ops = manager != null ? new TransactionTemplate(manager)
                    : TransactionOperations.withoutTransaction();
            return new JdbcKeyVault(template, ops, secrets, clock, validity, grace, writer);
        }
        Path file = k.getMasterKeyFile() != null ? k.getMasterKeyFile()
                : hub.getDataDir().resolve("keys").resolve("master.key");
        return new LocalKeyVault(file, clock, validity, grace);
    }

    @Bean
    DeviceStore deviceRegistry(AccessProperties props, KeyVault vault, Clock clock, ObjectProvider<JdbcTemplate> jdbc,
                               SecretFields secrets, AsyncWriter writer, ObjectProvider<MeterRegistry> meters) {
        JdbcTemplate template = jdbc.getIfAvailable();
        DeviceStore store;
        if (template != null) {
            JdbcDeviceStore s = new JdbcDeviceStore(template, secrets, clock, writer);
            s.setMaxPendingActivations(props.getMaxPendingActivations());
            if (vault instanceof JdbcKeyVault jv) {
                s.onInvalidate(jv::invalidate);
                s.onSecretsOverridden(jv::dropPending);
            }
            store = s;
            MeterRegistry registry = meters.getIfAvailable();
            if (registry != null) {
                writeMetrics(registry, s, vault instanceof JdbcKeyVault jv ? jv : null, writer);
            }
        } else {
            log.info("没有数据库：数采仪登记、密钥只在内存里，重启后以配置 eh.hj212.devices 为准");
            store = new DeviceRegistry(clock);
        }
        seed(props, store, vault);
        return store;
    }

    /**
     * 「内存先换上、库后写」的新密码、新密钥还有几台没写进库、累计失败几次，平台监控据此提示（持续写不进库时告警日志）。
     */
    private static void writeMetrics(MeterRegistry registry, JdbcDeviceStore store, JdbcKeyVault vault,
                                     AsyncWriter writer) {
        // 写库队列排着多少、满了丢掉多少（新密钥、新密码不会丢，排不上会过一会再排）
        Gauge.builder("eh.access.write.queue", writer, AsyncWriter::queued).register(registry);
        FunctionCounter.builder("eh.access.write.dropped", writer, AsyncWriter::dropped).register(registry);
        Gauge.builder("eh.access.pending.writes", store, JdbcDeviceStore::pendingPasswordWrites)
                .tag("kind", "password").register(registry);
        FunctionCounter.builder("eh.access.write.failures", store, JdbcDeviceStore::passwordWriteFailures)
                .tag("kind", "password").register(registry);
        if (vault != null) {
            Gauge.builder("eh.access.pending.writes", vault, JdbcKeyVault::pendingWrites)
                    .tag("kind", "key").register(registry);
            FunctionCounter.builder("eh.access.write.failures", vault, JdbcKeyVault::writeFailures)
                    .tag("kind", "key").register(registry);
        }
    }

    /** 配置里预先登记的数采仪：库里没有的登记进去，有的不动。 */
    private static void seed(AccessProperties props, DeviceStore store, KeyVault vault) {
        for (AccessProperties.Device d : props.getDevices()) {
            if (d.getMn() == null || d.getMn().isBlank()) {
                continue;
            }
            String mn = d.getMn().trim();
            boolean exists = store instanceof JdbcDeviceStore j ? j.loadNow(mn).isPresent() : store.find(mn).isPresent();
            if (exists) {
                continue;
            }
            boolean hasKey = d.getKey() != null && !d.getKey().isBlank();
            EncryptMode mode = d.getEncrypt() != null ? d.getEncrypt() : hasKey ? EncryptMode.REQUIRED : EncryptMode.NONE;
            store.register(DeviceStore.Registration.of(mn, d.getPassword(), mode, d.getSiteName(), false));
            if (hasKey && vault.keys(mn).isEmpty()) {
                vault.put(mn, d.getKey().trim(), null);
            }
        }
    }

    @Bean
    RecentFrames recentFrames(AccessProperties props, DeviceStore store, ObjectProvider<MeterRegistry> meters) {
        if (props.getRecentFrames() < 0 || props.getRecentFrames() > RecentFrames.MAX_PER_DEVICE) {
            log.warn("eh.hj212.recent-frames={} 超出范围 0~{}，按 {} 处理", props.getRecentFrames(),
                    RecentFrames.MAX_PER_DEVICE, Math.max(0, Math.min(props.getRecentFrames(), RecentFrames.MAX_PER_DEVICE)));
        }
        RecentFrames recent = new RecentFrames(props.getRecentFrames(),
                props.getRecentFramesMaxBytes() == null ? 0 : props.getRecentFramesMaxBytes().toBytes(),
                props.getRecentFrameMaxChars());
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            Gauge.builder("eh.access.recent.frames.bytes", recent, RecentFrames::bytes).register(registry);
        }
        if (store instanceof JdbcDeviceStore s) {
            // 档案删了（或 MN 改了）：这个 MN 在内存里的最近帧一起清掉
            s.onInvalidate(mn -> {
                // 失效通知在接口、写库线程上（不在 IO 线程），直接查库确认
                if (s.loadNow(mn).isEmpty()) {
                    recent.forget(mn);
                }
            });
        }
        return recent;
    }

    /** 有数据库时才跑的后台活：设备状态、抓包、密钥到期提醒。 */
    @Bean(destroyMethod = "close")
    AccessBackground accessBackground(AccessProperties props, ObjectProvider<JdbcTemplate> jdbc, AsyncWriter writer,
                                      EventBus bus, KeyVault vault, DeviceStore store, Clock clock) {
        JdbcTemplate template = jdbc.getIfAvailable();
        if (template == null) {
            return AccessBackground.none();
        }
        int remindDays = props.getKey().getRemindDays();
        DeviceStateTracker states = new DeviceStateTracker(template, writer, bus, vault, clock,
                Duration.ofDays(remindDays));
        RawCaptureWriter captures = new RawCaptureWriter(template, writer, clock, props.getRawCaptureRetention());
        if (store instanceof JdbcDeviceStore s) {
            // 平台改了台账、建了抓包任务后会调 invalidate：顺带让抓包任务马上生效
            s.onInvalidate(mn -> captures.refreshSoon());
        }
        KeyExpiryReminder reminder = new KeyExpiryReminder(template, store, states, bus, clock, remindDays);
        return new AccessBackground(states, captures, reminder);
    }

    @Bean
    FrameTap frameTap(RecentFrames recent, DeviceStore store, EventBus bus, Clock clock, AccessBackground background) {
        FrameTap tap = new FrameTap(recent, store, bus, clock);
        tap.setCaptures(background.captures());
        return tap;
    }

    @Bean
    ActivationService activationService(EventBus bus, DeviceStore registry, KeyVault vault, Clock clock) {
        return new ActivationService(bus, registry, vault, clock);
    }

    @Bean
    Hj212AccessService hj212AccessService(AccessProperties props, EventBus bus, DeviceStore registry, KeyVault vault,
                                          ActivationService activation, ObjectProvider<RuntimeSettings> settings,
                                          ProtocolZone zone, Clock clock, ObjectProvider<MeterRegistry> meters,
                                          FrameTap tap, AccessBackground background) {
        Hj212AccessService access = new Hj212AccessService(props, bus, registry, vault, activation,
                Optional.ofNullable(settings.getIfAvailable()), zone, clock, meters.getIfAvailable(), tap,
                profileGate(registry, vault, props.getProfileLoadsPerSecond(), meters.getIfAvailable()));
        DeviceStateTracker states = background.states();
        if (states != null) {
            // DataTime 不合理、没入库的数据：设备状态记时钟异常（诊断里提示校时）
            access.onClockAnomaly(a -> {
                Long dauId = registry.resolve(a.mn()).dauId();
                if (dauId != null) {
                    states.clockAnomaly(dauId, a.dataTime(), a.receivedAt());
                }
            });
            // 上下线事件丢了也能自己纠正：定时按会话表里的真实连接数校正在线状态
            states.liveConnections(() -> {
                java.util.Map<Long, Integer> live = new java.util.HashMap<>();
                for (io.github.xiaowuiot.protocol.codec.session.Session s : access.sessions().all()) {
                    Long dauId = registry.resolve(s.getDeviceId()).dauId();
                    if (dauId != null && s.isActive()) {
                        live.merge(dauId, 1, Integer::sum);
                    }
                }
                return live;
            });
        }
        return access;
    }

    /** 数据库台账：档案、密钥没进缓存时挂起报文、后台查库；内存登记不需要。 */
    private static ProfileGate profileGate(DeviceStore registry, KeyVault vault, int loadsPerSecond,
                                           MeterRegistry meters) {
        if (!(registry instanceof JdbcDeviceStore store)) {
            return null;
        }
        JdbcKeyVault keys = vault instanceof JdbcKeyVault jv ? jv : null;
        ProfileGate gate = new ProfileGate(mn -> store.known(mn) && (keys == null || keys.known(mn)),
                mn -> keys == null ? store.prefetch(mn) : CompletableFuture.allOf(
                        store.prefetch(mn).toCompletableFuture(), keys.prefetch(mn).toCompletableFuture()),
                loadsPerSecond);
        if (meters != null) {
            FunctionCounter.builder("eh.access.profile.throttled", gate, ProfileGate::throttled).register(meters);
        }
        return gate;
    }

    /**
     * 接入层流水表的保留期删除，平台的保留期任务调用（清理任务、保留天数归平台）。没有数据库时什么也不删。
     */
    @Bean
    io.github.xiaowuiot.env.core.retention.AccessRetention accessRetention(ObjectProvider<JdbcTemplate> jdbc) {
        JdbcTemplate template = jdbc.getIfAvailable();
        if (template != null) {
            return new io.github.xiaowuiot.env.access.store.AccessPurge(template);
        }
        return new io.github.xiaowuiot.env.core.retention.AccessRetention() {
            @Override
            public int purgeOnlineLogs(java.time.Instant before) {
                return 0;
            }

            @Override
            public int purgeCommands(java.time.Instant before) {
                return 0;
            }

            @Override
            public int purgePendingDevices(String kind, java.time.Instant before, boolean includeNew) {
                return 0;
            }
        };
    }

    @Bean
    SessionRegistry sessionRegistry(Hj212AccessService access) {
        return new Hj212SessionRegistry(access);
    }

    @Bean
    CommandGateway commandGateway(AccessProperties props, Hj212AccessService access, DeviceStore registry,
                                  KeyVault vault, ActivationService activation, EventBus bus, Clock clock,
                                  ObjectProvider<JdbcTemplate> jdbc, AsyncWriter writer) {
        JdbcTemplate template = jdbc.getIfAvailable();
        CommandStore records = template == null ? CommandStore.NONE : new JdbcCommandStore(template, writer);
        return new Hj212CommandGateway(access, registry, vault, activation, bus, clock, records,
                props.getCommandTimeout(), props.getKey().isAutoRotate());
    }
}
