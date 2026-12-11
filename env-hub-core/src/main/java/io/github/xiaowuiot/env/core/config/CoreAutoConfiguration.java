package io.github.xiaowuiot.env.core.config;

import io.github.xiaowuiot.env.core.common.IdGenerator;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.device.DeviceDirectory;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.LocalEventBus;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.ops.NodeHeartbeat;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import io.github.xiaowuiot.env.core.storage.FileStore;
import io.github.xiaowuiot.env.core.storage.LocalFileStore;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * 共享内核的默认装配：事件总线、ID 生成器、本地文件存储、时钟。都可以被应用自己的 Bean 覆盖。
 */
@AutoConfiguration
@EnableConfigurationProperties(HubProperties.class)
public class CoreAutoConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(EventBus.class)
    LocalEventBus eventBus(ObjectProvider<MeterRegistry> meters) {
        return new LocalEventBus(meters.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    IdGenerator idGenerator(HubProperties props) {
        IdGenerator generator = new IdGenerator(props.getNodeId());
        Ids.install(generator);
        return generator;
    }

    /** 没有平台模块（只跑接入或互联角色）时不做数据权限限制，由前置网关负责认证。 */
    @Bean
    @ConditionalOnMissingBean(AccessGuard.class)
    AccessGuard allowAllAccessGuard() {
        return new AccessGuard() {
            @Override
            public Optional<CurrentUser> currentUser() {
                return Optional.empty();
            }

            @Override
            public void checkDevice(String mn) {
            }

            @Override
            public void checkSite(long siteId) {
            }

            @Override
            public boolean hasPermission(String permission) {
                return true;
            }

            @Override
            public Predicate<Long> orgFilter() {
                return org -> true;
            }
        };
    }

    /**
     * 多语言文案，Bean 名必须是 messageSource：Bean Validation 的 {@code message = "{key}"} 和 Spring 的文案解析都用它。
     * 和 {@link Messages} 是同一个实例，代码里直接用 Messages 的静态方法。
     */
    @Bean
    @ConditionalOnMissingBean(name = "messageSource")
    MessageSource messageSource(HubProperties props) {
        Messages.setDefaultLocale(Messages.parse(props.getLocale()));
        return Messages.source();
    }

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    @ConditionalOnMissingBean
    ZoneId hubZone(HubProperties props) {
        return ZoneId.of(props.getZone());
    }

    @Bean
    @ConditionalOnMissingBean
    ProtocolZone protocolZone(HubProperties props) {
        return new ProtocolZone(ZoneId.of(props.getProtocolZone()));
    }

    @Bean
    @ConditionalOnMissingBean(FileStore.class)
    @ConditionalOnProperty(prefix = "eh.storage", name = "type", havingValue = "local", matchIfMissing = true)
    FileStore localFileStore(HubProperties props) throws IOException {
        var dir = props.getStorage().getLocalDir() != null ? props.getStorage().getLocalDir()
                : props.getDataDir().resolve("files");
        return new LocalFileStore(dir, ZoneId.of(props.getZone()));
    }

    @Bean
    @ConditionalOnMissingBean(DeviceDirectory.class)
    DeviceDirectory noDeviceDirectory() {
        return DeviceDirectory.NONE;
    }

    /**
     * 数采仪密钥、访问密码的加密器。主密钥文件取 {@code eh.hj212.key.master-key-file}，不配时在
     * {@code {eh.data-dir}/keys/master.key}；接入和平台角色共用。
     */
    @Bean
    @ConditionalOnMissingBean
    MasterKeyCipher masterKeyCipher(HubProperties props, Environment env) {
        String configured = env.getProperty("eh.hj212.key.master-key-file");
        Path file = configured != null && !configured.isBlank() ? Path.of(configured.trim())
                : props.getDataDir().resolve("keys").resolve("master.key");
        return new MasterKeyCipher(file);
    }

    /** 节点心跳：节点号、角色、主密钥指纹写进数据库，平台监控核对各节点的主密钥是否一致；没有数据库时不写。 */
    @Bean
    @ConditionalOnMissingBean
    NodeHeartbeat nodeHeartbeat(ObjectProvider<DataSource> dataSource, HubProperties props, MasterKeyCipher cipher,
                                Clock clock) {
        return new NodeHeartbeat(dataSource.getIfAvailable(), props, cipher.masterFingerprint(), clock);
    }

    /** 秘密字段（访问密码、密钥）的加解密：密文绑定到所在的行。 */
    @Bean
    @ConditionalOnMissingBean
    SecretFields secretFields(MasterKeyCipher cipher) {
        return new SecretFields(cipher);
    }
}
