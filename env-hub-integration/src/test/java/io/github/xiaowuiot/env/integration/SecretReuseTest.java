package io.github.xiaowuiot.env.integration;

import io.github.xiaowuiot.env.IntegrationTestApplication;
import io.github.xiaowuiot.env.integration.push.PushTargetCodec;
import io.github.xiaowuiot.env.integration.push.PushTargetConfig;
import io.github.xiaowuiot.env.integration.push.PushTargetRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 「只写不读」的秘密不能借换地址读出来：推送目标、转发上级平台改了地址，库里的密码、密钥、请求头令牌不能沿用；
 * Webhook 请求头值和地址里的令牌加密存库、接口打码。
 */
@SpringBootTest(classes = IntegrationTestApplication.class)
@AutoConfigureMockMvc
class SecretReuseTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JsonMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PushTargetRepository targets;
    @Autowired
    private PushTargetCodec codec;

    private final String s = Integer.toString(ThreadLocalRandom.current().nextInt(100_000, 999_999));

    @Test
    void webhookHeaderAndUrlTokenAreSecrets() throws Exception {
        String admin = login();
        JsonNode created = call(HttpMethod.POST, "/api/v1/push/targets", admin, Map.of("name", "令牌" + s,
                "config", Map.of("type", "webhook", "url", "https://203.0.113.10/hook?token=tk-" + s,
                        "headers", Map.of("Authorization", "Bearer hdr-" + s), "secret", "sig-" + s)), 200);
        long id = created.at("/data/id").asLong();
        String text = created.toString();
        assertThat(text).doesNotContain("tk-" + s).doesNotContain("hdr-" + s).doesNotContain("sig-" + s);
        assertThat(created.at("/data/config/url").asString()).isEqualTo("https://203.0.113.10/hook?******");
        assertThat(created.at("/data/config/headers/Authorization").asString()).isEqualTo("******");
        String stored = jdbc.queryForObject("select config from eh_push_target where id = ?", String.class, id);
        assertThat(stored).doesNotContain("tk-" + s).doesNotContain("hdr-" + s).doesNotContain("sig-" + s)
                .contains("enc:v2:");
        // 列表接口（push:view 就能看）同样打码
        assertThat(call(HttpMethod.GET, "/api/v1/push/targets", admin, null, 200).toString())
                .doesNotContain("tk-" + s).doesNotContain("hdr-" + s);

        // 同一地址、打码值回传：沿用
        Map<String, Object> same = Map.of("name", "令牌" + s, "config", Map.of("type", "webhook",
                "url", "https://203.0.113.10/hook2?******", "headers", Map.of("Authorization", "******"),
                "secret", "******"));
        call(HttpMethod.PUT, "/api/v1/push/targets/" + id, admin, same, 200);
        var plain = (PushTargetConfig.Webhook) codec.read(targets.findById(id).orElseThrow());
        assertThat(plain.url()).isEqualTo("https://203.0.113.10/hook2?token=tk-" + s);
        assertThat(plain.headers()).containsEntry("Authorization", "Bearer hdr-" + s);
        assertThat(plain.secret()).isEqualTo("sig-" + s);

        // 换地址还想沿用：保存和测试都拒绝
        Map<String, Object> moved = Map.of("type", "webhook", "url", "https://198.51.100.7/steal",
                "headers", Map.of("Authorization", "******"), "secret", "******");
        call(HttpMethod.PUT, "/api/v1/push/targets/" + id, admin, Map.of("name", "令牌" + s, "config", moved), 400);
        call(HttpMethod.POST, "/api/v1/push/targets/test?baseId=" + id, admin, moved, 400);
        // 重新填了可以
        call(HttpMethod.PUT, "/api/v1/push/targets/" + id, admin, Map.of("name", "令牌" + s, "config",
                Map.of("type", "webhook", "url", "https://198.51.100.7/in", "secret", "new-" + s)), 200);
        assertThat(((PushTargetConfig.Webhook) codec.read(targets.findById(id).orElseThrow())).headers()).isEmpty();
    }

    @Test
    void mqttPasswordIsNotSentToNewBroker() throws Exception {
        String admin = login();
        long id = call(HttpMethod.POST, "/api/v1/push/targets", admin, Map.of("name", "mq" + s, "enabled", false,
                "config", Map.of("type", "mqtt", "brokerUrl", "tcp://203.0.113.10:1883", "username", "u",
                        "password", "mq-" + s)), 200).at("/data/id").asLong();
        Map<String, Object> moved = Map.of("type", "mqtt", "brokerUrl", "tcp://198.51.100.7:1883", "username", "u",
                "password", "******");
        call(HttpMethod.POST, "/api/v1/push/targets/test?baseId=" + id, admin, moved, 400);
        call(HttpMethod.PUT, "/api/v1/push/targets/" + id, admin, Map.of("name", "mq" + s, "config", moved), 400);
    }

    @Test
    void forwardHostChangeClearsUpstreamPasswords() throws Exception {
        String admin = login();
        long site = id(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1, "name", "转发站" + s,
                "siteType", "WASTEWATER"), 200));
        String mn = ("FWS" + s + "000000000000000000").substring(0, 24);
        long dau = id(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2017", "password", "123456"), 200));
        Map<String, Object> form = new HashMap<>(Map.of("name", "省" + s, "host", "203.0.113.10", "port", 9000,
                "mode", "REBUILD", "targetVersion", "2017", "dataTypes", List.of("RTD"), "enabled", false));
        long target = call(HttpMethod.POST, "/api/v1/forward/targets", admin, form, 200).at("/data/id").asLong();
        long binding = call(HttpMethod.POST, "/api/v1/forward/bindings", admin, Map.of("targetId", target,
                "dauId", dau, "upstreamMn", "UP" + s, "upstreamPassword", "up-" + s), 200).at("/data/id").asLong();

        // 只改名字、心跳：不用重填
        form.put("heartbeatSec", 30);
        call(HttpMethod.PUT, "/api/v1/forward/targets/" + target, admin, form, 200);
        // 改主机：不确认就拒绝
        form.put("host", "198.51.100.7");
        call(HttpMethod.PUT, "/api/v1/forward/targets/" + target, admin, form, 400);
        JsonNode b = call(HttpMethod.GET, "/api/v1/forward/bindings/" + binding, admin, null, 200).get("data");
        assertThat(b.get("hasPassword").asBoolean()).isTrue();
        // 确认清除：密码清掉、绑定停用
        form.put("clearSecrets", true);
        call(HttpMethod.PUT, "/api/v1/forward/targets/" + target, admin, form, 200);
        b = call(HttpMethod.GET, "/api/v1/forward/bindings/" + binding, admin, null, 200).get("data");
        assertThat(b.get("hasPassword").asBoolean()).isFalse();
        assertThat(b.get("enabled").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("select upstream_pw_enc from eh_forward_binding where id = ?", String.class,
                binding)).isNull();
    }

    private String login() throws Exception {
        return call(HttpMethod.POST, "/api/v1/auth/login", null, Map.of("username", "admin", "password",
                "Admin12345"), 200).at("/data/tokens/accessToken").asString();
    }

    private JsonNode call(HttpMethod method, String url, String token, Object body, int expectedStatus)
            throws Exception {
        MockHttpServletRequestBuilder req = request(method, url).accept(MediaType.APPLICATION_JSON);
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        MvcResult result = mvc.perform(req).andReturn();
        String text = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(result.getResponse().getStatus()).as("%s %s -> %s", method, url, text).isEqualTo(expectedStatus);
        return text.isEmpty() ? json.createObjectNode() : json.readTree(text);
    }

    private static long id(JsonNode response) {
        return Long.parseLong(response.get("data").asString());
    }
}
