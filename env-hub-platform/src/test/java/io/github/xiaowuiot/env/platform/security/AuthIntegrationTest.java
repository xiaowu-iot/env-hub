package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 登录锁定、令牌刷新与吊销。
 */
class AuthIntegrationTest extends IntegrationTestSupport {

    private String createUser(String password) throws Exception {
        String username = "u" + suffix();
        call(HttpMethod.POST, "/api/v1/users", admin(), Map.of("username", username, "displayName", "测试",
                "password", password, "orgId", 1, "roleIds", List.of(2)), 200);
        return username;
    }

    private JsonNode login(String username, String password, int status) throws Exception {
        return call(HttpMethod.POST, "/api/v1/auth/login", null, Map.of("username", username, "password", password), status);
    }

    @Test
    void fiveWrongPasswordsLockTheAccount() throws Exception {
        String username = createUser("Correct123");
        for (int i = 1; i <= 4; i++) {
            JsonNode r = login(username, "wrong" + i, 401);
            assertThat(r.get("code").asInt()).isEqualTo(20001);
            // 和用户名不存在时完全一样，分辨不出账号是否存在
            assertThat(r.get("message").asString()).isEqualTo("用户名或密码错误");
        }
        assertThat(login(username, "wrong5", 423).get("code").asInt()).isEqualTo(20002);
        // 锁定期间密码对了也不行
        assertThat(login(username, "Correct123", 423).get("message").asString()).contains("分钟后再试");

        clock.advance(Duration.ofMinutes(16));
        JsonNode ok = login(username, "Correct123", 200);
        assertThat(ok.at("/data/user/username").asString()).isEqualTo(username);
        // 成功后计数清零：再错 4 次也不会锁
        for (int i = 1; i <= 4; i++) {
            login(username, "wrong" + i, 401);
        }
        login(username, "Correct123", 200);
    }

    @Test
    void unknownUserLooksLikeWrongPassword() throws Exception {
        JsonNode r = login("nobody" + suffix(), "whatever1", 401);
        assertThat(r.get("code").asInt()).isEqualTo(20001);
        assertThat(r.get("message").asString()).isEqualTo("用户名或密码错误");
    }

    @Test
    void refreshRotatesTokensAndLogoutRevokesSession() throws Exception {
        String username = createUser("Correct123");
        JsonNode tokens = login(username, "Correct123", 200).at("/data/tokens");
        String access = tokens.get("accessToken").asString();
        String refresh1 = tokens.get("refreshToken").asString();
        call(HttpMethod.GET, "/api/v1/auth/me", access, null, 200);

        JsonNode next = call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", refresh1), 200);
        String refresh2 = next.at("/data/refreshToken").asString();
        String access2 = next.at("/data/accessToken").asString();
        assertThat(refresh2).isNotEqualTo(refresh1);
        // 旧刷新令牌已作废（宽限期内重复使用只是拒绝，不吊销会话）
        call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", refresh1), 401);
        JsonNode me = call(HttpMethod.GET, "/api/v1/auth/me", access2, null, 200);
        assertThat(me.at("/data/permissions").toString()).contains("monitor:view").doesNotContain("site:manage");

        call(HttpMethod.POST, "/api/v1/auth/logout", access2, null, 200);
        // 退出后：访问令牌（同一会话的新旧两个）和刷新令牌都立即失效
        call(HttpMethod.GET, "/api/v1/auth/me", access2, null, 401);
        call(HttpMethod.GET, "/api/v1/auth/me", access, null, 401);
        call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", refresh2), 401);
    }

    @Test
    void reusingRotatedRefreshTokenRevokesTheSession() throws Exception {
        String username = createUser("Correct123");
        JsonNode tokens = login(username, "Correct123", 200).at("/data/tokens");
        String stolen = tokens.get("refreshToken").asString();
        JsonNode next = call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", stolen), 200);
        String legit = next.at("/data/refreshToken").asString();
        String access = next.at("/data/accessToken").asString();

        // 过了宽限期，旧令牌又出现：视为泄露，整个会话吊销，正常用户也要重新登录
        clock.advance(Duration.ofMinutes(2));
        call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", stolen), 401);
        call(HttpMethod.POST, "/api/v1/auth/refresh", null, Map.of("refreshToken", legit), 401);
        call(HttpMethod.GET, "/api/v1/auth/me", access, null, 401);
    }

    @Test
    void disablingUserKicksOutActiveTokens() throws Exception {
        String username = createUser("Correct123");
        String token = login(username, "Correct123", 200).at("/data/tokens/accessToken").asString();
        long userId = login(username, "Correct123", 200).at("/data/user/id").asLong();
        call(HttpMethod.GET, "/api/v1/auth/me", token, null, 200);

        call(HttpMethod.PUT, "/api/v1/users/" + userId + "/enabled", admin(), Map.of("enabled", false), 200);

        call(HttpMethod.GET, "/api/v1/auth/me", token, null, 401);
        login(username, "Correct123", 403);
    }
}
