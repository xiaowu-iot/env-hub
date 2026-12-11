package io.github.xiaowuiot.env.ai.model;

import io.github.xiaowuiot.env.core.i18n.Messages;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

/**
 * 一次模型调用是干什么的：写进调用日志，便于按用途统计次数和 token。
 */
@Getter
@Accessors(fluent = true)
@RequiredArgsConstructor
public enum CallPurpose {

    AGENT("平台助手"),
    EXPLAIN("报文解读"),
    DIAGNOSE("接入诊断"),
    ANOMALY("数据异常研判"),
    PATROL("运维值守"),
    TEST("连通测试");

    private final String label;

    /** 当前语言的用途名称。 */
    public String label() {
        return Messages.getOrDefault("ai.purpose." + name(), label);
    }
}
