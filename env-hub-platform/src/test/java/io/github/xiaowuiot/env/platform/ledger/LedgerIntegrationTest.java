package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 台账接口：站点、数采仪（密码和密钥只写不读）、密钥、站点因子、监测设备、因子字典、未登记设备、数据权限。
 * 平台单独测试时没有接入层：换钥返回 503。
 */
class LedgerIntegrationTest extends IntegrationTestSupport {

    static final String KEY = "1234567890abcdef";
    static final String KEY2 = "abcdefghijklmnop";

    @Autowired
    JdbcTemplate jdbc;

    String admin;
    String s;

    @BeforeEach
    void setUp() throws Exception {
        admin = admin();
        s = suffix();
    }

    private long site(String token, long orgId, String name) throws Exception {
        return createdId(call(HttpMethod.POST, "/api/v1/sites", token, Map.of("orgId", orgId, "name", name,
                "siteType", "wastegas", "phone", "13800138000", "st", "31"), 200));
    }

    private String mn(String tail) {
        String base = "EH" + s + tail;
        return (base + "000000000000000000000000").substring(0, 24);
    }

    @Test
    void siteCrudAndFactors() throws Exception {
        long id = site(admin, 1, "站点" + s);
        JsonNode list = call(HttpMethod.GET, "/api/v1/sites?keyword=" + s, admin, null, 200);
        JsonNode row = list.at("/data/items/0");
        assertThat(row.get("siteType").asString()).isEqualTo("WASTEGAS");
        assertThat(row.get("phoneMasked").asString()).isEqualTo("138****8000");
        assertThat(row.get("phone").isNull()).isTrue();
        assertThat(row.get("orgName").asString()).isNotBlank();
        assertThat(row.get("dauCount").asLong()).isZero();
        assertThat(call(HttpMethod.GET, "/api/v1/sites/" + id, admin, null, 200).at("/data/phone").asString())
                .isEqualTo("13800138000");

        // 编辑时电话不传（null）表示不改
        Map<String, Object> form = new HashMap<>(Map.of("orgId", 1, "name", "改名" + s, "siteType", "WASTEGAS"));
        call(HttpMethod.PUT, "/api/v1/sites/" + id, admin, form, 200);
        JsonNode detail = call(HttpMethod.GET, "/api/v1/sites/" + id, admin, null, 200).get("data");
        assertThat(detail.get("name").asString()).isEqualTo("改名" + s);
        assertThat(detail.get("phone").asString()).isEqualTo("13800138000");
        form.put("siteType", "BAD");
        call(HttpMethod.PUT, "/api/v1/sites/" + id, admin, form, 400);

        // 站点因子：整体替换，带因子名称
        call(HttpMethod.PUT, "/api/v1/sites/" + id + "/factors", admin, List.of(
                Map.of("factorCode", "a21026", "upperLimit", 35, "lowerLimit", 0, "limitType", "ZS",
                        "consecutiveN", 3, "emission", true),
                Map.of("factorCode", "a19001", "decimals", 1)), 200);
        JsonNode factors = call(HttpMethod.GET, "/api/v1/sites/" + id + "/factors", admin, null, 200).get("data");
        assertThat(factors).hasSize(2);
        assertThat(factors.toString()).contains("\"limitType\":\"ZS\"").contains("\"consecutiveN\":3")
                .contains("factorName");
        call(HttpMethod.PUT, "/api/v1/sites/" + id + "/factors", admin, List.of(
                Map.of("factorCode", "a21026", "upperLimit", 1, "lowerLimit", 5)), 400);
        // 限值超出库里 DECIMAL(18,6) 的范围、一次给太多因子：400，不是写库出错
        call(HttpMethod.PUT, "/api/v1/sites/" + id + "/factors", admin, List.of(
                Map.of("factorCode", "a21026", "upperLimit", new java.math.BigDecimal("1E+20"))), 400);
        List<Map<String, Object>> many = new java.util.ArrayList<>();
        for (int i = 0; i <= SiteService.MAX_SITE_FACTORS; i++) {
            many.add(Map.of("factorCode", "x" + i));
        }
        call(HttpMethod.PUT, "/api/v1/sites/" + id + "/factors", admin, many, 400);
        assertThat(call(HttpMethod.GET, "/api/v1/sites/" + id + "/factors", admin, null, 200).get("data")).hasSize(2);

        // 有数采仪时不能删
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", id, "mn", mn("S"),
                "protocolVersion", "2017"), 200));
        call(HttpMethod.DELETE, "/api/v1/sites/" + id, admin, null, 409);
        assertThat(call(HttpMethod.GET, "/api/v1/sites?keyword=" + s, admin, null, 200).at("/data/items/0/dauCount")
                .asLong()).isEqualTo(1);
        call(HttpMethod.DELETE, "/api/v1/daus/" + dau, admin, null, 200);
        call(HttpMethod.DELETE, "/api/v1/sites/" + id, admin, null, 200);
        call(HttpMethod.GET, "/api/v1/sites/" + id, admin, null, 404);
    }

    @Test
    void dauSecretsAreWriteOnlyAndKeysManaged() throws Exception {
        long siteId = site(admin, 1, "数采仪站点" + s);
        String mn = mn("K");
        // 必须加密却没有初始密钥：拒绝
        call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn, "encryptMode", "REQUIRED"),
                400);
        long id = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn,
                "protocolVersion", "2025", "password", "secret-pw", "initialKey", KEY), 200));
        call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("mn", mn), 409);

        JsonNode dau = call(HttpMethod.GET, "/api/v1/daus/" + id, admin, null, 200).get("data");
        assertThat(dau.toString()).doesNotContain(KEY).doesNotContain("secret-pw");
        assertThat(dau.get("encryptMode").asString()).isEqualTo("REQUIRED");
        assertThat(dau.get("hasPassword").asBoolean()).isTrue();
        assertThat(dau.get("keyFingerprint").asString()).isEqualTo(MasterKeyCipher.fingerprint(KEY));
        assertThat(dau.get("keyDaysLeft").asLong()).isBetween(89L, 90L);
        assertThat(dau.get("keyExpiring").asBoolean()).isFalse();
        assertThat(dau.get("siteName").asString()).isEqualTo("数采仪站点" + s);
        // 库里只有密文
        assertThat(jdbc.queryForObject("select password_enc from eh_dau where id = ?", String.class, id))
                .startsWith("enc:v2:").doesNotContain("secret-pw");
        assertThat(jdbc.queryForList("select key_enc from eh_dau_key where dau_id = ?", String.class, id))
                .hasSize(2).allSatisfy(k -> assertThat(k).startsWith("enc:v2:").doesNotContain(KEY));

        // 编辑时密码为 null 表示不改
        Map<String, Object> form = new HashMap<>(Map.of("siteId", siteId, "mn", mn, "protocolVersion", "2025",
                "encryptMode", "REQUIRED", "commType", "4G"));
        call(HttpMethod.PUT, "/api/v1/daus/" + id, admin, form, 200);
        assertThat(call(HttpMethod.GET, "/api/v1/daus/" + id, admin, null, 200).at("/data/hasPassword").asBoolean())
                .isTrue();

        // 初始密钥：当前密钥从没换过，跟着换
        JsonNode keys = call(HttpMethod.GET, "/api/v1/daus/" + id + "/keys", admin, null, 200).get("data");
        assertThat(keys).hasSize(2);
        assertThat(keys.get(0).get("kind").asString()).isEqualTo("INITIAL");
        call(HttpMethod.PUT, "/api/v1/daus/" + id + "/keys/initial", admin, Map.of("key", "short"), 400);
        call(HttpMethod.PUT, "/api/v1/daus/" + id + "/keys/initial", admin, Map.of("key", KEY2), 200);
        keys = call(HttpMethod.GET, "/api/v1/daus/" + id + "/keys", admin, null, 200).get("data");
        assertThat(keys.toString()).doesNotContain(KEY2).contains(MasterKeyCipher.fingerprint(KEY2))
                .doesNotContain(MasterKeyCipher.fingerprint(KEY));

        // 重置为初始密钥：不下发命令，commandId 为空
        JsonNode reset = call(HttpMethod.POST, "/api/v1/daus/" + id + "/keys/reset", admin, null, 200);
        assertThat(reset.at("/data/commandId").isNull()).isTrue();
        // 没有接入层：换钥不可用
        call(HttpMethod.POST, "/api/v1/daus/" + id + "/keys/rotate", admin, null, 503);

        // 状态、报文监视：没有记录时也能查
        JsonNode state = call(HttpMethod.GET, "/api/v1/daus/" + id + "/state", admin, null, 200).get("data");
        assertThat(state.get("online").asBoolean()).isFalse();
        assertThat(state.get("keyExpiring").asBoolean()).isFalse();
        assertThat(call(HttpMethod.GET, "/api/v1/daus/" + id + "/frames", admin, null, 200).get("data")).isEmpty();
        assertThat(call(HttpMethod.GET, "/api/v1/commands?dauId=" + id, admin, null, 200).at("/data/total").asLong())
                .isZero();

        // 停用、启用；按状态、版本过滤
        call(HttpMethod.POST, "/api/v1/daus/" + id + "/disable", admin, null, 200);
        assertThat(call(HttpMethod.GET, "/api/v1/daus?status=DISABLED&keyword=" + mn, admin, null, 200)
                .at("/data/total").asLong()).isEqualTo(1);
        call(HttpMethod.POST, "/api/v1/daus/" + id + "/enable", admin, null, 200);
        assertThat(call(HttpMethod.GET, "/api/v1/daus?version=2025&keyword=" + mn, admin, null, 200)
                .at("/data/total").asLong()).isEqualTo(1);
        assertThat(call(HttpMethod.GET, "/api/v1/daus?online=true&keyword=" + mn, admin, null, 200)
                .at("/data/total").asLong()).isZero();
    }

    @Test
    void instrumentsAndFactors() throws Exception {
        long siteId = site(admin, 1, "仪表站点" + s);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteId, "mn", mn("I")),
                200));
        String sn = "6970000000001" + "ABCDE" + s;
        // 表 6 结构：13 位数字 + 11 位产品序列号
        call(HttpMethod.POST, "/api/v1/instruments", admin, Map.of("dauId", dau, "sn", "ABC"), 400);
        call(HttpMethod.POST, "/api/v1/instruments", admin, Map.of("dauId", dau, "sn", "6970000000001" + "ABCDE" + s,
                "rangeUpper", new java.math.BigDecimal("1E+20")), 400);
        long id = createdId(call(HttpMethod.POST, "/api/v1/instruments", admin, Map.of("dauId", dau, "sn", sn,
                "factorCode", "a21026", "vendor", "厂家", "rangeUpper", 100, "rangeLower", 0), 200));
        call(HttpMethod.POST, "/api/v1/instruments", admin, Map.of("dauId", dau, "sn", sn), 409);
        JsonNode row = call(HttpMethod.GET, "/api/v1/instruments?dauId=" + dau, admin, null, 200).at("/data/items/0");
        assertThat(row.get("mn").asString()).isEqualTo(mn("I"));
        assertThat(row.get("siteName").asString()).isEqualTo("仪表站点" + s);
        assertThat(row.get("factorName").asString()).isNotBlank();
        assertThat(call(HttpMethod.GET, "/api/v1/instruments?siteId=" + siteId, admin, null, 200).at("/data/total")
                .asLong()).isEqualTo(1);
        // 下面还有监测设备的数采仪不能删
        call(HttpMethod.DELETE, "/api/v1/daus/" + dau, admin, null, 409);
        call(HttpMethod.DELETE, "/api/v1/instruments/" + id, admin, null, 200);

        // 因子字典：两版附录 B 启动时导入，内置只读；一次最多取 2000 条
        JsonNode v2017 = call(HttpMethod.GET, "/api/v1/factors?version=2017&size=2000", admin, null, 200).get("data");
        assertThat(v2017.get("total").asLong()).isGreaterThan(300);
        assertThat(v2017.get("items").size()).isEqualTo(v2017.get("total").asInt());
        JsonNode w = call(HttpMethod.GET, "/api/v1/factors?version=2025&keyword=w01018", admin, null, 200)
                .at("/data/items/0");
        assertThat(w.get("builtin").asBoolean()).isTrue();
        assertThat(w.get("category").asString()).isEqualTo("WATER");
        assertThat(w.get("version").asString()).isEqualTo("2025");
        call(HttpMethod.PUT, "/api/v1/factors/w01018", admin, Map.of("code", "w01018", "nameZh", "改",
                "version", "2025"), 409);
        String code = "x" + s;
        call(HttpMethod.POST, "/api/v1/factors", admin, Map.of("code", code, "nameZh", "自定义", "category",
                "WASTE_GAS_PROCESS", "version", "2025"), 200);
        call(HttpMethod.POST, "/api/v1/factors", admin, Map.of("code", code, "nameZh", "重复", "version", "2025"), 409);
        call(HttpMethod.POST, "/api/v1/factors", admin, Map.of("code", "y" + s, "nameZh", "错分类",
                "category", "BAD"), 400);
        call(HttpMethod.PUT, "/api/v1/factors/" + code, admin, Map.of("code", code, "nameZh", "改名", "version",
                "2025", "enabled", false), 200);
        JsonNode custom = call(HttpMethod.GET, "/api/v1/factors?keyword=" + code, admin, null, 200).at("/data/items/0");
        assertThat(custom.get("nameZh").asString()).isEqualTo("改名");
        assertThat(custom.get("enabled").asBoolean()).isFalse();
        assertThat(custom.get("builtin").asBoolean()).isFalse();
    }

    @Test
    void unknownDeviceRegister() throws Exception {
        String mn = mn("U");
        long pendingId = Ids.next();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into eh_pending_device (id, kind, mn, remote_addr, policy, first_seen, last_seen, "
                        + "frame_count, last_frame, status, created_at, updated_at, version) "
                        + "values (?, 'UNKNOWN', ?, '1.2.3.4:5', 'PENDING', ?, ?, 3, '##0001x', 'NEW', ?, ?, 0)",
                pendingId, mn, now, now, now, now);
        assertThat(call(HttpMethod.GET, "/api/v1/pending-devices", admin, null, 200).toString()).contains(mn)
                .contains("1.2.3.4:5");
        long siteId = site(admin, 1, "未登记站点" + s);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/pending-devices/" + pendingId + "/register", admin,
                Map.of("siteId", siteId, "password", "pw", "encryptMode", "OPTIONAL", "protocolVersion", "2025"), 200));
        JsonNode d = call(HttpMethod.GET, "/api/v1/daus/" + dau, admin, null, 200).get("data");
        assertThat(d.get("mn").asString()).isEqualTo(mn);
        assertThat(d.get("encryptMode").asString()).isEqualTo("OPTIONAL");
        assertThat(call(HttpMethod.GET, "/api/v1/pending-devices", admin, null, 200).toString()).doesNotContain(mn);
        call(HttpMethod.POST, "/api/v1/pending-devices/" + pendingId + "/register", admin, Map.of(), 409);
        assertThat(call(HttpMethod.GET, "/api/v1/activations", admin, null, 200).get("data").isArray()).isTrue();
    }

    /**
     * 临时抓包：建任务；抓到的报文（接入节点写）新的在前，带 decryptFailed
     */
    @Test
    void rawCaptureFramesNewestFirst() throws Exception {
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("mn", mn("R")), 200));
        long capture = createdId(call(HttpMethod.POST, "/api/v1/raw-captures", admin, Map.of("dauId", dau,
                "minutes", 5, "maxFrames", 10), 200));
        LocalDateTime t = LocalDateTime.now();
        jdbc.update("insert into eh_raw_frame (id, capture_id, direction, frame, cn, crc_ok, decrypted, decrypt_failed, "
                + "received_at) values (?, ?, 'UP', 'first', '2011', true, true, false, ?)", Ids.next(), capture, t);
        jdbc.update("insert into eh_raw_frame (id, capture_id, direction, frame, cn, crc_ok, decrypted, decrypt_failed, "
                + "received_at) values (?, ?, 'UP', 'second', '2011', false, false, true, ?)", Ids.next(), capture,
                t.plusSeconds(1));
        JsonNode frames = call(HttpMethod.GET, "/api/v1/raw-captures/" + capture + "/frames", admin, null, 200)
                .get("data");
        assertThat(frames).hasSize(2);
        assertThat(frames.get(0).get("frame").asString()).isEqualTo("second");
        assertThat(frames.get(0).get("decryptFailed").asBoolean()).isTrue();
        assertThat(frames.get(1).get("decryptFailed").asBoolean()).isFalse();
        JsonNode captures = call(HttpMethod.GET, "/api/v1/raw-captures?dauId=" + dau, admin, null, 200).get("data");
        assertThat(captures.get(0).get("active").asBoolean()).isTrue();
        // 同一台同时只能有一个进行中的任务：409，data 是现有任务的 ID
        JsonNode dup = call(HttpMethod.POST, "/api/v1/raw-captures", admin, Map.of("dauId", dau), 409);
        assertThat(dup.get("data").asString()).isEqualTo(String.valueOf(capture));
        call(HttpMethod.POST, "/api/v1/raw-captures", admin, Map.of("dauId", dau, "maxFrames", 10_001), 400);
        // 删除数采仪：进行中的抓包就地结束。只和接口自己记下的时间比（结束时间提前了），
        // 不拿真实时间和测试共用的可拨时钟比：别的测试把时钟拨前了也不影响
        LocalDateTime plannedEnd = jdbc.queryForObject("select ends_at from eh_raw_capture where id = ?",
                LocalDateTime.class, capture);
        LocalDateTime started = jdbc.queryForObject("select started_at from eh_raw_capture where id = ?",
                LocalDateTime.class, capture);
        call(HttpMethod.DELETE, "/api/v1/daus/" + dau, admin, null, 200);
        LocalDateTime endedAt = jdbc.queryForObject("select ends_at from eh_raw_capture where id = ?",
                LocalDateTime.class, capture);
        assertThat(endedAt).isBefore(plannedEnd).isAfterOrEqualTo(started);
    }

    /** 抓到的报文里的访问密码：没有 dau:key 的打码，有的给原文 */
    @Test
    void capturedPasswordsMaskedWithoutKeyPermission() throws Exception {
        long org = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "戊" + s, "parentId", 1),
                200));
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "raw" + s,
                "name", "报文" + s, "permissions", List.of("site:view", "dau:view", "raw:view")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "r" + s, "displayName", "r",
                "password", "Passw0rd1", "orgId", org, "roleIds", List.of(role)), 200);
        String viewer = login("r" + s, "Passw0rd1");
        long site = site(admin, org, "戊站" + s);
        long dau = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", site, "mn", mn("P")),
                200));
        long capture = createdId(call(HttpMethod.POST, "/api/v1/raw-captures", admin, Map.of("dauId", dau), 200));
        jdbc.update("insert into eh_raw_frame (id, capture_id, direction, frame, cn, crc_ok, decrypted, decrypt_failed, "
                        + "received_at) values (?, ?, 'UP', ?, '2011', true, false, false, ?)", Ids.next(), capture,
                "##0050QN=20240601085857223;ST=31;CN=2011;PW=123456;MN=" + mn("P") + ";CP=&&&&ABCD",
                LocalDateTime.now());
        String masked = call(HttpMethod.GET, "/api/v1/raw-captures/" + capture + "/frames", viewer, null, 200)
                .toString();
        assertThat(masked).contains("PW=******").doesNotContain("123456");
        assertThat(call(HttpMethod.GET, "/api/v1/raw-captures/" + capture + "/frames", admin, null, 200).toString())
                .contains("PW=123456");
    }

    @Test
    void dataScopeByOrganization() throws Exception {
        long orgA = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "甲" + s, "parentId", 1),
                200));
        long orgB = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "乙" + s, "parentId", 1),
                200));
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "ledger" + s,
                "name", "台账" + s, "permissions", List.of("site:view", "site:manage", "dau:view", "dau:manage")), 200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "a" + s, "displayName", "a",
                "password", "Passw0rd1", "orgId", orgA, "roleIds", List.of(role)), 200);
        String userA = login("a" + s, "Passw0rd1");

        long siteA = site(userA, orgA, "甲站" + s);
        long siteB = site(admin, orgB, "乙站" + s);
        // 只能在自己的组织下建站点
        call(HttpMethod.POST, "/api/v1/sites", userA, Map.of("orgId", orgB, "name", "越权", "siteType", "AIR"), 403);
        call(HttpMethod.GET, "/api/v1/sites/" + siteB, userA, null, 403);
        String visible = call(HttpMethod.GET, "/api/v1/sites?keyword=" + s, userA, null, 200).toString();
        assertThat(visible).contains("甲站" + s).doesNotContain("乙站" + s);

        long dauB = createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteB, "mn", mn("B")),
                200));
        call(HttpMethod.GET, "/api/v1/daus/" + dauB, userA, null, 403);
        call(HttpMethod.POST, "/api/v1/daus", userA, Map.of("siteId", siteB, "mn", mn("C")), 403);
        long dauA = createdId(call(HttpMethod.POST, "/api/v1/daus", userA, Map.of("siteId", siteA, "mn", mn("A")),
                200));
        String daus = call(HttpMethod.GET, "/api/v1/daus?keyword=EH" + s, userA, null, 200).toString();
        assertThat(daus).contains(mn("A")).doesNotContain(mn("B"));
        // 没有 dau:key 权限不能带初始密钥
        call(HttpMethod.POST, "/api/v1/daus", userA, Map.of("siteId", siteA, "mn", mn("D"), "initialKey", KEY), 403);
        call(HttpMethod.PUT, "/api/v1/daus/" + dauA + "/keys/initial", userA, Map.of("key", KEY), 403);
        // 受限用户登记、修改都必须挂站点：不挂的话建完自己看不到、删不掉，还占着这个 MN
        JsonNode noSite = call(HttpMethod.POST, "/api/v1/daus", userA, Map.of("mn", mn("E")), 400);
        assertThat(noSite.get("message").asString()).contains("站点");
        call(HttpMethod.PUT, "/api/v1/daus/" + dauA, userA, Map.of("mn", mn("A")), 400);
        // MN 被别的组织占用：统一说「不可用」，不暴露那边已登记；自己范围内的照常说「已登记」（409）
        JsonNode other = call(HttpMethod.POST, "/api/v1/daus", userA, Map.of("siteId", siteA, "mn", mn("B")), 400);
        assertThat(other.get("message").asString()).contains("不可用").doesNotContain("登记");
        call(HttpMethod.PUT, "/api/v1/daus/" + dauA, userA, Map.of("siteId", siteA, "mn", mn("B")), 400);
        call(HttpMethod.POST, "/api/v1/daus", userA, Map.of("siteId", siteA, "mn", mn("A")), 409);
        // 不受限的用户仍然可以先登记不挂站点的（批量导入 MN 再分配）
        call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("mn", mn("F")), 200);
        // 未登记设备没有组织：受限用户看不到
        assertThat(call(HttpMethod.GET, "/api/v1/pending-devices", userA, null, 200).get("data")).isEmpty();
    }

    /**
     * 联网激活的重新激活不能覆盖别的组织的数采仪；数采仪删掉之后，它的命令记录也只有不受限的用户能看
     */
    @Test
    void reactivateAndCommandRecordsRespectScope() throws Exception {
        long orgA = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "丙" + s, "parentId", 1),
                200));
        long orgB = createdId(call(HttpMethod.POST, "/api/v1/orgs", admin, Map.of("name", "丁" + s, "parentId", 1),
                200));
        long role = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "activate" + s,
                "name", "激活" + s, "permissions", List.of("site:view", "dau:view", "dau:activate", "command:view",
                        "dau:manage")),
                200));
        call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "c" + s, "displayName", "c",
                "password", "Passw0rd1", "orgId", orgA, "roleIds", List.of(role)), 200);
        String userA = login("c" + s, "Passw0rd1");
        long siteA = site(admin, orgA, "丙站" + s);
        long siteB = site(admin, orgB, "丁站" + s);
        String hexMn = ("AB" + Long.toHexString(System.nanoTime()) + "000000000000000000000000").substring(0, 24)
                .toUpperCase();
        createdId(call(HttpMethod.POST, "/api/v1/daus", admin, Map.of("siteId", siteB, "mn", hexMn), 200));

        long pendingId = Ids.next();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into eh_pending_device (id, kind, hw_sn, first_seen, last_seen, frame_count, status, "
                + "created_at, updated_at, version) values (?, 'ACTIVATION', ?, ?, ?, 1, 'NEW', ?, ?, 0)",
                pendingId, "HW" + s, now, now, now, now);
        // 默认联网激活只由不受限的用户处理：受限用户看不到待激活列表，不能赋码、不能忽略
        assertThat(call(HttpMethod.GET, "/api/v1/activations", userA, null, 200).get("data")).isEmpty();
        assertThat(call(HttpMethod.GET, "/api/v1/activations", admin, null, 200).toString()).contains("HW" + s);
        call(HttpMethod.POST, "/api/v1/activations/" + pendingId + "/approve", userA, Map.of("siteId", siteA), 403);
        call(HttpMethod.POST, "/api/v1/activations/" + pendingId + "/ignore", userA, null, 403);
        call(HttpMethod.PUT, "/api/v1/settings", admin, Map.of("activation.unrestricted-only", "false"), 200);
        try {
            // 只有 dau:activate：写初始密钥要 dau:key，重新激活要 dau:manage（和台账登记、修改一致）
            long narrow = createdId(call(HttpMethod.POST, "/api/v1/roles", admin, Map.of("code", "act" + s,
                    "name", "只激活" + s, "permissions", List.of("site:view", "dau:view", "dau:activate")), 200));
            call(HttpMethod.POST, "/api/v1/users", admin, Map.of("username", "n" + s, "displayName", "n",
                    "password", "Passw0rd1", "orgId", orgA, "roleIds", List.of(narrow)), 200);
            String narrowUser = login("n" + s, "Passw0rd1");
            call(HttpMethod.POST, "/api/v1/activations/" + pendingId + "/approve", narrowUser,
                    Map.of("siteId", siteA, "initialKey", "0123456789abcdef"), 403);
            call(HttpMethod.POST, "/api/v1/activations/" + pendingId + "/approve", narrowUser,
                    Map.of("siteId", siteA, "mn", hexMn, "reactivate", true), 403);
            // 不带密钥、不重新激活的照常往下走（测试里没有接入层，到下发那一步 503）
            call(HttpMethod.POST, "/api/v1/activations/" + pendingId + "/approve", narrowUser,
                    Map.of("siteId", siteA), 503);
            // 放开以后：用别的组织已登记的 MN 重新激活，400「MN 不可用」（不到下发那一步，也不说它已登记）
            JsonNode taken = call(HttpMethod.POST, "/api/v1/activations/" + pendingId + "/approve", userA,
                    Map.of("siteId", siteA, "mn", hexMn, "reactivate", true), 400);
            assertThat(taken.get("message").asString()).contains("不可用").doesNotContain("登记");
        } finally {
            call(HttpMethod.PUT, "/api/v1/settings", admin, Map.of("activation.unrestricted-only", "true"), 200);
        }

        // 命令记录：数采仪删除后受限用户按 ID 也读不到
        long deletedDau = Ids.next();
        long record = Ids.next();
        jdbc.update("insert into eh_command_record (id, dau_id, mn, cn, status, attempts, data_count, source, sent_at) "
                + "values (?, ?, ?, '1011', 'SUCCESS', 1, 0, 'WEB', ?)", record, deletedDau, hexMn, now);
        call(HttpMethod.GET, "/api/v1/commands/" + record, userA, null, 403);
        call(HttpMethod.GET, "/api/v1/commands/" + record, admin, null, 200);
    }
}
