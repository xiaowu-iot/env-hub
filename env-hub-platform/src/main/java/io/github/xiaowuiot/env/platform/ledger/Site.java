package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 站点（排口 / 监测点）。数采仪挂在站点下，数据权限按站点所属组织算。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_site")
public class Site extends BaseEntity {

    private Long orgId;
    private String name;
    private String code;
    /** WASTEWATER / WASTEGAS / AIR / WATER / NOISE / DUST / OTHER */
    private String siteType;
    /** 默认系统编码（表 7），新数采仪继承 */
    private String st;
    private BigDecimal lng;
    private BigDecimal lat;
    private String address;
    private String contact;
    private String phone;
    private String permitNo;
    private String outletQr;
    private String remark;
}
