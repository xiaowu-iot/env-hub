package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubProperties;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import io.github.xiaowuiot.env.platform.audit.AuditRecorder;
import io.github.xiaowuiot.env.platform.common.PlatformError;
import io.github.xiaowuiot.env.platform.org.OrganizationRepository;
import io.github.xiaowuiot.env.platform.org.Organization;
import io.github.xiaowuiot.env.platform.user.User;
import io.github.xiaowuiot.env.platform.user.UserRepository;
import io.github.xiaowuiot.env.platform.web.ClientInfo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/**
 * 登录、刷新、退出、改密码。
 * <p>
 * 登录失败按账号计数（存库，重启不丢），连续 {@code max-failed-attempts} 次锁定 {@code lock-duration}；
 * 另外按 IP 限流挡撞库。用户名不存在时也做一次 BCrypt 比较，避免通过响应时间判断用户名是否存在。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AuthService {

    /** 并发刷新（两个标签页同时刷新）时，旧令牌在这个时间内再用不算盗用。 */
    private static final Duration REUSE_GRACE = Duration.ofSeconds(30);
    /** 不存在的用户也比较一次，耗时和真实用户一致。首次用到时生成。 */
    private volatile String dummyHash;

    private final UserRepository users;
    private final OrganizationRepository orgs;
    private final AuthSessionRepository sessions;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokens;
    private final SessionValidity sessionValidity;
    private final AuthorityCache authorities;
    private final LoginThrottle throttle;
    private final AuditRecorder recorder;
    private final PlatformProperties props;
    private final HubProperties hub;
    private final Clock clock;

    public record TokenPair(String accessToken, Instant accessTokenExpiresAt, String refreshToken,
                            Instant refreshTokenExpiresAt, String tokenType) {
    }

    public record CurrentUserView(long id, String username, String displayName, long orgId, String orgName,
                                  boolean superAdmin, Set<String> permissions) {
    }

    public record LoginResult(TokenPair tokens, CurrentUserView user) {
    }

    @Transactional(noRollbackFor = BizException.class)
    public LoginResult login(String username, String password, ClientInfo client) {
        Instant now = clock.instant();
        if (throttle.blocked(client.ip())) {
            recorder.login(null, username, false, Messages.get("platform.auth.log.ipThrottled"), client);
            throw new BizException(PlatformError.IP_THROTTLED);
        }
        Optional<User> found = users.findByUsername(username);
        if (found.isEmpty()) {
            passwordEncoder.matches(password, dummyHash());
            throttle.failed(client.ip());
            recorder.login(null, username, false, Messages.get("platform.auth.log.noUser"), client);
            throw new BizException(PlatformError.BAD_CREDENTIALS);
        }
        User user = found.get();
        if (user.lockedAt(now)) {
            recorder.login(user.getId(), username, false, Messages.get("platform.auth.log.locked"), client);
            throw lockedError(user.getLockedUntil(), now);
        }
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throttle.failed(client.ip());
            users.incrementFailures(user.getId());
            int failures = users.failures(user.getId());
            var security = props.getSecurity();
            if (failures >= security.getMaxFailedAttempts()) {
                Instant until = now.plus(security.getLockDuration());
                users.lock(user.getId(), until);
                log.warn("账号 {} 连续 {} 次密码错误，锁定到 {}（IP {}）", username, failures, until, client.ip());
                recorder.login(user.getId(), username, false, Messages.get("platform.auth.log.lockedNow"), client);
                throw lockedError(until, now);
            }
            recorder.login(user.getId(), username, false, Messages.get("platform.auth.log.badPassword", failures), client);
            // 不提示「还剩几次」：那样用户名存在与否从响应上就能分辨出来
            throw new BizException(PlatformError.BAD_CREDENTIALS);
        }
        if (!user.isEnabled()) {
            recorder.login(user.getId(), username, false, Messages.get("platform.auth.log.disabled"), client);
            throw new BizException(PlatformError.ACCOUNT_DISABLED);
        }
        users.loginSucceeded(user.getId(), now, client.ip());
        String refresh = TokenService.newRefreshToken();
        AuthSession session = new AuthSession();
        session.setUserId(user.getId());
        session.setRefreshHash(TokenService.hash(refresh));
        session.setExpiresAt(now.plus(props.getSecurity().getRefreshTokenTtl()));
        session.setIp(client.ip());
        session.setUserAgent(client.userAgent());
        session.setLastUsedAt(now);
        sessions.save(session);
        recorder.login(user.getId(), username, true, null, client);
        return new LoginResult(pair(user.getId(), user.getUsername(), session, refresh), currentUser(user.getId()));
    }

    /** 用刷新令牌换一对新令牌；旧刷新令牌作废。 */
    @Transactional(noRollbackFor = BizException.class)
    public TokenPair refresh(String refreshToken, ClientInfo client) {
        Instant now = clock.instant();
        String hash = TokenService.hash(refreshToken);
        AuthSession session = sessions.findByRefreshHash(hash).orElse(null);
        if (session == null) {
            sessions.findByPreviousHash(hash).ifPresent(s -> suspectedReuse(s, now, client));
            throw new BizException(PlatformError.REFRESH_TOKEN_INVALID);
        }
        if (!session.activeAt(now)) {
            throw new BizException(PlatformError.REFRESH_TOKEN_INVALID);
        }
        AuthorityCache.UserAuthority user = authorities.get(session.getUserId())
                .filter(AuthorityCache.UserAuthority::enabled)
                .orElseThrow(() -> new BizException(PlatformError.REFRESH_TOKEN_INVALID));
        String next = TokenService.newRefreshToken();
        session.setPreviousHash(hash);
        session.setRefreshHash(TokenService.hash(next));
        session.setLastUsedAt(now);
        // 滑动续期：活跃用户不用每 7 天重新登录
        session.setExpiresAt(now.plus(props.getSecurity().getRefreshTokenTtl()));
        return pair(user.userId(), user.username(), session, next);
    }

    /** 已轮换掉的刷新令牌又被使用：超过宽限期视为泄露，吊销整个会话。 */
    private void suspectedReuse(AuthSession session, Instant now, ClientInfo client) {
        if (session.getLastUsedAt() != null && session.getLastUsedAt().plus(REUSE_GRACE).isAfter(now)) {
            return;
        }
        if (session.activeAt(now)) {
            session.revoke("REFRESH_REUSED", now);
            sessionValidity.revoked(session.getId());
            log.warn("用户 {} 的刷新令牌被重复使用（IP {}），已吊销该会话", session.getUserId(), client.ip());
        }
    }

    @Transactional
    public void logout(long sessionId) {
        sessions.findById(sessionId).ifPresent(s -> s.revoke("LOGOUT", clock.instant()));
        sessionValidity.revoked(sessionId);
    }

    @Transactional
    public void changePassword(AuthPrincipal principal, String oldPassword, String newPassword) {
        User user = users.findById(principal.userId()).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.user")));
        if (!passwordEncoder.matches(oldPassword, user.getPasswordHash())) {
            throw new BizException(PlatformError.OLD_PASSWORD_MISMATCH);
        }
        PasswordPolicy.check(newPassword);
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setPasswordChangedAt(clock.instant());
        // 改密码后其他设备上的登录全部下线，当前会话保留
        revokeSessions(user.getId(), principal.sessionId(), "PASSWORD_CHANGED");
        if (AdminBootstrap.ADMIN.equals(user.getUsername())) {
            deleteInitialPasswordFile();
        }
    }

    /** 管理员改过密码后，首次启动生成的初始密码文件就没用了，删掉免得留在磁盘上。 */
    private void deleteInitialPasswordFile() {
        try {
            if (Files.deleteIfExists(AdminBootstrap.passwordFile(hub))) {
                log.info("管理员已修改密码，删除初始密码文件");
            }
        } catch (IOException e) {
            log.warn("删除初始密码文件失败：{}", e.toString());
        }
    }

    /** 吊销用户的所有会话（keepSessionId 除外，传 -1 表示全部）。 */
    @Transactional
    public void revokeSessions(long userId, long keepSessionId, String reason) {
        var ids = sessions.findActiveIds(userId);
        sessions.revokeAllExcept(userId, keepSessionId, reason, clock.instant());
        sessionValidity.revoked(ids.stream().filter(id -> id != keepSessionId).toList());
    }

    @Transactional(readOnly = true)
    public CurrentUserView currentUser(long userId) {
        AuthorityCache.UserAuthority user = authorities.get(userId)
                .orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.user")));
        String orgName = orgs.findById(user.orgId()).map(Organization::getName).orElse(null);
        return new CurrentUserView(user.userId(), user.username(), user.displayName(), user.orgId(), orgName,
                user.superAdmin(), user.permissions());
    }

    private String dummyHash() {
        String h = dummyHash;
        if (h == null) {
            h = passwordEncoder.encode(PasswordPolicy.random(16));
            dummyHash = h;
        }
        return h;
    }

    @Scheduled(cron = "0 20 3 * * *")
    @Transactional
    public void purgeExpiredSessions() {
        int n = sessions.deleteExpired(clock.instant().minus(Duration.ofDays(1)));
        if (n > 0) {
            log.info("清理过期登录会话 {} 条", n);
        }
    }

    private TokenPair pair(long userId, String username, AuthSession session, String refresh) {
        TokenService.AccessToken access = tokens.issueAccessToken(userId, username, session.getId());
        return new TokenPair(access.value(), access.expiresAt(), refresh, session.getExpiresAt(), "Bearer");
    }

    private static BizException lockedError(Instant until, Instant now) {
        long minutes = Math.max(1, Duration.between(now, until).toMinutes() + 1);
        return BizException.i18n(PlatformError.ACCOUNT_LOCKED, "platform.auth.lockedRetry", minutes);
    }
}
