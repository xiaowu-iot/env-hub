package io.github.xiaowuiot.env.ai.assist;

import io.github.xiaowuiot.env.ai.AiIntegrationTestSupport;
import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AI 辅助接口：报文解读走得通、要 ai:use 权限；AI 总开关关着时回「未启用」。
 */
class AssistApiTest extends AiIntegrationTestSupport {

    static final String DATA = "QN=20260315093000012;ST=32;CN=2011;PW=123456;MN=010000A8900016F000169DC0;Flag=9;"
            + "CP=&&DataTime=20260315093000;w01018-Rtd=25.6,w01018-Flag=N&&";

    @Test
    void explainFrame() throws Exception {
        String admin = admin();
        JsonNode r = call(HttpMethod.POST, "/api/v1/ai/explain-frame", admin,
                Map.of("frame", Hj212Format.frame(DATA)), 200).get("data");
        assertThat(r.get("version").asString()).isEqualTo("2025");
        assertThat(r.get("level").asString()).isEqualTo("OK");
        assertThat(r.get("segments").size()).isGreaterThan(5);
        assertThat(r.get("checks").size()).isGreaterThan(2);
        assertThat(r.get("narrative").asString()).isNotBlank();
        // 测试环境配了本地假模型：讲解由模型给出，规则结论照样完整
        assertThat(r.get("narrativeByModel").asBoolean()).isTrue();
        call(HttpMethod.POST, "/api/v1/ai/explain-frame", admin, Map.of("frame", " "), 400);
    }

    @Test
    void explainNeedsAiUse() throws Exception {
        String admin = admin();
        String s = suffix();
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "r" + s, "name", "只看" + s,
                "permissions", List.of("dashboard:view")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "u" + s, "password", "Passw0rd!" + s,
                "displayName", "用户" + s, "orgId", 1, "roleIds", List.of(role)), 200);
        String user = login("u" + s, "Passw0rd!" + s);
        call(HttpMethod.POST, "/api/v1/ai/explain-frame", user, Map.of("frame", Hj212Format.frame(DATA)), 403);
    }

    @Test
    void gateFollowsAiSwitch() {
        AiProperties props = new AiProperties();
        props.setEnabled(false);
        AssistGate gate = new AssistGate(props);
        assertThatThrownBy(gate::requireEnabled).isInstanceOf(BizException.class);
        props.setEnabled(true);
        gate.requireEnabled();
    }
}
