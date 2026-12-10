package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 数采仪密钥：INITIAL 初始密钥、CURRENT 当前密钥、PREVIOUS 上一把（retiredAt 之前还能解晚到的数据）。
 * keyEnc 是主密钥加密后的密文，接口只给指纹和时间。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_dau_key")
public class DauKey extends BaseEntity {

    private Long dauId;
    private String kind;
    private String keyEnc;
    private String fingerprint;
    private String skCreateTime;
    private Instant expiresAt;
    private Instant retiredAt;
    private String createdBy;

    @Override
    public String toString() {
        return "DauKey[dauId=" + dauId + ", kind=" + kind + ", fingerprint=" + fingerprint + "]";
    }
}
