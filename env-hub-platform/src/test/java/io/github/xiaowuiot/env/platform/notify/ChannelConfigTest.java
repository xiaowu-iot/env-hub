package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.common.BizException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 渠道密钥打码与沿用：沿用旧密钥的前提是地址没变。
 */
class ChannelConfigTest {

    private static final String MASK = ChannelConfig.MASK;

    @Test
    void feishuTokenInPathIsMasked() {
        var f = new ChannelConfig.Feishu("https://open.feishu.cn/open-apis/bot/v2/hook/abc-token", "s3cret");
        var masked = (ChannelConfig.Feishu) f.masked();
        assertThat(masked.webhook()).isEqualTo("https://open.feishu.cn/open-apis/bot/v2/hook/" + MASK);
        assertThat(masked.secret()).isEqualTo(MASK);
        // 原样回传打码值：沿用旧地址和密钥
        assertThat(masked.keepSecrets(f)).isEqualTo(f);
    }

    @Test
    void changingHostWhileKeepingMaskedTokenIsRejected() {
        var old = new ChannelConfig.DingTalk("https://oapi.dingtalk.com/robot/send?access_token=t1", "SEC1",
                List.of(), false);
        var attack = new ChannelConfig.DingTalk("https://evil.example/robot/send?" + MASK, MASK, List.of(), false);
        assertThatThrownBy(() -> attack.keepSecrets(old)).isInstanceOf(BizException.class);
        // 地址填了新的完整值，但加签密钥还是打码值：密钥也不能沿用到新地址
        var newUrl = new ChannelConfig.DingTalk("https://oapi.dingtalk.com/robot/send?access_token=t2", MASK,
                List.of(), false);
        assertThatThrownBy(() -> newUrl.keepSecrets(old)).isInstanceOf(BizException.class);
        var unchanged = new ChannelConfig.DingTalk("https://oapi.dingtalk.com/robot/send?" + MASK, MASK,
                List.of("13800000000"), true);
        assertThat(unchanged.keepSecrets(old)).isEqualTo(new ChannelConfig.DingTalk(
                "https://oapi.dingtalk.com/robot/send?access_token=t1", "SEC1", List.of("13800000000"), true));
    }

    @Test
    void webhookHeadersFollowTheUrl() {
        var old = new ChannelConfig.Webhook("https://hooks.example.com/in?key=k1", "sig",
                Map.of("Authorization", "Bearer abc"));
        var masked = (ChannelConfig.Webhook) old.masked();
        assertThat(masked.url()).isEqualTo("https://hooks.example.com/in?" + MASK);
        assertThat(masked.headers()).containsEntry("Authorization", MASK);
        assertThat(masked.keepSecrets(old)).isEqualTo(old);

        var moved = new ChannelConfig.Webhook("https://evil.example/in", MASK, Map.of("Authorization", MASK));
        assertThatThrownBy(() -> moved.keepSecrets(old)).isInstanceOf(BizException.class);
        var movedWithNewSecrets = new ChannelConfig.Webhook("https://other.example/in", "new",
                Map.of("Authorization", "Bearer new"));
        assertThat(movedWithNewSecrets.keepSecrets(old)).isEqualTo(movedWithNewSecrets);
    }

    @Test
    void credentialsInUrlAreRejected() {
        assertThatThrownBy(() -> new ChannelConfig.Webhook("https://user:pass@hooks.example.com/", null, null).validate())
                .isInstanceOf(BizException.class);
    }
}
