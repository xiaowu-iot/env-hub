package io.github.xiaowuiot.env.access.registry;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.Ids;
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
 * 数采仪登记的内存实现：配置里预先登记的、自动建档的、联网激活的都放在这里，重启后以配置为准。
 * 测试和没有数据库的场景用；正常部署用 {@link JdbcDeviceStore}。
 */
public class DeviceRegistry implements DeviceStore {

    /** 内存登记没有组织：都挂在默认组织下，数据权限按默认组织算。 */
    static final long DEFAULT_ORG = 1L;

    private final Map<String, DeviceProfile> devices = new ConcurrentHashMap<>();
    private final Map<String, PendingDevice> pending = new ConcurrentHashMap<>();
    private final Clock clock;

    public DeviceRegistry(Clock clock) {
        this.clock = clock;
    }

    /** 登记或覆盖一台数采仪，返回档案。 */
    public DeviceProfile register(String mn, String password, EncryptMode encrypt, String siteName, boolean auto) {
        return register(Registration.of(mn, password, encrypt, siteName, auto));
    }

    @Override
    public DeviceProfile register(Registration r) {
        DeviceProfile old = devices.get(r.mn());
        DeviceProfile p = new DeviceProfile(old != null ? old.dauId() : Ids.next(), r.mn(), r.password(),
                r.encrypt() == null ? EncryptMode.NONE : r.encrypt(),
                r.siteId() != null ? r.siteId() : old != null ? old.siteId() : null,
                r.siteName() != null ? r.siteName() : old != null ? old.siteName() : null, DEFAULT_ORG,
                old != null ? old.detectedVersion() : null, r.auto(), r.status(),
                old != null ? old.hardwareSn() : null, old != null ? old.createdAt() : clock.instant());
        devices.put(r.mn(), p);
        pending.remove(r.mn());
        return p;
    }

    @Override
    public void passwordChanged(String mn, String password) {
        devices.computeIfPresent(mn, (k, p) -> p.withPassword(password));
    }

    @Override
    public void restore(DeviceProfile profile) {
        devices.put(profile.mn(), profile);
    }

    @Override
    public boolean remove(String mn) {
        return devices.remove(mn) != null;
    }

    @Override
    public Optional<DeviceProfile> find(String mn) {
        return Optional.ofNullable(devices.get(mn));
    }

    public Collection<DeviceProfile> all() {
        return devices.values().stream().sorted(Comparator.comparing(DeviceProfile::mn)).toList();
    }

    @Override
    public int count() {
        return devices.size();
    }

    @Override
    public int count(java.util.function.Predicate<Long> orgFilter) {
        return (int) devices.values().stream().filter(p -> orgFilter.test(p.orgId())).count();
    }

    @Override
    public void detected(String mn, String version) {
        devices.computeIfPresent(mn, (k, p) -> version.equals(p.detectedVersion()) ? p : p.withDetectedVersion(version));
    }

    @Override
    public int autoCreatedCount() {
        return (int) devices.values().stream().filter(DeviceProfile::autoCreated).count();
    }

    @Override
    public boolean acceptsUnknown(String mn) {
        return pending.containsKey(mn) || pending.size() < MAX_PENDING;
    }

    /** 同 {@link #seenUnknown(String, String, String, String)}，不记最近一帧。 */
    public boolean seenUnknown(String mn, String remoteAddress, String policy) {
        return seenUnknown(mn, remoteAddress, policy, null);
    }

    @Override
    public boolean seenUnknown(String mn, String remoteAddress, String policy, String lastFrame) {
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

    @Override
    public List<PendingDevice> pending() {
        return pending.values().stream().sorted(Comparator.comparing(PendingDevice::firstSeen)).toList();
    }

    @Override
    public void activated(String mn, CommandGateway.ActivationCandidate c) {
        devices.computeIfPresent(mn, (k, p) -> new DeviceProfile(p.dauId(), p.mn(), p.password(), p.encrypt(),
                p.siteId(), p.siteName(), p.orgId(), p.detectedVersion(), p.autoCreated(), DauStatus.ACTIVE,
                c.hardwareSn(), p.createdAt()));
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
        return new DeviceRef(p.mn(), p.dauId(), p.siteId(), p.siteName(), p.orgId());
    }
}
