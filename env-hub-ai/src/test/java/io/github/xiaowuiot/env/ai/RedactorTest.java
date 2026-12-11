package io.github.xiaowuiot.env.ai;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 打码：报文里的访问密码、新密码、新密钥，JSON 里叫密码、密钥的字段。
 */
class RedactorTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void masksPasswordsAndKeysInFrames() {
        String frame = "##0101QN=20261211120000000;ST=32;CN=1072;PW=123456;MN=010000A8900016F000169DC0;Flag=5;"
                + "CP=&&NewPW=654321;NewSK=ABCDEF0123456789&&1C80";
        String masked = Redactor.text(frame);
        assertThat(masked).doesNotContain("123456", "654321", "ABCDEF0123456789")
                .contains("PW=******;MN=010000A8900016F000169DC0", "NewPW=******;NewSK=******&&");
        // 别的字段不动，空值不硬塞星号
        assertThat(Redactor.text("CN=2011;PW=;MN=1")).isEqualTo("CN=2011;PW=;MN=1");
        assertThat(Redactor.text("w01018-Rtd=12.3,w01018-Flag=N")).isEqualTo("w01018-Rtd=12.3,w01018-Flag=N");
        assertThat(Redactor.text("key=abc&x=1")).isEqualTo("key=******&x=1");
        assertThat(Redactor.text(null)).isNull();
    }

    @Test
    void masksSecretFieldsInJson() {
        JsonNode in = json.readTree("""
                {"mn":"010000A8","PW":"123456","nested":{"password":"p@ss","apiKey":"sk-1","keyFingerprint":"AB12CD34",
                 "frames":["QN=1;PW=999999;CN=2011"]},"newPassword":"","list":[{"NewSK":"0123456789ABCDEF"}]}""");
        JsonNode out = Redactor.tree(in);
        assertThat(out.toString()).doesNotContain("123456", "p@ss", "sk-1", "999999", "0123456789ABCDEF");
        assertThat(out.path("mn").asString()).isEqualTo("010000A8");
        assertThat(out.at("/nested/keyFingerprint").asString()).isEqualTo("AB12CD34");
        assertThat(out.at("/nested/frames/0").asString()).isEqualTo("QN=1;PW=******;CN=2011");
        assertThat(out.path("newPassword").asString()).isEmpty();
        // 原对象不动
        assertThat(in.path("PW").asString()).isEqualTo("123456");
    }
}
