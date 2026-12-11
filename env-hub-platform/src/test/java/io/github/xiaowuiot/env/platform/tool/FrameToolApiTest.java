package io.github.xiaowuiot.env.platform.tool;

import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 报文工具接口：权限、返回结构；密钥不进日志和审计（审计只记操作类型）。
 */
@ExtendWith(OutputCaptureExtension.class)
class FrameToolApiTest extends IntegrationTestSupport {

    /** 一个不会在别处出现的密钥，方便在日志和审计里查 */
    private static final String SECRET_KEY = "Zq8Wx3Lm5Np7Rt9V";

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void toolsWorkAndKeepKeysOutOfLogsAndAudit(CapturedOutput output) throws Exception {
        String admin = admin();
        String frame = "##0087QN=20240601085857223;ST=32;CN=1011;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
                + "CP=&&&&2200\r\n";
        JsonNode parsed = call(HttpMethod.POST, "/api/v1/tools/parse", admin, Map.of("frame", frame), 200)
                .get("data");
        assertThat(parsed.get("ok").asBoolean()).isTrue();
        assertThat(parsed.get("version").asString()).isEqualTo("2025");
        assertThat(parsed.at("/length/declared").asInt()).isEqualTo(87);
        assertThat(parsed.at("/length/actual").asInt()).isEqualTo(87);
        assertThat(parsed.at("/crc/declared").asString()).isEqualTo("2200");
        assertThat(parsed.at("/crc/actual").asString()).isEqualTo("2200");
        assertThat(parsed.at("/crc/ok").asBoolean()).isTrue();
        assertThat(parsed.get("encrypted").asBoolean()).isFalse();
        assertThat(parsed.get("errors")).isEmpty();
        JsonNode first = parsed.get("segments").get(0);
        assertThat(first.get("key").asString()).isEqualTo("head");
        assertThat(first.get("name").asString()).isEqualTo("包头");
        assertThat(first.get("level").asString()).isEqualTo("OK");
        assertThat(parsed.get("fields").toString()).contains("\"group\":\"header\"").contains("\"key\":\"QN\"");

        // 组包并加密，再拿密钥解析回来
        JsonNode built = call(HttpMethod.POST, "/api/v1/tools/frame", admin, Map.of("version", "2025", "st", "32",
                "cn", "2011", "mn", "010000A8900016F000169DC0", "pw", "123456", "qn", "20261211083000123",
                "cp", Map.of("DataTime", "20261211083000", "w01018-Rtd", "42.6", "w01018-Flag", "N"),
                "key", SECRET_KEY), 200).get("data");
        assertThat(built.get("encrypted").asBoolean()).isTrue();
        assertThat(built.get("dataSegment").asString()).startsWith("QN=20261211083000123;ST=32;CN=2011;");
        assertThat(built.get("crc").asString()).matches("[0-9A-F]{4}");
        JsonNode back = call(HttpMethod.POST, "/api/v1/tools/parse", admin, Map.of("frame",
                built.get("frame").asString(), "key", SECRET_KEY), 200).get("data");
        assertThat(back.get("ok").asBoolean()).isTrue();
        assertThat(back.get("encrypted").asBoolean()).isTrue();
        assertThat(back.get("decrypted").asString()).contains("w01018-Rtd=42.6");

        JsonNode crc = call(HttpMethod.POST, "/api/v1/tools/crc", admin, Map.of("text",
                "QN=20240601085857223;ST=32;CN=1011;PW=123456;MN=010000A8900016F000169DC0;Flag=9;CP=&&&&"), 200)
                .get("data");
        assertThat(crc.get("crc").asString()).isEqualTo("2200");
        assertThat(crc.get("length").asInt()).isEqualTo(87);

        JsonNode enc = call(HttpMethod.POST, "/api/v1/tools/sm4/encrypt", admin, Map.of("key", SECRET_KEY,
                "plaintext", "0123456789abcdef"), 200).get("data");
        String cipher = enc.get("result").asString();
        assertThat(cipher).matches("[0-9A-F]{32}");
        JsonNode dec = call(HttpMethod.POST, "/api/v1/tools/sm4/decrypt", admin, Map.of("key", SECRET_KEY,
                "ciphertext", cipher), 200).get("data");
        assertThat(dec.get("result").asString()).isEqualTo("0123456789abcdef");

        // 密钥格式不对：400，提示里不带密钥
        JsonNode bad = call(HttpMethod.POST, "/api/v1/tools/sm4/decrypt", admin, Map.of("key", "Zq8Wx3Lm5Np7Rt9",
                "ciphertext", cipher), 400);
        assertThat(bad.toString()).doesNotContain("Zq8Wx3Lm5Np7Rt9");

        // 审计：只记组包和 SM4（解析、CRC 是只读的，点得频繁，不记），只有操作类型，没有报文和密钥
        List<Map<String, Object>> audits = waitAudits(4);
        assertThat(audits).extracting(m -> m.get("action")).contains("组包", "SM4 加密", "SM4 解密")
                .doesNotContain("解析报文", "计算 CRC");
        assertThat(audits.toString()).doesNotContain(SECRET_KEY).doesNotContain("Zq8Wx3Lm5Np7Rt9")
                .doesNotContain("123456");
        assertThat(output.getAll()).doesNotContain(SECRET_KEY).doesNotContain("Zq8Wx3Lm5Np7Rt9");
    }

    @Test
    void needsToolPermission() throws Exception {
        String s = suffix();
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin(), Map.of("code", "nt" + s,
                "name", "无工具" + s, "permissions", List.of("site:view")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin(), Map.of("username", "nt" + s, "displayName", "nt",
                "password", "Passw0rd1", "orgId", 1, "roleIds", List.of(role)), 200);
        String token = login("nt" + s, "Passw0rd1");
        call(HttpMethod.POST, "/api/v1/tools/crc", token, Map.of("text", "abc"), 403);
        call(HttpMethod.POST, "/api/v1/tools/parse", null, Map.of("frame", "abc"), 401);
    }

    private List<Map<String, Object>> waitAudits(int n) throws InterruptedException {
        List<Map<String, Object>> rows = List.of();
        for (int i = 0; i < 50; i++) {
            rows = jdbc.queryForList("select module, action, target, error from eh_audit_log where module = 'tool'");
            if (rows.size() >= n) {
                break;
            }
            Thread.sleep(100);
        }
        return rows;
    }
}
