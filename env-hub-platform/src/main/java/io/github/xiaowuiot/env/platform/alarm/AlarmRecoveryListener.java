package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.model.AlarmInfo;

/**
 * 报警恢复（数据回到正常、重新上线）的回调，平台内部用（恢复通知）。
 * <p>
 * 总线上恢复和确认发的都是 {@code ALARM_UPDATED}，分不出来，所以恢复另走这里。只在跑报警判断的节点（持有租约的）上调用，
 * 在报警引擎的线程上，实现不能阻塞。规则打开了恢复即关闭（autoClose）的不走这里，走 {@code ALARM_CLOSED}。
 */
public interface AlarmRecoveryListener {

    void recovered(AlarmInfo alarm);
}
