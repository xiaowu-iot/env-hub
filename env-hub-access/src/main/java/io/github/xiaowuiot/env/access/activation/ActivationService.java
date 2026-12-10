package io.github.xiaowuiot.env.access.activation;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.codec.Versions;
import io.github.xiaowuiot.env.access.registry.DeviceProfile;
import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.device.KeyVault;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Activation;
import io.github.xiaowuiot.protocol.hj212.server.Hj212ActivationHandler;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 2025 版联网激活（6.8、附录 C.2、C.3）：MN 为空的数采仪发 1001 → 进待激活列表、发 ACTIVATION_REQUEST 事件 →
 * 管理员核对硬件信息和远端地址后赋码（{@link #approve}）→ 下发 1002 → 现场机用新 MN 回 9011 / 9012 → 按新 MN 上线。
 * <p>
 * 硬件序号不是秘密，可以被冒用：同一个硬件序号出现在几条连接上时不赋码，让管理员先核实。
 * 赋码默认不覆盖已登记的 MN（重新激活要显式确认）；1002 失败（超时、被拒）时回滚登记，密钥执行成功后才登记。
 */
@Slf4j
public class ActivationService implements Hj212ActivationHandler {

    /**
     * 待激活的数采仪。
     *
     * @param hardwareSn    数采仪唯一标识 i23005
     * @param cpuId         CPUID i23006
     * @param macs          网卡物理地址 i23007~i23009
     * @param remoteAddress 发 1001 的连接的远端地址
     */
    public record PendingActivation(String hardwareSn, String cpuId, List<String> macs, String version,
                                    String remoteAddress, Instant receivedAt) {
    }

    /**
     * 赋码。
     *
     * @param mn         分配的入网编码
     * @param password   访问密码，空时沿用 1001 里的
     * @param encrypt    加密要求，空时有密钥按 REQUIRED、没有按 OPTIONAL
     * @param key        初始密钥（16 个字符），数采仪加密上传时必须登记
     * @param reactivate MN 已登记时是否覆盖（重新激活）；不确认时拒绝
     */
    public record Approval(String mn, String password, EncryptMode encrypt, String key, String siteName,
                           boolean reactivate) {

        public Approval(String mn, String password, EncryptMode encrypt, String key, String siteName) {
            this(mn, password, encrypt, key, siteName, false);
        }
    }

    private final EventBus bus;
    private final DeviceRegistry registry;
    private final KeyVault vault;
    private final Clock clock;
    private volatile Supplier<Hj212CommandSender> sender;

    public ActivationService(EventBus bus, DeviceRegistry registry, KeyVault vault, Clock clock) {
        this.bus = bus;
        this.registry = registry;
        this.vault = vault;
        this.clock = clock;
    }

    /** 接入服务启动后接上命令发送器。 */
    public void attach(Supplier<Hj212CommandSender> sender) {
        this.sender = sender;
    }

    @Override
    public void onHardwareInfo(Hj212Activation a) {
        log.info("收到联网激活请求：硬件序号 {}，来自 {}", a.hardwareSn(), a.remoteAddress());
        Map<String, String> hardware = new LinkedHashMap<>();
        put(hardware, "i23005", a.hardwareSn());
        put(hardware, "i23006", a.cpuId());
        List<String> macs = a.macs();
        for (int i = 0; i < macs.size(); i++) {
            put(hardware, "i2300" + (7 + i), macs.get(i));
        }
        bus.publish(new HubEvent.ActivationRequested(DeviceRef.unregistered(""), a.remoteAddress(), hardware,
                clock.instant()));
    }

    @Override
    public void onActivated(Session session, Hj212Activation activation) {
        log.info("联网激活完成：硬件序号 {} → MN {}", activation.hardwareSn(), session == null ? "?" : session.getDeviceId());
    }

    @Override
    public void onActivationFailed(Hj212Activation activation, Hj212CommandSender.Result result, Throwable error) {
        log.warn("联网激活失败：硬件序号 {}，{}", activation.hardwareSn(), result != null ? result : String.valueOf(error));
    }

    public List<PendingActivation> pending() {
        return commandSender().pendingActivations().stream()
                .map(a -> new PendingActivation(a.hardwareSn(), a.cpuId(), a.macs(), Versions.name(a.version()),
                        a.remoteAddress(), Instant.ofEpochMilli(a.receivedAt())))
                .toList();
    }

    /**
     * 赋码：先登记新 MN（现场机用新 MN 回 9011 时要通过密码校验），再从发 1001 的那条连接下发 1002；
     * 执行成功后登记密钥，失败时把登记恢复原样。
     *
     * @return 1002 的执行结果
     */
    public CompletableFuture<Hj212CommandSender.Result> approve(String hardwareSn, Approval approval) {
        List<Hj212Activation> matches = commandSender().pendingActivations().stream()
                .filter(x -> hardwareSn.equals(x.hardwareSn())).toList();
        if (matches.isEmpty()) {
            throw BizException.i18n(CommonError.NOT_FOUND, "access.activation.notPending", hardwareSn);
        }
        if (matches.stream().map(Hj212Activation::connectionId).distinct().count() > 1) {
            String remotes = matches.stream().map(Hj212Activation::remoteAddress).collect(Collectors.joining(", "));
            throw BizException.i18n(CommonError.CONFLICT, "access.activation.ambiguous", hardwareSn, matches.size(),
                    remotes);
        }
        // 待激活表按连接 + 硬件序号存，同一条连接只有一条
        Hj212Activation a = matches.get(0);
        if (approval.mn() == null || approval.mn().isBlank()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "access.activation.mnRequired");
        }
        String mn = approval.mn().trim();
        Optional<DeviceProfile> previous = registry.find(mn);
        if (previous.isPresent() && !approval.reactivate()) {
            throw BizException.i18n(CommonError.CONFLICT, "access.activation.mnRegistered", mn);
        }
        String key = approval.key() == null || approval.key().isBlank() ? null : approval.key().trim();
        EncryptMode encrypt = approval.encrypt() != null ? approval.encrypt()
                : key != null ? EncryptMode.REQUIRED : EncryptMode.OPTIONAL;
        String password = approval.password() != null && !approval.password().isBlank() ? approval.password() : a.pw();
        registry.register(mn, password, encrypt, approval.siteName(), false);
        CompletableFuture<Hj212CommandSender.Result> f;
        try {
            f = commandSender().activate(a, mn);
        } catch (RuntimeException e) {
            rollback(mn, previous);
            throw e;
        }
        // 9012 在 IO 线程里完成这个 future，回调同步执行，在现场机下一条（加密）报文之前就登记好密钥
        return f.whenComplete((r, e) -> {
            if (e == null && r.isSuccess()) {
                if (key != null) {
                    vault.put(mn, key, null);
                }
            } else {
                rollback(mn, previous);
                log.warn("硬件序号 {} 赋码 {} 没有成功，登记已恢复", hardwareSn, mn);
            }
        });
    }

    private void rollback(String mn, Optional<DeviceProfile> previous) {
        if (previous.isPresent()) {
            registry.restore(previous.get());
        } else {
            registry.remove(mn);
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
