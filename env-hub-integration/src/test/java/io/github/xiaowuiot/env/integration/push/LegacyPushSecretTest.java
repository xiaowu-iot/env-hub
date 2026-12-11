package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.IntegrationTestApplication;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.config.HubProperties;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.integration.IntegrationAutoConfiguration;
import io.github.xiaowuiot.env.integration.support.AesGcmSecretCipher;
import io.github.xiaowuiot.env.integration.support.SecretCipher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 早期推送配置（{@code enc:v1:}，integration.key 加密）：照样能读，后台任务转成主密钥加密；
 * 旧密钥文件先找主密钥所在目录、再找数据目录，找不到也不生成新的。
 */
@SpringBootTest(classes = IntegrationTestApplication.class)
class LegacyPushSecretTest {

    @Autowired
    JsonMapper json;
    @Autowired
    SecretFields secrets;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PushTargetRepository targets;

    @TempDir
    Path dir;

    @Test
    void legacySecretsAreReadAndUpgradedToMasterKey() throws Exception {
        String s = Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));
        Path keyFile = dir.resolve("integration.key");
        SecretCipher legacy = new AesGcmSecretCipher(keyFile);
        PushTargetCodec codec = new PushTargetCodec(json, AesGcmSecretCipher.legacyReader(List.of(keyFile)), secrets,
                ZoneId.of("Asia/Shanghai"));

        PushTargetConfig plain = new PushTargetConfig.Webhook("https://203.0.113.10/old?token=tk" + s,
                Map.of("Authorization", "Bearer h" + s), "sig" + s, null, null, null);
        PushTarget t = new PushTarget();
        t.setId(Ids.next());
        t.setName("旧格式" + s);
        t.setType(PushTargetConfig.Webhook.TYPE);
        t.setEnabled(false);
        t.setConfig(json.writeValueAsString(plain.mapSecrets(legacy::encrypt)));
        targets.save(t);
        assertThat(t.getConfig()).contains("enc:v1:");

        assertThat(codec.read(t)).isEqualTo(plain);

        assertThat(new PushSecretUpgrade(codec, jdbc).run()).isGreaterThanOrEqualTo(1);
        String stored = jdbc.queryForObject("select config from eh_push_target where id = ?", String.class, t.getId());
        assertThat(stored).doesNotContain("enc:v1:").contains("enc:v2:").doesNotContain("tk" + s);
        PushTarget reloaded = targets.findById(t.getId()).orElseThrow();
        assertThat(codec.read(reloaded)).isEqualTo(plain);

        // 没有旧密钥文件：新格式照常，旧密文报错并说明文件该放哪
        PushTargetCodec without = new PushTargetCodec(json,
                AesGcmSecretCipher.legacyReader(List.of(dir.resolve("none/integration.key"))), secrets,
                ZoneId.of("Asia/Shanghai"));
        assertThat(without.read(reloaded)).isEqualTo(plain);
        assertThatThrownBy(() -> without.read(t)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("integration.key");
        assertThat(dir.resolve("none")).doesNotExist();
    }

    @Test
    void legacyKeyIsLookedUpNextToTheMasterKeyFirst() throws Exception {
        HubProperties hub = new HubProperties();
        hub.setDataDir(dir.resolve("data"));
        Path master = dir.resolve("secrets/master.key");
        assertThat(IntegrationAutoConfiguration.legacyKeyFiles(hub, master.toString())).containsExactly(
                dir.resolve("secrets/integration.key").toAbsolutePath(),
                dir.resolve("data/keys/integration.key"));
        assertThat(IntegrationAutoConfiguration.legacyKeyFiles(hub, null))
                .containsExactly(dir.resolve("data/keys/integration.key"));

        // 只有数据目录里有：用它
        Files.createDirectories(dir.resolve("data/keys"));
        SecretCipher old = new AesGcmSecretCipher(dir.resolve("data/keys/integration.key"));
        String sealed = old.encrypt("pw");
        SecretCipher reader = AesGcmSecretCipher.legacyReader(IntegrationAutoConfiguration.legacyKeyFiles(hub,
                master.toString()));
        assertThat(reader.decrypt(sealed)).isEqualTo("pw");
        assertThat(dir.resolve("secrets/integration.key")).doesNotExist();
    }
}
