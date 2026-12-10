package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 自动监测设备（分析仪），挂在数采仪下。sn 是设备唯一标识（3019 上传，表 6 结构）。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_instrument")
public class Instrument extends BaseEntity {

    private Long dauId;
    private String sn;
    private String factorCode;
    private String vendor;
    private String model;
    private BigDecimal rangeUpper;
    private BigDecimal rangeLower;
    private Instant installedAt;
}
