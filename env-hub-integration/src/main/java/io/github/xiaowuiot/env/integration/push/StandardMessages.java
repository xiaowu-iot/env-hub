package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.device.FrameMasks;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.core.model.AlarmInfo;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 标准推送报文：
 * <pre>
 * {
 *   "id": "消息 ID（字符串，重发时不变，接收方据此幂等）",
 *   "type": "事件类型编码，如 data.stat、alarm.raised",
 *   "occurredAt": "2026-12-11T08:30:05.123Z",
 *   "device": {"mn", "dauId", "siteId", "siteName", "orgId"},
 *   "data": { 每种事件不同，见下 }
 * }
 * </pre>
 * 约定：时间一律 ISO-8601 UTC；64 位 ID（dauId、siteId、orgId、commandId、alarmId）输出成字符串，避免 JavaScript 丢精度；
 * 监测值是报文里的原样字符串（不转浮点数、不丢精度），结构是「因子 → 字段 → 值」，如
 * {@code {"w01018": {"Avg": "25.6", "Flag": "N"}}}；值为空的字段不输出。
 * <p>
 * 不带访问密码、密钥：原始报文里的 PW、NewPW、NewSK 一律打码；密钥事件只有创建时间和到期时间。
 */
public final class StandardMessages {

    /** 下发报文里的新密码、新密钥（接入层已经打码，这里再兜一次底） */
    private static final Pattern SECRET_PARAMS = Pattern.compile("(?<![0-9A-Za-z])(NewPW|NewSK)=[^;&]+");

    private StandardMessages() {
    }

    /** 渲染标准报文（不含 id）。过滤条件在它上面求值，每个订阅再按模板加上自己的 id。 */
    public static Map<String, Object> render(HubEvent event) {
        return render(event, false);
    }

    /**
     * @param replay 是不是按时段从库里补推的（data 里带 {@code replay: true}）
     */
    public static Map<String, Object> render(HubEvent event, boolean replay) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("type", event.type().code());
        root.put("occurredAt", time(event.occurredAt()));
        root.put("device", device(event.device()));
        Map<String, Object> data = data(event);
        if (replay) {
            data.put("replay", true);
        }
        root.put("data", data);
        return root;
    }

    /** 加上消息 ID，id 放在第一个字段。 */
    public static Map<String, Object> withId(Map<String, Object> standard, long id) {
        Map<String, Object> m = new LinkedHashMap<>(standard.size() + 1);
        m.put("id", String.valueOf(id));
        m.putAll(standard);
        return m;
    }

    /**
     * 按订阅的因子过滤 {@code data.values}：只留选中的因子（空编码下的非因子参数照留）。
     * 过滤后一个因子都不剩时返回 null（这条不推）；报文里没有监测值的事件原样返回。
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> onlyFactors(Map<String, Object> standard, Collection<String> factors) {
        if (factors == null || factors.isEmpty() || !(standard.get("data") instanceof Map<?, ?> data)
                || !(data.get("values") instanceof Map<?, ?> values)) {
            return standard;
        }
        Map<String, Object> kept = new LinkedHashMap<>();
        boolean anyFactor = false;
        for (Map.Entry<?, ?> e : values.entrySet()) {
            String code = String.valueOf(e.getKey());
            if (code.isEmpty()) {
                kept.put(code, e.getValue());
            } else if (factors.contains(code)) {
                kept.put(code, e.getValue());
                anyFactor = true;
            }
        }
        if (!anyFactor) {
            return null;
        }
        Map<String, Object> d = new LinkedHashMap<>((Map<String, Object>) data);
        d.put("values", kept);
        Map<String, Object> root = new LinkedHashMap<>(standard);
        root.put("data", d);
        return root;
    }

    public static Map<String, Object> device(DeviceRef d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mn", d.mn());
        putId(m, "dauId", d.dauId());
        putId(m, "siteId", d.siteId());
        putIfPresent(m, "siteName", d.siteName());
        putId(m, "orgId", d.orgId());
        return m;
    }

    static Map<String, Object> data(HubEvent event) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (event) {
            // {connectionId, version, encrypted, remoteAddress, nodeId, connectedAt}
            case HubEvent.SessionOnline e -> {
                if (e.session() != null) {
                    putIfPresent(m, "connectionId", e.session().connectionId());
                    putIfPresent(m, "version", e.session().protocolVersion());
                    m.put("encrypted", e.session().encrypted());
                    putIfPresent(m, "remoteAddress", e.session().remoteAddress());
                    putIfPresent(m, "nodeId", e.session().nodeId());
                    putIfPresent(m, "connectedAt", time(e.session().connectedAt()));
                }
            }
            // {connectionId, reason}
            case HubEvent.SessionOffline e -> {
                putIfPresent(m, "connectionId", e.connectionId());
                putIfPresent(m, "reason", e.reason());
            }
            // {version, dataTime, refill, values}
            case HubEvent.RtdReported e -> {
                putIfPresent(m, "version", e.version());
                putIfPresent(m, "dataTime", time(e.dataTime()));
                m.put("refill", e.refill());
                m.put("values", e.values());
            }
            // {version, cn, period, dataTime, refill, fetched, commandId, values}
            case HubEvent.StatReported e -> {
                putIfPresent(m, "version", e.version());
                putIfPresent(m, "cn", e.cn());
                m.put("period", e.period().name());
                putIfPresent(m, "dataTime", time(e.dataTime()));
                m.put("refill", e.refill());
                m.put("fetched", e.fetched());
                putId(m, "commandId", e.commandId());
                m.put("values", e.values());
            }
            // {version, cn, dataTime, refill, values}；非因子参数（如 2081 的 RestartTime）在空编码下
            case HubEvent.OtherDataReported e -> {
                putIfPresent(m, "version", e.version());
                putIfPresent(m, "cn", e.cn());
                putIfPresent(m, "dataTime", time(e.dataTime()));
                m.put("refill", e.refill());
                m.put("values", e.values());
            }
            // {version, cn, dataTime, values}：3020 是 因子 → InfoId → 值，3019 是 因子 → SN → 设备唯一标识
            case HubEvent.SiteInfoReported e -> {
                putIfPresent(m, "version", e.version());
                putIfPresent(m, "cn", e.cn());
                putIfPresent(m, "dataTime", time(e.dataTime()));
                m.put("values", e.values());
            }
            // {commandId, cn, qn, status}
            case HubEvent.CommandUpdated e -> {
                m.put("commandId", String.valueOf(e.commandId()));
                putIfPresent(m, "cn", e.cn());
                putIfPresent(m, "qn", e.qn());
                putIfPresent(m, "status", e.status());
            }
            // {remoteAddress, policy}
            case HubEvent.UnknownDeviceSeen e -> {
                putIfPresent(m, "remoteAddress", e.remoteAddress());
                putIfPresent(m, "policy", e.policy());
            }
            // {remoteAddress, hardware}
            case HubEvent.ActivationRequested e -> {
                putIfPresent(m, "remoteAddress", e.remoteAddress());
                m.put("hardware", e.hardware());
            }
            // {action, skCreateTime, expiresAt}：不带密钥本身
            case HubEvent.KeyEvent e -> {
                m.put("action", e.action().name());
                putIfPresent(m, "skCreateTime", e.skCreateTime());
                putIfPresent(m, "expiresAt", time(e.expiresAt()));
            }
            // {connectionId, direction, frame, crcOk, decrypted, authenticated}：密码、新密钥打码
            case HubEvent.RawFrame e -> {
                putIfPresent(m, "connectionId", e.connectionId());
                m.put("direction", e.direction().name());
                m.put("frame", maskFrame(e.frame()));
                m.put("crcOk", e.crcOk());
                m.put("decrypted", e.decrypted());
                m.put("authenticated", e.authenticated());
            }
            // 报警：{alarmId, alarmType, typeName, level, factorCode, value, limitValue, startedAt, endedAt, detail}
            case HubEvent.AlarmRaised e -> m.putAll(alarm(e.alarm()));
            case HubEvent.AlarmUpdated e -> m.putAll(alarm(e.alarm()));
            case HubEvent.AlarmClosed e -> m.putAll(alarm(e.alarm()));
        }
        return m;
    }

    static Map<String, Object> alarm(AlarmInfo a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("alarmId", String.valueOf(a.alarmId()));
        putIfPresent(m, "alarmType", a.type());
        putIfPresent(m, "typeName", a.typeName());
        m.put("level", a.level());
        putIfPresent(m, "factorCode", a.factorCode());
        putIfPresent(m, "value", a.value());
        putIfPresent(m, "limitValue", a.limitValue());
        putIfPresent(m, "startedAt", time(a.startedAt()));
        putIfPresent(m, "endedAt", time(a.endedAt()));
        putIfPresent(m, "detail", a.detail());
        return m;
    }

    /** 原始报文里的访问密码、新密码、新密钥打码。 */
    static String maskFrame(String frame) {
        String masked = FrameMasks.maskPassword(frame);
        if (masked == null || !(masked.contains("NewPW=") || masked.contains("NewSK="))) {
            return masked;
        }
        return SECRET_PARAMS.matcher(masked).replaceAll("$1=" + FrameMasks.MASKED_PW);
    }

    private static String time(Instant t) {
        return t == null ? null : t.toString();
    }

    private static void putId(Map<String, Object> m, String key, Long id) {
        if (id != null) {
            m.put(key, String.valueOf(id));
        }
    }

    private static void putIfPresent(Map<String, Object> m, String key, Object value) {
        if (value != null) {
            m.put(key, value instanceof Enum<?> e ? e.name() : value);
        }
    }
}
