package io.github.xiaowuiot.env.core.config;

import java.time.ZoneId;
import java.util.Objects;

/**
 * 协议时区：HJ 212 报文里的 QN、DataTime、SystemTime 按标准都是北京时间，
 * 和平台部署在哪个国家、按哪个时区出报表（{@link HubProperties#getZone()}，注入 {@code ZoneId}）无关。
 * <p>
 * 单独用一个类型注入，避免接入层误用业务时区。
 */
public record ProtocolZone(ZoneId zone) {

    public static final ProtocolZone BEIJING = new ProtocolZone(ZoneId.of("Asia/Shanghai"));

    public ProtocolZone {
        Objects.requireNonNull(zone, "zone");
    }
}
