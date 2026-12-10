package io.github.xiaowuiot.env.platform.i18n;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.notify.ChannelType;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 平台模块的多语言：业务异常、错误码默认文案、校验错误、枚举显示名。
 * 请求按 Accept-Language 取语言，没带时为平台默认语言（中文）。
 */
class PlatformI18nTest extends IntegrationTestSupport {

    @Test
    void bizExceptionFollowsAcceptLanguage() throws Exception {
        String token = admin();
        assertThat(message(get("/api/v1/users/987654321"), token, "en", 404)).isEqualTo("User not found");
        assertThat(message(get("/api/v1/users/987654321"), token, "zh-CN", 404)).isEqualTo("用户不存在");
    }

    @Test
    void errorCodeDefaultMessageIsLocalized() throws Exception {
        MvcResult en = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en")
                .content(json.writeValueAsString(Map.of("username", "nobody" + suffix(), "password", "Wrong12345"))))
                .andReturn();
        assertThat(en.getResponse().getStatus()).isEqualTo(401);
        assertThat(text(en)).contains("Incorrect username or password");
        MvcResult zh = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("username", "nobody" + suffix(), "password", "Wrong12345"))))
                .andReturn();
        assertThat(text(zh)).contains("用户名或密码错误");
    }

    @Test
    void validationMessageFollowsAcceptLanguage() throws Exception {
        String token = admin();
        String body = json.writeValueAsString(Map.of("code", "Bad Code!", "name", "x"));
        MvcResult en = mvc.perform(post("/api/v1/roles").contentType(MediaType.APPLICATION_JSON).content(body)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andReturn();
        assertThat(en.getResponse().getStatus()).isEqualTo(400);
        assertThat(text(en)).contains("Only lowercase letters, digits, _ and - are allowed").doesNotContain("只能包含");
        MvcResult zh = mvc.perform(post("/api/v1/roles").contentType(MediaType.APPLICATION_JSON).content(body)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn();
        assertThat(text(zh)).contains("只能包含小写字母、数字和 _-");
    }

    @Test
    void enumLabelsAndTemplates() {
        assertThat(ChannelType.DINGTALK.label()).isEqualTo("钉钉机器人");
        assertThat(Messages.get("platform.alarm.level.3")).isEqualTo("严重");
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            assertThat(ChannelType.DINGTALK.label()).isEqualTo("DingTalk bot");
            assertThat(Messages.get("platform.alarm.level.3")).isEqualTo("Serious");
            assertThat(Messages.get("platform.notify.defaultTitle")).startsWith("[{levelName}]");
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    private String message(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req,
                           String token, String lang, int status) throws Exception {
        req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (lang != null) {
            req.header(HttpHeaders.ACCEPT_LANGUAGE, lang);
        }
        MvcResult r = mvc.perform(req).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(status);
        return json.readTree(text(r)).get("message").asString();
    }

    private static String text(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}
