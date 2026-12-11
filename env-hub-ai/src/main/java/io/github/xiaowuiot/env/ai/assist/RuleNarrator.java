package io.github.xiaowuiot.env.ai.assist;

import java.util.Locale;
import java.util.Optional;

/**
 * 规则模式：不讲，调用方直接用规则文案。没有配模型的实现时用它。
 */
public class RuleNarrator implements AiNarrator {

    @Override
    public Optional<String> narrate(String task, Object facts, Locale locale) {
        return Optional.empty();
    }
}
