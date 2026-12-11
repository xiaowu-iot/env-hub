package io.github.xiaowuiot.env.integration.openapi;

import io.github.xiaowuiot.env.core.i18n.Messages;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.security.IpWhitelist;
import io.github.xiaowuiot.env.integration.IntegrationProperties;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.security.AuthPrincipal;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 开放令牌：管理（创建时返回一次明文）和请求校验（启用、过期、IP 白名单、限流）。
 * <p>
 * 校验在每个开放接口请求上都要做，按哈希缓存 30 秒，令牌改动时本节点立即失效；
 * 限流桶在内存里按令牌各一个（集群部署时每个节点各算各的，总量是配置值 × 节点数）。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
public class OpenTokenService {

    static final String PREFIX = "eho_";
    private static final String COMMAND_PERMISSION = "command:send";
    private static final Duration TOUCH_INTERVAL = Duration.ofMinutes(1);
    private static final OpenClient INVALID = new OpenClient(-1, "", null, OpenScope.READ_ONLY, null,
            IpWhitelist.ANY, 0, false);

    private final OpenTokenRepository tokens;
    private final DataScopeResolver scopes;
    private final TransactionTemplate tx;
    private final IntegrationProperties props;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Cache<String, OpenClient> byHash = Caffeine.newBuilder().maximumSize(10_000)
            .expireAfterWrite(Duration.ofSeconds(30)).build();
    private final Cache<Long, RateLimiter> limiters = Caffeine.newBuilder().maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(10)).build();
    private final Cache<Long, Instant> touched = Caffeine.newBuilder().maximumSize(10_000)
            .expireAfterWrite(TOUCH_INTERVAL).build();

    public OpenTokenService(OpenTokenRepository tokens, DataScopeResolver scopes, TransactionTemplate tx,
                            IntegrationProperties props, Clock clock) {
        this.tokens = tokens;
        this.scopes = scopes;
        this.tx = tx;
        this.props = props;
        this.clock = clock;
    }

    /**
     * @param orgId       可见组织（含下级）；空表示全部，只有超级管理员能建
     * @param expiresAt   过期时间，空表示不过期
     * @param ipWhitelist 逗号分隔的 IP / CIDR，空表示不限
     * @param rateLimit   每分钟最多请求数，默认见配置
     */
    public record TokenForm(@NotBlank @Size(max = 64) String name, Long orgId, @NotNull OpenScope scope,
                            Instant expiresAt, @Size(max = 1024) String ipWhitelist,
                            @Min(1) @Max(100_000) Integer rateLimit, Boolean enabled, @Size(max = 255) String remark) {
    }

    public record TokenView(long id, String name, String tokenPrefix, Long orgId, OpenScope scope, Instant expiresAt,
                            String ipWhitelist, int rateLimit, boolean enabled, Instant lastUsedAt, String lastUsedIp,
                            String createdBy, String remark, Instant createdAt) {
    }

    /** @param token 令牌明文，只在这一次返回，请妥善保存 */
    public record CreatedToken(@Schema(description = "令牌明文，只返回这一次") String token, TokenView info) {
    }

    // ---------------- 管理 ----------------

    @Transactional(readOnly = true)
    public PageResult<TokenView> page(String keyword, PageQuery page) {
        var scope = scopes.current();
        var spec = Specs.<OpenToken>keyword(keyword, "name");
        if (!scope.unrestricted()) {
            spec = spec.and(Specs.in("orgId", scope.orgIds()));
        }
        return PageQuery.result(tokens.findAll(spec, page.pageable(Sort.by(Sort.Direction.DESC, "id"))),
                OpenTokenService::view);
    }

    @Transactional
    public CreatedToken create(TokenForm form) {
        String raw = generate();
        OpenToken t = new OpenToken();
        t.setTokenHash(hash(raw));
        t.setTokenPrefix(raw.substring(0, PREFIX.length() + 6));
        t.setCreatedBy(SecurityContexts.operatorName());
        apply(t, form);
        tokens.save(t);
        return new CreatedToken(raw, view(t));
    }

    @Transactional
    public void update(long id, TokenForm form) {
        OpenToken t = load(id);
        apply(t, form);
        invalidate(t);
    }

    /**
     * 重新生成令牌：旧令牌立即失效。拿到新明文就拿到了令牌的全部能力，所以和新建一样，下发命令的令牌只有能下发命令的人能重新生成。
     */
    @Transactional
    public CreatedToken regenerate(long id) {
        OpenToken t = load(id);
        checkCommandScope(t.getScope());
        invalidate(t);
        String raw = generate();
        t.setTokenHash(hash(raw));
        t.setTokenPrefix(raw.substring(0, PREFIX.length() + 6));
        return new CreatedToken(raw, view(t));
    }

    @Transactional
    public void delete(long id) {
        OpenToken t = load(id);
        tokens.delete(t);
        invalidate(t);
    }

    public boolean referencesOrg(long orgId) {
        return tokens.existsByOrgId(orgId);
    }

    // ---------------- 请求校验 ----------------

    /**
     * 校验令牌，通过返回令牌信息；不通过抛对应的业务异常（缺失 / 无效 / 过期 / IP / 限流）。
     */
    public OpenClient authenticate(String raw, String ip) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(IntegrationError.OPEN_TOKEN_MISSING);
        }
        String token = raw.trim();
        if (!token.startsWith(PREFIX) || token.length() > 128) {
            throw new BizException(IntegrationError.OPEN_TOKEN_INVALID);
        }
        OpenClient client = byHash.get(hash(token), h -> tokens.findByTokenHash(h).map(OpenTokenService::client)
                .orElse(INVALID));
        if (client == null || !client.enabled()) {
            throw new BizException(IntegrationError.OPEN_TOKEN_INVALID);
        }
        Instant now = clock.instant();
        if (client.expiresAt() != null && !now.isBefore(client.expiresAt())) {
            throw new BizException(IntegrationError.OPEN_TOKEN_EXPIRED);
        }
        if (!client.whitelist().allows(ip)) {
            throw new BizException(IntegrationError.OPEN_IP_DENIED);
        }
        RateLimiter limiter = limiters.asMap().compute(client.tokenId(), (k, old) ->
                old != null && old.perMinute() == client.rateLimit() ? old : new RateLimiter(client.rateLimit(),
                        now.toEpochMilli()));
        if (!limiter.tryAcquire(now.toEpochMilli())) {
            throw new BizException(IntegrationError.OPEN_RATE_LIMITED);
        }
        touch(client.tokenId(), now, ip);
        return client;
    }

    /** 最近使用时间按分钟节流写库，在后台虚拟线程里做，不拖慢请求。 */
    private void touch(long id, Instant now, String ip) {
        if (touched.asMap().putIfAbsent(id, now) != null) {
            return;
        }
        Thread.ofVirtual().start(() -> {
            try {
                tx.executeWithoutResult(s -> tokens.touch(id, now, ip));
            } catch (RuntimeException e) {
                log.debug("更新令牌使用时间失败：{}", e.toString());
            }
        });
    }

    // ---------------- 内部 ----------------

    private void apply(OpenToken t, TokenForm form) {
        AuthPrincipal user = SecurityContexts.requirePrincipal();
        if (form.orgId() == null) {
            if (!user.superAdmin()) {
                throw new BizException(CommonError.FORBIDDEN, Messages.get("openapi.token.superAdminOnly"));
            }
        } else {
            scopes.checkOrg(form.orgId());
        }
        checkCommandScope(form.scope());
        IpWhitelist.parse(form.ipWhitelist());
        t.setName(form.name().trim());
        t.setOrgId(form.orgId());
        t.setScope(form.scope());
        t.setExpiresAt(form.expiresAt());
        t.setIpWhitelist(form.ipWhitelist() == null || form.ipWhitelist().isBlank() ? null : form.ipWhitelist().trim());
        t.setRateLimit(form.rateLimit() == null ? props.getOpenApi().getDefaultRateLimit() : form.rateLimit());
        t.setEnabled(form.enabled() == null || form.enabled());
        t.setRemark(form.remark());
    }

    /**
     * 令牌拿到的能力不能超过操作人：没有下发命令权限的人建出（或重新生成出）能下发命令的令牌就是变相提权。
     */
    private static void checkCommandScope(OpenScope scope) {
        if (scope == OpenScope.COMMAND && !SecurityContexts.requirePrincipal().superAdmin()
                && !hasAuthority(COMMAND_PERMISSION)) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("openapi.token.noCommandPermission"));
        }
    }

    private OpenToken load(long id) {
        OpenToken t = tokens.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("openapi.entity.token")));
        var scope = scopes.current();
        if (!scope.unrestricted() && (t.getOrgId() == null || !scope.allows(t.getOrgId()))) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("openapi.token.noManage"));
        }
        return t;
    }

    private static boolean hasAuthority(String authority) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }

    private void invalidate(OpenToken t) {
        byHash.invalidate(t.getTokenHash());
        limiters.invalidate(t.getId());
    }

    private String generate() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String hash(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static OpenClient client(OpenToken t) {
        IpWhitelist whitelist;
        try {
            whitelist = IpWhitelist.parse(t.getIpWhitelist());
        } catch (BizException e) {
            // 库里的白名单坏了：宁可全拒，也不能放开
            whitelist = IpWhitelist.parse("0.0.0.0/32");
        }
        return new OpenClient(t.getId(), t.getName(), t.getOrgId(), t.getScope(), t.getExpiresAt(), whitelist,
                t.getRateLimit(), t.isEnabled());
    }

    static TokenView view(OpenToken t) {
        return new TokenView(t.getId(), t.getName(), t.getTokenPrefix() + "…", t.getOrgId(), t.getScope(),
                t.getExpiresAt(), t.getIpWhitelist(), t.getRateLimit(), t.isEnabled(), t.getLastUsedAt(),
                t.getLastUsedIp(), t.getCreatedBy(), t.getRemark(), t.getCreatedAt());
    }
}
