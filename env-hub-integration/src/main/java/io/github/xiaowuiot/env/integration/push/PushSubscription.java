package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * 推送订阅：数据类型 × 站点范围 × 因子 × 周期 × 过滤条件 → 目标，外加字段模板。
 * 过滤条件和模板以 JSON 存库，启动和配置变更时编译成内存索引。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_push_subscription")
public class PushSubscription extends BaseEntity {

    private String name;
    private Long targetId;
    /** 数据类型编码（事件类型 {@code EventType.code()}），逗号分隔。 */
    private String eventTypes;
    private String scopeType;
    private String scopeIds;
    private boolean includeUnregistered;
    /** 只推这些因子（逗号分隔，区分大小写），空表示全部。 */
    private String factorCodes;
    /** 统计数据只推这些周期（MINUTE / HOUR / DAY，逗号分隔），空表示全部。 */
    private String periods;
    /** 过滤条件的 JSON。 */
    private String filters;
    /** 字段模板的 JSON，空表示标准报文。 */
    private String template;
    private boolean enabled = true;
    private String remark;
}
