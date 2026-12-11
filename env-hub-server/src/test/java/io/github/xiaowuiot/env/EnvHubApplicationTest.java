package io.github.xiaowuiot.env;

import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 整机冒烟测试：全部角色一起装配，能启动、能登录、权限点齐全、各模块接口都挂上了。
 * 初始密码没配置，验证随机密码写进数据目录的文件、改密码后文件删除。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eh.hj212.port=0",
        "eh.media.port=0",
        "logging.file.name="
})
class EnvHubApplicationTest {

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void dataDir(DynamicPropertyRegistry registry) {
        registry.add("eh.data-dir", () -> dataDir.toString());
    }

    @Value("${local.server.port}")
    int port;
    @Autowired
    MeterRegistry meters;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void bootsLogsInAndExposesEveryModule() throws Exception {
        assertThat(get("/actuator/health", null).body()).contains("\"UP\"");

        Path passwordFile = dataDir.resolve("initial-admin-password.txt");
        assertThat(passwordFile).exists();
        Matcher pm = Pattern.compile("password: (\\S+)").matcher(Files.readString(passwordFile));
        assertThat(pm.find()).isTrue();
        String password = pm.group(1);

        HttpResponse<String> login = post("/api/v1/auth/login", null,
                "{\"username\":\"admin\",\"password\":\"" + password + "\"}");
        assertThat(login.statusCode()).isEqualTo(200);
        Matcher m = Pattern.compile("\"accessToken\":\"([^\"]+)\"").matcher(login.body());
        assertThat(m.find()).isTrue();
        String token = m.group(1);

        String me = get("/api/v1/auth/me", token).body();
        for (String permission : new String[]{"dashboard:view", "dau:manage", "command:send", "forward:manage",
                "push:manage", "openapi:manage", "ai:use", "ops:view"}) {
            assertThat(me).contains(permission);
        }

        // 每个模块挑一个接口，确认装配成功（AI 默认关闭，状态接口仍可用）
        for (String path : new String[]{"/api/v1/orgs/tree", "/api/v1/settings/public", "/api/v1/notify/channels",
                "/api/v1/ops/overview", "/api/v1/open-tokens", "/api/v1/push/data-types", "/api/v1/ai/status",
                "/api/v1/sites", "/api/v1/daus", "/api/v1/factors?version=2017", "/api/v1/instruments",
                "/api/v1/activations", "/api/v1/pending-devices", "/api/v1/commands", "/api/v1/access/overview"}) {
            HttpResponse<String> r = get(path, token);
            assertThat(r.statusCode()).as(path).isEqualTo(200);
            assertThat(r.body()).as(path).contains("\"code\":0");
        }
        assertThat(get("/api/v1/orgs/tree", null).statusCode()).isEqualTo(401);
        // 平台监控带上接入层的写库积压（接入层的指标接上了）
        assertThat(get("/api/v1/ops/overview", token).body()).contains("\"pendingKeyWrites\":0")
                .contains("\"pendingPasswordWrites\":0");
        assertThat(meters.find("eh.access.pending.writes").meters()).hasSize(2);

        // 管理员改密码后初始密码文件删除
        HttpResponse<String> changed = put("/api/v1/auth/password", token,
                "{\"oldPassword\":\"" + password + "\",\"newPassword\":\"Changed-Pass-1\"}");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(passwordFile).doesNotExist();
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path)).GET();
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String token, String body) throws Exception {
        return send(HttpRequest.newBuilder(uri(path)).POST(HttpRequest.BodyPublishers.ofString(body)), token);
    }

    private HttpResponse<String> put(String path, String token, String body) throws Exception {
        return send(HttpRequest.newBuilder(uri(path)).PUT(HttpRequest.BodyPublishers.ofString(body)), token);
    }

    private HttpResponse<String> send(HttpRequest.Builder b, String token) throws Exception {
        b.header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
