package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 秘密字段绑定行（enc:v2，AAD = 表名|字段|行 ID）：旧格式 v1 照样能用，后台任务逐行转成 v2；
 * 把别的行的密文复制过来解不开。
 */
class SecretUpgradeIntegrationTest extends IntegrationTestSupport {

    static final String KEY = "1234567890abcdef";

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MasterKeyCipher cipher;
    @Autowired
    SecretFields secrets;
    @Autowired
    SecretUpgradeJob job;

    @Test
    @SuppressWarnings("deprecation")
    void legacyCiphertextIsUpgradedRowByRow() throws Exception {
        String admin = admin();
        String s = suffix();
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1, "name", "密文" + s,
                "siteType", "WASTEGAS"), 200));
        String mn = ("SEC" + s + "0000000000000000000000").substring(0, 24);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2025", "password", "pw" + s, "initialKey", KEY), 200));

        // 模拟升级前的库：密码、两把密钥都是没有绑定行的 v1
        jdbc.update("update eh_dau set password_enc = ? where id = ?", cipher.encryptLegacy("pw" + s), dau);
        for (Long keyRow : jdbc.queryForList("select id from eh_dau_key where dau_id = ?", Long.class, dau)) {
            jdbc.update("update eh_dau_key set key_enc = ? where id = ?", cipher.encryptLegacy(KEY), keyRow);
        }
        // v1 照样能用：重置为初始密钥要解开初始密钥那一行
        call(HttpMethod.POST, "/api/v1/daus/" + dau + "/keys/reset", admin, null, 200);

        assertThat(job.run()).isGreaterThanOrEqualTo(2);
        String pw = jdbc.queryForObject("select password_enc from eh_dau where id = ?", String.class, dau);
        assertThat(pw).startsWith("enc:v2:");
        assertThat(secrets.open(SecretField.DAU_PASSWORD, dau, pw)).isEqualTo("pw" + s);
        List<Map<String, Object>> keys = jdbc.queryForList("select id, key_enc from eh_dau_key where dau_id = ?", dau);
        assertThat(keys).hasSize(2).allSatisfy(k -> {
            String stored = (String) k.get("key_enc");
            assertThat(stored).startsWith("enc:v2:");
            assertThat(secrets.open(SecretField.DAU_KEY, ((Number) k.get("id")).longValue(), stored)).isEqualTo(KEY);
        });
        // 已经是 v2 的不再动
        assertThat(job.run()).isZero();

        // 把这台的密码密文复制到另一台：那一行解不开
        long other = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site,
                "mn", mn.substring(0, 23) + "Z"), 200));
        jdbc.update("update eh_dau set password_enc = ? where id = ?", pw, other);
        assertThatThrownBy(() -> secrets.open(SecretField.DAU_PASSWORD, other, pw))
                .isInstanceOf(IllegalStateException.class);
    }
}
