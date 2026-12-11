package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * 上级 HJ 212 平台。字段含义见 V210 迁移脚本的注释。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_forward_target")
public class ForwardTarget extends BaseEntity {

    /** 原样透传时的目标版本：跟随设备 */
    public static final String VERSION_AUTO = "AUTO";

    private String name;
    private String host;
    private int port;
    private String mode;
    private String targetVersion;
    private boolean encrypt;
    private String dataTypes;
    private boolean waitAck = true;
    private int heartbeatSec = 60;
    private String linkMode = ForwardTypes.LinkMode.PER_DEVICE.name();
    private int ackTimeoutSec = 10;
    private int resendCount = 2;
    private int maxAttempts = 10;
    private int backlogLimit = 100_000;
    private long dropped;
    private boolean enabled = true;
    private String remark;

    public ForwardTypes.Mode modeEnum() {
        return ForwardTypes.Mode.valueOf(mode);
    }

    public ForwardTypes.LinkMode linkModeEnum() {
        return ForwardTypes.LinkMode.valueOf(linkMode);
    }
}
