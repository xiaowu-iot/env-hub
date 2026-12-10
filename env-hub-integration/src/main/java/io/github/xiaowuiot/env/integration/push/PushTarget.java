package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * 推送目标。{@link #config} 是 {@link PushTargetConfig} 的 JSON，秘密字段用 {@link io.github.xiaowuiot.env.integration.support.SecretCipher} 加密后保存。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_push_target")
public class PushTarget extends BaseEntity {

    private String name;
    private String type;
    private String config;
    private boolean enabled = true;
    /** 每秒最多投递几条，0 不限。 */
    private int rateLimit;
    /** 总投递次数上限，超过进死信。 */
    private int maxAttempts = 10;
    private String remark;
}
