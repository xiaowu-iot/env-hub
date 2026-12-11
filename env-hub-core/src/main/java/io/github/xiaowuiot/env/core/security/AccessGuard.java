package io.github.xiaowuiot.env.core.security;

import java.util.Optional;
import java.util.function.Predicate;

/**
 * 数据权限检查（SPI）：互联、AI 模块的接口需要判断「当前用户能不能看这个站点 / 这台数采仪」，由平台模块实现。
 * 不在 Web 请求里（定时任务、Agent 后台运行）时按实现的约定处理。
 */
public interface AccessGuard {

    Optional<CurrentUser> currentUser();

    /** 当前用户能否访问这台数采仪（按 MN）；不能则抛 {@code BizException(FORBIDDEN)}。 */
    void checkDevice(String mn);

    /** 当前用户能否访问这个站点；不能则抛 {@code BizException(FORBIDDEN)}。 */
    void checkSite(long siteId);

    /** 不抛异常的版本，过滤列表时用。默认实现基于 {@link #checkDevice}，实现方可以覆盖成更便宜的判断。 */
    default boolean canAccessDevice(String mn) {
        try {
            checkDevice(mn);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 当前用户是否有某个权限点，如 {@code command:send}、{@code push:manage}。 */
    boolean hasPermission(String permission);

    /** 当前用户可见的组织过滤器，用于内存里过滤事件（WebSocket 推送）。 */
    Predicate<Long> orgFilter();

    /** 当前用户不受数据范围限制（超级管理员、后台任务、没有平台角色时）。 */
    default boolean unrestricted() {
        // 不受限的范围连"没有组织"的数据也放行
        return orgFilter().test(null);
    }

    /**
     * 当前登录用户。
     *
     * @param superAdmin 超级管理员不受数据权限限制
     */
    record CurrentUser(long userId, String username, String displayName, Long orgId, boolean superAdmin) {
    }
}
