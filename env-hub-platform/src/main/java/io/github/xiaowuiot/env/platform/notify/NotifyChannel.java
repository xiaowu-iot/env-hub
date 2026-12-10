package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * 通知渠道。配置 JSON 里有机器人地址和密钥，接口返回时打码。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_notify_channel")
public class NotifyChannel extends BaseEntity {

    private String name;
    @Enumerated(EnumType.STRING)
    private ChannelType channelType;
    private String config;
    private boolean enabled = true;
    private Long ownerOrgId;
    private String remark;
}
