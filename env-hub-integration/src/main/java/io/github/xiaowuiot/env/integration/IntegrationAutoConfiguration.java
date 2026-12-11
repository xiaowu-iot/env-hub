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
import org.springframework.core.env.Environment;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 平台互联的兜底 Bean，应用提供了同类型的 Bean 时让位。
 */
@AutoConfiguration
@ConditionalOnHubRole(HubRole.INTEGRATION)
@EnableConfigurationProperties(HubProperties.class)
public class IntegrationAutoConfiguration {

    static final String LEGACY_KEY_FILE = "integration.key";

    /**
     * 读早期推送配置（{@code enc:v1:}）用的旧密钥：先找主密钥文件（{@code eh.hj212.key.master-key-file}）所在目录，
     * 再找 {@code {eh.data-dir}/keys/}。新数据一律用主密钥加密，这里不再生成新的密钥文件。
     */
    @Bean
    @ConditionalOnMissingBean(SecretCipher.class)
    SecretCipher integrationSecretCipher(HubProperties hub, Environment env) {
        return AesGcmSecretCipher.legacyReader(legacyKeyFiles(hub, env.getProperty("eh.hj212.key.master-key-file")));
    }

    /** 旧密钥文件的查找顺序。 */
    public static List<Path> legacyKeyFiles(HubProperties hub, String masterKeyFile) {
        List<Path> out = new ArrayList<>(2);
        if (masterKeyFile != null && !masterKeyFile.isBlank()) {
            Path parent = Path.of(masterKeyFile.trim()).toAbsolutePath().getParent();
            if (parent != null) {
                out.add(parent.resolve(LEGACY_KEY_FILE));
            }
        }
        Path inDataDir = hub.getDataDir().resolve("keys").resolve(LEGACY_KEY_FILE);
        if (out.stream().noneMatch(p -> p.equals(inDataDir.toAbsolutePath()))) {
            out.add(inDataDir);
        }
        return out;
    }
}
