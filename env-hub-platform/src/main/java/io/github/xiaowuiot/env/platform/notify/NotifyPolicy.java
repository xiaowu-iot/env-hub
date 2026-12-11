package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import io.github.xiaowuiot.env.platform.common.LongSetConverter;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.util.Set;

/**
 * 通知策略：哪些报警（类型、级别、组织）发到哪些渠道，免打扰时段、同一数采仪同类型限频、消息模板。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_notify_policy")
public class NotifyPolicy extends BaseEntity {

    private String name;
    /** 报警类型编码，逗号分隔；空表示全部 */
    private String alarmTypes;
    private int minLevel = 1;
    @Convert(converter = LongSetConverter.class)
    private Set<Long> orgIds = Set.of();
    @Convert(converter = LongSetConverter.class)
    private Set<Long> channelIds = Set.of();
    /** 免打扰时段 HH:mm，可跨午夜；都为空表示不设 */
    private String quietStart;
    private String quietEnd;
    /** 免打扰时段内级别不低于它的仍然通知；0 表示时段内一律不发 */
    private int quietBypassLevel = 3;
    private int throttleMinutes = 10;
    private String titleTemplate;
    private String contentTemplate;
    /** 报警结束时也通知 */
    private boolean notifyClosed;
    /** 报警恢复（数据回到正常、重新上线）时也通知 */
    private boolean notifyRecovered = true;
    private boolean enabled = true;
    private Long ownerOrgId;
    private String remark;
}
