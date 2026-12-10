package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 站点因子配置：限值（实测或折算）、小数位、连续几次超限才报、是否参与排放量。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_site_factor")
public class SiteFactor extends BaseEntity {

    private Long siteId;
    private String factorCode;
    private String unit;
    private Integer decimals;
    private BigDecimal upperLimit;
    private BigDecimal lowerLimit;
    /** RAW 实测 / ZS 折算 */
    private String limitType;
    @Column(name = "consecutive_n")
    private int consecutiveN;
    private boolean emission;
    private boolean enabled;
}
