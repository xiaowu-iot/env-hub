package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 转发绑定：本平台的一台数采仪在某个上级平台上的身份。密码、密钥列存的是 {@code enc:v2} 密文
 * （{@link io.github.xiaowuiot.env.core.crypto.SecretFields}，附加认证数据绑定本行），只在发送前解开。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_forward_binding")
public class ForwardBinding extends BaseEntity {

    private Long targetId;
    private Long dauId;
    private String upstreamMn;
    @Column(name = "upstream_pw_enc")
    private String upstreamPwEnc;
    @Column(name = "upstream_key_enc")
    private String upstreamKeyEnc;
    @Column(name = "upstream_key_fp")
    private String upstreamKeyFp;
    private String upstreamKeyCreated;
    @Column(name = "upstream_prev_key_enc")
    private String upstreamPrevKeyEnc;
    private Instant prevKeyUntil;
    private String upstreamSt;
    private String factorFilter;
    private String codeMap;
    private String dataTypes;
    private boolean enabled = true;
}
