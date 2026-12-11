package io.github.xiaowuiot.env.ai.setting;

import io.github.xiaowuiot.env.ai.model.ChatProtocol;
import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * 模型设置。key 加密存放（{@code enc:v2}，绑定到这一行），另存指纹给页面核对。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_ai_model")
public class AiModel extends BaseEntity {

    private String name;
    @Enumerated(EnumType.STRING)
    private ChatProtocol provider;
    private String baseUrl;
    private String model;
    private String apiKeyEnc;
    private String apiKeyFp;
    private Double temperature;
    private int maxTokens;
    private int timeoutSec;
    private boolean enabled = true;
    @Column(name = "is_default")
    private boolean defaultModel;
    private String remark;
}
