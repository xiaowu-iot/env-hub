package io.github.xiaowuiot.env.platform.i18n;

import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.org.DefaultOrg;
import io.github.xiaowuiot.env.platform.org.OrgNames;
import io.github.xiaowuiot.env.platform.org.OrganizationRepository;
import io.github.xiaowuiot.env.platform.common.DataScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 内置默认组织没改过名时按语言显示（库里的数据不变）；英文界面原样保存不把翻译写进库；改过名的不翻译。
 */
class DefaultOrgNameTest extends IntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    OrganizationRepository orgs;

    @AfterEach
    void restore() {
        jdbc.update("update eh_org set name = ?, code = 'default' where id = ?", DefaultOrg.SEED_NAME, DefaultOrg.ID);
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void seedNameFollowsLanguage() throws Exception {
        String admin = admin();
        assertThat(root(admin, "en").get("name").asString()).isEqualTo("Default organization");
        assertThat(root(admin, "zh-CN").get("name").asString()).isEqualTo("默认组织");
        assertThat(get(admin, "/api/v1/auth/me", "en").at("/data/orgName").asString())
                .isEqualTo("Default organization");
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1, "name",
                "默认组织下" + suffix(), "siteType", "WASTEWATER"), 200));
        assertThat(get(admin, "/api/v1/sites/" + site, "en").at("/data/orgName").asString())
                .isEqualTo("Default organization");

        // 导入导出按名称互查：库里的名称和显示的名称都认
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        OrgNames names = OrgNames.load(orgs, DataScope.ALL);
        assertThat(names.name(DefaultOrg.ID)).isEqualTo("Default organization");
        assertThat(names.resolve("Default organization", 0)).isEqualTo(DefaultOrg.ID);
        assertThat(names.resolve("默认组织", 0)).isEqualTo(DefaultOrg.ID);

        // 英文界面原样保存：库里仍是种子名称
        update(admin, "Default organization");
        assertThat(storedName()).isEqualTo(DefaultOrg.SEED_NAME);
        assertThat(root(admin, "zh-CN").get("name").asString()).isEqualTo("默认组织");

        // 改过名的按改后的显示，不翻译
        update(admin, "总部");
        assertThat(storedName()).isEqualTo("总部");
        assertThat(root(admin, "en").get("name").asString()).isEqualTo("总部");
        // 改过名以后再叫「Default organization」就是用户自己起的名字
        update(admin, "Default organization");
        assertThat(storedName()).isEqualTo("Default organization");
    }

    private void update(String token, String name) throws Exception {
        call(HttpMethod.PUT, "/api/v1/orgs/" + DefaultOrg.ID, token, Map.of("name", name, "code", "default",
                "parentId", 1), 200);
    }

    private String storedName() {
        return jdbc.queryForObject("select name from eh_org where id = ?", String.class, DefaultOrg.ID);
    }

    private JsonNode root(String token, String lang) throws Exception {
        for (JsonNode n : get(token, "/api/v1/orgs/tree", lang).get("data")) {
            if (Long.parseLong(n.get("id").asString()) == DefaultOrg.ID) {
                return n;
            }
        }
        throw new AssertionError("root not found");
    }

    private JsonNode get(String token, String url, String lang) throws Exception {
        MvcResult r = mvc.perform(request(HttpMethod.GET, url).accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT_LANGUAGE, lang)).andReturn();
        String text = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(r.getResponse().getStatus()).as(text).isEqualTo(200);
        return json.readTree(text);
    }
}
