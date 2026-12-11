package io.github.xiaowuiot.env.platform.alarm;

/**
 * 报警规则改过了（事务提交后让规则簿重新编译）。
 */
public record RulesChanged(String reason) {
}
