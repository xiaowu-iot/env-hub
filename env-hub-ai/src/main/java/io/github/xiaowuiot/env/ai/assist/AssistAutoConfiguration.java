package io.github.xiaowuiot.env.ai.assist;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * AI 辅助的默认组件。放在自动配置里，保证排在应用自己的 Bean 之后判断：
 * 模型网关那边提供了 {@link AiNarrator} 就用它，没有才用规则模式。
 */
@AutoConfiguration
public class AssistAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(AiNarrator.class)
    public AiNarrator ruleNarrator() {
        return new RuleNarrator();
    }
}
