package io.github.xiaowuiot.env.ai.mcp;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.org.OrgHierarchy;
import io.github.xiaowuiot.env.platform.org.OrgNames;
import io.github.xiaowuiot.env.platform.org.OrganizationRepository;
import io.github.xiaowuiot.env.platform.security.AuthPrincipal;
import io.github.xiaowuiot.env.platform.security.AuthorityCache;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import io.github.xiaowuiot.env.platform.security.PlatformAuthentication;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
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
import java.util.List;
import java.util.Optional;

/**
 * MCP 访问密钥：创建（明文只返回一次）、校验、删除。
 * <p>
 * 校验在每个 MCP 请求上做，按哈希缓存 1 分钟；删除时本节点立即失效。最后使用时间最多每分钟写一次库。
 * 校验通过后按「创建人的权限点 + 密钥绑定的组织」造一个身份，工具在这个身份下执行：
 * 数据范围是绑定组织及下级（不会超过创建人自己的范围），能用的工具不会超过创建人的权限。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
public class McpKeyService {

    static final String PREFIX = "ehm_";
    /** 用 MCP 要求创建人仍有的权限点（和网页上用 AI 助手一样） */
    static final String AI_USE = "ai:use";
    private static final Duration TOUCH_INTERVAL = Duration.ofMinutes(1);

    private final McpKeyRepository repository;
    private final AuthorityCache authorities;
    private final DataScopeResolver scopes;
    private final OrgHierarchy hierarchy;
    private final OrganizationRepository orgs;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Cache<String, Optional<McpKey>> cache = Caffeine.newBuilder().maximumSize(10_000)
            .expireAfterWrite(Duration.ofMinutes(1)).build();
    /** 最近写过使用时间的密钥，节流用 */
    private final Cache<Long, Instant> touched = Caffeine.newBuilder().maximumSize(10_000)
            .expireAfterWrite(TOUCH_INTERVAL).build();

    public McpKeyService(McpKeyRepository repository, AuthorityCache authorities, DataScopeResolver scopes,
                         OrgHierarchy hierarchy, OrganizationRepository orgs, TransactionTemplate tx, Clock clock) {
        this.repository = repository;
        this.authorities = authorities;
        this.scopes = scopes;
        this.hierarchy = hierarchy;
        this.orgs = orgs;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * 通过校验的密钥。
     *
     * @param authentication 工具执行时用的身份
     */
    public record McpPrincipal(long keyId, String keyName, long userId, String username, boolean allowWrite,
                               PlatformAuthentication authentication) {
    }

    /** 校验结果：{@link Status#INVALID} 回 401，{@link Status#FORBIDDEN} 回 403。 */
    public enum Status {
        OK,
        /** 密钥不存在、已删除、过期，创建人已停用，或绑定组织已不在创建人范围内 */
        INVALID,
        /** 密钥有效，但创建人已经没有使用 AI 的权限 */
        FORBIDDEN
    }

    /**
     * @param principal 只在 {@link Status#OK} 时有值
     */
    public record AuthResult(Status status, McpPrincipal principal) {
        static final AuthResult INVALID = new AuthResult(Status.INVALID, null);
        static final AuthResult FORBIDDEN = new AuthResult(Status.FORBIDDEN, null);
    }

    /**
     * @param orgId      绑定的组织（数据范围：这个组织及下级）；空表示全部，只有超级管理员能建
     * @param allowWrite 允许写工具（只生成待确认动作），默认否
     * @param expiresAt  过期时间，空表示不过期
     */
    public record KeyForm(@NotBlank @Size(max = 64) String name, Long orgId, Boolean allowWrite, Instant expiresAt) {
    }

    /**
     * @param prefix 密钥明文的开头几位，用来认出是哪一把
     */
    public record KeyView(long id, String name, String prefix, Long orgId, String orgName, boolean allowWrite,
                          Instant lastUsedAt, Instant expiresAt, String createdBy, Instant createdAt) {
    }

    /**
     * @param key 密钥明文，只在这一次返回
     */
    public record CreatedKey(@Schema(description = "密钥明文，只返回这一次") String key, KeyView info) {
    }

    public CreatedKey create(KeyForm form) {
        AuthPrincipal me = SecurityContexts.requirePrincipal();
        if (form.orgId() == null) {
            if (!me.superAdmin()) {
                throw BizException.i18n(CommonError.FORBIDDEN, "ai.mcpKey.allOrgsAdminOnly");
            }
        } else {
            scopes.checkOrg(form.orgId());
            if (!orgs.existsById(form.orgId())) {
                throw BizException.notFound(Messages.get("platform.entity.org"));
            }
        }
        if (form.expiresAt() != null && !form.expiresAt().isAfter(clock.instant())) {
            throw BizException.badRequest(Messages.get("ai.mcpKey.expired"));
        }
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String plain = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        McpKey k = new McpKey();
        k.setName(form.name().strip());
        k.setKeyPrefix(plain.substring(0, PREFIX.length() + 6));
        k.setKeyHash(hash(plain));
        k.setOrgId(form.orgId());
        k.setUserId(me.userId());
        k.setAllowWrite(Boolean.TRUE.equals(form.allowWrite()));
        k.setExpiresAt(form.expiresAt());
        k.setCreatedBy(me.username());
        McpKey saved = tx.execute(s -> repository.save(k));
        log.info("{} 创建了 MCP 密钥 #{}（{}），组织 {}，{}", me.username(), saved.getId(), saved.getName(),
                saved.getOrgId() == null ? "全部" : saved.getOrgId(), saved.isAllowWrite() ? "允许写工具" : "只读");
        return new CreatedKey(plain, view(saved, names()));
    }

    /** 当前用户范围内的密钥（超级管理员看全部）。 */
    public List<KeyView> list() {
        DataScope scope = scopes.current();
        OrgNames names = names();
        return repository.findAllByOrderByIdDesc().stream()
                .filter(k -> scope.unrestricted() || k.getOrgId() != null && scope.allows(k.getOrgId()))
                .map(k -> view(k, names)).toList();
    }

    public void delete(long id) {
        McpKey k = repository.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("ai.mcpKey.name")));
        DataScope scope = scopes.current();
        if (!scope.unrestricted() && (k.getOrgId() == null || !scope.allows(k.getOrgId()))) {
            throw BizException.i18n(CommonError.FORBIDDEN, "ai.mcpKey.noManage");
        }
        tx.executeWithoutResult(s -> repository.delete(k));
        cache.invalidateAll();
    }

    public boolean referencesOrg(long orgId) {
        return repository.existsByOrgId(orgId);
    }

    /**
     * 校验请求带的密钥，通过时返回执行身份。无效、过期、创建人停用、绑定组织已不在创建人范围内、
     * 创建人已没有 {@value #AI_USE} 都返回空。
     */
    public Optional<McpPrincipal> authenticate(String token) {
        return Optional.ofNullable(check(token).principal());
    }

    /**
     * 校验请求带的密钥。每次请求都按创建人现在的状态查：停用了算无效（401）；还在，但角色里已经去掉了
     * {@value #AI_USE}，算没有权限（403）。工具各自要求的权限点在列工具、调工具时再按创建人的权限过滤。
     */
    public AuthResult check(String token) {
        if (token == null || !token.startsWith(PREFIX) || token.length() > 128) {
            return AuthResult.INVALID;
        }
        Optional<McpKey> found = cache.get(hash(token), h -> repository.findByKeyHash(h));
        if (found.isEmpty()) {
            return AuthResult.INVALID;
        }
        McpKey k = found.get();
        Instant now = clock.instant();
        if (k.getExpiresAt() != null && !now.isBefore(k.getExpiresAt())) {
            return AuthResult.INVALID;
        }
        Optional<AuthorityCache.UserAuthority> creator = authorities.get(k.getUserId())
                .filter(AuthorityCache.UserAuthority::enabled);
        if (creator.isEmpty()) {
            return AuthResult.INVALID;
        }
        AuthorityCache.UserAuthority u = creator.get();
        boolean allOrgs = k.getOrgId() == null;
        if (allOrgs ? !u.superAdmin() : !u.superAdmin() && !hierarchy.contains(u.orgId(), k.getOrgId())) {
            // 创建人后来调了组织或降了权，密钥不能比他现在的范围更大
            return AuthResult.INVALID;
        }
        if (!u.has(AI_USE)) {
            return AuthResult.FORBIDDEN;
        }
        String username = u.username() + "@mcp";
        AuthPrincipal principal = new AuthPrincipal(u.userId(), username, k.getName(),
                allOrgs ? u.orgId() : k.getOrgId(), allOrgs, 0L);
        touch(k.getId(), now);
        return new AuthResult(Status.OK, new McpPrincipal(k.getId(), k.getName(), u.userId(), username,
                k.isAllowWrite(), new PlatformAuthentication(principal, null, u.authorities())));
    }

    private void touch(long keyId, Instant now) {
        if (touched.asMap().putIfAbsent(keyId, now) != null) {
            return;
        }
        try {
            tx.executeWithoutResult(s -> repository.touch(keyId, now));
        } catch (RuntimeException e) {
            log.debug("更新 MCP 密钥使用时间失败：{}", e.toString());
        }
    }

    private OrgNames names() {
        return OrgNames.load(orgs, DataScope.ALL);
    }

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyView view(McpKey k, OrgNames names) {
        return new KeyView(k.getId(), k.getName(), k.getKeyPrefix(), k.getOrgId(), names.name(k.getOrgId()),
                k.isAllowWrite(), k.getLastUsedAt(), k.getExpiresAt(), k.getCreatedBy(), k.getCreatedAt());
    }
}
