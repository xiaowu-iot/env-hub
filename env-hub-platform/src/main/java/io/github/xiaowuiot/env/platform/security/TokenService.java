package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/**
 * 令牌：访问令牌是 HS256 JWT（2 小时），刷新令牌是 32 字节随机串（7 天，库里只存 SHA-256）。
 * <p>
 * 也是 JWT → {@link PlatformAuthentication} 的转换器：校验会话没被吊销、账号还启用，再从缓存取权限。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class TokenService implements Converter<Jwt, PlatformAuthentication> {

    static final String CLAIM_SESSION = "sid";
    static final String CLAIM_USERNAME = "usr";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JwtEncoder encoder;
    private final JwtDecoder decoder;
    private final PlatformProperties props;
    private final AuthorityCache authorities;
    private final SessionValidity sessions;
    private final Clock clock;

    public record AccessToken(String value, Instant expiresAt) {
    }

    public AccessToken issueAccessToken(long userId, String username, long sessionId) {
        Instant now = clock.instant();
        Instant exp = now.plus(props.getSecurity().getAccessTokenTtl());
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(props.getSecurity().getIssuer())
                .subject(Long.toString(userId))
                .issuedAt(now)
                .expiresAt(exp)
                .claim(CLAIM_SESSION, Long.toString(sessionId))
                .claim(CLAIM_USERNAME, username)
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return new AccessToken(encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue(), exp);
    }

    /** 新的刷新令牌（明文只返回给客户端这一次）。 */
    public static String newRefreshToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String hash(String refreshToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(refreshToken.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** WebSocket 握手等不经过过滤链的地方用：令牌无效返回空。 */
    public Optional<PlatformAuthentication> authenticate(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(convert(decoder.decode(token)));
        } catch (JwtException | InvalidBearerTokenException e) {
            return Optional.empty();
        }
    }

    @Override
    public PlatformAuthentication convert(Jwt jwt) {
        long userId;
        long sessionId;
        try {
            userId = Long.parseLong(jwt.getSubject());
            sessionId = Long.parseLong(jwt.getClaimAsString(CLAIM_SESSION));
        } catch (RuntimeException e) {
            throw new InvalidBearerTokenException("令牌内容不正确");
        }
        if (!sessions.active(sessionId)) {
            throw new InvalidBearerTokenException("会话已退出或被吊销");
        }
        AuthorityCache.UserAuthority user = authorities.get(userId)
                .filter(AuthorityCache.UserAuthority::enabled)
                .orElseThrow(() -> new InvalidBearerTokenException("账号不存在或已停用"));
        AuthPrincipal principal = new AuthPrincipal(user.userId(), user.username(), user.displayName(), user.orgId(),
                user.superAdmin(), sessionId);
        return new PlatformAuthentication(principal, jwt.getTokenValue(), user.authorities());
    }
}
