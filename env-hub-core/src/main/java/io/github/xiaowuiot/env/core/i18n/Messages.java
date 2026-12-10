package io.github.xiaowuiot.env.core.i18n;

import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 多语言文案。每个模块在 {@code src/main/resources/i18n/} 下放自己的资源文件：
 * {@code <模块>.properties}（英文，兜底）和 {@code <模块>_zh.properties}（中文），UTF-8 编码。
 * <p>
 * 语言的取法：在 HTTP 请求里按 {@code Accept-Language}（前端按用户选的语言发送）；
 * 不在请求里（定时任务、通知、导出、数采仪接入线程）用平台默认语言 {@code eh.locale}。
 * <p>
 * 写法约定：
 * <ul>
 *   <li>键名 {@code <模块>.<功能>.<含义>}，如 {@code push.template.timezoneInvalid}；错误码的默认文案用
 *       {@code error.<错误码数字>}。</li>
 *   <li>参数用 {@code {0}}、{@code {1}}；带参数的文案里英文单引号要写成两个 {@code ''}（MessageFormat 规则）。</li>
 *   <li>找不到键时原样返回键名，界面上一眼能看出漏了哪条。</li>
 * </ul>
 * 不依赖 Spring 容器也能用（单元测试、命令行），容器里的 {@code messageSource} Bean 也是同一个实例，
 * Bean Validation 的 {@code message = "{key}"} 因此也走这里。
 */
public final class Messages {

    /** 各模块资源文件的基名。新增模块时加在这里。 */
    public static final List<String> BASENAMES = List.of(
            "i18n/core", "i18n/access", "i18n/platform", "i18n/integration", "i18n/ai");

    public static final Locale CHINESE = Locale.SIMPLIFIED_CHINESE;
    public static final Locale ENGLISH = Locale.ENGLISH;

    private static final ResourceBundleMessageSource SOURCE = create();
    private static volatile Locale defaultLocale = CHINESE;

    private Messages() {
    }

    private static ResourceBundleMessageSource create() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasenames(BASENAMES.toArray(String[]::new));
        source.setDefaultEncoding("UTF-8");
        // 请求的语言没有对应文件时落到英文（基础文件），而不是服务器操作系统的语言
        source.setFallbackToSystemLocale(false);
        return source;
    }

    public static MessageSource source() {
        return SOURCE;
    }

    /** 平台默认语言，由 {@code eh.locale} 设置。 */
    public static Locale defaultLocale() {
        return defaultLocale;
    }

    public static void setDefaultLocale(Locale locale) {
        defaultLocale = Objects.requireNonNull(locale, "locale");
    }

    /** 当前语言：请求里按 Accept-Language，否则平台默认语言。 */
    public static Locale locale() {
        LocaleContext context = LocaleContextHolder.getLocaleContext();
        Locale locale = context == null ? null : context.getLocale();
        return locale == null ? defaultLocale : locale;
    }

    /** 当前语言是不是中文，给少量需要分支处理的地方用（比如拼接中文标点）。 */
    public static boolean isChinese() {
        return "zh".equals(locale().getLanguage());
    }

    public static String get(String key, Object... args) {
        return get(locale(), key, args);
    }

    public static String get(Locale locale, String key, Object... args) {
        return SOURCE.getMessage(key, args.length == 0 ? null : args, key, locale);
    }

    /** 找不到键时用 fallback，用于历史数据或可选文案（比如枚举的显示名）。 */
    public static String getOrDefault(String key, String fallback, Object... args) {
        return SOURCE.getMessage(key, args.length == 0 ? null : args, fallback, locale());
    }

    /** 解析 {@code zh-CN}、{@code zh_CN}、{@code en} 这类写法。 */
    public static Locale parse(String tag) {
        if (tag == null || tag.isBlank()) {
            return CHINESE;
        }
        return Locale.forLanguageTag(tag.trim().replace('_', '-'));
    }
}
