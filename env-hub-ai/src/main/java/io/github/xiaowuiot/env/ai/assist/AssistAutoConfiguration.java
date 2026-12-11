package io.github.xiaowuiot.env.ai.assist;

import io.github.xiaowuiot.env.ai.patrol.PatrolRunGuard;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * AI 辅助、运维值守的默认组件。放在自动配置里，保证排在应用自己的 Bean 之后判断：
 * 别处提供了同类 Bean 就用别处的，没有才用这里的默认实现。
 */
@AutoConfiguration
public class AssistAutoConfiguration {

    /** 讲解：模型网关那边提供了就用它，没有就是规则模式（不讲）。 */
    @Bean
    @ConditionalOnMissingBean(AiNarrator.class)
    public AiNarrator ruleNarrator() {
        return new RuleNarrator();
    }

    /** 定时巡检「该不该我跑」：默认单节点，总是跑；集群部署时由按租约判断的实现替换。 */
    @Bean
    @ConditionalOnMissingBean(PatrolRunGuard.class)
    public PatrolRunGuard alwaysRunPatrol() {
        return task -> true;
    }
}
