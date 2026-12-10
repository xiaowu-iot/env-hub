package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 数采仪档案。接入节点按 MN 读它（密码、加密要求、站点），也会写识别到的版本、自动建档、联网激活的结果。
 * 访问密码只存主密钥加密后的密文。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_dau")
public class Dau extends BaseEntity {

    private Long siteId;
    private String mn;
    /** AUTO / 2005 / 2017 / 2025 */
    private String protocolVersion;
    private String detectedVersion;
    private String st;
    private String passwordEnc;
    /** NONE / OPTIONAL / REQUIRED */
    private String encryptMode;
    private String commType;
    private Integer timeoutSec;
    private Integer retries;
    private Integer rtdInterval;
    private Integer minInterval;
    private String hwSn;
    private String cpuid;
    private String mac;
    /** PENDING_ACTIVATION / ACTIVE / DISABLED */
    private String status;
    private Instant activatedAt;
    /** KEEP / DROP */
    private String unknownFactorPolicy;
    private boolean autoCreated;
    private String remark;
}
