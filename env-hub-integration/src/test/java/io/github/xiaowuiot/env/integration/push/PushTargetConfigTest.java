package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.integration.support.SecretCipher;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 推送目标配置的秘密字段：Webhook 请求头值、地址查询串也是秘密；换了地址不能沿用库里的秘密。
 */
class PushTargetConfigTest {

    private static final String MASK = SecretCipher.MASK;

    @Test
    void webhookHeadersAndQueryAreMasked() {
        var w = new PushTargetConfig.Webhook("https://hook.example.com/in?token=abc&x=1",
                Map.of("Authorization", "Bearer abc"), "s3", null, null, null);
        var masked = (PushTargetConfig.Webhook) w.mapSecrets(SecretCipher::mask);
        assertThat(masked.url()).isEqualTo("https://hook.example.com/in?" + MASK);
        assertThat(masked.headers()).containsEntry("Authorization", MASK);
        assertThat(masked.secret()).isEqualTo(MASK);
        assertThat(new PushTargetConfig.Webhook("https://hook.example.com/in", null, null, null, null, null)
                .mapSecrets(SecretCipher::mask)).extracting("url").isEqualTo("https://hook.example.com/in");
    }

    @Test
    void sameAddressKeepsStoredSecrets() {
        var old = new PushTargetConfig.Webhook("https://hook.example.com/in?token=abc",
                Map.of("Authorization", "Bearer abc"), "s3", null, null, null);
        var form = new PushTargetConfig.Webhook("https://HOOK.example.com/v2?" + MASK,
                Map.of("Authorization", MASK, "X-New", "plain"), MASK, null, null, null);
        var kept = (PushTargetConfig.Webhook) form.keepSecretsFrom(old);
        assertThat(kept.url()).isEqualTo("https://HOOK.example.com/v2?token=abc");
        assertThat(kept.headers()).containsEntry("Authorization", "Bearer abc").containsEntry("X-New", "plain");
        assertThat(kept.secret()).isEqualTo("s3");
    }

    @Test
    void changedAddressRequiresSecretsAgain() {
        var old = new PushTargetConfig.Webhook("https://hook.example.com/in?token=abc",
                Map.of("Authorization", "Bearer abc"), "s3", null, null, null);
        // 签名密钥打码
        assertThatThrownBy(() -> new PushTargetConfig.Webhook("https://evil.example.net/in", null, MASK, null, null,
                null).keepSecretsFrom(old)).isInstanceOf(BizException.class);
        // 请求头打码
        assertThatThrownBy(() -> new PushTargetConfig.Webhook("https://evil.example.net/in",
                Map.of("Authorization", MASK), "new", null, null, null).keepSecretsFrom(old))
                .isInstanceOf(BizException.class);
        // 查询串打码
        assertThatThrownBy(() -> new PushTargetConfig.Webhook("https://evil.example.net/in?" + MASK, null, "new",
                null, null, null).keepSecretsFrom(old)).isInstanceOf(BizException.class);
        // 端口不同也算换地址
        assertThatThrownBy(() -> new PushTargetConfig.Webhook("https://hook.example.com:8443/in", null, MASK, null,
                null, null).keepSecretsFrom(old)).isInstanceOf(BizException.class);
        // 全部重新填了可以
        var fresh = (PushTargetConfig.Webhook) new PushTargetConfig.Webhook("https://other.example.net/in?k=2",
                Map.of("Authorization", "Bearer new"), "new", null, null, null).keepSecretsFrom(old);
        assertThat(fresh.secret()).isEqualTo("new");
        assertThat(fresh.url()).endsWith("?k=2");
    }

    @Test
    void mqttAndKafkaRequirePasswordWhenAddressChanges() {
        var mqtt = new PushTargetConfig.Mqtt("tcp://broker.example.com:1883", null, "u", "p", null, null, null, null);
        assertThat(((PushTargetConfig.Mqtt) new PushTargetConfig.Mqtt("tcp://broker.example.com:1883", null, "u", MASK,
                null, null, null, null).keepSecretsFrom(mqtt)).password()).isEqualTo("p");
        assertThatThrownBy(() -> new PushTargetConfig.Mqtt("tcp://evil.example.net:1883", null, "u", MASK, null,
                null, null, null).keepSecretsFrom(mqtt)).isInstanceOf(BizException.class);
        // 原来没口令的，换地址不用填
        var open = new PushTargetConfig.Mqtt("tcp://broker.example.com:1883", null, null, null, null, null, null, null);
        assertThat(((PushTargetConfig.Mqtt) new PushTargetConfig.Mqtt("tcp://other.example.net:1883", null, null,
                null, null, null, null, null).keepSecretsFrom(open)).password()).isNull();

        var kafka = new PushTargetConfig.Kafka("a:9092,b:9092", "t", Map.of("sasl.jaas.config", "secret-jaas"), null);
        assertThat(((PushTargetConfig.Kafka) new PushTargetConfig.Kafka("B:9092, a:9092", "t",
                Map.of("sasl.jaas.config", MASK), null).keepSecretsFrom(kafka)).properties())
                .containsEntry("sasl.jaas.config", "secret-jaas");
        assertThatThrownBy(() -> new PushTargetConfig.Kafka("evil:9092", "t", Map.of("sasl.jaas.config", MASK), null)
                .keepSecretsFrom(kafka)).isInstanceOf(BizException.class);
    }

    @Test
    void webhookUrlWithUserInfoIsRejected() {
        assertThatThrownBy(() -> new PushTargetConfig.Webhook("https://u:p@hook.example.com/in", null, null, null,
                null, null).validate()).isInstanceOf(BizException.class);
    }
}
