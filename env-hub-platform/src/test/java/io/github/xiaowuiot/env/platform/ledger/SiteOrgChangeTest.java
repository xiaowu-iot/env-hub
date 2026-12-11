package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.TestApplication;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 站点换组织：站点下数采仪的目录缓存（按 MN 做权限检查用）要立即失效，不能沿用旧组织几十秒。
 */
class SiteOrgChangeTest extends IntegrationTestSupport {

    @Autowired
    TestApplication.RecordingDirectory directory;

    @Test
    void movingSiteToAnotherOrgInvalidatesItsDevices() throws Exception {
        String admin = admin();
        String s = suffix();
        long orgA = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "甲" + s, "parentId", 1),
                200));
        long orgB = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "乙" + s, "parentId", 1),
                200));
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", orgA, "name", "换" + s,
                "siteType", "WASTEWATER"), 200));
        String mn1 = ("SO" + s + "1000000000000000000000000").substring(0, 24);
        String mn2 = ("SO" + s + "2000000000000000000000000").substring(0, 24);
        call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn1), 200);
        call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn2), 200);

        // 只改名字：不用失效
        directory.invalidated.clear();
        call(HttpMethod.PUT, "/api/v1/sites/" + site, admin, Map.of("orgId", orgA, "name", "换名" + s,
                "siteType", "WASTEWATER"), 200);
        assertThat(directory.invalidated).doesNotContain(mn1, mn2);

        call(HttpMethod.PUT, "/api/v1/sites/" + site, admin, Map.of("orgId", orgB, "name", "换名" + s,
                "siteType", "WASTEWATER"), 200);
        assertThat(directory.invalidated).contains(mn1, mn2);
    }
}
