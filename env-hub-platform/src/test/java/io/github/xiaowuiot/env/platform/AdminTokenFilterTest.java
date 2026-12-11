package io.github.xiaowuiot.env.platform;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 非平台节点的接入管理接口：没配令牌 403，令牌不对 401，其他路径不管
 */
class AdminTokenFilterTest {

    private static MockHttpServletResponse run(String token, String path, String header) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", path);
        if (header != null) {
            req.addHeader(NonPlatformSecurityAutoConfiguration.TOKEN_HEADER, header);
        }
        MockHttpServletResponse resp = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        new NonPlatformSecurityAutoConfiguration.AdminTokenFilter(token).doFilter(req, resp, chain);
        if (chain.getRequest() != null) {
            resp.setStatus(200);
        }
        return resp;
    }

    @Test
    void notConfiguredRejectsEverything() throws Exception {
        assertThat(run(null, "/api/v1/access/devices", "anything").getStatus()).isEqualTo(403);
        assertThat(run("  ", "/api/v1/access", null).getStatus()).isEqualTo(403);
    }

    @Test
    void tokenChecked() throws Exception {
        assertThat(run("s3cret", "/api/v1/access/devices", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/api/v1/access/devices", "wrong").getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/api/v1/access/devices", "s3cret").getStatus()).isEqualTo(200);
    }

    /** 编码过的路径（MVC 解码后照样匹配到接口）、大小写变化、带分号参数：同样要令牌 */
    @Test
    void encodedPathsStillChecked() throws Exception {
        assertThat(run("s3cret", "/api/v1/%61ccess/overview", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/api/v1/acc%65ss/commands", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/api/v1/ACCESS/sessions", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/api/v1/access;x=1/sessions", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/api/v1/%61ccess/overview", "s3cret").getStatus()).isEqualTo(200);
    }

    @Test
    void forwardAndPushAdminAlsoChecked() throws Exception {
        // 只开互联角色的节点：转发、推送的管理接口同样要内部令牌
        assertThat(run("s3cret", "/api/v1/forward/targets", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/api/v1/push/targets", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/API/v1/forward/targets", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/api/v1/forward/targets", "s3cret").getStatus()).isEqualTo(200);
        assertThat(run(null, "/api/v1/push/targets", null).getStatus()).isEqualTo(403);
    }

    /** 监控端点（health 除外）、接口文档也要令牌：里面有连接数、接口路径、JVM 和连接池信息、全部管理接口 */
    @Test
    void actuatorAndApiDocsAlsoChecked() throws Exception {
        assertThat(run("s3cret", "/actuator/metrics/eh.access.connections", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/actuator/metrics", "s3cret").getStatus()).isEqualTo(200);
        assertThat(run("s3cret", "/actuator", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/v3/api-docs", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/v3/api-docs/swagger-config", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/swagger-ui.html", null).getStatus()).isEqualTo(401);
        assertThat(run("s3cret", "/swagger-ui/index.html", null).getStatus()).isEqualTo(401);
        assertThat(run(null, "/actuator/info", null).getStatus()).isEqualTo(403);
        // 负载均衡探活不用令牌
        assertThat(run(null, "/actuator/health", null).getStatus()).isEqualTo(200);
        assertThat(run(null, "/actuator/health/liveness", null).getStatus()).isEqualTo(200);
        assertThat(run("s3cret", "/ACTUATOR/metrics", null).getStatus()).isEqualTo(401);
        // 开放接口的文档给第三方看
        assertThat(run(null, "/v3/api-docs/open", null).getStatus()).isEqualTo(200);
    }

    @Test
    void otherPathsUntouched() throws Exception {
        // 开放接口自己校验开放令牌
        assertThat(run(null, "/open/v1/sites", null).getStatus()).isEqualTo(200);
        assertThat(run(null, "/apidocs", null).getStatus()).isEqualTo(200);
        assertThat(run(null, "/actuatorx", null).getStatus()).isEqualTo(200);
    }
}
