package io.github.xiaowuiot.env.integration.push.deliver;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.integration.IntegrationProperties;
import io.github.xiaowuiot.env.integration.push.PushTargetConfig;
import io.github.xiaowuiot.env.integration.support.OutboundGuard;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;

/**
 * 按目标配置创建投递器。新增目标类型时在 switch 里加一个分支（不加编译不过）。
 */
@Component
@ConditionalOnHubRole(HubRole.INTEGRATION)
public class DelivererFactory implements DisposableBean {

    private final IntegrationProperties props;
    private final Clock clock;
    private final OutboundGuard guard;
    /** 所有 Webhook 目标共用一个 HttpClient（连接池按主机复用）；请求在虚拟线程里阻塞等待。 */
    private final HttpClient http;

    public DelivererFactory(IntegrationProperties props, Clock clock, OutboundGuard guard) {
        this.props = props;
        this.clock = clock;
        this.guard = guard;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
    }

    /**
     * @param clientId 连接标识：MQTT clientId、Kafka client.id，同一个目标的正式投递和测试连通要用不同的值
     */
    public Deliverer create(PushTargetConfig config, String clientId) {
        // 每次建立连接前都查一遍地址：保存时查过不代表域名现在还指向同一个地方
        return switch (config) {
            case PushTargetConfig.Webhook w -> new WebhookDeliverer(w, http, clock, props.getPush().getWebhookMaxBatch(),
                    guard);
            case PushTargetConfig.Mqtt m -> new MqttDeliverer(m, () -> {
                guard.requireAllowed(URI.create(m.brokerUrl().trim()).getHost());
                return PahoMqttPublisher.connect(m,
                        m.clientId() == null || m.clientId().isBlank() ? clientId : m.clientId().trim());
            });
            case PushTargetConfig.Kafka k -> new KafkaDeliverer(k, () -> {
                guard.requireAllowedServers(k.bootstrapServers());
                return KafkaDeliverer.newProducer(k, clientId);
            });
        };
    }

    /** 保存、测试前检查目标地址，被拒绝时抛 {@code BizException}。 */
    public void checkAddress(PushTargetConfig config) {
        switch (config) {
            case PushTargetConfig.Webhook w -> guard.validate(URI.create(w.url().trim()).getHost());
            case PushTargetConfig.Mqtt m -> guard.validate(URI.create(m.brokerUrl().trim()).getHost());
            case PushTargetConfig.Kafka k -> {
                for (String server : k.bootstrapServers().split(",")) {
                    try {
                        guard.requireAllowedServers(server);
                    } catch (UncheckedIOException e) {
                        // 解析不出来的放过，连接前再查
                    }
                }
            }
        }
    }

    @Override
    public void destroy() {
        http.close();
    }
}
