package io.github.xiaowuiot.env.integration.support;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.i18n.Messages;

import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

/**
 * 站点范围：推送订阅决定「哪些站点的数据往外送」。
 *
 * @param type                范围类型
 * @param ids                 ORG 时是组织 ID（含下级），SITE 时是站点 ID
 * @param includeUnregistered ALL 时是否包含没登记的数采仪（其他类型的范围本来就要求登记并挂了站点）
 */
public record SiteScope(Type type, Set<Long> ids, Boolean includeUnregistered) {

    public enum Type {
        /** 全部站点 */
        ALL,
        /** 指定组织，含下级组织 */
        ORG,
        /** 指定站点 */
        SITE
    }

    public SiteScope {
        Objects.requireNonNull(type, "type");
        ids = ids == null ? Set.of() : Set.copyOf(ids);
        includeUnregistered = includeUnregistered != null && includeUnregistered;
        if (type != Type.ALL && ids.isEmpty()) {
            throw new IllegalArgumentException(Messages.get("push.scope.selectOne"));
        }
    }

    public static SiteScope all(boolean includeUnregistered) {
        return new SiteScope(Type.ALL, Set.of(), includeUnregistered);
    }

    /**
     * @param orgContains 「组织 A 包含组织 B（含 A 自己）」，没有平台模块时传 {@code Objects::equals}（只认直接所属）
     */
    public boolean matches(DeviceRef device, BiPredicate<Long, Long> orgContains) {
        return switch (type) {
            case ALL -> device.registered() || includeUnregistered;
            case ORG -> device.orgId() != null && ids.stream().anyMatch(o -> orgContains.test(o, device.orgId()));
            case SITE -> device.siteId() != null && ids.contains(device.siteId());
        };
    }

    // ---------------- 存库：类型 + 逗号分隔的 ID ----------------

    public String idsText() {
        return ids.stream().sorted().map(String::valueOf).collect(Collectors.joining(","));
    }

    public static SiteScope of(String type, String ids, boolean includeUnregistered) {
        Set<Long> set = ids == null || ids.isBlank() ? Set.of()
                : Arrays.stream(ids.split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(Long::valueOf)
                .collect(Collectors.toUnmodifiableSet());
        return new SiteScope(Type.valueOf(type), set, includeUnregistered);
    }
}
