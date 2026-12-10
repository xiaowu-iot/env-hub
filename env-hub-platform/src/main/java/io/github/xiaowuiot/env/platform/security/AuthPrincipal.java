package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.core.security.AccessGuard;

/**
 * 已登录用户（放在 SecurityContext 里）。
 *
 * @param sessionId 登录会话 ID（访问令牌的 sid），退出登录时据此作废
 */
public record AuthPrincipal(long userId, String username, String displayName, long orgId, boolean superAdmin,
                            long sessionId) {

    public AccessGuard.CurrentUser toCurrentUser() {
        return new AccessGuard.CurrentUser(userId, username, displayName, orgId, superAdmin);
    }
}
