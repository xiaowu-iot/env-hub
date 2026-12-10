package io.github.xiaowuiot.env.platform.security;

import java.util.Optional;

/**
 * 站点 → 所属组织，数据权限检查用。由站点台账实现（要带缓存）；台账装配之前用兜底实现。
 */
@FunctionalInterface
public interface SiteOrgLookup {

    /** 站点不存在返回空。 */
    Optional<Long> orgOf(long siteId);
}
