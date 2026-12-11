package io.github.xiaowuiot.env.ai.assist.diagnosis;

import io.github.xiaowuiot.env.ai.assist.Level;
import io.github.xiaowuiot.env.ai.assist.frame.FrameExplainer;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Flags;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 接入诊断规则（纯函数）：根据设备状态、最近报文、上下线记录、命令记录、密钥、未登记列表和标记分布给出确定的结论。
 * 结论由规则得出，模型只负责把结论讲成人话，不参与判断。
 * <p>
 * 覆盖的原因：
 * <ul>
 *   <li>不在线 / 从没上过线：停用、没激活、没登记密码、从没收到报文（地址端口、网络、MN 配置）、MN 大小写和台账不一致、
 *   访问密码错、连上了没通过校验、掉线（按下线原因给建议）、频繁上下线、多条连接</li>
 *   <li>解不开密文：没登记密钥、换钥中断（1014 超时 / 失败）、平台重置了密钥现场机没重置、初始密钥不对、密钥不同步；
 *   密钥过期 / 将到期；要求加密却收到明文</li>
 *   <li>分包丢包：同一组 PNUM / PNO 没收齐</li>
 *   <li>时间偏差：1011 回的时间、数据帧 QN 和收到时间的差</li>
 *   <li>数据断续：连接在（心跳在）、数据不来；实时数据在来、小时数据断了</li>
 *   <li>标记长期异常：最近 24 小时某因子的小时数据大多不是有效标记</li>
 *   <li>报文本身：CRC 错、宽进写法、版本和登记的不一致、命令老是超时</li>
 * </ul>
 */
public final class DiagnosisRules {

    /** 多久以内的解密失败算「最近」 */
    static final Duration RECENT_DECRYPT = Duration.ofHours(24);
    /** 在线但多久没有数据算断了 */
    static final Duration DATA_STALE = Duration.ofHours(2);
    /** 实时数据在来、小时数据多久没来算断了 */
    static final Duration HOUR_STALE = Duration.ofHours(3);
    /** 一小时内上线这么多次算频繁掉线 */
    static final int FLAPPING = 6;
    /** 1011 回的时间偏差超过这个算不准 */
    static final long CLOCK_STATE_MS = 60_000;
    /** 多久以内出现过 DataTime 不合理的数据算「最近」 */
    static final Duration RECENT_CLOCK_ANOMALY = Duration.ofHours(24);
    /** 数据帧 QN 和收到时间的偏差超过这个算不准（含网络延迟、发送排队） */
    static final long CLOCK_FRAME_MS = 120_000;
    /** 标记不是有效的占比超过这个算长期异常 */
    static final double FLAG_SHARE = 0.8;
    static final int FLAG_MIN = 6;
    /** 命令发出后多久还没结果算卡住 */
    static final Duration COMMAND_STUCK = Duration.ofMinutes(5);
    /** 最近几条命令里超时这么多条算下行不通 */
    static final int COMMAND_TIMEOUTS = 3;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private DiagnosisRules() {
    }

    /**
     * 一个原因。
     *
     * @param code       规则编号，前端可据此链到对应的处理页面
     * @param evidence   依据（时间、次数、状态），让人能复核
     * @param suggestion 处理建议，没有为空
     */
    public record Cause(String code, Level level, String title, List<String> evidence, String suggestion) {
    }

    /**
     * @param verdict 一句话结论（最严重的原因）
     * @param level   最严重的级别
     */
    public record Diagnosis(String verdict, Level level, List<Cause> causes) {
    }

    public static Diagnosis diagnose(AccessFacts f, ZoneId zone) {
        Work w = new Work(f, zone);
        w.archive();
        w.connection();
        w.encryption();
        w.split();
        w.clock();
        w.data();
        w.flags();
        w.frames();
        w.commands();
        List<Cause> causes = w.causes.stream()
                .sorted(Comparator.comparing((Cause c) -> c.level().ordinal()).reversed()).toList();
        Level level = causes.stream().map(Cause::level).reduce(Level.OK, Level::max);
        String verdict = causes.stream().filter(c -> c.level() != Level.OK).findFirst().map(Cause::title)
                .orElseGet(() -> Messages.get(w.online() ? "ai.diag.verdict.onlineOk" : "ai.diag.verdict.none"));
        return new Diagnosis(verdict, level, causes);
    }

    private static final class Work {
        final AccessFacts f;
        final ZoneId zone;
        final List<Cause> causes = new ArrayList<>();

        Work(AccessFacts f, ZoneId zone) {
            this.f = f;
            this.zone = zone;
        }

        AccessFacts.StateFacts st() {
            return f.state();
        }

        boolean online() {
            return st() != null && st().online();
        }

        // ---------------- 台账 ----------------

        void archive() {
            if ("DISABLED".equals(f.status())) {
                add("DAU_DISABLED", Level.ERROR, List.of(ev("statusDisabled")));
            }
            if ("PENDING_ACTIVATION".equals(f.status()) || f.mn() == null || f.mn().isBlank()) {
                add("NOT_ACTIVATED", Level.WARN, List.of(ev("statusPendingActivation")));
            }
            if (!f.passwordRegistered()) {
                add("NO_PASSWORD", Level.WARN, List.of(ev("noPassword")));
            }
        }

        // ---------------- 在线 ----------------

        void connection() {
            if (f.mn() == null || f.mn().isBlank()) {
                // 没激活的数采仪没有 MN，上面已经说了
                return;
            }
            AccessFacts.StateFacts s = st();
            FrameDigest.Stats fr = f.frames();
            boolean everSeen = s != null && s.lastSeen() != null || !f.onlineLogs().isEmpty() || fr.lastUp() != null
                    && fr.up() > fr.unauthenticated();
            if (online()) {
                add("ONLINE", Level.OK, list(ev("connectedAt", at(s.connectedAt()), nz(s.remoteAddr())),
                        ev("lastSeen", at(s.lastSeen()), ago(s.lastSeen()))));
                if (s.connections() > 1) {
                    add("MULTI_CONNECTION", Level.WARN, List.of(ev("connections", s.connections())));
                }
            }
            if (fr.passwordMismatch() > 0) {
                List<String> e = new ArrayList<>();
                e.add(ev("passwordMismatch", fr.passwordMismatch(), at(fr.lastUnauthenticated())));
                lastCommand(Hj212Commands.SET_PASSWORD).ifPresent(c ->
                        e.add(ev("lastPasswordCommand", at(c.sentAt()), c.status())));
                add("PASSWORD_WRONG", online() ? Level.WARN : Level.ERROR, e);
            }
            if (online()) {
                flapping();
                return;
            }
            boolean caseMismatch = false;
            for (AccessFacts.PendingFacts p : f.pending()) {
                if (f.mn() != null && !f.mn().equals(p.mn()) && f.mn().equalsIgnoreCase(p.mn())) {
                    caseMismatch = true;
                    add("MN_CASE_MISMATCH", Level.ERROR, List.of(ev("pendingMn", p.mn(), f.mn()),
                            ev("pendingSeen", at(p.firstSeen()), at(p.lastSeen()), p.frameCount(), nz(p.remoteAddr()))));
                    break;
                }
            }
            if (!everSeen) {
                if (fr.unauthenticated() > fr.passwordMismatch()) {
                    add("NOT_AUTHENTICATED", Level.WARN, List.of(ev("unauthenticated", fr.unauthenticated(),
                            at(fr.lastUnauthenticated()))));
                } else if (fr.passwordMismatch() == 0 && !caseMismatch) {
                    add("NEVER_SEEN", Level.ERROR, list(ev("noOnlineRecord"), ev("noFrames"),
                            f.accessPort() == null ? null : ev("accessPort", f.accessPort()),
                            ev("registeredMn", nz(f.mn()))));
                }
                return;
            }
            if ("DISABLED".equals(f.status())) {
                return;
            }
            Instant last = s == null ? null : s.lastSeen();
            Optional<AccessFacts.OnlineEvent> lastOff = f.onlineLogs().stream().filter(e -> e.offlineAt() != null)
                    .findFirst();
            if (last == null) {
                last = lastOff.map(AccessFacts.OnlineEvent::offlineAt).orElse(fr.lastUp());
            }
            List<String> e = new ArrayList<>();
            e.add(ev("lastSeen", at(last), ago(last)));
            String suggestion = null;
            if (lastOff.isPresent()) {
                String reason = nz(lastOff.get().reason());
                e.add(ev("lastOffline", at(lastOff.get().offlineAt()), reason));
                suggestion = offlineSuggestion(reason);
            }
            if (s != null && s.remoteAddr() != null) {
                e.add(ev("lastRemote", s.remoteAddr()));
            }
            add("OFFLINE", Level.ERROR, e, suggestion);
            flapping();
        }

        String offlineSuggestion(String reason) {
            String r = reason.toLowerCase(Locale.ROOT);
            if (r.contains("超时") || r.contains("timeout") || r.contains("idle") || r.contains("空闲")) {
                return Messages.get("ai.diag.OFFLINE.idle");
            }
            if (r.contains("重启") || r.contains("restart")) {
                return Messages.get("ai.diag.OFFLINE.restart");
            }
            if (r.contains("拒绝") || r.contains("reject")) {
                return Messages.get("ai.diag.OFFLINE.rejected");
            }
            return null;
        }

        void flapping() {
            Instant hourAgo = f.now().minus(Duration.ofHours(1));
            long n = f.onlineLogs().stream().filter(e -> e.onlineAt() != null && e.onlineAt().isAfter(hourAgo)).count();
            if (n >= FLAPPING) {
                List<String> e = new ArrayList<>();
                e.add(ev("flapping", n));
                if (st() != null && st().bootAt() != null && st().bootAt().isAfter(hourAgo)) {
                    e.add(ev("rebooted", at(st().bootAt())));
                }
                add("FLAPPING", Level.WARN, e);
            }
        }

        // ---------------- 加密 ----------------

        void encryption() {
            AccessFacts.StateFacts s = st();
            FrameDigest.Stats fr = f.frames();
            Instant failedAt = s == null ? null : s.decryptFailedAt();
            boolean recent = failedAt != null && failedAt.isAfter(f.now().minus(RECENT_DECRYPT)) || fr.decryptFailed() > 0;
            AccessFacts.KeyFacts current = key("CURRENT");
            AccessFacts.KeyFacts initial = key("INITIAL");
            AccessFacts.KeyFacts previous = key("PREVIOUS");
            if (recent) {
                List<String> base = new ArrayList<>();
                if (failedAt != null) {
                    base.add(ev("decryptFailedAt", at(failedAt), ago(failedAt)));
                }
                if (fr.decryptFailed() > 0) {
                    base.add(ev("decryptFailedFrames", fr.decryptFailed(), fr.total()));
                }
                Optional<AccessFacts.CommandFacts> rotate = lastCommand(Hj212Commands.SECRET_KEY);
                if (current == null) {
                    add("NO_KEY", Level.ERROR, base);
                } else if (rotate.isPresent() && interrupted(rotate.get())) {
                    AccessFacts.CommandFacts c = rotate.get();
                    base.add(ev("rotateCommand", at(c.sentAt()), c.status(), nz(c.error())));
                    if (previous != null) {
                        base.add(ev("previousKey", previous.fingerprint(), at(previous.retiredAt())));
                    }
                    base.add(ev("currentKey", current.fingerprint(), nz(current.skCreateTime())));
                    add("KEY_ROTATION_INTERRUPTED", Level.ERROR, base);
                } else if (initial != null && Objects.equals(initial.fingerprint(), current.fingerprint())
                        && current.skCreateTime() == null && previous == null && current.updatedAt() != null
                        && initial.updatedAt() != null
                        && current.updatedAt().isAfter(initial.updatedAt().plus(Duration.ofMinutes(1)))) {
                    base.add(ev("keyReset", at(current.updatedAt()), current.fingerprint()));
                    add("KEY_RESET_NOT_SYNCED", Level.ERROR, base);
                } else if (initial != null && Objects.equals(initial.fingerprint(), current.fingerprint())
                        && neverDecrypted()) {
                    base.add(ev("initialKeyOnly", initial.fingerprint()));
                    add("INITIAL_KEY_WRONG", Level.ERROR, base);
                } else {
                    base.add(ev("currentKey", current.fingerprint(), nz(current.skCreateTime())));
                    rotate.filter(c -> "SUCCESS".equals(c.status()))
                            .ifPresent(c -> base.add(ev("rotateDone", at(c.finishedAt()))));
                    add("KEY_OUT_OF_SYNC", Level.ERROR, base);
                }
            }
            if (current != null && current.expiresAt() != null) {
                if (current.expiresAt().isBefore(f.now())) {
                    add("KEY_EXPIRED", Level.ERROR, List.of(ev("keyExpiresAt", at(current.expiresAt()))));
                } else if (current.expiresAt().isBefore(f.now().plus(Duration.ofDays(f.keyRemindDays())))) {
                    add("KEY_EXPIRING", Level.WARN, List.of(ev("keyExpiresAt", at(current.expiresAt()))));
                }
            }
            if ("REQUIRED".equals(f.encryptMode()) && fr.plaintextData() > 0) {
                add("PLAINTEXT_WHEN_REQUIRED", Level.WARN, List.of(ev("plaintextFrames", fr.plaintextData())));
            }
        }

        boolean neverDecrypted() {
            AccessFacts.StateFacts s = st();
            return s == null || !s.encrypted() && s.lastRtdAt() == null && s.lastMinuteAt() == null
                    && s.lastHourAt() == null && s.lastDayAt() == null;
        }

        boolean interrupted(AccessFacts.CommandFacts c) {
            String status = c.status();
            if (Set.of("TIMEOUT", "FAILED", "ERROR", "REJECTED").contains(status)) {
                return true;
            }
            return Set.of("SENT", "ACCEPTED", "RECEIVING").contains(status) && c.sentAt() != null
                    && c.sentAt().plus(COMMAND_STUCK).isBefore(f.now());
        }

        // ---------------- 分包 ----------------

        void split() {
            List<FrameDigest.SplitGap> gaps = f.frames().splitGaps();
            if (gaps.isEmpty()) {
                return;
            }
            List<String> e = gaps.stream().map(g -> ev("splitGap", nz(g.cn()), nz(g.dataTime()), g.pnum(),
                    g.received().stream().map(String::valueOf).collect(Collectors.joining("、")), at(g.lastAt())))
                    .toList();
            add("SPLIT_LOST", Level.WARN, e);
        }

        // ---------------- 时间 ----------------

        void clock() {
            AccessFacts.StateFacts s = st();
            if (s != null && s.clockAnomalyAt() != null && s.clockAnomalyAt().isAfter(f.now().minus(RECENT_CLOCK_ANOMALY))) {
                // 接入层发现 DataTime 不合理（未来时间、早于下限），那些数据没有入库
                add("CLOCK_INVALID", Level.ERROR, List.of(ev("clockAnomaly", nz(s.clockAnomalyValue()),
                        at(s.clockAnomalyAt()), ago(s.clockAnomalyAt()))));
                return;
            }
            if (s != null && s.clockOffsetMs() != null && Math.abs(s.clockOffsetMs()) >= CLOCK_STATE_MS) {
                add("CLOCK_OFFSET", Level.WARN, List.of(ev(s.clockOffsetMs() > 0 ? "clockFast1011" : "clockSlow1011",
                        human(Duration.ofMillis(Math.abs(s.clockOffsetMs()))))));
                return;
            }
            FrameDigest.Stats fr = f.frames();
            if (fr.clockOffsetMs() != null && Math.abs(fr.clockOffsetMs()) >= CLOCK_FRAME_MS) {
                add("CLOCK_OFFSET", Level.WARN, List.of(ev(fr.clockOffsetMs() > 0 ? "clockFastQn" : "clockSlowQn",
                        fr.clockSamples(), human(Duration.ofMillis(Math.abs(fr.clockOffsetMs()))))));
            }
        }

        // ---------------- 数据 ----------------

        void data() {
            AccessFacts.StateFacts s = st();
            if (s == null || !s.online()) {
                return;
            }
            FrameDigest.Stats fr = f.frames();
            Instant lastData = Stream.of(s.lastRtdAt(), s.lastMinuteAt(), s.lastHourAt(), s.lastDayAt(), fr.lastData())
                    .filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
            Instant connected = s.connectedAt() != null ? s.connectedAt() : s.lastSeen();
            boolean longEnough = connected != null && connected.plus(DATA_STALE).isBefore(f.now());
            if ((lastData == null || lastData.plus(DATA_STALE).isBefore(f.now())) && longEnough) {
                List<String> e = new ArrayList<>();
                e.add(ev("lastSeen", at(s.lastSeen()), ago(s.lastSeen())));
                if (fr.heartbeats() > 0) {
                    e.add(ev("heartbeats", fr.heartbeats(), at(fr.lastHeartbeat())));
                }
                e.add(lastData == null ? ev("noData") : ev("lastData", at(lastData), ago(lastData)));
                lastCommand(Hj212Commands.STOP_REALTIME).filter(c -> "SUCCESS".equals(c.status()))
                        .ifPresent(c -> e.add(ev("stopRealtime", at(c.sentAt()))));
                add("HEARTBEAT_NO_DATA", Level.WARN, e);
                return;
            }
            Instant rtd = s.lastRtdAt();
            Instant hour = s.lastHourAt();
            boolean registeredLongAgo = f.registeredAt() == null || f.registeredAt().plus(HOUR_STALE).isBefore(f.now());
            if (rtd != null && rtd.plus(DATA_STALE).isAfter(f.now()) && registeredLongAgo && longEnough
                    && (hour == null || hour.plus(HOUR_STALE).isBefore(f.now()))) {
                add("HOURLY_GAP", Level.WARN, List.of(ev("lastRtd", at(rtd)),
                        hour == null ? ev("noHourly") : ev("lastHourly", at(hour), ago(hour))));
            }
        }

        // ---------------- 标记 ----------------

        void flags() {
            int version = versionCode();
            List<String> e = new ArrayList<>();
            for (AccessFacts.FlagFacts ff : f.flags()) {
                if (ff.total() < FLAG_MIN) {
                    continue;
                }
                int valid = 0;
                String worst = null;
                int worstCount = 0;
                for (Map.Entry<String, Integer> x : ff.byFlag().entrySet()) {
                    Hj212Flags.Validity v = Hj212Flags.validity(x.getKey(), version, Hj212Flags.Medium.OTHER);
                    if (v == Hj212Flags.Validity.VALID || v == Hj212Flags.Validity.VALID_AFTER_CORRECTION
                            || v == Hj212Flags.Validity.UNMARKED) {
                        valid += x.getValue();
                    } else if (x.getValue() > worstCount) {
                        worst = x.getKey();
                        worstCount = x.getValue();
                    }
                }
                int bad = ff.total() - valid;
                if (worst != null && bad >= ff.total() * FLAG_SHARE) {
                    e.add(ev("flagShare", ff.factorCode(), ff.total(), bad, worst,
                            FrameExplainer.flagName(worst, version, Hj212Flags.Medium.OTHER)));
                }
            }
            if (!e.isEmpty()) {
                add("FLAG_ABNORMAL", Level.WARN, e);
            }
        }

        int versionCode() {
            String v = f.detectedVersion() != null ? f.detectedVersion() : f.registeredVersion();
            if ("2025".equals(v)) {
                return Hj212Packet.VERSION_2025;
            }
            return "2005".equals(v) ? Hj212Packet.VERSION_2005 : Hj212Packet.VERSION_2017;
        }

        // ---------------- 报文 ----------------

        void frames() {
            FrameDigest.Stats fr = f.frames();
            int authenticatedUp = fr.up() - fr.unauthenticated();
            if (fr.crcErrors() > 0) {
                add("CRC_ERRORS", fr.crcErrors() >= authenticatedUp ? Level.ERROR : Level.WARN,
                        List.of(ev("crcErrors", fr.crcErrors(), authenticatedUp)));
            }
            if (!fr.anomalies().isEmpty()) {
                add("FRAME_TOLERATED", Level.OK, List.of(ev("anomalies", String.join(", ", fr.anomalies()))));
            }
            String reg = f.registeredVersion();
            String seen = fr.frameVersion() != null ? fr.frameVersion() : f.detectedVersion();
            if (reg != null && !"AUTO".equals(reg) && seen != null && !reg.equals(seen)) {
                add("VERSION_MISMATCH", Level.WARN, List.of(ev("versions", reg, seen)));
            }
            if (!fr.source().equals("NONE")) {
                add("FRAMES_SEEN", Level.OK, List.of(ev("frameSource", Messages.get("ai.diag.source." + fr.source()),
                        fr.total(), fr.up(), fr.down())));
            }
        }

        void commands() {
            List<AccessFacts.CommandFacts> recent = f.commands().stream().limit(5).toList();
            long timeouts = recent.stream().filter(c -> "TIMEOUT".equals(c.status())).count();
            if (timeouts >= COMMAND_TIMEOUTS) {
                add("COMMANDS_TIMEOUT", Level.WARN, List.of(ev("commandTimeouts", recent.size(), timeouts,
                        recent.stream().map(AccessFacts.CommandFacts::cn).distinct().collect(Collectors.joining("、")))));
            }
        }

        // ---------------- 工具 ----------------

        Optional<AccessFacts.CommandFacts> lastCommand(String cn) {
            return f.commands().stream().filter(c -> cn.equals(c.cn())).findFirst();
        }

        AccessFacts.KeyFacts key(String kind) {
            return f.keys().stream().filter(k -> kind.equals(k.kind())).findFirst().orElse(null);
        }

        void add(String code, Level level, List<String> evidence) {
            add(code, level, evidence, null);
        }

        void add(String code, Level level, List<String> evidence, String suggestion) {
            String s = suggestion != null ? suggestion
                    : Messages.getOrDefault("ai.diag." + code + ".suggestion", null, args());
            causes.add(new Cause(code, level, Messages.get("ai.diag." + code + ".title"),
                    evidence.stream().filter(Objects::nonNull).toList(), s));
        }

        /** 建议里可能用到的参数：接入端口、台账 MN。 */
        Object[] args() {
            return new Object[]{f.accessPort() == null ? "-" : f.accessPort().toString(), nz(f.mn())};
        }

        String ev(String key, Object... args) {
            Object[] a = Arrays.stream(args).map(x -> x instanceof Number ? x.toString() : x).toArray();
            return Messages.get("ai.diag.ev." + key, a);
        }

        String at(Instant t) {
            return t == null ? "-" : TIME.format(t.atZone(zone));
        }

        String ago(Instant t) {
            return t == null ? "-" : human(Duration.between(t, f.now()));
        }
    }

    static String human(Duration d) {
        long s = Math.max(0, d.toSeconds());
        if (s < 120) {
            return Messages.get("ai.diag.unit.sec", String.valueOf(s));
        }
        if (s < 7200) {
            return Messages.get("ai.diag.unit.min", String.valueOf(s / 60));
        }
        if (s < 172_800) {
            return Messages.get("ai.diag.unit.hour", String.valueOf(s / 3600));
        }
        return Messages.get("ai.diag.unit.day", String.valueOf(s / 86_400));
    }

    private static String nz(String s) {
        return s == null || s.isBlank() ? "-" : s;
    }

    private static List<String> list(String... items) {
        List<String> out = new ArrayList<>();
        for (String s : items) {
            if (s != null) {
                out.add(s);
            }
        }
        return out;
    }
}
