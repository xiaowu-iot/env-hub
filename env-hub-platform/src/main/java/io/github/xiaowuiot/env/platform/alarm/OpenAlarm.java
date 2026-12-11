package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.model.AlarmInfo;
import lombok.Getter;

import java.time.Instant;

/**
 * 一条没关闭的报警（引擎内存里）。只在 {@code ConcurrentHashMap.compute} 里改，落库和发事件用它的快照。
 */
@Getter
public final class OpenAlarm {

    private final long id;
    private final String key;
    private final Long ruleId;
    private final String ruleName;
    private final RuleType type;
    private final DeviceRef device;
    private final String factorCode;
    /** 和设备无关的对象（转发链路）的显示名 */
    private final String targetName;
    private final Instant firstAt;
    private int level;
    private String value;
    private String limitValue;
    private String detail;
    private Instant lastAt;
    private int hits;
    /** OPEN / ACKED / CLOSED */
    private String status;
    private Instant recoveredAt;
    private Instant closedAt;
    /** 上次把进度写库的时间，用来节流 */
    Instant writtenAt;

    OpenAlarm(long id, String key, Long ruleId, String ruleName, RuleType type, int level, DeviceRef device,
              String factorCode, String targetName, String value, String limitValue, String detail, Instant firstAt,
              Instant lastAt, int hits, String status, Instant recoveredAt) {
        this.id = id;
        this.key = key;
        this.ruleId = ruleId;
        this.ruleName = ruleName;
        this.type = type;
        this.level = level;
        this.device = device;
        this.factorCode = factorCode;
        this.targetName = targetName;
        this.value = value;
        this.limitValue = limitValue;
        this.detail = detail;
        this.firstAt = firstAt;
        this.lastAt = lastAt != null ? lastAt : firstAt;
        this.hits = hits;
        this.status = status;
        this.recoveredAt = recoveredAt;
        this.writtenAt = this.lastAt;
    }

    /**
     * 又触发了一次：累计次数、更新最近值；恢复过的重新算作未恢复。
     *
     * @return 是不是从「已恢复」变回来的（要立即写库、发更新事件）
     */
    boolean touch(String newValue, String newLimit, String newDetail, int newLevel, Instant at) {
        hits++;
        value = newValue;
        if (newLimit != null) {
            limitValue = newLimit;
        }
        if (newDetail != null) {
            detail = newDetail;
        }
        level = Math.max(level, newLevel);
        if (at != null && at.isAfter(lastAt)) {
            lastAt = at;
        }
        boolean revived = recoveredAt != null;
        recoveredAt = null;
        return revived;
    }

    /** 数据回到正常 / 重新上线。 @return 之前是不是还没恢复 */
    boolean recover(Instant at) {
        if (recoveredAt != null) {
            return false;
        }
        recoveredAt = at == null || at.isBefore(firstAt) ? firstAt : at;
        return true;
    }

    void ack() {
        if ("OPEN".equals(status)) {
            status = "ACKED";
        }
    }

    void close(Instant at) {
        status = "CLOSED";
        closedAt = at;
    }

    /** 对外视图：结束时间取关闭时间，没关闭取恢复时间。 */
    public AlarmInfo info() {
        Instant end = closedAt != null ? closedAt : recoveredAt;
        return new AlarmInfo(id, device, type.name(), type.label(), level, factorCode, value, limitValue, firstAt,
                end, detail);
    }
}
