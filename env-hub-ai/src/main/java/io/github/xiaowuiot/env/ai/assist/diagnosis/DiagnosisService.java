package io.github.xiaowuiot.env.ai.assist.diagnosis;

import io.github.xiaowuiot.env.ai.assist.AiNarrator;
import io.github.xiaowuiot.env.ai.assist.DiagnosisStore;
import io.github.xiaowuiot.env.ai.assist.Level;
import io.github.xiaowuiot.env.ai.assist.Narration;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.env.core.device.SessionRegistry;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.setting.SettingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * 接入诊断：「这台数采仪为什么不上数 / 为什么解不开密文 / 为什么分包丢了」。先收集事实（设备状态、最近报文、上下线记录、
 * 命令记录、密钥、未登记列表、标记分布），用规则（{@link DiagnosisRules}）得出确定结论，再交给 {@link AiNarrator} 讲成人话。
 * <p>
 * 访问密码只在比对报文时解开、用完就丢，结论和讲解里只有「对 / 不对」；密钥只取指纹和时间。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
public class DiagnosisService {

    /** 最多看多少帧最近的报文 */
    static final int FRAMES = 200;
    static final Duration FLAG_WINDOW = Duration.ofHours(24);

    private final JdbcTemplate jdbc;
    private final DataScopes scopes;
    private final DataTables tables;
    private final SecretFields secrets;
    private final ObjectProvider<FrameMonitor> monitor;
    private final ObjectProvider<SessionRegistry> sessions;
    private final ObjectProvider<SettingService> settings;
    private final AiNarrator narrator;
    private final DiagnosisStore store;
    private final ProtocolZone protocolZone;
    private final ZoneId zone;
    private final Clock clock;
    private final int accessPort;
    private final int remindDays;
    private final String unknownDefault;

    public DiagnosisService(JdbcTemplate jdbc, DataScopes scopes, DataTables tables, SecretFields secrets,
                            ObjectProvider<FrameMonitor> monitor, ObjectProvider<SessionRegistry> sessions,
                            ObjectProvider<SettingService> settings, AiNarrator narrator, DiagnosisStore store,
                            ProtocolZone protocolZone, ZoneId zone, Clock clock,
                            @Value("${eh.hj212.port:9212}") int accessPort,
                            @Value("${eh.hj212.key.remind-days:7}") int remindDays,
                            @Value("${eh.hj212.unknown-device:PENDING}") String unknownDefault) {
        this.jdbc = jdbc;
        this.scopes = scopes;
        this.tables = tables;
        this.secrets = secrets;
        this.monitor = monitor;
        this.sessions = sessions;
        this.settings = settings;
        this.narrator = narrator;
        this.store = store;
        this.protocolZone = protocolZone;
        this.zone = zone;
        this.clock = clock;
        this.accessPort = accessPort;
        this.remindDays = remindDays;
        this.unknownDefault = unknownDefault;
    }

    /**
     * @param id               存档 ID（{@code GET /api/v1/ai/diagnoses} 里查得到）
     * @param verdict          一句话结论
     * @param level            最严重的级别
     * @param causes           原因，严重的在前；每条有依据和建议
     * @param facts            诊断依据的事实（没有密码、密钥）
     * @param narrative        讲解：配了模型是模型讲的，否则是规则拼的一段话
     * @param narrativeByModel 讲解是不是模型给的
     */
    public record Result(long id, long dauId, String mn, String verdict, Level level,
                         List<DiagnosisRules.Cause> causes, AccessFacts facts, String narrative,
                         boolean narrativeByModel, Instant diagnosedAt) {
    }

    /** 交给讲解的内容。 */
    public record NarrateFacts(String mn, String verdict, Level level, List<DiagnosisRules.Cause> causes,
                               AccessFacts facts) {
    }

    public Result diagnose(long dauId) {
        DauCatalog.DauInfo info = scopes.dau(dauId);
        AccessFacts facts = collect(dauId);
        DiagnosisRules.Diagnosis d = DiagnosisRules.diagnose(facts, zone);
        Narration n = Narration.of(narrator, AiNarrator.DIAGNOSE,
                new NarrateFacts(facts.mn(), d.verdict(), d.level(), d.causes(), facts), Messages.locale(),
                () -> ruleText(d));
        Instant now = facts.now();
        Result draft = new Result(0, dauId, facts.mn(), d.verdict(), d.level(), d.causes(), facts, n.text(),
                n.byModel(), now);
        long id = store.save(DiagnosisStore.ACCESS, dauId, info.siteId(), info.orgId(), null, d.level().name(),
                d.verdict(), draft, n.text(), n.byModel());
        return new Result(id, dauId, facts.mn(), d.verdict(), d.level(), d.causes(), facts, n.text(), n.byModel(), now);
    }

    /** 没有模型时的讲解：结论一句，再按严重程度列出原因和建议。 */
    static String ruleText(DiagnosisRules.Diagnosis d) {
        StringBuilder sb = new StringBuilder(d.verdict());
        int i = 1;
        for (DiagnosisRules.Cause c : d.causes()) {
            if (c.level() == Level.OK) {
                continue;
            }
            sb.append('\n').append(i++).append(". ").append(c.title());
            if (c.suggestion() != null) {
                sb.append(Messages.get("ai.diag.suggestionPrefix")).append(c.suggestion());
            }
        }
        return sb.toString();
    }

    // ======================= 收集事实 =======================

    AccessFacts collect(long dauId) {
        Instant now = clock.instant();
        Map<String, Object> dau = jdbc.queryForList("select id, mn, status, protocol_version, detected_version, "
                + "encrypt_mode, password_enc, created_at from eh_dau where id = ?", dauId).stream().findFirst()
                .orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.dau")));
        String mn = (String) dau.get("mn");
        String passwordEnc = (String) dau.get("password_enc");
        AccessFacts.StateFacts state = state(dauId, mn);
        List<FrameMonitor.Frame> frames = new ArrayList<>();
        String source = "NONE";
        FrameMonitor m = monitor.getIfAvailable();
        if (m != null && mn != null) {
            frames.addAll(m.recent(mn, FRAMES));
            source = frames.isEmpty() ? source : "MONITOR";
        }
        if (frames.isEmpty()) {
            frames.addAll(captured(dauId));
            source = frames.isEmpty() ? source : "CAPTURE";
        }
        FrameDigest.Stats stats = FrameDigest.of(source, frames, passwordCheck(dauId, passwordEnc),
                protocolZone.zone(), now);
        return new AccessFacts(dauId, mn, (String) dau.get("status"), (String) dau.get("protocol_version"),
                (String) dau.get("detected_version"), (String) dau.get("encrypt_mode"), passwordEnc != null,
                toInstant(dau.get("created_at")), state, keys(dauId), stats, onlineLogs(dauId), commands(dauId),
                pending(mn), flags(dauId, now), unknownPolicy(), accessPort, remindDays, now);
    }

    /**
     * 报文里的访问密码对不对：台账里的密码只在这里解开，判断完就丢。没登记密码时接入层任何密码都收，这里也都算对。
     */
    private Predicate<String> passwordCheck(long dauId, String passwordEnc) {
        if (passwordEnc == null) {
            return pw -> true;
        }
        String registered;
        try {
            registered = secrets.open(SecretField.DAU_PASSWORD, dauId, passwordEnc);
        } catch (RuntimeException e) {
            log.warn("数采仪 {} 的访问密码解不开，诊断时不比对密码", dauId);
            return pw -> true;
        }
        return pw -> registered == null || registered.isEmpty() || registered.equals(pw);
    }

    private AccessFacts.StateFacts state(long dauId, String mn) {
        List<AccessFacts.StateFacts> rows = jdbc.query("select * from eh_device_state where dau_id = ?", (rs, n) ->
                new AccessFacts.StateFacts(rs.getBoolean("online"), rs.getInt("connection_count"),
                        DbTimes.get(rs, "last_seen"), DbTimes.get(rs, "connected_at"), rs.getString("remote_addr"),
                        rs.getString("protocol_version"), rs.getBoolean("encrypted"), DbTimes.get(rs, "last_rtd_at"),
                        DbTimes.get(rs, "last_minute_at"), DbTimes.get(rs, "last_hour_at"),
                        DbTimes.get(rs, "last_day_at"), DbTimes.get(rs, "boot_at"),
                        rs.getObject("clock_offset_ms", Long.class), DbTimes.get(rs, "decrypt_failed_at"),
                        DbTimes.get(rs, "clock_anomaly_at"), rs.getString("clock_anomaly_value")), dauId);
        AccessFacts.StateFacts s = rows.isEmpty() ? null : rows.getFirst();
        // 同一进程里有接入层时，在线、连接数、最后时间取实时的（库里的每几秒才写一次）
        SessionRegistry registry = sessions.getIfAvailable();
        if (registry == null || mn == null) {
            return s;
        }
        List<DeviceSession> live = registry.find(mn);
        if (live.isEmpty()) {
            return s == null ? null : new AccessFacts.StateFacts(false, 0, s.lastSeen(), s.connectedAt(),
                    s.remoteAddr(), s.protocolVersion(), s.encrypted(), s.lastRtdAt(), s.lastMinuteAt(), s.lastHourAt(),
                    s.lastDayAt(), s.bootAt(), s.clockOffsetMs(), s.decryptFailedAt(), s.clockAnomalyAt(),
                    s.clockAnomalyValue());
        }
        Instant lastActive = live.stream().map(DeviceSession::lastActiveAt).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(s == null ? null : s.lastSeen());
        Instant connected = live.stream().map(DeviceSession::connectedAt).filter(Objects::nonNull)
                .min(Comparator.naturalOrder()).orElse(null);
        DeviceSession first = live.getFirst();
        boolean encrypted = live.stream().anyMatch(DeviceSession::encrypted);
        return s == null
                ? new AccessFacts.StateFacts(true, live.size(), lastActive, connected, first.remoteAddress(),
                first.protocolVersion(), encrypted, null, null, null, null, null, null, null)
                : new AccessFacts.StateFacts(true, live.size(), lastActive, connected, first.remoteAddress(),
                first.protocolVersion(), encrypted || s.encrypted(), s.lastRtdAt(), s.lastMinuteAt(), s.lastHourAt(),
                s.lastDayAt(), s.bootAt(), s.clockOffsetMs(), s.decryptFailedAt(), s.clockAnomalyAt(),
                s.clockAnomalyValue());
    }

    private List<AccessFacts.KeyFacts> keys(long dauId) {
        return jdbc.query("select kind, fingerprint, sk_create_time, expires_at, retired_at, updated_at from eh_dau_key "
                + "where dau_id = ?", (rs, n) -> new AccessFacts.KeyFacts(rs.getString("kind"),
                rs.getString("fingerprint"), rs.getString("sk_create_time"), DbTimes.get(rs, "expires_at"),
                DbTimes.get(rs, "retired_at"), DbTimes.get(rs, "updated_at")), dauId);
    }

    /** 报文监视里没有（平台和接入分开部署、或者内存里还没有）时，取这台最近一次临时抓包的报文。 */
    private List<FrameMonitor.Frame> captured(long dauId) {
        List<Long> capture = jdbc.queryForList("select id from eh_raw_capture where dau_id = ? order by started_at desc "
                + "limit 1", Long.class, dauId);
        if (capture.isEmpty()) {
            return List.of();
        }
        return jdbc.query("select direction, frame, crc_ok, decrypted, decrypt_failed, cn, received_at from eh_raw_frame "
                + "where capture_id = ? order by id desc limit ?", (rs, n) -> new FrameMonitor.Frame(
                DbTimes.get(rs, "received_at"), rs.getString("direction"), rs.getString("frame"), rs.getBoolean("crc_ok"),
                rs.getBoolean("decrypted"), rs.getBoolean("decrypt_failed"), rs.getString("cn"), true),
                capture.getFirst(), FRAMES);
    }

    private List<AccessFacts.OnlineEvent> onlineLogs(long dauId) {
        return jdbc.query("select online_at, offline_at, reason, remote_addr from eh_online_log where dau_id = ? "
                + "order by online_at desc limit 50", (rs, n) -> new AccessFacts.OnlineEvent(
                DbTimes.get(rs, "online_at"), DbTimes.get(rs, "offline_at"), rs.getString("reason"),
                rs.getString("remote_addr")), dauId);
    }

    private List<AccessFacts.CommandFacts> commands(long dauId) {
        return jdbc.query("select cn, status, qn_rtn, exe_rtn, sent_at, finished_at, error from eh_command_record "
                + "where dau_id = ? order by sent_at desc limit 30", (rs, n) -> new AccessFacts.CommandFacts(
                rs.getString("cn"), rs.getString("status"), rs.getObject("qn_rtn", Integer.class),
                rs.getObject("exe_rtn", Integer.class), DbTimes.get(rs, "sent_at"), DbTimes.get(rs, "finished_at"),
                rs.getString("error")), dauId);
    }

    /** 未登记列表里 MN 只差大小写的记录（MN 大小写配错时，设备报上来的那个会进未登记列表）。 */
    private List<AccessFacts.PendingFacts> pending(String mn) {
        if (mn == null || mn.isBlank()) {
            return List.of();
        }
        return jdbc.query("select mn, status, first_seen, last_seen, frame_count, remote_addr from eh_pending_device "
                + "where kind = 'UNKNOWN' and lower(mn) = lower(?) and mn <> ? order by last_seen desc limit 5",
                (rs, n) -> new AccessFacts.PendingFacts(rs.getString("mn"), rs.getString("status"),
                        DbTimes.get(rs, "first_seen"), DbTimes.get(rs, "last_seen"), rs.getLong("frame_count"),
                        rs.getString("remote_addr")), mn, mn);
    }

    /** 最近 24 小时小时数据的标记分布。 */
    private List<AccessFacts.FlagFacts> flags(long dauId, Instant now) {
        Map<String, Map<String, Integer>> by = new LinkedHashMap<>();
        Instant from = now.minus(FLAG_WINDOW);
        for (String table : tables.tablesBetween(DataTables.Kind.HOUR, from, now)) {
            jdbc.query("select factor_code, flag, count(*) n from " + table + " where dau_id = ? and data_time >= ? "
                    + "group by factor_code, flag", rs -> {
                String flag = rs.getString("flag");
                by.computeIfAbsent(rs.getString("factor_code"), k -> new LinkedHashMap<>())
                        .merge(flag == null || flag.isBlank() ? "N" : flag, rs.getInt("n"), Integer::sum);
            }, dauId, DbTimes.toDb(from));
        }
        List<AccessFacts.FlagFacts> out = new ArrayList<>();
        by.forEach((code, m) -> out.add(new AccessFacts.FlagFacts(code,
                m.values().stream().mapToInt(Integer::intValue).sum(), Map.copyOf(m))));
        return out;
    }

    private String unknownPolicy() {
        SettingService s = settings.getIfAvailable();
        return s == null ? unknownDefault : s.find("hj212.unknown-device").filter(v -> !v.isBlank()).orElse(unknownDefault);
    }

    private static Instant toInstant(Object v) {
        if (v instanceof java.time.LocalDateTime t) {
            return DbTimes.fromDb(t);
        }
        if (v instanceof java.sql.Timestamp t) {
            return DbTimes.fromDb(t.toLocalDateTime());
        }
        return null;
    }
}
