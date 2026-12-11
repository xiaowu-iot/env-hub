package io.github.xiaowuiot.env.integration.openapi;

import io.github.xiaowuiot.env.core.security.IpWhitelist;
import io.github.xiaowuiot.env.platform.security.AuthPrincipal;

import java.time.Instant;

/**
 * 通过校验的开放令牌（缓存里的形态，不含哈希以外的敏感信息）。
 *
 * @param orgId 可见组织（含下级），空表示全部
 */
public record OpenClient(long tokenId, String name, Long orgId, OpenScope scope, Instant expiresAt,
                         IpWhitelist whitelist, int rateLimit, boolean enabled) {

    public boolean canSendCommand() {
        return scope == OpenScope.COMMAND;
    }

    /** 开放令牌身份的用户名前缀 */
    public static final String USERNAME_PREFIX = "openapi:";

    /**
     * 以令牌身份放进 SecurityContext：数据权限、命令记录、审计沿用平台现成的逻辑。
     * <p>
     * 身份和真实用户分开：用户名是 {@code openapi:<令牌名>}，用户 ID 是令牌 ID 取负（用户 ID 都是正数，不会混号），
     * 审计、命令记录里的操作人一眼能看出是开放接口调的，按用户 ID 查也查不到别的用户头上。
     */
    public AuthPrincipal principal() {
        return new AuthPrincipal(-tokenId, USERNAME_PREFIX + name, name, orgId == null ? 0 : orgId, orgId == null, 0);
    }

    /** 这个身份是不是开放令牌（而不是登录用户）。 */
    public static boolean isOpenApi(AuthPrincipal principal) {
        return principal.userId() < 0 && principal.username().startsWith(USERNAME_PREFIX);
    }
}
