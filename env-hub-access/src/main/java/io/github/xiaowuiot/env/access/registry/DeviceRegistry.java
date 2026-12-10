package io.github.xiaowuiot.env.access.registry;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.device.DeviceDirectory;
import io.github.xiaowuiot.env.core.device.DeviceRef;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 数采仪登记的内存实现（core {@link DeviceDirectory} 的实现）：配置里预先登记的、接口登记的、自动建档的、
 * 联网激活的都放在这里；未登记设备记进待审核列表。台账表做好后由平台模块提供数据库实现，这个类退成缓存。
 */
public class DeviceRegistry implements DeviceDirectory {

    /** 台账还没有组织字段：都挂在默认组织下，数据权限按默认组织算。 */
    static final long DEFAULT_ORG = 1L;

    private final Map<String, DeviceProfile> devices = new ConcurrentHashMap<>();
    private final Map<String, PendingDevice> pending = new ConcurrentHashMap<>();
    private final Clock clock;

    public DeviceRegistry(Clock clock) {
        this.clock = clock;
    }

    /** 登记或覆盖一台数采仪，返回档案。 */
    public DeviceProfile register(String mn, String password, EncryptMode encrypt, String siteName, boolean auto) {
        DeviceProfile old = devices.get(mn);
        DeviceProfile p = new DeviceProfile(old != null ? old.dauId() : Ids.next(), mn, password,
                encrypt == null ? EncryptMode.NONE : encrypt, siteName, DEFAULT_ORG,
                old != null ? old.detectedVersion() : null, auto, old != null ? old.createdAt() : clock.instant());
        devices.put(mn, p);
        pending.remove(mn);
        return p;
    }

    /** 把档案恢复成之前的样子（赋码失败回滚用）。 */
    public void restore(DeviceProfile profile) {
        devices.put(profile.mn(), profile);
    }

    public boolean remove(String mn) {
        return devices.remove(mn) != null;
    }

    public Optional<DeviceProfile> find(String mn) {
        return Optional.ofNullable(devices.get(mn));
    }

    public Collection<DeviceProfile> all() {
        return devices.values().stream().sorted(Comparator.comparing(DeviceProfile::mn)).toList();
    }

    public EncryptMode encryptMode(String mn) {
        DeviceProfile p = devices.get(mn);
        return p == null ? EncryptMode.OPTIONAL : p.encrypt();
    }

    /** 记下识别到的协议版本。 */
    public void detected(String mn, String version) {
        devices.computeIfPresent(mn, (k, p) -> version.equals(p.detectedVersion()) ? p : p.withDetectedVersion(version));
    }

    /**
     * 待审核列表最多记多少个 MN。未登记的报文不校验密码，换着 MN 一直发的话列表会无限增长
     */
    public static final int MAX_PENDING = 10_000;

    /** 这个 MN 能不能记进待审核列表：已经在列表里，或者列表还没满。 */
    public boolean acceptsUnknown(String mn) {
        return pending.containsKey(mn) || pending.size() < MAX_PENDING;
    }

    /**
     * 未登记的数采仪又发来一条报文：记进列表（列表满了、又是新 MN 时不记，返回 false）。
     *
     * @return true 表示第一次见到（调用方发事件）
     */
    public boolean seenUnknown(String mn, String remoteAddress, String policy) {
        if (!acceptsUnknown(mn)) {
            return false;
        }
        Instant now = clock.instant();
        boolean[] first = {false};
        pending.compute(mn, (k, old) -> {
            if (old == null) {
                first[0] = true;
                return new PendingDevice(mn, remoteAddress, policy, now, now, 1);
            }
            return new PendingDevice(mn, remoteAddress != null ? remoteAddress : old.remoteAddress(), policy,
                    old.firstSeen(), now, old.frameCount() + 1);
        });
        return first[0];
    }

    public List<PendingDevice> pending() {
        return pending.values().stream().sorted(Comparator.comparing(PendingDevice::firstSeen)).toList();
    }

    @Override
    public DeviceRef resolve(String mn) {
        DeviceProfile p = devices.get(mn);
        return p == null ? DeviceRef.unregistered(mn) : ref(p);
    }

    @Override
    public Optional<DeviceRef> findByDau(long dauId) {
        return devices.values().stream().filter(p -> p.dauId() == dauId).findFirst().map(DeviceRegistry::ref);
    }

    private static DeviceRef ref(DeviceProfile p) {
        return new DeviceRef(p.mn(), p.dauId(), null, p.siteName(), p.orgId());
    }
}
