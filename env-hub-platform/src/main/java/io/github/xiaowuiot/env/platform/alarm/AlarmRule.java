package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import io.github.xiaowuiot.env.platform.common.LongSetConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.util.Set;

/**
 * 报警规则。生效范围：ALL 所属组织（含下级）的全部数采仪，SITE 指定站点，DAU 指定数采仪。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_alarm_rule")
public class AlarmRule extends BaseEntity {

    private String name;
    /** {@link RuleType} 的编码 */
    private String ruleType;
    /** ALL / SITE / DAU */
    private String scope;
    @Convert(converter = LongSetConverter.class)
    private Set<Long> scopeIds = Set.of();
    /** 参数 JSON */
    private String params;
    /** 1 提示 2 一般 3 严重 */
    @Column(name = "alarm_level")
    private int level;
    private boolean enabled = true;
    private boolean builtin;
    private Long ownerOrgId;
    private String createdBy;
}
