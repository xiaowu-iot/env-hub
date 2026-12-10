package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.List;
import java.util.Map;

/**
 * 越权：有用户管理、开放令牌管理权限的人，不能借这些权限拿到自己没有的能力。
 */
class PrivilegeEscalationIntegrationTest extends IntegrationTestSupport {

    String admin;
    String s;

    @BeforeEach
    void setUp() throws Exception {
        admin = admin();
        s = suffix();
    }

    private long role(String code, List<String> permissions) throws Exception {
        return createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", code + s, "name", code + s,
                "permissions", permissions), 200));
    }

    private long user(String name, long roleId) throws Exception {
        return createdId(call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", name + s, "displayName", name,
                "password", "Passw0rd1", "orgId", 1, "roleIds", List.of(roleId)), 200));
    }

    private long adminId() throws Exception {
        return call(HttpMethod.GET, "/api/v1/auth/me", admin, null, 200).at("/data/id").asLong();
    }

    @Test
    void userManagerCannotTakeOverStrongerAccounts() throws Exception {
        long managerRole = role("usermgr", List.of("user:view", "user:manage"));
        long opsRole = role("ops", List.of("user:view", "command:send", "monitor:view"));
        long viewerRole = role("viewer", List.of("user:view"));
        user("mgr", managerRole);
        long ops = user("ops", opsRole);
        long viewer = user("viewer", viewerRole);
        String mgr = login("mgr" + s, "Passw0rd1");

        // 重置超级管理员或权限更多的用户的密码，就等于拿到了他们的权限
        call(HttpMethod.PUT, "/api/v1/users/" + adminId() + "/password", mgr, Map.of("password", "Hacked123"), 403);
        call(HttpMethod.PUT, "/api/v1/users/" + ops + "/password", mgr, Map.of("password", "Hacked123"), 403);
        call(HttpMethod.PUT, "/api/v1/users/" + ops + "/enabled", mgr, Map.of("enabled", false), 403);
        login("ops" + s, "Passw0rd1");

        // 权限不超过自己的用户照常管理
        call(HttpMethod.PUT, "/api/v1/users/" + viewer + "/password", mgr, Map.of("password", "NewPassw0rd"), 200);
        login("viewer" + s, "NewPassw0rd");
    }
}
