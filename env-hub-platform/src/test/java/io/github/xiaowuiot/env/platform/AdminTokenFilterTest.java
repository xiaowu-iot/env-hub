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
    void otherPathsUntouched() throws Exception {
        assertThat(run(null, "/api/v1/open/data", null).getStatus()).isEqualTo(200);
        assertThat(run(null, "/api/v1/accessories", null).getStatus()).isEqualTo(200);
    }
}
