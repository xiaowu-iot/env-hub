package io.github.xiaowuiot.env.integration.push;

import java.time.Instant;
import java.util.Objects;

/**
 * 一条待投递的消息：已经按订阅的模板渲染成 JSON。
 *
 * @param id             消息 ID，也是 outbox 主键；重发时不变，接收方据此幂等
 * @param targetId       目标
 * @param subscriptionId 来自哪个订阅，测试消息为空
 * @param eventType      数据类型编码，见 {@link PushDataType#code()}
 * @param mn             数采仪编码：Kafka 的消息键、MQTT 主题变量
 * @param siteId         站点 ID，MQTT 主题变量，未登记为空
 * @param occurredAt     事件时间
 * @param payload        JSON 报文
 * @param attempts       已经投递失败的次数
 */
public record PushMessage(long id, long targetId, Long subscriptionId, String eventType, String mn,
                          Long siteId, Instant occurredAt, String payload, int attempts) {

    public PushMessage {
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(mn, "mn");
        Objects.requireNonNull(payload, "payload");
    }

    public PushMessage withAttempts(int attempts) {
        return new PushMessage(id, targetId, subscriptionId, eventType, mn, siteId, occurredAt, payload, attempts);
    }
}
