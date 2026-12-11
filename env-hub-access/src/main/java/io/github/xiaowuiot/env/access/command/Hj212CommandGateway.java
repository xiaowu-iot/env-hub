package io.github.xiaowuiot.env.access.command;

import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.access.activation.ActivationService;
import io.github.xiaowuiot.env.access.codec.Versions;
import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.device.KeyVault;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Request;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * 命令网关（core {@link CommandGateway} 的单机实现）：交给协议库的 {@link Hj212CommandSender}，由它按设备版本组包、
 * 等 9011、超时重发、收回包、等 9012。每条命令写命令记录（{@link CommandStore}），状态变化发 COMMAND_UPDATE 事件。
 * <p>
 * 换钥（1014）的新密钥只在这里生成、直接交给协议库：命令记录、事件、日志里的参数都打码。
 */
@Slf4j
public class Hj212CommandGateway implements CommandGateway {

    private static final DateTimeFormatter SK_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final ZoneId GMT8 = ZoneId.of("Asia/Shanghai");
    private static final String MASKED = "****************";
    private static final DateTimeFormatter SYSTEM_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final Hj212AccessService access;
    private final DeviceStore registry;
    private final KeyVault vault;
    private final ActivationService activation;
    private final EventBus bus;
    private final Clock clock;
    private final CommandStore records;
    private final Duration defaultTimeout;
    private final boolean autoRotate;
    private final CommandTimeline timeline;

    public Hj212CommandGateway(Hj212AccessService access, DeviceStore registry, KeyVault vault,
                               ActivationService activation, EventBus bus, Clock clock, CommandStore records,
                               Duration defaultTimeout, boolean autoRotate) {
        this.access = access;
        this.registry = registry;
        this.vault = vault;
        this.activation = activation;
        this.bus = bus;
        this.clock = clock;
        this.records = records;
        this.defaultTimeout = defaultTimeout == null ? DEFAULT_TIMEOUT : defaultTimeout;
        this.autoRotate = autoRotate;
        this.timeline = new CommandTimeline(records, clock);
        access.onKeyRequest(this::onKeyRequest);
        // 每条连接插上时间线的取样点（看 9011、回传数据、重发）
        access.onConnect(ch -> timeline.install(ch.pipeline()));
        // 提取类命令的回传数据：按命令跟踪直接填上命令 ID（平台按补采任务认领作为兜底）
        access.commandOwner(timeline::owner);
    }

    /** 时间线（测试用）。 */
    CommandTimeline timeline() {
        return timeline;
    }

    @Override
    public Submitted submit(String mn, String cn, Map<String, String> params, Duration timeout, Origin origin) {
        if (Hj212Commands.SECRET_KEY.equals(cn)) {
            // 换钥只走 rotateKey（要 dau:key 权限，新密钥由平台生成）：普通命令带着调用方自选的 NewSK 下发 1014，
            // 9012 成功后协议库会把它换成当前密钥，调用方就知道了数采仪的密钥
            throw BizException.i18n(CommonError.BAD_REQUEST, "access.key.useRotate");
        }
        if (Hj212Commands.SET_MN.equals(cn)) {
            // 赋码只走联网激活：普通命令改了现场机的 MN，台账不知道，设备就成了未登记的
            throw BizException.i18n(CommonError.BAD_REQUEST, "access.command.useActivation");
        }
        if (Hj212Commands.SET_PASSWORD.equals(cn)) {
            // 改访问密码要同步台账（否则设备重连时密码对不上被拒），普通命令不能发
            throw BizException.i18n(CommonError.BAD_REQUEST, "access.command.passwordNotAllowed");
        }
        Session online = access.sessions().get(mn);
        if (online == null) {
            throw new BizException(CommonError.DEVICE_OFFLINE);
        }
        checkParams(params);
        checkVersion(cn, online.getAttribute(Hj212CommandSender.ATTR_VERSION));
        Duration t = timeout != null ? timeout : defaultTimeout;
        Hj212Request req = Hj212Request.of(mn, cn).execTimeoutSeconds((int) Math.max(1, t.toSeconds()));
        if (params != null) {
            req.params(params);
        }
        Map<String, String> raw = params == null ? Map.of() : Map.copyOf(params);
        return dispatch(mn, cn, mask(params), () -> access.commandSender().send(req), origin, raw);
    }

    /** 只有 2017 版（2005 按 2017）有的命令（HJ 212—2025 表 12 删掉了）。 */
    static final java.util.Set<String> ONLY_2017 = java.util.Set.of("3014", "3015", "3016", "3017");
    /** 只有 2025 版有的命令（1002、1014 走专门流程，不在这里）。 */
    static final java.util.Set<String> ONLY_2025 = java.util.Set.of("2013", "2052", "2062", "3022", "3024");

    /**
     * 参数原样拼进报文、组包不转义：字段名和值带 {@code ; , = &}、回车换行这类字符，就能拼出另一条命令
     * （比如被禁止从这里下发的 1072）。一律拒绝，错误里只给字段名，不回显值。
     */
    static void checkParams(Map<String, String> params) {
        if (params == null) {
            return;
        }
        for (Map.Entry<String, String> e : params.entrySet()) {
            String key = e.getKey();
            if (key == null || key.isEmpty() || key.length() > 64 || !safe(key) || !safe(e.getValue())) {
                throw BizException.i18n(CommonError.BAD_REQUEST, "access.command.paramInvalid",
                        key == null || !safe(key) ? "?" : key);
            }
        }
    }

    private static boolean safe(String s) {
        if (s == null) {
            return true;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ';' || c == ',' || c == '=' || c == '&' || c < 0x20 || c == 0x7F) {
                return false;
            }
        }
        return true;
    }

    /** 命令能不能发给这个版本的数采仪（2017、2025 两版命令表的差异）。版本还不知道时不拦。 */
    static void checkVersion(String cn, Integer version) {
        String v = Versions.name(version);
        if (v == null || v.startsWith("unknown")) {
            return;
        }
        boolean is2025 = "2025".equals(v);
        if (is2025 && ONLY_2017.contains(cn) || !is2025 && ONLY_2025.contains(cn)) {
            throw BizException.i18n(CommonError.COMMAND_UNSUPPORTED, "access.command.versionUnavailable", cn, v);
        }
    }

    @Override
    public Submitted changePassword(String mn, String newPassword, Origin origin) {
        if (newPassword == null || newPassword.isEmpty()) {
            throw new BizException(CommonError.BAD_REQUEST);
        }
        Session session = soleDevice(mn);
        Hj212Request req = Hj212Request.of(mn, Hj212Commands.SET_PASSWORD).param("NewPW", newPassword)
                .execTimeoutSeconds((int) Math.max(1, defaultTimeout.toSeconds())).channel(session.getChannel());
        Submitted s = dispatch(mn, Hj212Commands.SET_PASSWORD, mask(Map.of("NewPW", newPassword)),
                () -> access.commandSender().send(req), origin, null);
        // 9012 成功（在 IO 线程上）：接入层马上按新密码校验，现场机紧接着就会用新密码上报
        s.result().thenAccept(r -> {
            if (r.success()) {
                registry.passwordChanged(mn, newPassword);
            }
        });
        return s;
    }

    @Override
    public Submitted rotateKey(String mn, Origin origin) {
        Session session = access.sessions().get(mn);
        if (session == null) {
            throw new BizException(CommonError.DEVICE_OFFLINE);
        }
        Integer version = session.getAttribute(Hj212CommandSender.ATTR_VERSION);
        if (version == null || version < Hj212Packet.VERSION_2025) {
            throw BizException.i18n(CommonError.COMMAND_UNSUPPORTED, "access.key.only2025");
        }
        List<byte[]> keys = vault.keys(mn);
        if (keys.isEmpty()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "access.key.notRegistered", mn);
        }
        soleDevice(mn);
        // 新密钥只发给最近用当前密钥加密上报过的那条连接：PW 在包头里是明文，抓到一帧就能另开连接冒充心跳，
        // 但它拿不到密钥，加密不了数据
        Session holder = null;
        for (Session s : access.sessions().sessionsOf(mn)) {
            Object k = s.getAttribute(Hj212CommandSender.ATTR_KEY);
            if (s.isActive() && k instanceof byte[] b && java.util.Arrays.equals(b, keys.get(0))
                    && (holder == null || s.getLastActiveTime() > holder.getLastActiveTime())) {
                holder = s;
            }
        }
        if (holder == null) {
            throw BizException.i18n(CommonError.CONFLICT, "access.key.noVerifiedConnection", mn);
        }
        return rotate(mn, holder, origin);
    }

    /**
     * 改密码、换钥前确认在线的是一台真设备：同一 MN 的连接来自不同的远端 IP 时（可能有人抓到 MN 和明文 PW 另开了连接），
     * 不知道该发给谁，拒绝，让管理员先核实、断开可疑连接。同一个 IP 的几条（重连时新旧交叠）取最近活跃的。
     */
    private Session soleDevice(String mn) {
        Session best = access.sessions().get(mn);
        if (best == null) {
            throw new BizException(CommonError.DEVICE_OFFLINE);
        }
        java.util.Set<String> hosts = new java.util.LinkedHashSet<>();
        for (Session s : access.sessions().sessionsOf(mn)) {
            if (s.isActive()) {
                hosts.add(host(s.getChannel().remoteAddress()));
            }
        }
        if (hosts.size() > 1) {
            log.warn("数采仪 {} 同时有来自不同地址的连接 {}，拒绝改密码、换钥", mn, hosts);
            throw BizException.i18n(CommonError.CONFLICT, "access.command.multipleRemotes", mn, String.join(", ", hosts));
        }
        return best;
    }

    private static String host(java.net.SocketAddress a) {
        if (a instanceof java.net.InetSocketAddress i) {
            return i.getAddress() != null ? i.getAddress().getHostAddress() : i.getHostString();
        }
        return String.valueOf(a);
    }

    /**
     * 新密钥发回请求进来的（或者最近活跃的）那条连接：同一 MN 可能有多条连接，持有旧密钥的真设备在哪条上就发哪条
     */
    private Submitted rotate(String mn, Session session, Origin origin) {
        String newKey = Hj212Crypto.newKey();
        String created = LocalDateTime.now(GMT8).format(SK_TIME);
        Map<String, String> masked = new LinkedHashMap<>();
        masked.put("SKCreateTime", created);
        masked.put("NewSK", MASKED);
        return dispatch(mn, Hj212Commands.SECRET_KEY, masked, () -> access.commandSender().send(
                Hj212Request.of(mn, Hj212Commands.SECRET_KEY).param("SKCreateTime", created).param("NewSK", newKey)
                        .execTimeoutSeconds((int) Math.max(1, defaultTimeout.toSeconds()))
                        .channel(session.getChannel())), origin);
    }

    /**
     * 现场机请求换钥（1014，附录 C.7）：生成新密钥，用旧密钥加密下发（C.8），执行成功后协议库回调换上。
     */
    private void onKeyRequest(Session from, Hj212Packet request) {
        String mn = request.getMn();
        if (!autoRotate || vault.keys(mn).isEmpty()) {
            return;
        }
        if (!request.isEncrypted()) {
            // C.7：现场机的换钥请求要用旧密钥加密。明文的 1014 证明不了持有旧密钥，知道 MN 和密码就能发，
            // 再冒充回 9011 / 9012 就能让平台换掉密钥、真设备的数据从此解不开
            log.warn("数采仪 {} 的换钥请求（1014）是明文，不下发新密钥", mn);
            return;
        }
        try {
            rotate(mn, from, Origin.SYSTEM).result().whenComplete((r, e) -> {
                if (e != null || !r.success()) {
                    log.warn("数采仪 {} 换钥失败：{}", mn, e != null ? e.toString() : r.status());
                }
            });
        } catch (RuntimeException e) {
            log.warn("数采仪 {} 换钥失败：{}", mn, e.toString());
        }
    }

    @Override
    public List<ActivationCandidate> pendingActivations() {
        return activation.pending();
    }

    @Override
    public Submitted activate(ActivationOrder order, Origin origin) {
        String mn = order.mn() == null ? null : order.mn().trim();
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("i23005-Info", order.hardwareSn());
        return dispatch(mn, Hj212Commands.SET_MN, payload, () -> activation.approve(order), origin);
    }

    /**
     * 先发（同步校验在这里抛出），再写记录，最后挂上结果处理：结果回调排在插入之后，写库顺序不会乱
     */
    private Submitted dispatch(String mn, String cn, Map<String, String> payload,
                               Supplier<CompletableFuture<Hj212CommandSender.Result>> sender, Origin origin) {
        return dispatch(mn, cn, payload, sender, origin, null);
    }

    /**
     * @param raw 下发的原始参数（执行成功后同步台账用），不需要同步的为空
     */
    private Submitted dispatch(String mn, String cn, Map<String, String> payload,
                               Supplier<CompletableFuture<Hj212CommandSender.Result>> sender, Origin origin,
                               Map<String, String> raw) {
        Origin o = origin == null ? Origin.SYSTEM : origin;
        long id = Ids.next();
        Instant sentAt = clock.instant();
        // 先登记时间线再发：现场机可能马上就回 9011
        timeline.track(id, mn, cn, payload);
        CompletableFuture<Hj212CommandSender.Result> sent;
        try {
            sent = sender.get();
        } catch (RuntimeException e) {
            timeline.forget(id);
            throw e;
        }
        DeviceRef ref = registry.resolve(mn);
        Session s = access.sessions().get(mn);
        String version = s == null ? null : Versions.name((Integer) s.getAttribute(Hj212CommandSender.ATTR_VERSION));
        records.sent(new CommandStore.NewCommand(id, ref.dauId(), mn, cn, version, payload, o.source().name(),
                o.operator(), sentAt));
        timeline.sent(id, sentAt, payload);
        publish(mn, id, cn, null, "SENT");
        CompletableFuture<CommandResult> result = sent.handle((r, e) -> {
            Instant now = clock.instant();
            if (e == null) {
                CommandResult cr = toResult(id, r);
                Integer qnRtn = r.notified || r.sendTimes == 0 ? null : r.qnRtn;
                Instant accepted = r.qnRtn == Hj212Commands.QN_READY ? timeline.acceptedAt(id, now) : null;
                timeline.finish(id, finalKind(cr, r), finalSummary(r), finalData(r));
                records.finished(new CommandStore.Finished(id, r.qn, cr.status(), qnRtn, r.exeRtn, r.sendTimes,
                        cr.data().size(), null, accepted, now));
                if (cr.success() && raw != null) {
                    records.applied(mn, cn, raw, clockOffset(cn, raw, cr, now));
                }
                publish(mn, id, cn, cr.qn(), cr.status());
                return cr;
            }
            Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
            if (cause instanceof TimeoutException) {
                timeline.finish(id, "TIMEOUT", String.valueOf(cause.getMessage()), null);
                records.finished(new CommandStore.Finished(id, null, "TIMEOUT", null, null, 0, 0,
                        cause.getMessage(), null, now));
                publish(mn, id, cn, null, "TIMEOUT");
                return new CommandResult(id, null, "TIMEOUT", null, null, List.of());
            }
            timeline.finish(id, "ERROR", String.valueOf(cause.getMessage()), null);
            records.finished(new CommandStore.Finished(id, null, "ERROR", null, null, 0, 0,
                    String.valueOf(cause.getMessage()), null, now));
            publish(mn, id, cn, null, "ERROR");
            if (cause instanceof IllegalStateException) {
                // 协议库：设备不在线、没有密钥不能下发 1014……
                throw new CompletionException(new BizException(CommonError.DEVICE_OFFLINE, cause.getMessage()));
            }
            throw cause instanceof RuntimeException re ? new CompletionException(re) : new CompletionException(cause);
        });
        return new Submitted(id, result);
    }

    /** 时间线的最后一步：收到 9012（或 9013 通知应答）记 EXE_RTN；被拒绝的 9011 已经记过，不再记。 */
    private static String finalKind(CommandResult cr, Hj212CommandSender.Result r) {
        if (r.notified || r.exeRtn != null) {
            return "EXE_RTN";
        }
        return null;
    }

    private static String finalSummary(Hj212CommandSender.Result r) {
        return r.notified ? "CN=" + Hj212Commands.NOTIFY_ACK : "ExeRtn=" + r.exeRtn;
    }

    private static Map<String, String> finalData(Hj212CommandSender.Result r) {
        return r.notified ? Map.of("CN", Hj212Commands.NOTIFY_ACK)
                : r.exeRtn == null ? null : Map.of("ExeRtn", String.valueOf(r.exeRtn));
    }

    /**
     * 1011 提取现场机时间（不带 PolId，即数采仪本身）：现场机时间减平台时间，毫秒。现场机时间按协议时区（北京时间）。
     */
    static Long clockOffset(String cn, Map<String, String> params, CommandResult cr, Instant now) {
        if (!Hj212Commands.GET_TIME.equals(cn) || params.containsKey("PolId")) {
            return null;
        }
        for (Map<String, String> d : cr.data()) {
            String t = d.get("SystemTime");
            if (t != null && t.length() >= 14) {
                try {
                    Instant device = LocalDateTime.parse(t.substring(0, 14), SYSTEM_TIME).atZone(GMT8).toInstant();
                    return Duration.between(now, device).toMillis();
                } catch (java.time.format.DateTimeParseException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static CommandResult toResult(long id, Hj212CommandSender.Result r) {
        String status;
        if (r.notified) {
            status = "SUCCESS";
        } else if (r.qnRtn != Hj212Commands.QN_READY) {
            status = "REJECTED";
        } else if (r.exeRtn == null) {
            status = "ACCEPTED";
        } else {
            status = r.exeRtn == Hj212Commands.EXE_SUCCESS ? "SUCCESS"
                    : r.exeRtn == Hj212Commands.EXE_NO_DATA ? "NO_DATA" : "FAILED";
        }
        List<Map<String, String>> data = new ArrayList<>();
        synchronized (r.data) {
            for (Hj212Packet p : r.data) {
                data.add(flatten(p));
            }
        }
        return new CommandResult(id, r.qn, status, r.qnRtn, r.exeRtn, data);
    }

    /** 参数原样，因子字段写成 {@code w01018-Rtd}。 */
    static Map<String, String> flatten(Hj212Packet p) {
        Map<String, String> out = new LinkedHashMap<>(p.getParams());
        p.getFactors().forEach((code, fields) -> fields.forEach((k, v) -> out.put(code + "-" + k, v)));
        return out;
    }

    /** 记录里的参数：新密钥、新密码打码。 */
    static Map<String, String> mask(Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>(params);
        for (String secret : new String[]{"NewSK", "NewPW"}) {
            if (out.containsKey(secret)) {
                out.put(secret, MASKED);
            }
        }
        return out;
    }

    private void publish(String mn, long id, String cn, String qn, String status) {
        bus.publish(new HubEvent.CommandUpdated(registry.resolve(mn), id, cn, qn, status, clock.instant()));
    }
}
