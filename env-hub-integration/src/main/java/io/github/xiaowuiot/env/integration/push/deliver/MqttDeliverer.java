package io.github.xiaowuiot.env.integration.push.deliver;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.integration.push.PushMessage;
import io.github.xiaowuiot.env.integration.push.PushTargetConfig;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/**
 * MQTT 投递：每条消息按主题模板发布一次。连接懒建立，任何一次发布失败就断开重建，
 * 不依赖 Paho 的自动重连（自动重连期间 publish 的行为不好控制）。
 */
@Slf4j
public final class MqttDeliverer implements Deliverer {

    /** 发布能力的抽象：生产用 Paho，测试用假实现。 */
    public interface Publisher extends AutoCloseable {
        void publish(String topic, byte[] payload, int qos, boolean retained) throws Exception;

        @Override
        void close();
    }

    private final PushTargetConfig.Mqtt config;
    private final Supplier<Publisher> connector;
    private Publisher publisher;

    public MqttDeliverer(PushTargetConfig.Mqtt config, Supplier<Publisher> connector) {
        this.config = config;
        this.connector = connector;
    }

    @Override
    public int maxBatch() {
        return 50;
    }

    @Override
    public Result deliver(List<PushMessage> batch) {
        long start = System.nanoTime();
        int done = 0;
        try {
            if (publisher == null) {
                publisher = connector.get();
            }
            for (PushMessage m : batch) {
                publisher.publish(topic(config.topicTemplate(), m), m.payload().getBytes(StandardCharsets.UTF_8),
                        config.qos(), config.retained());
                done++;
            }
            return Result.success(done, Duration.ofNanos(System.nanoTime() - start));
        } catch (BizException e) {
            // 地址被出站规则拒绝：配置问题，重试没有意义
            reset();
            return Result.failure(done, e.getMessage(), false, Duration.ofNanos(System.nanoTime() - start));
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            reset();
            return Result.failure(done, Messages.get("push.deliver.mqttFailed", String.valueOf(e)), true, Duration.ofNanos(System.nanoTime() - start));
        }
    }

    /** 主题模板变量：{mn}、{type}、{siteId}（未登记站点时为 unbound）。 */
    public static String topic(String template, PushMessage m) {
        return template.replace("{mn}", m.mn())
                .replace("{type}", m.eventType())
                .replace("{siteId}", m.siteId() == null ? "unbound" : String.valueOf(m.siteId()));
    }

    private void reset() {
        if (publisher != null) {
            try {
                publisher.close();
            } catch (RuntimeException e) {
                log.debug("关闭 MQTT 连接出错", e);
            }
            publisher = null;
        }
    }

    @Override
    public void close() {
        reset();
    }
}
