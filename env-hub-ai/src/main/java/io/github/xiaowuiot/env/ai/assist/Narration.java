package io.github.xiaowuiot.env.ai.assist;

import lombok.extern.slf4j.Slf4j;

import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 调 {@link AiNarrator} 的统一做法：模型给了讲解就用模型的，没给或出错就用规则拼的文案。
 * 出错只记一行日志，不带 facts（facts 里虽然没有密码密钥，也没必要进日志）。
 *
 * @param text    讲解文字，总有值
 * @param byModel true 是模型讲的，false 是规则文案
 */
@Slf4j
public record Narration(String text, boolean byModel) {

    public static Narration of(AiNarrator narrator, String task, Object facts, Locale locale, Supplier<String> rule) {
        try {
            Optional<String> told = narrator.narrate(task, facts, locale);
            if (told.isPresent() && !told.get().isBlank()) {
                return new Narration(told.get().strip(), true);
            }
        } catch (RuntimeException e) {
            log.warn("讲解（{}）调用失败，改用规则文案：{}", task, e.toString());
        }
        return new Narration(rule.get(), false);
    }
}
