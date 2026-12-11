package io.github.xiaowuiot.env.platform.alarm;

import com.sun.net.httpserver.HttpServer;
import io.github.xiaowuiot.env.TestApplication;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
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
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 报警引擎：每种规则的触发和恢复、去重累计、不进判断的数据（补传、补采、停运类标记）、
 * 规则保存即生效、确认 / 关闭、报警 → 通知记录。
 */
class AlarmEngineTest extends IntegrationTestSupport {

    @Autowired
    EventBus bus;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AlarmEngine engine;
    @Autowired
    TestApplication.FakeLinks links;

    /** 测试里建的站点和数采仪。 */
    record Device(long orgId, long siteId, long dauId, String mn, String siteName) {
        DeviceRef ref() {
            return new DeviceRef(mn, dauId, siteId, siteName, orgId);
        }
    }

    Device device(String admin, Long orgId, List<Map<String, Object>> factors) throws Exception {
        String s = suffix();
        long org = orgId != null ? orgId : createdId(call(HttpMethod.POST, "/api/v1/orgs", admin,
                Map.of("name", "报" + s, "parentId", 1), 200));
        String name = "报警站" + s;
        long site = createdId(call(HttpMethod.POST, "/api/v1/sites", admin, Map.of("orgId", org, "name", name,
                "siteType", "WASTEWATER"), 200));
        call(HttpMethod.PUT, "/api/v1/sites/" + site + "/factors", admin, factors, 200);
        String mn = ("AL" + s + "000000000000000000000000").substring(0, 24);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn,
                "protocolVersion", "2017"), 200));
        engine.invalidateLimits();
        return new Device(org, site, dau, mn, name);
    }

    long rule(String admin, String type, String scope, List<Long> ids, Map<String, Object> params, int level)
            throws Exception {
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("name", type + suffix());
        form.put("type", type);
        form.put("scope", scope);
        form.put("scopeIds", ids);
        form.put("params", params);
        form.put("level", level);
        return createdId(call(HttpMethod.POST, "/api/v1/alarm-rules", admin, form, 200));
    }

    void rtd(Device d, String factor, String value, String flag, boolean refill) {
        bus.publish(new HubEvent.RtdReported(d.ref(), "2017", Instant.now(), refill,
                Map.of(factor, Map.of("Rtd", value, "Flag", flag)), Instant.now()));
    }

    void rtd(Device d, String factor, String value) {
        rtd(d, factor, value, "N", false);
    }

    List<Map<String, Object>> alarms(long ruleId, long dauId) {
        return jdbc.queryForList("select * from eh_alarm where rule_id = ? and dau_id = ? order by first_at, id",
                ruleId, dauId);
    }

    Map<String, Object> awaitAlarm(long ruleId, long dauId, java.util.function.Predicate<Map<String, Object>> p) {
        return awaitAlarm(ruleId, dauId, p, false);
    }

    /** @param checkMissing 每次检查前跑一遍缺数检查（定时检查也在后台跑，不拨共用的时钟） */
    Map<String, Object> awaitAlarm(long ruleId, long dauId, java.util.function.Predicate<Map<String, Object>> p,
                                   boolean checkMissing) {
        List<Map<String, Object>> found = new ArrayList<>();
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            if (checkMissing) {
                engine.checkMissingOnNextTick();
                engine.tick();
            }
            found.clear();
            alarms(ruleId, dauId).stream().filter(p).forEach(found::add);
            return !found.isEmpty();
        });
        return found.getLast();
    }

    @Test
    void overLimitDedupRecoverHandleAndNotify() throws Exception {
        String admin = admin();
        Device d = device(admin, null, List.of(Map.of("factorCode", "w01018", "upperLimit", 100)));
        // 通知：Webhook 收到报警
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
                    "钩子" + suffix(), "config", Map.of("type", "WEBHOOK", "url", "http://127.0.0.1:"
                            + server.getAddress().getPort() + "/hook")), 200));
            call(HttpMethod.POST, "/api/v1/notify/policies", admin, Map.of("name", "超标通知" + suffix(),
                    "alarmTypes", List.of("OVER_LIMIT"), "orgIds", List.of(d.orgId()), "channelIds", List.of(channel),
                    "throttleMinutes", 0, "notifyClosed", true), 200);

            // 规则保存即生效：连续 2 次超限才报
            long rule = rule(admin, "OVER_LIMIT", "SITE", List.of(d.siteId()), Map.of("consecutive", 2), 3);
            rtd(d, "w01018", "150");
            rtd(d, "w01018", "160.5");
            Map<String, Object> a = awaitAlarm(rule, d.dauId(), r -> true);
            assertThat(a.get("status")).isEqualTo("OPEN");
            assertThat(a.get("alarm_value")).isEqualTo("160.5");
            assertThat(a.get("limit_value")).isEqualTo("100");
            assertThat(a.get("alarm_level")).isEqualTo(3);
            assertThat(a.get("factor_code")).isEqualTo("w01018");
            long id = ((Number) a.get("id")).longValue();

            // 补传、停运标记的数据不判断；再超一次累计到同一条，回到限值内算恢复（不自动关）
            rtd(d, "w01018", "999", "N", true);
            rtd(d, "w01018", "999", "F", false);
            rtd(d, "w01018", "170");
            rtd(d, "w01018", "50");
            a = awaitAlarm(rule, d.dauId(), r -> r.get("recovered_at") != null);
            assertThat(a.get("hits")).isEqualTo(2);
            assertThat(a.get("alarm_value")).isEqualTo("170");
            assertThat(a.get("status")).isEqualTo("OPEN");
            // 恢复后再触发：还是这一条，恢复时间清掉
            rtd(d, "w01018", "180");
            rtd(d, "w01018", "190");
            a = awaitAlarm(rule, d.dauId(), r -> r.get("recovered_at") == null && ((Number) r.get("hits")).intValue()
                    == 3);
            assertThat(alarms(rule, d.dauId())).hasSize(1);

            // 接口：详情、确认、关闭
            JsonNode view = call(HttpMethod.GET, "/api/v1/alarms/" + id, admin, null, 200).get("data");
            assertThat(view.get("type").asString()).isEqualTo("OVER_LIMIT");
            assertThat(view.get("typeName").asString()).isEqualTo("超标");
            assertThat(view.get("ruleId").asString()).isEqualTo(String.valueOf(rule));
            assertThat(view.get("siteName").asString()).isEqualTo(d.siteName());
            assertThat(view.get("mn").asString()).isEqualTo(d.mn());
            assertThat(view.get("factorName").asString()).isNotBlank();
            assertThat(view.get("count").asInt()).isEqualTo(3);
            assertThat(view.get("limitValue").asString()).isEqualTo("100");
            call(HttpMethod.POST, "/api/v1/alarms/" + id + "/ack", admin, Map.of("remark", "已通知运维"), 200);
            call(HttpMethod.POST, "/api/v1/alarms/" + id + "/ack", admin, Map.of(), 409);
            view = call(HttpMethod.GET, "/api/v1/alarms/" + id, admin, null, 200).get("data");
            assertThat(view.get("status").asString()).isEqualTo("ACKED");
            assertThat(view.get("ackBy").asString()).isEqualTo("admin");
            assertThat(view.get("remark").asString()).isEqualTo("已通知运维");
            // 已确认的继续累计
            rtd(d, "w01018", "200");
            rtd(d, "w01018", "60");
            awaitAlarm(rule, d.dauId(), r -> ((Number) r.get("hits")).intValue() == 4 && r.get("recovered_at") != null);
            call(HttpMethod.POST, "/api/v1/alarms/" + id + "/close", admin, Map.of("remark", "设备已检修"), 200);
            call(HttpMethod.POST, "/api/v1/alarms/" + id + "/close", admin, null, 409);
            view = call(HttpMethod.GET, "/api/v1/alarms/" + id, admin, null, 200).get("data");
            assertThat(view.get("status").asString()).isEqualTo("CLOSED");
            assertThat(view.get("closeRemark").asString()).isEqualTo("设备已检修");
            assertThat(view.get("ackRemark").asString()).isEqualTo("已通知运维");
            // 关闭后同一对象再触发：新的一条
            rtd(d, "w01018", "300");
            rtd(d, "w01018", "310");
            await().atMost(Duration.ofSeconds(10)).until(() -> alarms(rule, d.dauId()).size() == 2);

            // 列表按条件筛选
            JsonNode page = call(HttpMethod.GET, "/api/v1/alarms?siteId=" + d.siteId() + "&type=OVER_LIMIT&status=CLOSED",
                    admin, null, 200).get("data");
            assertThat(page.get("total").asInt()).isEqualTo(1);
            assertThat(page.at("/items/0/id").asString()).isEqualTo(String.valueOf(id));

            // 通知：产生和关闭都发了，记进发送记录
            await().atMost(Duration.ofSeconds(15)).until(() -> received.stream().anyMatch(b -> b.contains(d.siteName())));
            await().atMost(Duration.ofSeconds(15)).until(() -> jdbc.queryForObject("select count(*) from "
                    + "eh_notify_record where alarm_id = ? and status = 'SUCCESS'", Long.class, id) >= 2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void statDataSkippedWhenFetchedOrRefilled() throws Exception {
        String admin = admin();
        Device d = device(admin, null, List.of(Map.of("factorCode", "w01018", "upperLimit", 100)));
        long rule = rule(admin, "OVER_LIMIT", "DAU", List.of(d.dauId()), Map.of("period", "HOUR"), 2);
        Instant hour = Instant.now().truncatedTo(ChronoUnit.HOURS);
        Map<String, Map<String, String>> high = Map.of("w01018", Map.of("Avg", "500", "Flag", "N"));
        // 补采回来的（fetched / 带命令）、补传的只入库不报
        bus.publish(new HubEvent.StatReported(d.ref(), "2017", "2061", HubEvent.Period.HOUR, hour, false, true, null,
                high, Instant.now()));
        bus.publish(new HubEvent.StatReported(d.ref(), "2017", "2061", HubEvent.Period.HOUR, hour, false, false, 1L,
                high, Instant.now()));
        bus.publish(new HubEvent.StatReported(d.ref(), "2017", "2061", HubEvent.Period.HOUR, hour, true, false, null,
                high, Instant.now()));
        // 分钟数据不归这条规则
        bus.publish(new HubEvent.StatReported(d.ref(), "2017", "2051", HubEvent.Period.MINUTE, hour, false, false,
                null, high, Instant.now()));
        // 主动上传的小时数据报
        bus.publish(new HubEvent.StatReported(d.ref(), "2017", "2061", HubEvent.Period.HOUR, hour, false, false, null,
                high, Instant.now()));
        Map<String, Object> a = awaitAlarm(rule, d.dauId(), r -> true);
        assertThat(a.get("hits")).isEqualTo(1);
        assertThat(a.get("alarm_value")).isEqualTo("500");
        Thread.sleep(300);
        assertThat(alarms(rule, d.dauId())).hasSize(1);
    }

    @Test
    void flagConstantAndJump() throws Exception {
        String admin = admin();
        Device d = device(admin, null, List.of(Map.of("factorCode", "w21003"), Map.of("factorCode", "w01018")));
        List<Long> site = List.of(d.siteId());
        long flag = rule(admin, "FLAG_ABNORMAL", "SITE", site, Map.of("count", 2), 1);
        long constant = rule(admin, "CONSTANT", "SITE", site, Map.of("count", 3), 1);
        long jump = rule(admin, "JUMP", "SITE", site, Map.of("percent", 50, "autoClose", true), 1);

        rtd(d, "w21003", "10", "T", false);
        rtd(d, "w21003", "10", "M", false);
        rtd(d, "w21003", "10", "T", false);
        Map<String, Object> f = awaitAlarm(flag, d.dauId(), r -> true);
        assertThat(f.get("alarm_value")).isEqualTo("T");
        rtd(d, "w21003", "10");
        awaitAlarm(constant, d.dauId(), r -> true);
        awaitAlarm(flag, d.dauId(), r -> r.get("recovered_at") != null);
        rtd(d, "w21003", "30");
        Map<String, Object> j = awaitAlarm(jump, d.dauId(), r -> true);
        assertThat(j.get("limit_value")).isEqualTo("50%");
        awaitAlarm(constant, d.dauId(), r -> r.get("recovered_at") != null);
        rtd(d, "w21003", "31");
        // 突变规则打开了恢复即关闭
        Map<String, Object> closed = awaitAlarm(jump, d.dauId(), r -> "CLOSED".equals(r.get("status")));
        assertThat(closed.get("close_by")).isEqualTo("system");
        assertThat(closed.get("recovered_at")).isNotNull();
    }

    @Test
    void offlineByConnectionAndByData() throws Exception {
        String admin = admin();
        Device d = device(admin, null, List.of(Map.of("factorCode", "w01018")));
        long byConnection = rule(admin, "OFFLINE", "DAU", List.of(d.dauId()), Map.of("minutes", 10), 2);
        long byData = rule(admin, "OFFLINE", "DAU", List.of(d.dauId()), Map.of("minutes", 15, "basis", "DATA"), 2);
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        jdbc.update("insert into eh_device_state (dau_id, online, last_seen, last_rtd_at, connection_count, encrypted, "
                + "key_expiring, updated_at) values (?, false, ?, ?, 0, false, false, ?)", d.dauId(),
                now.minusMinutes(20), now.minusMinutes(25), now);
        engine.tick();
        Map<String, Object> off = awaitAlarm(byConnection, d.dauId(), r -> true);
        assertThat(Integer.parseInt((String) off.get("alarm_value"))).isBetween(19, 21);
        assertThat(off.get("limit_value")).isEqualTo("10");
        awaitAlarm(byData, d.dauId(), r -> true);

        // 重新上线：按连接判断的立即恢复；收到数据：按数据判断的恢复（设备状态先跟上，免得定时检查又报出来）
        jdbc.update("update eh_device_state set online = true, last_seen = ? where dau_id = ?", now, d.dauId());
        bus.publish(new HubEvent.SessionOnline(d.ref(), new io.github.xiaowuiot.env.core.device.DeviceSession("c1",
                d.mn(), "2017", false, "n1", "127.0.0.1:5000", Instant.now(), Instant.now()), Instant.now()));
        awaitAlarm(byConnection, d.dauId(), r -> r.get("recovered_at") != null);
        assertThat(alarms(byData, d.dauId()).getFirst().get("recovered_at")).isNull();
        jdbc.update("update eh_device_state set last_rtd_at = ? where dau_id = ?", now, d.dauId());
        rtd(d, "w01018", "1");
        awaitAlarm(byData, d.dauId(), r -> r.get("recovered_at") != null);
        // 定时检查看到在线、有数据也不会再报
        engine.tick();
        assertThat(alarms(byConnection, d.dauId())).hasSize(1).allSatisfy(r -> assertThat(r.get("recovered_at"))
                .isNotNull());
    }

    @Test
    void keyExpiringBuiltinRule() throws Exception {
        String admin = admin();
        Device d = device(admin, null, List.of(Map.of("factorCode", "w01018")));
        long builtin = 120003L;
        bus.publish(new HubEvent.KeyEvent(d.ref(), HubEvent.KeyAction.EXPIRING, null,
                clock.instant().plus(Duration.ofDays(3)), Instant.now()));
        Map<String, Object> a = awaitAlarm(builtin, d.dauId(), r -> true);
        assertThat(a.get("alarm_type")).isEqualTo("KEY_EXPIRING");
        assertThat(a.get("limit_value")).isEqualTo("7");
        // 换钥后恢复，内置规则恢复即关闭
        bus.publish(new HubEvent.KeyEvent(d.ref(), HubEvent.KeyAction.ROTATED, null,
                clock.instant().plus(Duration.ofDays(90)), Instant.now()));
        Map<String, Object> closed = awaitAlarm(builtin, d.dauId(), r -> "CLOSED".equals(r.get("status")));
        assertThat(closed.get("recovered_at")).isNotNull();
        // 未登记设备的事件（没通过密码校验的连接上的）不报
        bus.publish(new HubEvent.KeyEvent(DeviceRef.unregistered(d.mn()), HubEvent.KeyAction.EXPIRING, null,
                clock.instant().plus(Duration.ofDays(1)), Instant.now()));
        Thread.sleep(300);
        assertThat(alarms(builtin, d.dauId())).hasSize(1);
    }

    @Test
    void forwardDownFromLinkProviders() throws Exception {
        long builtin = 120004L;
        String id = "t" + suffix();
        try {
            links.set(List.of(new LinkStatus("forward", id, "上级平台" + id, LinkStatus.State.DOWN, "连接被拒绝",
                    clock.instant().minus(Duration.ofMinutes(5)))));
            engine.tick();
            Thread.sleep(200);
            assertThat(forwardAlarms(builtin, id)).isEmpty();
            // 推送等其他分类的链路不算
            links.set(List.of(new LinkStatus("forward", id, "上级平台" + id, LinkStatus.State.DOWN, "连接被拒绝",
                    clock.instant().minus(Duration.ofMinutes(15))), new LinkStatus("push", id, "推送",
                    LinkStatus.State.DOWN, null, clock.instant().minus(Duration.ofHours(1)))));
            engine.tick();
            await().atMost(Duration.ofSeconds(10)).until(() -> forwardAlarms(builtin, id).size() == 1);
            Map<String, Object> a = forwardAlarms(builtin, id).getFirst();
            assertThat(a.get("target_name")).isEqualTo("上级平台" + id);
            assertThat(a.get("detail")).isEqualTo("连接被拒绝");
            assertThat(a.get("dau_id")).isNull();
            assertThat(a.get("org_id")).isEqualTo(1L);
            links.set(List.of(new LinkStatus("forward", id, "上级平台" + id, LinkStatus.State.UP, null,
                    clock.instant())));
            engine.tick();
            await().atMost(Duration.ofSeconds(10)).until(() -> forwardAlarms(builtin, id).getFirst()
                    .get("recovered_at") != null);
            // 管理员能在列表里看到（不属于站点）
            JsonNode page = call(HttpMethod.GET, "/api/v1/alarms?type=FORWARD_DOWN&size=100", admin(), null, 200)
                    .get("data");
            assertThat(page.toString()).contains("上级平台" + id);
        } finally {
            links.set(List.of());
        }
    }

    private List<Map<String, Object>> forwardAlarms(long rule, String linkId) {
        return jdbc.queryForList("select * from eh_alarm where rule_id = ? and alarm_key = ?", rule,
                rule + "|link:forward:" + linkId);
    }

    @Test
    void missingFromValidity() throws Exception {
        String admin = admin();
        Device d = device(admin, null, List.of(Map.of("factorCode", "w01018")));
        long rule = rule(admin, "MISSING", "SITE", List.of(d.siteId()), Map.of("hours", 2, "windowHours", 24), 1);
        Instant hour = clock.instant().truncatedTo(ChronoUnit.HOURS);
        for (int i = 1; i <= 3; i++) {
            jdbc.update("insert into eh_validity_hour (dau_id, factor_code, hour_at, site_id, status, reason, calc_at) "
                    + "values (?, 'w01018', ?, ?, 'MISSING', 'MISSING', ?)", d.dauId(),
                    LocalDateTime.ofInstant(hour.minus(Duration.ofHours(i)), ZoneOffset.UTC), d.siteId(),
                    LocalDateTime.now());
        }
        Map<String, Object> a = awaitAlarm(rule, d.dauId(), r -> true, true);
        // 后台的定时检查可能在插到第 2 个小时时先报了（之后的累计按节流写库）
        assertThat(a.get("alarm_value")).isIn("2", "3");
        assertThat(a.get("limit_value")).isEqualTo("2");
        assertThat(a.get("factor_code")).isEqualTo("w01018");
        // 补采补上了两个小时：只剩 1 个缺数，恢复
        jdbc.update("update eh_validity_hour set status = 'VALID' where dau_id = ? and hour_at < ?", d.dauId(),
                LocalDateTime.ofInstant(hour.minus(Duration.ofHours(1)), ZoneOffset.UTC));
        awaitAlarm(rule, d.dauId(), r -> r.get("recovered_at") != null, true);
    }
}
