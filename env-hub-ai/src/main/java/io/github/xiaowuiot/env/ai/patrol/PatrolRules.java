package io.github.xiaowuiot.env.ai.patrol;

import io.github.xiaowuiot.env.ai.assist.Level;
import io.github.xiaowuiot.env.core.ops.LinkStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运维值守的规则（纯函数）：输入一次巡检采集到的快照，输出发现的问题。每条发现带目标（数采仪、组织、转发目标、待处理设备）
 * 和所属组织，报告按查看人的数据范围过滤；文字在查看时按语言渲染，这里只给编码和参数。
 * <p>
 * 巡检项：在线率、离线 / 从没上线的数采仪、密钥过期 / 将到期、最近解不开密文、时钟偏差、缺数、转发链路断开 / 降级、
 * 转发积压和死信、未处理报警、待激活和未登记设备。同一类太多时只列前若干条，其余并成一条「还有 N 条」。
 */
public final class PatrolRules {

    private PatrolRules() {
    }

    /** 巡检的阈值（来自 {@link PatrolProperties}）。 */
    public record Thresholds(int offlineMinutes, double onlineRateMin, int missingHours, long backlog,
                             int keyRemindDays, long clockOffsetSeconds, int maxPerKind) {
    }

    /**
     * 一台在用的数采仪。
     *
     * @param expectedHours 最近 24 小时里应该有小时数据的小时数
     * @param arrivedHours  其中实际收到的
     */
    public record Dau(long id, String mn, Long siteId, String siteName, Long orgId, Instant registeredAt,
                      boolean online, Instant lastSeen, Instant keyExpiresAt, Instant decryptFailedAt,
                      Long clockOffsetMs, int expectedHours, int arrivedHours) {

        String name() {
            return siteName != null && !siteName.isBlank() ? siteName + "（" + mn + "）" : mn;
        }
    }

    /** @param name 组织名称 */
    public record Org(long id, String name) {
    }

    /**
     * 一个转发目标（上级平台）。
     *
     * @param backlog 积压（待发 + 失败待重试）
     * @param dead    最近 24 小时进死信的条数
     */
    public record Forward(String id, String name, LinkStatus.State state, String detail, long backlog, long dead) {
    }

    /** 某组织的未处理报警。 */
    public record OrgAlarms(Long orgId, int open, int severe, Instant oldest) {
    }

    /** @param kind ACTIVATION 待激活 / UNKNOWN 未登记 */
    public record Pending(long id, String kind, String mn, String hwSn, Instant lastSeen, String remoteAddr) {
    }

    public record Snapshot(Instant now, List<Dau> daus, List<Org> orgs, List<Forward> forwards,
                           List<OrgAlarms> alarms, List<Pending> pending) {

        public Snapshot {
            daus = daus == null ? List.of() : List.copyOf(daus);
            orgs = orgs == null ? List.of() : List.copyOf(orgs);
            forwards = forwards == null ? List.of() : List.copyOf(forwards);
            alarms = alarms == null ? List.of() : List.copyOf(alarms);
            pending = pending == null ? List.of() : List.copyOf(pending);
        }
    }

    /**
     * 一条发现。
     *
     * @param kind       类型，文字按 {@code ai.patrol.<kind>.title / detail / suggestion} 渲染
     * @param params     渲染文字用的参数
     * @param targetType DAU / ORG / FORWARD / PENDING，没有目标为空
     * @param orgId      所属组织，按它过滤数据范围；为空的只有不受限的用户能看
     */
    public record Finding(String kind, Level level, List<String> params, String targetType, Long targetId,
                          String targetName, Long orgId) {
    }

    /** 每个组织的在线情况（报告里存一份，查看时按数据范围汇总）。 */
    public record OrgOnline(Long orgId, int total, int online) {
    }

    public static List<Finding> evaluate(Snapshot s, Thresholds t) {
        Map<String, List<Finding>> byKind = new LinkedHashMap<>();
        Map<Long, String> orgNames = new LinkedHashMap<>();
        s.orgs().forEach(o -> orgNames.put(o.id(), o.name()));
        onlineRate(s, t, orgNames, byKind);
        for (Dau d : s.daus()) {
            dau(d, s.now(), t, byKind);
        }
        for (Forward f : s.forwards()) {
            forward(f, t, byKind);
        }
        for (OrgAlarms a : s.alarms()) {
            if (a.open() <= 0) {
                continue;
            }
            String age = a.oldest() == null ? "-" : hours(Duration.between(a.oldest(), s.now()));
            add(byKind, new Finding("OPEN_ALARMS", a.severe() > 0 ? Level.ERROR : Level.WARN,
                    List.of(orgName(orgNames, a.orgId()), str(a.open()), str(a.severe()), age), a.orgId() == null ? null
                    : "ORG", a.orgId(), orgName(orgNames, a.orgId()), a.orgId()));
        }
        for (Pending p : s.pending()) {
            boolean activation = "ACTIVATION".equals(p.kind());
            String who = activation ? nz(p.hwSn()) : nz(p.mn());
            add(byKind, new Finding(activation ? "PENDING_ACTIVATION" : "UNREGISTERED", Level.WARN,
                    List.of(who, nz(p.remoteAddr()), p.lastSeen() == null ? "-" : p.lastSeen().toString()), "PENDING",
                    p.id(), who, null));
        }
        List<Finding> out = new ArrayList<>();
        for (Map.Entry<String, List<Finding>> e : byKind.entrySet()) {
            List<Finding> list = e.getValue();
            list.sort(Comparator.comparing((Finding f) -> f.level().ordinal()).reversed());
            if (list.size() > t.maxPerKind()) {
                out.addAll(list.subList(0, t.maxPerKind()));
                out.add(new Finding("MORE", Level.OK, List.of(e.getKey(), str(list.size() - t.maxPerKind())), null,
                        null, null, null));
            } else {
                out.addAll(list);
            }
        }
        out.sort(Comparator.comparing((Finding f) -> f.level().ordinal()).reversed());
        return out;
    }

    /** 每个组织的在线数（含没挂站点的，组织为空）。 */
    public static List<OrgOnline> online(Snapshot s) {
        Map<Long, int[]> m = new LinkedHashMap<>();
        for (Dau d : s.daus()) {
            int[] c = m.computeIfAbsent(d.orgId(), k -> new int[2]);
            c[0]++;
            if (d.online()) {
                c[1]++;
            }
        }
        List<OrgOnline> out = new ArrayList<>();
        m.forEach((org, c) -> out.add(new OrgOnline(org, c[0], c[1])));
        return out;
    }

    private static void onlineRate(Snapshot s, Thresholds t, Map<Long, String> orgNames,
                                   Map<String, List<Finding>> byKind) {
        for (OrgOnline o : online(s)) {
            if (o.total() == 0 || o.orgId() == null) {
                continue;
            }
            double rate = o.online() * 100.0 / o.total();
            if (rate < t.onlineRateMin()) {
                add(byKind, new Finding("ONLINE_RATE", rate < t.onlineRateMin() / 2 ? Level.ERROR : Level.WARN,
                        List.of(orgName(orgNames, o.orgId()), String.format(java.util.Locale.ROOT, "%.1f", rate),
                                str(o.online()), str(o.total()), String.format(java.util.Locale.ROOT, "%.0f",
                                        t.onlineRateMin())), "ORG", o.orgId(), orgName(orgNames, o.orgId()), o.orgId()));
            }
        }
    }

    private static void dau(Dau d, Instant now, Thresholds t, Map<String, List<Finding>> byKind) {
        Duration grace = Duration.ofMinutes(t.offlineMinutes());
        boolean offlineReported = false;
        if (!d.online()) {
            if (d.lastSeen() == null) {
                if (d.registeredAt() == null || d.registeredAt().plus(grace).isBefore(now)) {
                    add(byKind, finding("DAU_NEVER_ONLINE", Level.WARN, d,
                            d.registeredAt() == null ? "-" : hours(Duration.between(d.registeredAt(), now))));
                    offlineReported = true;
                }
            } else if (d.lastSeen().plus(grace).isBefore(now)) {
                Duration gone = Duration.between(d.lastSeen(), now);
                add(byKind, finding("DAU_OFFLINE", gone.compareTo(Duration.ofHours(24)) > 0 ? Level.ERROR : Level.WARN,
                        d, hours(gone), d.lastSeen().toString()));
                offlineReported = true;
            }
        }
        if (d.keyExpiresAt() != null) {
            if (d.keyExpiresAt().isBefore(now)) {
                add(byKind, finding("KEY_EXPIRED", Level.ERROR, d, d.keyExpiresAt().toString()));
            } else if (d.keyExpiresAt().isBefore(now.plus(Duration.ofDays(t.keyRemindDays())))) {
                long days = (long) Math.ceil(Duration.between(now, d.keyExpiresAt()).toHours() / 24.0);
                add(byKind, finding("KEY_EXPIRING", Level.WARN, d, str(days), d.keyExpiresAt().toString()));
            }
        }
        if (d.decryptFailedAt() != null && d.decryptFailedAt().isAfter(now.minus(Duration.ofHours(24)))) {
            add(byKind, finding("KEY_MISMATCH", Level.ERROR, d, d.decryptFailedAt().toString()));
        }
        if (d.clockOffsetMs() != null && Math.abs(d.clockOffsetMs()) >= t.clockOffsetSeconds() * 1000) {
            add(byKind, finding("CLOCK_OFFSET", Level.WARN, d, str(d.clockOffsetMs() / 1000)));
        }
        int missing = d.expectedHours() - d.arrivedHours();
        if (!offlineReported && d.expectedHours() > 0 && missing >= t.missingHours()) {
            add(byKind, finding("DATA_MISSING", missing >= d.expectedHours() ? Level.ERROR : Level.WARN, d,
                    str(missing), str(d.expectedHours())));
        }
    }

    private static void forward(Forward f, Thresholds t, Map<String, List<Finding>> byKind) {
        Long id = parseLong(f.id());
        if (f.state() == LinkStatus.State.DOWN) {
            add(byKind, new Finding("FORWARD_DOWN", Level.ERROR, List.of(nz(f.name()), nz(f.detail())), "FORWARD", id,
                    f.name(), null));
        } else if (f.state() == LinkStatus.State.DEGRADED) {
            add(byKind, new Finding("FORWARD_DEGRADED", Level.WARN, List.of(nz(f.name()), nz(f.detail())), "FORWARD",
                    id, f.name(), null));
        }
        if (f.backlog() >= t.backlog()) {
            add(byKind, new Finding("FORWARD_BACKLOG", Level.WARN, List.of(nz(f.name()), str(f.backlog())), "FORWARD",
                    id, f.name(), null));
        }
        if (f.dead() > 0) {
            add(byKind, new Finding("FORWARD_DEAD", Level.WARN, List.of(nz(f.name()), str(f.dead())), "FORWARD", id,
                    f.name(), null));
        }
    }

    private static Finding finding(String kind, Level level, Dau d, String... extra) {
        List<String> params = new ArrayList<>();
        params.add(d.name());
        params.addAll(List.of(extra));
        return new Finding(kind, level, params, "DAU", d.id(), d.name(), d.orgId());
    }

    private static void add(Map<String, List<Finding>> byKind, Finding f) {
        byKind.computeIfAbsent(f.kind(), k -> new ArrayList<>()).add(f);
    }

    private static String orgName(Map<Long, String> names, Long id) {
        return id == null ? "-" : names.getOrDefault(id, String.valueOf(id));
    }

    /** 时长按小时（不足 1 小时按分钟），文字里再拼单位。 */
    static String hours(Duration d) {
        long m = Math.max(0, d.toMinutes());
        return m < 60 ? m + "m" : m / 60 + "h";
    }

    private static Long parseLong(String s) {
        try {
            return s == null ? null : Long.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String str(long n) {
        return Long.toString(n);
    }

    private static String nz(String s) {
        return s == null || s.isBlank() ? "-" : s;
    }
}
