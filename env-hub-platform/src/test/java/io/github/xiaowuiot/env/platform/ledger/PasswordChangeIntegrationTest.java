package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 改访问密码：9012 执行成功后才更新台账里的密码，被拒绝、执行失败、超时都不改（命令网关用假的，手动给结果）。
 */
@Import(PasswordChangeIntegrationTest.FakeGateway.class)
class PasswordChangeIntegrationTest extends IntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    SecretFields secrets;
    @Autowired
    FakeGateway gateway;

    @TestConfiguration(proxyBeanMethods = false)
    static class FakeGateway implements CommandGateway {

        record Call(String mn, String password, long id, CompletableFuture<CommandResult> result) {
        }

        final List<Call> calls = new CopyOnWriteArrayList<>();

        @Override
        public Submitted changePassword(String mn, String newPassword, Origin origin) {
            Call c = new Call(mn, newPassword, Ids.next(), new CompletableFuture<>());
            calls.add(c);
            return new Submitted(c.id(), c.result());
        }

        @Override
        public Submitted submit(String mn, String cn, Map<String, String> params, Duration timeout, Origin origin) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Submitted rotateKey(String mn, Origin origin) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ActivationCandidate> pendingActivations() {
            return List.of();
        }

        @Override
        public Submitted activate(ActivationOrder order, Origin origin) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void passwordUpdatedOnlyAfterSuccess() throws Exception {
        String admin = admin();
        String s = suffix();
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", 1, "name", "改密" + s,
                "siteType", "WASTEWATER"), 200));
        String mn = ("PW" + s + "0000000000000000000000").substring(0, 24);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "password", "123456"), 200));

        // 格式不对：400，不下发
        call(HttpMethod.POST, "/api/v1/daus/" + dau + "/password", admin, Map.of("newPassword", "12-45"), 400);
        call(HttpMethod.POST, "/api/v1/daus/" + dau + "/password", admin, Map.of("newPassword", "1234567"), 400);
        assertThat(gateway.calls).isEmpty();

        // 执行失败：台账不改
        long failed = call(HttpMethod.POST, "/api/v1/daus/" + dau + "/password", admin,
                Map.of("newPassword", "111111"), 200).at("/data/commandId").asLong();
        FakeGateway.Call first = gateway.calls.get(0);
        assertThat(first.id()).isEqualTo(failed);
        assertThat(first.mn()).isEqualTo(mn);
        first.result().complete(new CommandGateway.CommandResult(failed, "q", "FAILED", 1, 2, List.of()));
        Thread.sleep(300);
        assertThat(password(dau)).isEqualTo("123456");

        // 超时（结果以 TIMEOUT 完成）也不改
        call(HttpMethod.POST, "/api/v1/daus/" + dau + "/password", admin, Map.of("newPassword", "222222"), 200);
        gateway.calls.get(1).result().complete(new CommandGateway.CommandResult(1, null, "TIMEOUT", null, null,
                List.of()));
        Thread.sleep(300);
        assertThat(password(dau)).isEqualTo("123456");

        // 执行成功：台账换成新密码
        call(HttpMethod.POST, "/api/v1/daus/" + dau + "/password", admin, Map.of("newPassword", "abc123"), 200);
        gateway.calls.get(2).result().complete(new CommandGateway.CommandResult(1, "q", "SUCCESS", 1, 1, List.of()));
        await().atMost(Duration.ofSeconds(5)).until(() -> "abc123".equals(password(dau)));
    }

    private String password(long dau) {
        return secrets.open(SecretField.DAU_PASSWORD, dau,
                jdbc.queryForObject("select password_enc from eh_dau where id = ?", String.class, dau));
    }
}
