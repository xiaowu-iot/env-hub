package io.github.xiaowuiot.env.platform.alarm;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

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
 * 报警恢复也发通知：策略的「恢复时通知」默认开，关掉的不发；确认报警（同样是 ALARM_UPDATED）不会被当成恢复再发一次。
 */
class AlarmRecoveryNotifyTest extends IntegrationTestSupport {

    @Autowired
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AlarmEngine engine;

    @Test
    void recoveryNotifiedUnlessPolicyTurnsItOff() throws Exception {
        String admin = admin();
        String s = suffix();
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "恢" + s, "parentId", 1),
                200));
        String siteName = "恢复站" + s;
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", org, "name", siteName,
                "siteType", "WASTEWATER"), 200));
        call(HttpMethod.PUT, "/api/v1/sites/" + site + "/factors", admin, List.of(Map.of("factorCode", "w01018",
                "upperLimit", 100)), 200);
        String mn = ("RC" + s + "000000000000000000000000").substring(0, 24);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2017"), 200));
        engine.invalidateLimits();
        DeviceRef ref = new DeviceRef(mn, dau, site, siteName, org);

        List<String> on = new CopyOnWriteArrayList<>();
        List<String> off = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/on", ex -> {
            on.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.createContext("/off", ex -> {
            off.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            long chOn = createdId(call(HttpMethod.POST, "/api/v1/notify/channels", admin, Map.of("name", "开" + s,
                    "config", Map.of("type", "WEBHOOK", "url", base + "/on")), 200));
            long chOff = createdId(call(HttpMethod.POST, "/api/v1/notify/channels", admin, Map.of("name", "关" + s,
                    "config", Map.of("type", "WEBHOOK", "url", base + "/off")), 200));
            // 不传 notifyRecovered：默认开
            long pOn = createdId(call(HttpMethod.POST, "/api/v1/notify/policies", admin, Map.of("name", "恢复开" + s,
                    "alarmTypes", List.of("OVER_LIMIT"), "orgIds", List.of(org), "channelIds", List.of(chOn),
                    "throttleMinutes", 0), 200));
            long pOff = createdId(call(HttpMethod.POST, "/api/v1/notify/policies", admin, Map.of("name", "恢复关" + s,
                    "alarmTypes", List.of("OVER_LIMIT"), "orgIds", List.of(org), "channelIds", List.of(chOff),
                    "throttleMinutes", 0, "notifyRecovered", false), 200));
            JsonNode policies = call(HttpMethod.GET, "/api/v1/notify/policies", admin, null, 200).get("data");
            assertThat(policies.toString()).contains("恢复开" + s).contains("恢复关" + s);
            for (JsonNode p : policies.has("items") ? policies.get("items") : policies) {
                if (p.get("id").asString().equals(String.valueOf(pOn))) {
                    assertThat(p.get("notifyRecovered").asBoolean()).isTrue();
                } else if (p.get("id").asString().equals(String.valueOf(pOff))) {
                    assertThat(p.get("notifyRecovered").asBoolean()).isFalse();
                }
            }

            long rule = createdId(call(HttpMethod.POST, "/api/v1/alarm-rules", admin, Map.of("name", "恢复" + s,
                    "type", "OVER_LIMIT", "scope", "SITE", "scopeIds", List.of(site), "params",
                    Map.of("consecutive", 1), "level", 2), 200));
            // 内置的全局超标规则也会对同一台报一条，下面只看这条规则的报警
            rtd(ref, "150");
            await().atMost(Duration.ofSeconds(15)).until(() -> jdbc.queryForList("select id from eh_alarm where "
                    + "rule_id = ? and dau_id = ?", Long.class, rule, dau).size() == 1);
            long id = jdbc.queryForObject("select id from eh_alarm where rule_id = ? and dau_id = ?", Long.class, rule,
                    dau);
            await().atMost(Duration.ofSeconds(15)).until(() -> titles(id, pOn).size() == 1
                    && titles(id, pOff).size() == 1);
            rtd(ref, "50");
            await().atMost(Duration.ofSeconds(15)).until(() -> titles(id, pOn).size() == 2);
            assertThat(titles(id, pOn)).anyMatch(t -> t.contains(siteName) && t.contains("已恢复"));
            assertThat(on).anyMatch(b -> b.contains("已恢复"));
            assertThat(off).noneMatch(b -> b.contains("已恢复"));
            assertThat(jdbc.queryForObject("select recovered_at from eh_alarm where id = ?", Object.class, id))
                    .isNotNull();

            // 确认报警：不是恢复，不再发
            call(HttpMethod.POST, "/api/v1/alarms/" + id + "/ack", admin, Map.of(), 200);
            Thread.sleep(1500);
            assertThat(titles(id, pOn)).hasSize(2);
            assertThat(titles(id, pOff)).hasSize(1);
            // 修改策略时不传 notifyRecovered：保持原样
            call(HttpMethod.PUT, "/api/v1/notify/policies/" + pOff, admin, Map.of("name", "恢复关" + s,
                    "alarmTypes", List.of("OVER_LIMIT"), "orgIds", List.of(org), "channelIds", List.of(chOff),
                    "throttleMinutes", 0), 200);
            assertThat(jdbc.queryForObject("select notify_recovered from eh_notify_policy where id = ?", Boolean.class,
                    pOff)).isFalse();
        } finally {
            server.stop(0);
        }
    }

    private List<String> titles(long alarmId, long policyId) {
        return jdbc.queryForList("select title from eh_notify_record where alarm_id = ? and policy_id = ? "
                + "and status = 'SUCCESS'", String.class, alarmId, policyId);
    }

    private void rtd(DeviceRef ref, String value) {
        bus.publish(new HubEvent.RtdReported(ref, "2017", Instant.now(), false,
                Map.of("w01018", Map.of("Rtd", value, "Flag", "N")), Instant.now()));
    }
}
