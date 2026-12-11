package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.access.AccessProperties.UnknownDevicePolicy;
import io.github.xiaowuiot.env.access.activation.ActivationService;
import io.github.xiaowuiot.env.access.codec.UplinkPublisher;
import io.github.xiaowuiot.env.access.codec.Versions;
import io.github.xiaowuiot.env.access.crypto.VaultKeyLookup;
import io.github.xiaowuiot.env.access.registry.DeviceProfile;
import io.github.xiaowuiot.env.access.raw.FrameTap;
import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.access.registry.ProfileGate;
import io.github.xiaowuiot.env.access.session.ConnectionGuard;
import io.github.xiaowuiot.env.access.session.MultiSessionManager;
import io.github.xiaowuiot.env.core.common.Addresses;
import io.github.xiaowuiot.env.core.config.RuntimeSettings;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.device.KeyVault;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.codec.session.SessionListener;
import io.github.xiaowuiot.protocol.codec.util.RateLimitedLog;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * HJ 212 接入服务：启动协议库的 {@link Hj212Server}，把会话、上行数据、激活、密钥接到平台上。
 * <ul>
 *   <li>会话表用 {@link MultiSessionManager}，同一 MN 允许多条连接，每条连接上下线各发一次事件</li>
 *   <li>密码校验按数采仪登记；未登记的按策略（系统设置 {@code hj212.unknown-device} 优先，其次配置）处理</li>
 *   <li>应答（9013 / 9014）交给协议库按 Flag 的应答位回</li>
 *   <li>2025 加密：密钥从 {@link KeyVault} 取；现场机请求换钥（1014）交给命令网关（{@link #onKeyRequest}），换钥成功后在这里换上新密钥</li>
 *   <li>报文监视：每条连接建立时插上 {@link FrameTap}</li>
 * </ul>
 */
@Slf4j
public final class Hj212AccessService implements SmartLifecycle {

    /** 协议库记关闭原因用的连接属性（同名即同一个键）。 */
    private static final AttributeKey<String> CLOSE_REASON = AttributeKey.valueOf("iot.closeReason");
    private static final RateLimitedLog UNKNOWN_FULL_LOG = new RateLimitedLog(
            org.slf4j.LoggerFactory.getLogger(Hj212AccessService.class), 60_000);

    private final AccessProperties props;
    private final EventBus bus;
    private final DeviceStore registry;
    private final KeyVault vault;
    private final ActivationService activation;
    private final Optional<RuntimeSettings> settings;
    private final Clock clock;
    private final MultiSessionManager sessions;
    private final ConnectionGuard guard;
    private final UplinkPublisher uplink;
    private final Hj212Server server;
    private volatile boolean running;
    private final List<Consumer<Channel>> connectListeners = new CopyOnWriteArrayList<>();

    public Hj212AccessService(AccessProperties props, EventBus bus, DeviceStore registry, KeyVault vault,
                              ActivationService activation, Optional<RuntimeSettings> settings,
                              io.github.xiaowuiot.env.core.config.ProtocolZone zone, Clock clock, MeterRegistry meters) {
        this(props, bus, registry, vault, activation, settings, zone, clock, meters, null, null);
    }

    /**
     * @param tap  报文监视的取样点，null 表示不监视
     * @param gate 档案、密钥没进缓存时挂起报文、后台查库，null 表示不用（内存登记）
     */
    public Hj212AccessService(AccessProperties props, EventBus bus, DeviceStore registry, KeyVault vault,
                              ActivationService activation, Optional<RuntimeSettings> settings,
                              io.github.xiaowuiot.env.core.config.ProtocolZone zone, Clock clock, MeterRegistry meters,
                              FrameTap tap, ProfileGate gate) {
        this.props = props;
        this.bus = bus;
        this.registry = registry;
        this.vault = vault;
        this.activation = activation;
        this.settings = settings;
        this.clock = clock;
        this.uplink = new UplinkPublisher(bus, registry, zone, clock, meters);
        this.sessions = new MultiSessionManager(props.getMaxConnectionsPerMn());
        this.guard = new ConnectionGuard(props.getAuthTimeout(), props.getMaxHardwareSnPerConnection());
        this.server = Hj212Server.builder()
                .port(props.getPort())
                .idleSeconds((int) Math.max(30, props.getIdleTimeout().toSeconds()))
                .sessions(sessions)
                .passwordChecker(this::checkPassword)
                .listener(uplink)
                .keys(new VaultKeyLookup(vault, registry))
                .activation(activation)
                .build();
        if (props.getBindAddress() != null && !props.getBindAddress().isBlank()) {
            server.getTcpServer().setBindAddress(props.getBindAddress().trim());
        }
        // 公网端口：总连接数、单 IP 连接数有上限（ConnectionLimiter 在流水线最前面，超了直接断开）
        server.getTcpServer().setConnectionLimits(Math.max(0, props.getMaxConnections()),
                Math.max(0, props.getMaxConnectionsPerIp()));
        // 协议库自带的原始报文记录用不到（报文监视是 FrameTap / RecentFrames），还会在内存里留一份带明文 PW 的原文
        server.getTcpServer().setRawRecording(false);
        server.getCommandSender().setKeyEvents(this::onKeyChanged);
        activation.attach(server::getCommandSender);
        sessions.addSessionListener(new MultiSessionManager.Listener() {
            @Override
            public void onOnline(Session session) {
                // 上线时协议库还没把版本、加密这些记到会话上：放到当前报文处理完之后再发事件
                session.getChannel().eventLoop().execute(() -> publishOnline(session));
            }

            @Override
            public void onOffline(Session session) {
                String reason = session.getChannel().attr(CLOSE_REASON).get();
                bus.publish(new HubEvent.SessionOffline(registry.resolve(session.getDeviceId()),
                        connectionId(session.getChannel()), reason == null ? "连接断开" : reason, clock.instant()));
            }
        });
        sessions.addListener(new SessionListener() {
            @Override
            public void onConnect(String protocol, Channel channel) {
                guard.install(channel);
                if (tap != null) {
                    tap.install(channel);
                }
                if (gate != null) {
                    // 装在报文监视之后：插在切帧处理器紧后面，挂起的报文放行时才经过报文监视
                    gate.install(channel);
                }
                for (Consumer<Channel> l : connectListeners) {
                    l.accept(channel);
                }
            }

            @Override
            public void onAuth(String protocol, Channel channel, String deviceId, String action, boolean success,
                               String detail) {
                if (!success) {
                    onRejected(channel, deviceId);
                }
            }
        });
        if (meters != null) {
            for (String v : new String[]{"2005", "2017", "2025"}) {
                Gauge.builder("eh.access.sessions", sessions, s -> s.all().stream()
                        .filter(x -> v.equals(Versions.name((Integer) x.getAttribute(Hj212CommandSender.ATTR_VERSION))))
                        .count()).tag("version", v).register(meters);
            }
            Gauge.builder("eh.access.connections", sessions, MultiSessionManager::size).register(meters);
            io.github.xiaowuiot.protocol.codec.server.ConnectionLimiter limiter = server.getTcpServer().getLimiter();
            if (limiter != null) {
                Gauge.builder("eh.access.tcp.connections", limiter,
                        io.github.xiaowuiot.protocol.codec.server.ConnectionLimiter::connections).register(meters);
                io.micrometer.core.instrument.FunctionCounter.builder("eh.access.connections.rejected", limiter,
                        io.github.xiaowuiot.protocol.codec.server.ConnectionLimiter::rejected).register(meters);
            }
            io.micrometer.core.instrument.FunctionCounter.builder("eh.access.auth.timeouts", guard,
                    ConnectionGuard::authTimeouts).register(meters);
            io.micrometer.core.instrument.FunctionCounter.builder("eh.access.connections.kicked", guard,
                    ConnectionGuard::kicked).register(meters);
        }
    }

    // ---------------- 对外 ----------------

    public MultiSessionManager sessions() {
        return sessions;
    }

    /** 每条连接建立时回调（往流水线里插处理器用），在 IO 线程上。 */
    public void onConnect(Consumer<Channel> listener) {
        connectListeners.add(listener);
    }

    public Hj212CommandSender commandSender() {
        return server.getCommandSender();
    }

    /** 实际监听的端口（配置为 0 时是随机分配的）。 */
    public int port() {
        return server.getTcpServer().getPort();
    }

    /** 当前的未登记策略：系统设置优先，其次配置文件。 */
    public UnknownDevicePolicy unknownDevicePolicy() {
        return settings.flatMap(s -> s.find("hj212.unknown-device"))
                .map(v -> {
                    try {
                        return UnknownDevicePolicy.valueOf(v.trim().toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException e) {
                        return null;
                    }
                })
                .orElse(props.getUnknownDevice());
    }

    public DeviceSession toDeviceSession(Session s) {
        Integer version = s.getAttribute(Hj212CommandSender.ATTR_VERSION);
        Object key = s.getAttribute(Hj212CommandSender.ATTR_KEY);
        return new DeviceSession(connectionId(s.getChannel()), s.getDeviceId(), Versions.name(version), key != null,
                "0", Addresses.format(s.getChannel().remoteAddress()), Instant.ofEpochMilli(s.getCreateTime()),
                Instant.ofEpochMilli(s.getLastActiveTime()));
    }

    // ---------------- 密码校验与未登记设备 ----------------

    /** 在 IO 线程上调用：只读内存（{@link io.github.xiaowuiot.env.access.registry.ProfileGate} 已经把档案查好）。 */
    private boolean checkPassword(String mn, String pw) {
        Optional<DeviceProfile> p = registry.find(mn);
        if (p.isPresent()) {
            return !p.get().disabled() && p.get().passwordMatches(pw);
        }
        if (!registry.known(mn)) {
            // 还没查到（查库限流了）：这一帧先不收，不能当成没登记去自动建档
            return false;
        }
        if (unknownDevicePolicy() == UnknownDevicePolicy.AUTO_CREATE) {
            // 内存里先建好，写库交给写库线程
            registry.autoCreate(mn, pw);
            log.info("未登记的数采仪 {} 按策略自动建档", mn);
            return true;
        }
        return false;
    }

    /** 密码校验没通过：未登记的记进列表、发事件（每条连接一次），拒绝策略还要断开连接；停用的断开。 */
    private void onRejected(Channel channel, String mn) {
        if (mn != null && !registry.known(mn)) {
            // 档案还没查到（查库限流了）：不知道是密码错还是没登记，先不记
            return;
        }
        Optional<DeviceProfile> profile = mn == null ? Optional.empty() : registry.find(mn);
        if (profile.isPresent() && profile.get().disabled()) {
            log.info("数采仪 {} 已停用，断开 {}", mn, Addresses.format(channel.remoteAddress()));
            channel.attr(CLOSE_REASON).setIfAbsent("已停用");
            channel.close();
            return;
        }
        if (mn == null || profile.isPresent()) {
            log.warn("数采仪 {} 密码错误，来自 {}", mn, Addresses.format(channel.remoteAddress()));
            return;
        }
        UnknownDevicePolicy policy = unknownDevicePolicy();
        String remote = Addresses.format(channel.remoteAddress());
        if (!registry.acceptsUnknown(mn)) {
            // 待审核列表满了：多半是有人换着 MN 刷，不再记录、不再发事件
            UNKNOWN_FULL_LOG.warn("待审核列表已满（" + DeviceStore.MAX_PENDING + "），未登记的数采仪不再记录",
                    remote, null);
            if (policy == UnknownDevicePolicy.REJECT) {
                channel.attr(CLOSE_REASON).setIfAbsent("未登记，按策略拒绝");
                channel.close();
            }
            return;
        }
        boolean first = registry.seenUnknown(mn, remote, policy.name(), channel.attr(FrameTap.LAST_FRAME).get());
        log.info("未登记的数采仪 {}（{}），按策略 {} 处理{}", mn, remote, policy, first ? "" : "（再次出现）");
        bus.publish(new HubEvent.UnknownDeviceSeen(DeviceRef.unregistered(mn), remote, policy.name(), clock.instant()));
        if (policy == UnknownDevicePolicy.REJECT) {
            channel.attr(CLOSE_REASON).setIfAbsent("未登记，按策略拒绝");
            channel.close();
        }
    }

    private void publishOnline(Session session) {
        if (!session.isActive()) {
            return;
        }
        bus.publish(new HubEvent.SessionOnline(registry.resolve(session.getDeviceId()), toDeviceSession(session),
                clock.instant()));
    }

    // ---------------- 密钥 ----------------

    /**
     * 现场机请求换钥（1014，附录 C.7）时调用，带上请求来自的会话（连接）。由命令网关接上：生成新密钥、写命令记录、
     * 用旧密钥加密下发，执行成功后在 {@link #onKeyChanged} 换上。
     */
    public void onKeyRequest(BiConsumer<Session, Hj212Packet> handler) {
        uplink.onKeyRequest(handler);
    }

    /** 上行统计数据归哪条命令（命令网关按命令跟踪提供），归上的在 DATA_STAT 事件里带命令 ID。 */
    public void commandOwner(java.util.function.Function<Hj212Packet, Long> owner) {
        uplink.commandOwner(owner);
    }

    private void onKeyChanged(String mn, String newKey, String skCreateTime) {
        vault.rotate(mn, newKey, skCreateTime);
        log.info("数采仪 {} 已换用新密钥", mn);
        bus.publish(new HubEvent.KeyEvent(registry.resolve(mn), HubEvent.KeyAction.ROTATED, skCreateTime,
                vault.info(mn).map(io.github.xiaowuiot.env.core.device.KeyVault.KeyInfo::expiresAt).orElse(null),
                clock.instant()));
    }

    private static String connectionId(Channel channel) {
        return channel.id().asShortText();
    }

    // ---------------- 生命周期 ----------------

    @Override
    public void start() {
        if (!props.isEnabled()) {
            log.info("HJ 212 接入服务未启用（eh.hj212.enabled=false）");
            return;
        }
        try {
            server.start();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HJ 212 接入服务启动被中断", e);
        }
        running = true;
    }

    @Override
    public void stop() {
        if (running) {
            running = false;
            server.stop();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
