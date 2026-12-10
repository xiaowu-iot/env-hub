package io.github.xiaowuiot.env.platform.security;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Collection;

/**
 * 访问令牌所属会话是否还有效。退出登录、改密码、管理员停用后，未过期的访问令牌也要立即失效，
 * 所以每个请求都校验一次会话；结果缓存 30 秒，集群下其他节点最迟 30 秒后感知。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class SessionValidity {

    private final LoadingCache<Long, Boolean> cache;

    public SessionValidity(AuthSessionRepository sessions, Clock clock) {
        this.cache = Caffeine.newBuilder()
                .maximumSize(100_000)
                .expireAfterWrite(Duration.ofSeconds(30))
                .build(id -> sessions.findById(id).map(s -> s.activeAt(clock.instant())).orElse(false));
    }

    public boolean active(long sessionId) {
        return cache.get(sessionId);
    }

    public void revoked(long sessionId) {
        cache.put(sessionId, false);
    }

    public void revoked(Collection<Long> sessionIds) {
        sessionIds.forEach(this::revoked);
    }
}
