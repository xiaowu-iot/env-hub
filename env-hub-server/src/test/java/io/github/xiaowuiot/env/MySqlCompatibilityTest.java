package io.github.xiaowuiot.env;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MySQL 8 兼容性：在真的 MySQL 上跑一遍全部 Flyway 迁移，再走一遍台账的增删改查。
 * <ul>
 *   <li>迁移后业务表里不再有 TIMESTAMP 列（只到 2038 年），2038 年以后的时间能写能读</li>
 *   <li>站点、数采仪（带密码、初始密钥）登记、修改、删除</li>
 * </ul>
 * 需要 Docker；没有 Docker 时整个类跳过（H2 上的迁移由其他测试覆盖）。
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eh.hj212.port=0",
        "eh.media.port=0",
        "eh.platform.security.bootstrap-admin-password=" + MySqlCompatibilityTest.ADMIN_PASSWORD,
        "logging.file.name="
})
class MySqlCompatibilityTest {

    static final String ADMIN_PASSWORD = "MySql-Admin-12345";

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("env_hub").withUsername("env_hub").withPassword("env_hub");

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("eh.data-dir", () -> dataDir.toString());
        // 会话时区固定成 UTC，和部署样例一致
        registry.add("spring.datasource.url", () -> MYSQL.getJdbcUrl()
                + "?useUnicode=true&characterEncoding=utf8&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true");
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Value("${local.server.port}")
    int port;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JsonMapper json;

    private final HttpClient http = HttpClient.newHttpClient();
    private String token;

    @Test
    void migratesAndRunsLedgerCrud() throws Exception {
        assertThat(jdbc.queryForList("select concat(table_name, '.', column_name) from information_schema.columns "
                + "where table_schema = database() and data_type = 'timestamp' and table_name like 'eh\\_%'",
                String.class)).isEmpty();

        HttpResponse<String> login = send("POST", "/api/v1/auth/login",
                Map.of("username", "admin", "password", ADMIN_PASSWORD));
        assertThat(login.statusCode()).as(login.body()).isEqualTo(200);
        token = json.readTree(login.body()).get("data").get("tokens").get("accessToken").asString();

        long site = id(ok("POST", "/api/v1/sites", Map.of("orgId", 1, "name", "MySQL 排口", "siteType", "WASTEWATER")));
        String mn = "MYSQL" + "0".repeat(18) + "1";
        long dau = id(ok("POST", "/api/v1/daus", Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2025", "password", "123456", "initialKey", "1234567890abcdef")));
        JsonNode view = ok("GET", "/api/v1/daus/" + dau, null).get("data");
        assertThat(view.get("hasPassword").asBoolean()).isTrue();
        assertThat(view.get("keyFingerprint").asString()).hasSize(8);
        ok("PUT", "/api/v1/daus/" + dau, Map.of("siteId", site, "mn", mn, "protocolVersion", "2025",
                "remark", "改过"));
        assertThat(ok("GET", "/api/v1/daus/" + dau, null).get("data").get("remark").asString()).isEqualTo("改过");

        // 2038 年以后的时间：TIMESTAMP 列写不进去，DATETIME(3) 可以
        LocalDateTime far = LocalDateTime.of(2100, 1, 1, 0, 0, 0, 123_000_000);
        jdbc.update("update eh_dau_key set expires_at = ? where dau_id = ? and kind = 'CURRENT'", far, dau);
        assertThat(jdbc.queryForObject("select expires_at from eh_dau_key where dau_id = ? and kind = 'CURRENT'",
                LocalDateTime.class, dau)).isEqualTo(far);

        ok("DELETE", "/api/v1/daus/" + dau, null);
        ok("DELETE", "/api/v1/sites/" + site, null);
        assertThat(jdbc.queryForObject("select count(*) from eh_dau where id = ?", Integer.class, dau)).isZero();
    }

    private static long id(JsonNode response) {
        return Long.parseLong(response.get("data").asString());
    }

    private JsonNode ok(String method, String path, Object body) throws Exception {
        HttpResponse<String> r = send(method, path, body);
        assertThat(r.statusCode()).as(method + " " + path + " -> " + r.body()).isEqualTo(200);
        return json.readTree(r.body());
    }

    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
