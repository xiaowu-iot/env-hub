package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 未登记（kind=UNKNOWN，按 MN）和待激活（kind=ACTIVATION，按硬件序号）的设备。由接入节点写，平台审核。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_pending_device")
public class PendingDevice extends BaseEntity {

    public static final String UNKNOWN = "UNKNOWN";
    public static final String ACTIVATION = "ACTIVATION";

    private String kind;
    private String mn;
    private String hwSn;
    private String cpuid;
    private String mac;
    private String protocolVer;
    private String remoteAddr;
    private String connectionId;
    private String policy;
    private Instant firstSeen;
    private Instant lastSeen;
    private long frameCount;
    private String lastFrame;
    /** NEW / IGNORED / REGISTERED */
    private String status;
}
