package io.github.xiaowuiot.env.integration.push.deliver;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.integration.IntegrationProperties;
import io.github.xiaowuiot.env.integration.push.PushTargetConfig;
import io.github.xiaowuiot.env.integration.support.OutboundGuard;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Kafka 目标只能连配置里列出的集群（broker 元数据返回的地址没法做出站检查）。
 */
class KafkaTrustTest {

    private static PushTargetConfig.Kafka kafka(String servers) {
        return new PushTargetConfig.Kafka(servers, "env", Map.of(), null);
    }

    @Test
    void kafkaIsDisabledUntilClustersAreListed() {
        DelivererFactory f = new DelivererFactory(new IntegrationProperties(), Clock.systemUTC(),
                OutboundGuard.permitAll());
        assertThatThrownBy(() -> f.checkAddress(kafka("kafka.example.com:9092"))).isInstanceOf(BizException.class);
    }

    @Test
    void onlyListedServersAreAccepted() {
        IntegrationProperties props = new IntegrationProperties();
        props.getPush().setKafkaAllowedServers(List.of("Kafka1.example.com:9092", " kafka2.example.com:9092 "));
        DelivererFactory f = new DelivererFactory(props, Clock.systemUTC(), OutboundGuard.permitAll());
        assertThatCode(() -> f.checkAddress(kafka("kafka1.example.com:9092, KAFKA2.example.com:9092")))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> f.checkAddress(kafka("kafka1.example.com:9092,evil.example.net:9092")))
                .isInstanceOf(BizException.class);
        f.destroy();
    }
}
