package io.github.xiaowuiot.env.access.activation;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.codec.Versions;
import io.github.xiaowuiot.env.access.registry.DauStatus;
import io.github.xiaowuiot.env.access.registry.DeviceProfile;
import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.core.command.CommandGateway.ActivationCandidate;
import io.github.xiaowuiot.env.core.command.CommandGateway.ActivationOrder;
import io.github.xiaowuiot.env.core.common.Addresses;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.device.KeyVault;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.codec.util.RateLimitedLog;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Activation;
import io.github.xiaowuiot.protocol.hj212.server.Hj212ActivationHandler;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 2025 版联网激活（6.8、附录 C.2、C.3）：MN 为空的数采仪发 1001 → 进待激活列表（落库）、发 ACTIVATION_REQUEST 事件 →
 * 管理员核对硬件信息和远端地址后赋码（{@link #approve}）→ 下发 1002 → 现场机用新 MN 回 9011 / 9012 → 按新 MN 上线。
 * <p>
 * 硬件序号不是秘密，可以被冒用：同一个硬件序号出现在几条连接上时，不指定连接就不赋码，让管理员先核实。
 * 赋码默认不覆盖已登记的 MN（重新激活要显式确认）；1002 失败（超时、被拒）时回滚登记，执行成功后才登记初始密钥。
 */
@Slf4j
public class ActivationService implements Hj212ActivationHandler {

    private final EventBus bus;
    private final DeviceStore registry;
    private final KeyVault vault;
    private final Clock clock;
    private volatile Supplier<Hj212CommandSender> sender;

    public ActivationService(EventBus bus, DeviceStore registry, KeyVault vault, Clock clock) {
        this.bus = bus;
        this.registry = registry;
        this.vault = vault;
        this.clock = clock;
    }

    /** 接入服务启动后接上命令发送器。 */
    public void attach(Supplier<Hj212CommandSender> sender) {
        this.sender = sender;
    }

    /**
     * 1001 不校验密码、现场机会反复发：同一个硬件序号多久才再打一次日志、再发一次 ACTIVATION_REQUEST 事件
     * （事件会经推送转给外部系统）
     */
    static final long RENOTIFY_MILLIS = 3_600_000L;
    static final int MAX_NOTIFIED = 10_000;
    private static final RateLimitedLog FULL_LOG = new RateLimitedLog(
            org.slf4j.LoggerFactory.getLogger(ActivationService.class), 60_000);

    /** 硬件序号 → 上次发事件的时间（毫秒），最多记 {@value #MAX_NOTIFIED} 个，满了丢最老的。 */
    private final Map<String, Long> notified = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > MAX_NOTIFIED;
        }
    };

    @Override
    public void onHardwareInfo(Hj212Activation a) {
        if (a.hardwareSn() == null) {
            // 没有硬件序号赋不了码（协议库已经打过警告）
            return;
        }
        if (!registry.activationRequested(candidate(a))) {
            // 待激活列表满了（多半是有人刷 1001）：不记、不发事件
            FULL_LOG.warn("待激活列表已满，新的硬件序号不再记录", Addresses.normalize(a.remoteAddress()), null);
            return;
        }
        long now = clock.millis();
        String key = String.valueOf(a.hardwareSn());
        synchronized (notified) {
            Long last = notified.get(key);
            if (last != null && now - last < RENOTIFY_MILLIS) {
                // 同一个硬件序号刚报过：列表里已经更新，日志和事件不重复
                return;
            }
            notified.put(key, now);
        }
        log.info("收到联网激活请求：硬件序号 {}，来自 {}", a.hardwareSn(), Addresses.normalize(a.remoteAddress()));
        Map<String, String> hardware = new LinkedHashMap<>();
        put(hardware, "i23005", a.hardwareSn());
        put(hardware, "i23006", a.cpuId());
        List<String> macs = a.macs();
        for (int i = 0; i < macs.size(); i++) {
            put(hardware, "i2300" + (7 + i), macs.get(i));
        }
        bus.publish(new HubEvent.ActivationRequested(DeviceRef.unregistered(""), Addresses.normalize(a.remoteAddress()),
                hardware, clock.instant()));
    }

    @Override
    public void onActivated(Session session, Hj212Activation activation) {
        log.info("联网激活完成：硬件序号 {} → MN {}", activation.hardwareSn(), session == null ? "?" : session.getDeviceId());
    }

    @Override
    public void onActivationFailed(Hj212Activation activation, Hj212CommandSender.Result result, Throwable error) {
        log.warn("联网激活失败：硬件序号 {}，{}", activation.hardwareSn(), result != null ? result : String.valueOf(error));
    }

    /** 在线的待激活记录（已断开的不列）。 */
    public List<ActivationCandidate> pending() {
        return commandSender().pendingActivations().stream().map(ActivationService::candidate).toList();
    }

    static ActivationCandidate candidate(Hj212Activation a) {
        return new ActivationCandidate(a.connectionId(), a.hardwareSn(), a.cpuId(), a.macs(), Versions.name(a.version()),
                Addresses.normalize(a.remoteAddress()), Instant.ofEpochMilli(a.receivedAt()));
    }

    /**
     * 赋码：先登记新 MN（现场机用新 MN 回 9011 时要通过密码校验），再从发 1001 的那条连接下发 1002；
     * 执行成功后登记初始密钥、记下硬件信息，失败时把登记恢复原样。
     *
     * @return 1002 的执行结果
     */
    public CompletableFuture<Hj212CommandSender.Result> approve(ActivationOrder order) {
        String hardwareSn = order.hardwareSn();
        if (hardwareSn == null || hardwareSn.isBlank()) {
            throw BizException.i18n(CommonError.NOT_FOUND, "access.activation.notPending", "");
        }
        List<Hj212Activation> matches = commandSender().pendingActivations().stream()
                .filter(x -> hardwareSn.equals(x.hardwareSn()))
                .filter(x -> order.connectionId() == null || order.connectionId().equals(x.connectionId()))
                .toList();
        if (matches.isEmpty()) {
            throw BizException.i18n(CommonError.NOT_FOUND, "access.activation.notPending", hardwareSn);
        }
        if (matches.stream().map(Hj212Activation::connectionId).distinct().count() > 1) {
            String remotes = matches.stream().map(x -> Addresses.normalize(x.remoteAddress()))
                    .collect(Collectors.joining(", "));
            throw BizException.i18n(CommonError.CONFLICT, "access.activation.ambiguous", hardwareSn, matches.size(),
                    remotes);
        }
        // 待激活表按连接 + 硬件序号存，同一条连接只有一条
        Hj212Activation a = matches.get(0);
        if (order.mn() == null || order.mn().isBlank()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "access.activation.mnRequired");
        }
        String mn = order.mn().trim();
        Optional<DeviceProfile> previous = registry.find(mn);
        if (previous.isPresent() && !order.reactivate()) {
            throw BizException.i18n(CommonError.CONFLICT, "access.activation.mnRegistered", mn);
        }
        String key = order.initialKey() == null || order.initialKey().isBlank() ? null : order.initialKey().trim();
        EncryptMode encrypt = encryptMode(order.encryptMode(), key);
        if (encrypt == EncryptMode.REQUIRED && key == null && vault.keys(mn).isEmpty()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "access.device.keyRequired");
        }
        String password = order.password() != null && !order.password().isBlank() ? order.password() : a.pw();
        registry.register(new DeviceStore.Registration(mn, password, encrypt, order.siteId(),
                previous.map(DeviceProfile::siteName).orElse(null), false, DauStatus.PENDING_ACTIVATION));
        CompletableFuture<Hj212CommandSender.Result> f;
        try {
            f = commandSender().activate(a, mn);
        } catch (RuntimeException e) {
            rollback(mn, previous);
            throw e;
        }
        ActivationCandidate candidate = candidate(a);
        // 9012 在 IO 线程里完成这个 future，回调同步执行，在现场机下一条（加密）报文之前就登记好密钥
        return f.whenComplete((r, e) -> {
            if (e == null && r.isSuccess()) {
                if (key != null) {
                    vault.put(mn, key, null);
                }
                registry.activated(mn, candidate);
            } else {
                rollback(mn, previous);
                log.warn("硬件序号 {} 赋码 {} 没有成功，登记已恢复", hardwareSn, mn);
            }
        });
    }

    private static EncryptMode encryptMode(String s, String key) {
        if (s == null || s.isBlank()) {
            return key != null ? EncryptMode.REQUIRED : EncryptMode.OPTIONAL;
        }
        try {
            return EncryptMode.valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "access.device.encryptInvalid", s);
        }
    }

    private void rollback(String mn, Optional<DeviceProfile> previous) {
        try {
            if (previous.isPresent()) {
                registry.restore(previous.get());
            } else {
                registry.remove(mn);
            }
        } catch (RuntimeException e) {
            log.warn("赋码 {} 失败后恢复登记出错：{}", mn, e.toString());
        }
    }

    private Hj212CommandSender commandSender() {
        Supplier<Hj212CommandSender> s = sender;
        if (s == null) {
            throw new BizException(CommonError.UNAVAILABLE);
        }
        return s.get();
    }

    private static void put(Map<String, String> map, String code, String value) {
        if (value != null) {
            map.put(code, value);
        }
    }
}
