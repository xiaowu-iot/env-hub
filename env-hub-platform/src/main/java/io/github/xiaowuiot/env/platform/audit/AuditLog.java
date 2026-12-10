package io.github.xiaowuiot.env.platform.audit;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "eh_audit_log")
public class AuditLog extends BaseEntity {

    private Long userId;
    private String username;
    private String module;
    private String action;
    private String target;
    private boolean success;
    private String error;
    private long durationMs;
    private String ip;
    private String userAgent;
}
