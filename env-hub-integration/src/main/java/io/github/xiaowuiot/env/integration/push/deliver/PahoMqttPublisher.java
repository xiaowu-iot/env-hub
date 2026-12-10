package io.github.xiaowuiot.env.integration.push.deliver;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.integration.push.PushTargetConfig;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

/**
 * 基于 Paho MQTT v3 同步客户端的发布者。同步客户端在投递虚拟线程里用，阻塞没有代价，代码也直观。
 */
@Slf4j
final class PahoMqttPublisher implements MqttDeliverer.Publisher {

    private final MqttClient client;

    private PahoMqttPublisher(MqttClient client) {
        this.client = client;
    }

    static PahoMqttPublisher connect(PushTargetConfig.Mqtt config, String clientId) {
        try {
            MqttClient client = new MqttClient(config.brokerUrl().trim(), clientId, new MemoryPersistence());
            MqttConnectOptions options = new MqttConnectOptions();
            options.setCleanSession(true);
            options.setAutomaticReconnect(false);
            options.setConnectionTimeout(Math.max(1, config.timeoutMs() / 1000));
            options.setKeepAliveInterval(60);
            if (config.username() != null && !config.username().isBlank()) {
                options.setUserName(config.username());
            }
            if (config.password() != null && !config.password().isEmpty()) {
                options.setPassword(config.password().toCharArray());
            }
            client.setTimeToWait(config.timeoutMs());
            client.connect(options);
            return new PahoMqttPublisher(client);
        } catch (MqttException e) {
            throw new IllegalStateException(Messages.get("push.deliver.mqttConnect", config.brokerUrl(), String.valueOf(e.getMessage())), e);
        }
    }

    @Override
    public void publish(String topic, byte[] payload, int qos, boolean retained) throws MqttException {
        MqttMessage message = new MqttMessage(payload);
        message.setQos(qos);
        message.setRetained(retained);
        client.publish(topic, message);
    }

    @Override
    public void close() {
        try {
            if (client.isConnected()) {
                client.disconnect(1000);
            }
        } catch (MqttException e) {
            log.debug("断开 MQTT 出错", e);
        }
        try {
            client.close();
        } catch (MqttException e) {
            log.debug("关闭 MQTT 客户端出错", e);
        }
    }
}
