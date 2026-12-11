package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.user.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 全平台共用的配置（系统设置、角色、全局报警规则、转发中断规则）只有不受限的用户能改：
 * 拿到内置「管理员」角色的子组织管理员、顶级组织里的普通管理员都不行。
 */
class GlobalConfigAccessTest extends IntegrationTestSupport {

    String admin;
    String s;

    @BeforeEach
    void setUp() throws Exception {
        admin = admin();
        s = suffix();
    }

    private String user(String name, long orgId, long roleId) throws Exception {
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", name + s, "displayName", name,
                "password", "Passw0rd1", "orgId", orgId, "roleIds", List.of(roleId)), 200);
        return login(name + s, "Passw0rd1");
    }

    private long subOrg() throws Exception {
        return createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "子" + s, "parentId", 1), 200));
    }

    private static Map<String, Object> rule(String type, String scope) {
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("name", type + scope);
        form.put("type", type);
        form.put("scope", scope);
        return form;
    }

    @Test
    void subOrgAdministratorCannotChangeSettingsOrRoles() throws Exception {
        String sub = user("suba", subOrg(), Role.ADMIN_ID);
        // 读可以
        call(HttpMethod.GET, "/api/v1/settings", sub, null, 200);
        call(HttpMethod.GET, "/api/v1/roles", sub, null, 200);
        // 写一律 403
        call(HttpMethod.PUT, "/api/v1/settings", sub, Map.of("activation.unrestricted-only", "false"), 403);
        call(HttpMethod.PUT, "/api/v1/settings", sub, Map.of("hj212.unknown-device", "REJECT"), 403);
        call(HttpMethod.PUT, "/api/v1/roles/" + Role.MONITOR_ID, sub, Map.of("code", "monitor", "name", "监控员",
                "permissions", List.of()), 403);
        call(HttpMethod.POST, "/api/v1/roles", sub, Map.of("code", "r" + s, "name", "r" + s,
                "permissions", List.of("data:view")), 403);
        long custom = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "c" + s,
                "name", "c" + s, "permissions", List.of("data:view")), 200));
        call(HttpMethod.DELETE, "/api/v1/roles/" + custom, sub, null, 403);
        assertThat(call(HttpMethod.GET, "/api/v1/roles", admin, null, 200).get("data").toString())
                .contains("c" + s);

        // 顶级组织里的普通管理员（不是超级管理员）同样受限
        String top = user("topa", 1, Role.ADMIN_ID);
        call(HttpMethod.PUT, "/api/v1/settings", top, Map.of("platform.name", "x"), 403);

        // 超级管理员照常
        call(HttpMethod.PUT, "/api/v1/settings", admin, Map.of("platform.name", ""), 200);
        call(HttpMethod.DELETE, "/api/v1/roles/" + custom, admin, null, 200);
    }

    @Test
    void globalAndForwardRulesAreUnrestrictedOnly() throws Exception {
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "ar" + s,
                "name", "ar" + s, "permissions", List.of("alarm-rule:manage", "alarm:view")), 200));
        String sub = user("subr", subOrg(), role);
        String top = user("topr", 1, role);
        // 转发中断规则判断的是全平台的链路：受限用户建不了
        call(HttpMethod.POST, "/api/v1/alarm-rules", sub, rule("FORWARD_DOWN", "ALL"), 403);
        call(HttpMethod.POST, "/api/v1/alarm-rules", top, rule("FORWARD_DOWN", "ALL"), 403);
        // 子组织范围 ALL 的规则只管本组织：可以
        long own = createdId(call(HttpMethod.POST, "/api/v1/alarm-rules", sub, rule("OFFLINE", "ALL"), 200));
        call(HttpMethod.DELETE, "/api/v1/alarm-rules/" + own, sub, null, 200);
        // 顶级组织范围 ALL 的规则对全平台生效：受限用户建、改、删都不行
        call(HttpMethod.POST, "/api/v1/alarm-rules", top, rule("OFFLINE", "ALL"), 403);
        long global = createdId(call(HttpMethod.POST, "/api/v1/alarm-rules", admin, rule("OFFLINE", "ALL"), 200));
        call(HttpMethod.PUT, "/api/v1/alarm-rules/" + global, top, rule("OFFLINE", "ALL"), 403);
        call(HttpMethod.DELETE, "/api/v1/alarm-rules/" + global, top, null, 403);
        long forward = createdId(call(HttpMethod.POST, "/api/v1/alarm-rules", admin, rule("FORWARD_DOWN", "ALL"),
                200));
        call(HttpMethod.DELETE, "/api/v1/alarm-rules/" + forward, admin, null, 200);
        call(HttpMethod.DELETE, "/api/v1/alarm-rules/" + global, admin, null, 200);
    }
}
