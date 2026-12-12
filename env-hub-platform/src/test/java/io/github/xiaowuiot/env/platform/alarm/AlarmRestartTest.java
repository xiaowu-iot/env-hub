package io.github.xiaowuiot.env.platform.alarm;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 应用上下文停止后又启动（生命周期允许反复启停）：报警引擎当场重新拿到租约，报警照常判断、写库，通知照常发、记发送记录。
 */
class AlarmRestartTest extends IntegrationTestSupport {

    @Autowired
    ConfigurableApplicationContext context;
    @Autowired
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AlarmEngine engine;

    @Test
    void alarmsAreStoredAndNotifiedAfterStopAndStart() throws Exception {
        context.stop();
        assertThat(engine.isRunning()).isFalse();
        assertThat(engine.store().isOpen()).isFalse();
        context.start();
        assertThat(engine.isRunning()).isTrue();
        assertThat(engine.store().isOpen()).as("写库队列重新打开").isTrue();
        assertThat(engine.active()).as("启动时当场重新拿到租约，不等下一轮续约").isTrue();

        String admin = admin();
        String s = suffix();
        String siteName = "重启站" + s;
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "重启" + s, "parentId", 1),
                200));
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", org, "name", siteName,
                "siteType", "WASTEWATER"), 200));
        call(HttpMethod.PUT, "/api/v1/sites/" + site + "/factors", admin, List.of(Map.of("factorCode", "w01018",
                "upperLimit", 100)), 200);
        String mn = ("RS" + s + "000000000000000000000000").substring(0, 24);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2017"), 200));
        engine.invalidateLimits();
        DeviceRef ref = new DeviceRef(mn, dau, site, siteName, org);

        List<String> received = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", ex -> {
            received.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        try {
            long channel = createdId(call(HttpMethod.POST, "/api/v1/notify/channels", admin, Map.of("name",
                    "重启钩子" + s, "config", Map.of("type", "WEBHOOK", "url", "http://127.0.0.1:"
                            + server.getAddress().getPort() + "/hook")), 200));
            call(HttpMethod.POST, "/api/v1/notify/policies", admin, Map.of("name", "重启通知" + s,
                    "alarmTypes", List.of("OVER_LIMIT"), "orgIds", List.of(org), "channelIds", List.of(channel),
                    "throttleMinutes", 0), 200);
            long rule = createdId(call(HttpMethod.POST, "/api/v1/alarm-rules", admin, Map.of("name", "重启" + s,
                    "type", "OVER_LIMIT", "scope", "SITE", "scopeIds", List.of(site), "params",
                    Map.of("consecutive", 1), "level", 2), 200));

            bus.publish(new HubEvent.RtdReported(ref, "2017", Instant.now(), false,
                    Map.of("w01018", Map.of("Rtd", "150", "Flag", "N")), Instant.now()));
            await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject(
                    "select count(*) from eh_alarm where rule_id = ? and dau_id = ?", Integer.class, rule, dau) == 1);
            long id = jdbc.queryForObject("select id from eh_alarm where rule_id = ? and dau_id = ?", Long.class,
                    rule, dau);

            await().atMost(Duration.ofSeconds(15)).until(() -> received.stream().anyMatch(b -> b.contains(siteName)));
            await().atMost(Duration.ofSeconds(15)).until(() -> jdbc.queryForObject("select count(*) from "
                    + "eh_notify_record where alarm_id = ? and status = 'SUCCESS'", Long.class, id) >= 1);
        } finally {
            server.stop(0);
        }
    }
}
