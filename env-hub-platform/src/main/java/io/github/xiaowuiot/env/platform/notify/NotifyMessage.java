package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.model.AlarmInfo;

/**
 * 一条要发出去的通知。
 *
 * @param event {@code alarm.raised} / {@code alarm.recovered} / {@code alarm.closed} / {@code test}
 * @param alarm 报警（测试发送时为空）
 */
public record NotifyMessage(String event, String title, String content, AlarmInfo alarm) {
}
