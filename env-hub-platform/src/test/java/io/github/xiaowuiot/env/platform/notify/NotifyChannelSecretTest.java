package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 通知渠道的地址、加签密钥、请求头值加密存库（绑定行），接口打码；早期的明文配置照样能用，后台任务逐行加密。
 */
class NotifyChannelSecretTest extends IntegrationTestSupport {

    private static final String MASK = ChannelConfig.MASK;

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    NotifyChannelCodec codec;

    @Test
    void secretsAreEncryptedMaskedAndKeptOnUpdate() throws Exception {
        String admin = admin();
        String s = suffix();
        String url = "http://127.0.0.1:1/hook" + s + "?token=t" + s;
        long id = createdId(call(HttpMethod.POST, "/api/v1/notify/channels", admin, Map.of("name", "加密" + s,
                "config", Map.of("type", "WEBHOOK", "url", url, "secret", "sig" + s,
                        "headers", Map.of("X-Token", "h" + s))), 200));

        String stored = jdbc.queryForObject("select config from eh_notify_channel where id = ?", String.class, id);
        assertThat(stored).contains("enc:v2:").doesNotContain("t" + s).doesNotContain("sig" + s)
                .doesNotContain("h" + s).doesNotContain("127.0.0.1");

        JsonNode view = channel(admin, id);
        assertThat(view.get("url").asString()).isEqualTo("http://127.0.0.1:1/hook" + s + "?" + MASK);
        assertThat(view.get("secret").asString()).isEqualTo(MASK);
        assertThat(view.get("headers").get("X-Token").asString()).isEqualTo(MASK);

        // 原样回传打码值：沿用库里的地址和密钥
        call(HttpMethod.PUT, "/api/v1/notify/channels/" + id, admin, Map.of("name", "加密" + s,
                "config", Map.of("type", "WEBHOOK", "url", view.get("url").asString(), "secret", MASK,
                        "headers", Map.of("X-Token", MASK))), 200);
        var kept = (ChannelConfig.Webhook) codec.read(id,
                jdbc.queryForObject("select config from eh_notify_channel where id = ?", String.class, id));
        assertThat(kept).isEqualTo(new ChannelConfig.Webhook(url, "sig" + s, Map.of("X-Token", "h" + s)));

        // 密文挪到别的渠道解不开
        long other = createdId(call(HttpMethod.POST, "/api/v1/notify/channels", admin, Map.of("name", "别的" + s,
                "config", Map.of("type", "WECOM", "webhook", "http://127.0.0.1:1/wecom?key=k" + s)), 200));
        String mine = jdbc.queryForObject("select config from eh_notify_channel where id = ?", String.class, id);
        assertThatThrownBy(() -> codec.read(other, mine)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void legacyPlaintextStillWorksAndIsEncryptedInBackground() throws Exception {
        String admin = admin();
        String s = suffix();
        long id = createdId(call(HttpMethod.POST, "/api/v1/notify/channels", admin, Map.of("name", "明文" + s,
                "config", Map.of("type", "DINGTALK", "webhook", "http://127.0.0.1:1/robot?access_token=a" + s,
                        "secret", "SEC" + s)), 200));
        // 模拟早期版本存的明文
        String plain = "{\"type\":\"DINGTALK\",\"webhook\":\"http://127.0.0.1:1/robot?access_token=a" + s
                + "\",\"secret\":\"SEC" + s + "\",\"atMobiles\":[],\"atAll\":false}";
        jdbc.update("update eh_notify_channel set config = ? where id = ?", plain, id);

        ChannelConfig.DingTalk expected = new ChannelConfig.DingTalk("http://127.0.0.1:1/robot?access_token=a" + s,
                "SEC" + s, List.of(), false);
        assertThat(codec.read(id, plain)).isEqualTo(expected);
        assertThat(channel(admin, id).get("secret").asString()).isEqualTo(MASK);

        assertThat(codec.upgrade()).isGreaterThanOrEqualTo(1);
        String stored = jdbc.queryForObject("select config from eh_notify_channel where id = ?", String.class, id);
        assertThat(stored).contains("enc:v2:").doesNotContain("SEC" + s).doesNotContain("a" + s);
        assertThat(codec.read(id, stored)).isEqualTo(expected);
        // 都加密过了，再跑不再改
        String before = stored;
        codec.upgrade();
        assertThat(jdbc.queryForObject("select config from eh_notify_channel where id = ?", String.class, id))
                .isEqualTo(before);
    }

    @Test
    void corruptConfigIsReportedAsBusinessError() {
        assertThatThrownBy(() -> codec.read(1L, "not json")).isInstanceOf(BizException.class);
    }

    private JsonNode channel(String token, long id) throws Exception {
        for (JsonNode c : call(HttpMethod.GET, "/api/v1/notify/channels", token, null, 200).get("data")) {
            if (Long.parseLong(c.get("id").asString()) == id) {
                return c.get("config");
            }
        }
        throw new AssertionError("channel " + id + " not listed");
    }
}
