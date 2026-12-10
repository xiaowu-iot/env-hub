package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.i18n.Messages;

/**
 * 通知渠道类型。
 */
public enum ChannelType {
    DINGTALK("platform.channelType.DINGTALK"),
    WECOM("platform.channelType.WECOM"),
    FEISHU("platform.channelType.FEISHU"),
    EMAIL("platform.channelType.EMAIL"),
    WEBHOOK("platform.channelType.WEBHOOK");

    private final String label;

    ChannelType(String label) {
        this.label = label;
    }

    public String label() {
        return Messages.get(label);
    }
}
