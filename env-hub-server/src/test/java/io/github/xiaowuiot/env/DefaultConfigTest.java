package io.github.xiaowuiot.env;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 默认配置的安全底线：内置 H2 不开 TCP 服务（AUTO_SERVER 会在所有网卡上监听一个随机端口）
 */
class DefaultConfigTest {

    @Test
    void embeddedH2DoesNotOpenTcpServer() throws IOException {
        try (InputStream in = DefaultConfigTest.class.getResourceAsStream("/application.yml")) {
            assertThat(in).isNotNull();
            String yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            String url = yml.lines().filter(l -> l.trim().startsWith("url: jdbc:h2:")).findFirst().orElseThrow();
            assertThat(url.toUpperCase()).doesNotContain("AUTO_SERVER");
        }
    }

    /** 附录 H 文件上传还没有实现：默认配置里不写它的端口，免得部署的人以为 9213 在监听 */
    @Test
    void noMediaPortInDefaults() throws IOException {
        try (InputStream in = DefaultConfigTest.class.getResourceAsStream("/application.yml")) {
            String yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(yml).doesNotContain("9213").doesNotContain("media:");
        }
    }
}
