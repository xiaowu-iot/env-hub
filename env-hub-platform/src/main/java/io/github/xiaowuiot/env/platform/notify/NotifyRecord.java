package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 发送记录：每个渠道每次发送一条（重试算在同一条里）。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_notify_record")
public class NotifyRecord extends BaseEntity {

    public enum Status {SUCCESS, FAILED}

    private Long policyId;
    private Long channelId;
    @Enumerated(EnumType.STRING)
    private ChannelType channelType;
    private String channelName;
    private Long alarmId;
    private Long siteId;
    private Long orgId;
    private String siteName;
    private String mn;
    private String alarmType;
    private String title;
    private String content;
    @Enumerated(EnumType.STRING)
    private Status status;
    private int attempts;
    private String error;
    private Instant sentAt;
}
