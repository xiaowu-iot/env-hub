package io.github.xiaowuiot.env.access;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.activation.ActivationService;
import io.github.xiaowuiot.env.access.command.Hj212CommandGateway;
import io.github.xiaowuiot.env.access.crypto.LocalKeyVault;
import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.access.session.Hj212SessionRegistry;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubProperties;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.config.RuntimeSettings;
import io.github.xiaowuiot.env.core.device.KeyVault;
import io.github.xiaowuiot.env.core.device.SessionRegistry;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;

/**
 * 接入模块主配置：只在启用 {@code access} 角色时装配。
 * <p>
 * 数采仪登记和密钥保管目前是内存实现（启动时从 {@code eh.hj212.devices} 载入），台账落库后由平台模块提供
 * 数据库实现替换。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnHubRole(HubRole.ACCESS)
@EnableConfigurationProperties({AccessProperties.class, MediaProperties.class})
public class AccessConfiguration {

    @Bean
    KeyVault keyVault(AccessProperties props, HubProperties hub, Clock clock) {
        AccessProperties.Key k = props.getKey();
        Path file = k.getMasterKeyFile() != null ? k.getMasterKeyFile()
                : hub.getDataDir().resolve("keys").resolve("master.key");
        return new LocalKeyVault(file, clock, Duration.ofDays(k.getValidDays()),
                Duration.ofHours(k.getPreviousKeyGraceHours()));
    }

    @Bean
    DeviceRegistry deviceRegistry(AccessProperties props, KeyVault vault, Clock clock) {
        DeviceRegistry registry = new DeviceRegistry(clock);
        for (AccessProperties.Device d : props.getDevices()) {
            if (d.getMn() == null || d.getMn().isBlank()) {
                continue;
            }
            boolean hasKey = d.getKey() != null && !d.getKey().isBlank();
            EncryptMode mode = d.getEncrypt() != null ? d.getEncrypt() : hasKey ? EncryptMode.REQUIRED : EncryptMode.NONE;
            registry.register(d.getMn().trim(), d.getPassword(), mode, d.getSiteName(), false);
            if (hasKey) {
                vault.put(d.getMn().trim(), d.getKey().trim(), null);
            }
        }
        return registry;
    }

    @Bean
    ActivationService activationService(EventBus bus, DeviceRegistry registry, KeyVault vault, Clock clock) {
        return new ActivationService(bus, registry, vault, clock);
    }

    @Bean
    Hj212AccessService hj212AccessService(AccessProperties props, EventBus bus, DeviceRegistry registry, KeyVault vault,
                                          ActivationService activation, ObjectProvider<RuntimeSettings> settings,
                                          ProtocolZone zone, Clock clock, ObjectProvider<MeterRegistry> meters) {
        return new Hj212AccessService(props, bus, registry, vault, activation,
                Optional.ofNullable(settings.getIfAvailable()), zone, clock, meters.getIfAvailable());
    }

    @Bean
    SessionRegistry sessionRegistry(Hj212AccessService access) {
        return new Hj212SessionRegistry(access);
    }

    @Bean
    CommandGateway commandGateway(Hj212AccessService access, DeviceRegistry registry, EventBus bus, Clock clock) {
        return new Hj212CommandGateway(access, registry, bus, clock);
    }
}
