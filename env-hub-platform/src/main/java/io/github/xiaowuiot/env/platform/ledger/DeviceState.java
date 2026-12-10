package io.github.xiaowuiot.env.platform.ledger;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import org.hibernate.annotations.Immutable;

import java.time.Instant;

/**
 * 数采仪状态（接入节点每几秒写一次），平台只读。
 */
@Getter
@Entity
@Immutable
@Table(name = "eh_device_state")
public class DeviceState {

    @Id
    private Long dauId;
    private boolean online;
    private Instant lastSeen;
    private Instant connectedAt;
    private String remoteAddr;
    private int connectionCount;
    private String protocolVersion;
    private boolean encrypted;
    private Instant lastRtdAt;
    private Instant lastMinuteAt;
    private Instant lastHourAt;
    private Instant lastDayAt;
    private Instant keyExpiresAt;
    private boolean keyExpiring;
    private Instant bootAt;
    private Long clockOffsetMs;
    private Instant decryptFailedAt;
    private Instant updatedAt;
}
