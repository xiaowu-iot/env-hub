package io.github.xiaowuiot.env.core.i18n;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class MessagesTest {

    @AfterEach
    void reset() {
        LocaleContextHolder.resetLocaleContext();
        Messages.setDefaultLocale(Messages.CHINESE);
    }

    @Test
    void usesDefaultLocaleOutsideRequests() {
        assertThat(Messages.get("error.404")).isEqualTo("数据不存在");
        Messages.setDefaultLocale(Messages.ENGLISH);
        assertThat(Messages.get("error.404")).isEqualTo("Not found");
    }

    @Test
    void followsRequestLocaleAndFallsBackToEnglish() {
        LocaleContextHolder.setLocale(Locale.US);
        assertThat(Messages.get("common.notFound", "Site")).isEqualTo("Site not found");
        LocaleContextHolder.setLocale(Locale.TRADITIONAL_CHINESE);
        assertThat(Messages.get("common.notFound", "站点")).isEqualTo("站点不存在");
        // 没有对应语言的文件时落到英文，不跟服务器操作系统走
        LocaleContextHolder.setLocale(Locale.JAPANESE);
        assertThat(Messages.get("error.403")).isEqualTo("Permission denied");
    }

    @Test
    void missingKeyIsVisible() {
        assertThat(Messages.get("no.such.key")).isEqualTo("no.such.key");
        assertThat(Messages.getOrDefault("no.such.key", "兜底")).isEqualTo("兜底");
    }

    @Test
    void errorCodesAndExceptionsAreLocalized() {
        assertThat(new BizException(CommonError.DEVICE_OFFLINE).getMessage()).isEqualTo("数采仪不在线");
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        assertThat(new BizException(CommonError.DEVICE_OFFLINE).getMessage()).isEqualTo("Data acquisition unit is offline");
        assertThat(BizException.i18n(CommonError.NOT_FOUND, "common.notFound", "Route").getMessage())
                .isEqualTo("Route not found");
    }

    @Test
    void parsesTags() {
        assertThat(Messages.parse("zh_CN")).isEqualTo(Locale.SIMPLIFIED_CHINESE);
        assertThat(Messages.parse("en")).isEqualTo(Locale.ENGLISH);
        assertThat(Messages.parse(" ")).isEqualTo(Messages.CHINESE);
    }
}
