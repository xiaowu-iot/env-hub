package io.github.xiaowuiot.env.ai.model;

import io.github.xiaowuiot.env.core.i18n.Messages;

import java.util.Locale;

/**
 * 系统提示词的语言指令：提示词正文可以是中文，回答的语言由这里追加的一句话决定。
 * 语言取 {@link Messages#locale()}：请求里按用户选的语言，定时任务（运维值守）按平台默认语言 {@code eh.locale}。
 */
public final class Prompts {

    private Prompts() {
    }

    /** 语言指令本身，文案在资源文件 {@code ai.prompt.language}。 */
    public static String language(Locale locale) {
        return Messages.get(locale, "ai.prompt.language");
    }

    public static String language() {
        return language(Messages.locale());
    }

    /** 系统提示词后面追加语言指令。 */
    public static String withLanguage(String system) {
        return system + "\n\n" + language();
    }
}
