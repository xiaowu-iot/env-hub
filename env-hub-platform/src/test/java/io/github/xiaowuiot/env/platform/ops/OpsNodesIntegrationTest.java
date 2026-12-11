package io.github.xiaowuiot.env.platform.ops;

import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.ops.NodeHeartbeat;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 平台监控的节点列表：各节点心跳带主密钥指纹，指纹不一致时 masterKeyMismatch=true。
 */
class OpsNodesIntegrationTest extends IntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    NodeHeartbeat heartbeat;
    @Autowired
    MasterKeyCipher cipher;

    @Test
    void nodesCarryMasterKeyFingerprintAndMismatchIsFlagged() throws Exception {
        String token = admin();
        heartbeat.beat();
        assertThat(jdbc.queryForObject("select master_key_fp from eh_node where instance_id = ?", String.class,
                heartbeat.instanceId())).isEqualTo(cipher.masterFingerprint());

        JsonNode overview = call(HttpMethod.GET, "/api/v1/ops/overview", token, null, 200).get("data");
        assertThat(overview.at("/node/masterKeyFingerprint").asString()).isEqualTo(cipher.masterFingerprint())
                .matches("[0-9A-F]{8}");
        assertThat(overview.get("nodes")).hasSize(1);
        assertThat(overview.get("masterKeyMismatch").asBoolean()).isFalse();
        // 接入层写库失败的积压（平台测试里没有接入层，都是 0）
        assertThat(overview.at("/traffic/pendingKeyWrites").asLong()).isZero();
        assertThat(overview.at("/traffic/pendingPasswordWrites").asLong()).isZero();
        assertThat(overview.at("/traffic/accessWriteFailures").isNumber()).isTrue();

        // 另一个接入节点用了别的主密钥文件
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        jdbc.update("insert into eh_node (instance_id, node_id, host_name, pid, roles, master_key_fp, started_at, "
                + "last_seen) values ('access-2:1', 2, 'access-2', 1, 'ACCESS', 'DEADBEEF', ?, ?)", now, now);
        try {
            overview = call(HttpMethod.GET, "/api/v1/ops/overview", token, null, 200).get("data");
            assertThat(overview.get("nodes")).hasSize(2);
            assertThat(overview.toString()).contains("DEADBEEF").contains("\"roles\":[\"ACCESS\"]");
            assertThat(overview.get("masterKeyMismatch").asBoolean()).isTrue();
        } finally {
            jdbc.update("delete from eh_node where instance_id = 'access-2:1'");
        }
    }
}
