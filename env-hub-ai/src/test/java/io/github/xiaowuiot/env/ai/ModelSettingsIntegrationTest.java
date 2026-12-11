package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.ai.setting.ModelProfileService;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 模型设置：key 只写不读（加密存库、接口只回指纹）、测试连接、默认模型切换、出站检查、权限。
 */
class ModelSettingsIntegrationTest extends AiIntegrationTestSupport {

    @Autowired
    ModelProfileService profiles;

    private JsonNode defaultModel(String token) throws Exception {
        for (JsonNode m : call(HttpMethod.GET, "/api/v1/ai/models", token, null, 200).get("data")) {
            if (m.get("isDefault").asBoolean()) {
                return m;
            }
        }
        throw new AssertionError("没有默认模型");
    }

    @Test
    void keyIsWriteOnlyAndEncrypted() throws Exception {
        String admin = admin();
        JsonNode list = call(HttpMethod.GET, "/api/v1/ai/models", admin, null, 200);
        assertThat(list.toString()).doesNotContain(MODEL_KEY);
        JsonNode m = defaultModel(admin);
        assertThat(m.get("provider").asString()).isEqualTo("OPENAI");
        assertThat(m.get("apiKeyFingerprint").asString()).isEqualTo(MasterKeyCipher.fingerprint(MODEL_KEY));
        assertThat(m.has("apiKey")).isFalse();
        long id = m.get("id").asLong();
        String stored = jdbc.queryForObject("select api_key_enc from eh_ai_model where id = ?", String.class, id);
        assertThat(stored).startsWith("enc:v2:").doesNotContain(MODEL_KEY);
        assertThat(profiles.profile(id).apiKey()).isEqualTo(MODEL_KEY);

        // 改名不改 key：key 留空表示不改
        Map<String, Object> form = new HashMap<>(Map.of("name", m.get("name").asString(), "provider", "OPENAI",
                "baseUrl", MODEL.baseUrl(), "model", "fake-model", "remark", "改了备注"));
        call(HttpMethod.PUT, "/api/v1/ai/models/" + id, admin, form, 200);
        assertThat(profiles.profile(id).apiKey()).isEqualTo(MODEL_KEY);

        JsonNode status = call(HttpMethod.GET, "/api/v1/ai/status", admin, null, 200).get("data");
        assertThat(status.get("enabled").asBoolean()).isTrue();
        assertThat(status.get("modelConfigured").asBoolean()).isTrue();
        assertThat(status.at("/defaultModel/id").asLong()).isEqualTo(id);
        assertThat(status.at("/defaultModel/provider").asString()).isEqualTo("OPENAI");
        assertThat(status.toString()).doesNotContain(MODEL_KEY);
    }

    @Test
    void testConnectionSaysHelloAndKeepsKeyOutOfBody() throws Exception {
        String admin = admin();
        long id = defaultModel(admin).get("id").asLong();
        JsonNode r = call(HttpMethod.POST, "/api/v1/ai/models/" + id + "/test", admin, null, 200).get("data");
        assertThat(r.get("success").asBoolean()).isTrue();
        assertThat(r.get("reply").asString()).isEqualTo("好的");
        assertThat(r.get("model").asString()).isEqualTo("fake-model");
        assertThat(MODEL.requests).hasSize(1);
        assertThat(MODEL.requests.getFirst().path()).isEqualTo("/v1/chat/completions");
        assertThat(MODEL.requests.getFirst().authorization()).isEqualTo("Bearer " + MODEL_KEY);
        assertThat(MODEL.requests.getFirst().body()).contains("你好").doesNotContain(MODEL_KEY);

        await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.queryForObject(
                "select count(*) from eh_ai_call_log where purpose = 'TEST' and success = true and model_id = ?",
                Integer.class, id) > 0);
        List<String> errors = jdbc.queryForList("select error from eh_ai_call_log where error is not null", String.class);
        assertThat(String.join("\n", errors)).doesNotContain(MODEL_KEY);
    }

    @Test
    void claudeModelAndDefaultSwitching() throws Exception {
        String admin = admin();
        long first = defaultModel(admin).get("id").asLong();
        String s = suffix();
        JsonNode created = call(HttpMethod.POST, "/api/v1/ai/models", admin, Map.of("name", "Claude" + s,
                "provider", "CLAUDE", "baseUrl", MODEL.baseUrl(), "apiKey", "sk-ant-" + s, "model", "claude-test",
                "isDefault", true), 200).get("data");
        long second = created.get("id").asLong();
        assertThat(created.get("isDefault").asBoolean()).isTrue();
        assertThat(defaultModel(admin).get("id").asLong()).isEqualTo(second);

        JsonNode r = call(HttpMethod.POST, "/api/v1/ai/models/" + second + "/test", admin, null, 200).get("data");
        assertThat(r.get("success").asBoolean()).isTrue();
        assertThat(MODEL.requests.getLast().path()).isEqualTo("/v1/messages");
        assertThat(MODEL.requests.getLast().apiKey()).isEqualTo("sk-ant-" + s);
        assertThat(MODEL.requests.getLast().body()).doesNotContain("sk-ant-" + s);

        // 换了地址不重填 key：拒绝（不能把看不到的 key 发给新地址）
        call(HttpMethod.PUT, "/api/v1/ai/models/" + second, admin, Map.of("name", "Claude" + s, "provider", "CLAUDE",
                "baseUrl", MODEL.baseUrl() + "/other", "model", "claude-test"), 400);

        // 设回第一个为默认，再删第二个
        call(HttpMethod.POST, "/api/v1/ai/models/" + first + "/default", admin, null, 200);
        assertThat(defaultModel(admin).get("id").asLong()).isEqualTo(first);
        call(HttpMethod.POST, "/api/v1/ai/models/" + second + "/default", admin, null, 200);
        call(HttpMethod.DELETE, "/api/v1/ai/models/" + second, admin, null, 200);
        // 删的是默认模型：最早建的启用模型接任
        assertThat(defaultModel(admin).get("id").asLong()).isEqualTo(first);
    }

    @Test
    void modelAddressMustPassOutboundCheck() throws Exception {
        String admin = admin();
        call(HttpMethod.POST, "/api/v1/ai/models", admin, Map.of("name", "内网" + suffix(), "provider", "OPENAI",
                "baseUrl", "http://10.0.0.8/v1", "model", "m"), 400);
        call(HttpMethod.POST, "/api/v1/ai/models", admin, Map.of("name", "元数据" + suffix(), "provider", "OPENAI",
                "baseUrl", "http://169.254.169.254/v1", "model", "m"), 400);
        // OpenAI 兼容接口必须填地址
        call(HttpMethod.POST, "/api/v1/ai/models", admin, Map.of("name", "无地址" + suffix(), "provider", "OPENAI",
                "model", "m"), 400);
    }

    @Test
    void modelSettingsNeedAiManage() throws Exception {
        String admin = admin();
        String user = user(admin, 1, List.of("ai:use"));
        call(HttpMethod.GET, "/api/v1/ai/models", user, null, 403);
        call(HttpMethod.GET, "/api/v1/ai/mcp-keys", user, null, 403);
        call(HttpMethod.GET, "/api/v1/ai/call-logs", user, null, 403);
        // 状态接口登录即可，不带模型细节以外的东西
        JsonNode status = call(HttpMethod.GET, "/api/v1/ai/status", user, null, 200).get("data");
        assertThat(status.get("modelConfigured").asBoolean()).isTrue();
        assertThat(status.get("tools")).isEmpty();
    }
}
