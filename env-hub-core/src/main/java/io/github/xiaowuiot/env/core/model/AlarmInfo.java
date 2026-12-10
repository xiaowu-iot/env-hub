package io.github.xiaowuiot.env.core.model;

import io.github.xiaowuiot.env.core.device.DeviceRef;

import java.time.Instant;

/**
 * 平台报警记录的对外视图（通知、推送、Agent 都用它）。
 *
 * @param alarmId     平台报警 ID
 * @param device      数采仪与站点
 * @param type        报警类型：OVER_LIMIT 超标、OFFLINE 离线、FLAG_ABNORMAL 数据标记异常、CONSTANT 恒值、
 *                    JUMP 突变、KEY_EXPIRING 密钥将到期、FORWARD_DOWN 转发链路异常、MISSING 缺数
 * @param typeName    报警类型名称（已按当前语言）
 * @param level       级别：1 提示 2 一般 3 严重 4 紧急
 * @param factorCode  因子编码，和因子无关的报警为空
 * @param value       触发时的值（原样字符串，保留精度）
 * @param limitValue  限值
 * @param startedAt   首次发生时间
 * @param endedAt     恢复 / 关闭时间，未结束为空
 * @param detail      描述
 */
public record AlarmInfo(long alarmId, DeviceRef device, String type, String typeName, int level, String factorCode,
                        String value, String limitValue, Instant startedAt, Instant endedAt, String detail) {

    public boolean closed() {
        return endedAt != null;
    }
}
