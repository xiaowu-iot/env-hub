package io.github.xiaowuiot.env.platform.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 按 IP 限制登录失败次数（不分账号），挡住拿字典挨个试用户名的撞库。
 * 按账号的锁定记在用户表里（重启不丢）；这个只在内存里，重启清零可以接受。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class LoginThrottle {

    private final Cache<String, AtomicInteger> failures;
    private final int max;

    public LoginThrottle(PlatformProperties props) {
        this.max = props.getSecurity().getMaxFailuresPerIp();
        this.failures = Caffeine.newBuilder()
                .maximumSize(100_000)
                .expireAfterWrite(props.getSecurity().getLockDuration())
                .build();
    }

    public boolean blocked(String ip) {
        AtomicInteger n = ip == null ? null : failures.getIfPresent(ip);
        return n != null && n.get() >= max;
    }

    public void failed(String ip) {
        if (ip != null) {
            failures.get(ip, k -> new AtomicInteger()).incrementAndGet();
        }
    }
}
