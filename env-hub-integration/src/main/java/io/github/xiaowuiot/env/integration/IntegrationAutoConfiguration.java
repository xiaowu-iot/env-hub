package io.github.xiaowuiot.env.integration;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubProperties;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.integration.support.AesGcmSecretCipher;
import io.github.xiaowuiot.env.integration.support.SecretCipher;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 平台互联的兜底 Bean，应用提供了同类型的 Bean（比如接 KMS 的 {@link SecretCipher}）时让位。
 */
@AutoConfiguration
@ConditionalOnHubRole(HubRole.INTEGRATION)
@EnableConfigurationProperties(HubProperties.class)
public class IntegrationAutoConfiguration {

    /** 密码、密钥加密存库用的本地密钥，放在 {@code {eh.data-dir}/keys/integration.key}。 */
    @Bean
    @ConditionalOnMissingBean(SecretCipher.class)
    SecretCipher integrationSecretCipher(HubProperties hub) {
        return new AesGcmSecretCipher(hub.getDataDir().resolve("keys").resolve("integration.key"));
    }
}
