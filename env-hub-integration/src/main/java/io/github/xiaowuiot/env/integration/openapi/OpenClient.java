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

    /**
     * 以令牌身份放进 SecurityContext：数据权限、命令记录、审计沿用平台现成的逻辑。
     * 用户名带 {@code openapi:} 前缀，审计和命令记录里一眼能看出是开放接口调的。
     */
    public AuthPrincipal principal() {
        return new AuthPrincipal(tokenId, "openapi:" + name, name, orgId == null ? 0 : orgId, orgId == null, 0);
    }
}
