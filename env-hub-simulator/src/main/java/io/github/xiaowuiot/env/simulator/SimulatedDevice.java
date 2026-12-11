package io.github.xiaowuiot.env.simulator;

import io.github.xiaowuiot.env.simulator.SimulatorOptions.Scenario;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoop;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.concurrent.ScheduledFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一台模拟数采仪：连上平台后按间隔上报实时、分钟数据（小时、日数据跟着时钟走），2025 版定时发心跳；
 * 应答平台下发的请求（9011 / 数据 / 9012）。报文全部用协议库组包，2025 版按 6.4.4 用 SM4 加密上行数据。
 * <p>
 * 所有状态只在这台设备自己的事件循环线程里读写，不需要加锁。
 */
public final class SimulatedDevice {

    private static final Logger log = LoggerFactory.getLogger(SimulatedDevice.class);
    private static final ZoneId GMT8 = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final DateTimeFormatter QN = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final int MAX_BACKLOG = 10_000;
    /**
     * 一条提取历史数据命令最多回多少条。平台补采一条命令最多 2 小时分钟数据（120 条）、24 条小时数据、31 条日数据，
     * 这里留足余量；超过的不回数据，9012 回 ExeRtn=3（命令请求条件错误）。
     */
    static final int MAX_FETCH = 1500;
    /** 1064 允许的分钟数据间隔（分钟），HJ 212—2017 / 2025 的 MinInterval 取值 */
    private static final java.util.Set<Integer> MIN_INTERVALS = java.util.Set.of(1, 2, 3, 4, 5, 6, 10, 12, 15, 20, 30);

    private final SimulatorOptions opt;
    private final EventLoop loop;
    private final ValueGenerator values;
    private final int versionCode;
    private final String st;
    private final String hardwareSn;
    private final Deque<Hj212Packet> backlog = new ArrayDeque<>();
    private final List<ScheduledFuture<?>> tasks = new ArrayList<>();

    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong dataAcks = new AtomicLong();
    private final AtomicLong notifyAcks = new AtomicLong();
    private final AtomicLong commands = new AtomicLong();
    private final AtomicLong refilled = new AtomicLong();

    private volatile String mn;
    /** 访问密码：平台下发 1072 执行成功后换成新的 */
    private volatile String password;
    private volatile byte[] key;
    private volatile byte[] previousKey;
    private volatile Channel channel;
    private volatile boolean running;
    private volatile boolean forcedOffline;
    private int rtdInterval;
    private int minuteInterval;
    private ScheduledFuture<?> rtdTask;
    private ScheduledFuture<?> minuteTask;
    private long lastQn;
    private LocalDateTime lastHour;
    private LocalDateTime lastDay;

    SimulatedDevice(SimulatorOptions opt, int index, EventLoop loop, String key) {
        this.opt = opt;
        this.loop = loop;
        this.versionCode = opt.versionCode();
        this.st = opt.stOrDefault();
        this.values = new ValueGenerator(opt.medium(), opt.scenario(), versionCode);
        this.mn = opt.activate() ? "" : opt.mnOf(index);
        this.password = opt.password();
        this.hardwareSn = "6970000000001SIM" + String.format("%08d", index + 1);
        this.key = key == null ? null : key.getBytes(StandardCharsets.US_ASCII);
        this.rtdInterval = opt.rtdIntervalSeconds();
        this.minuteInterval = opt.minuteIntervalSeconds();
    }

    // ---------------- 状态（给命令行统计和测试用） ----------------

    /** 当前 MN；等激活时为空字符串。 */
    public String mn() {
        return mn;
    }

    /** 现在用的访问密码。 */
    public String password() {
        return password;
    }

    /** 1001 里上报的硬件序号（i23005）。 */
    public String hardwareSn() {
        return hardwareSn;
    }

    public boolean connected() {
        Channel ch = channel;
        return ch != null && ch.isActive();
    }

    public boolean activated() {
        return !mn.isEmpty();
    }

    /** 发出的上行报文数。 */
    public long sent() {
        return sent.get();
    }

    /** 收到的数据应答 9014。 */
    public long dataAcks() {
        return dataAcks.get();
    }

    /** 收到的通知应答 9013。 */
    public long notifyAcks() {
        return notifyAcks.get();
    }

    /** 处理过的平台请求。 */
    public long commands() {
        return commands.get();
    }

    /** 重连后补传的报文数。 */
    public long refilled() {
        return refilled.get();
    }

    /** 现在的实时数据上报间隔（秒），平台下发 1062 后会变。 */
    public int rtdIntervalSeconds() {
        return rtdInterval;
    }

    /** 现在的分钟数据上报间隔（秒），平台下发 1064 后会变。 */
    public int minuteIntervalSeconds() {
        return minuteInterval;
    }

    // ---------------- 生命周期 ----------------

    void start() {
        loop.execute(() -> {
            running = true;
            connect();
            rtdTask = schedule(this::rtdTick, rtdInterval);
            minuteTask = schedule(this::minuteTick, minuteInterval);
            if (versionCode == 2 && opt.heartbeatSeconds() > 0) {
                schedule(this::heartbeat, opt.heartbeatSeconds());
            }
            if (opt.activate()) {
                schedule(this::requestActivation, 30);
            }
            if (opt.scenario() == Scenario.OFFLINE) {
                loop.schedule(this::goOffline, opt.offlineAfterSeconds(), TimeUnit.SECONDS);
            }
        });
    }

    void stop() {
        loop.execute(() -> {
            running = false;
            tasks.forEach(t -> t.cancel(false));
            tasks.clear();
            Channel ch = channel;
            if (ch != null) {
                ch.close();
            }
        });
    }

    private ScheduledFuture<?> schedule(Runnable task, int seconds) {
        ScheduledFuture<?> f = loop.scheduleAtFixedRate(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                log.warn("{} task failed", name(), e);
            }
        }, seconds, seconds, TimeUnit.SECONDS);
        tasks.add(f);
        return f;
    }

    private void connect() {
        if (!running || forcedOffline) {
            return;
        }
        Bootstrap b = new Bootstrap()
                .group(loop)
                .channel(NioSocketChannel.class)
                .option(ChannelOption.TCP_NODELAY, true)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        Hj212Codecs.addTo(ch.pipeline(), SimulatedDevice.this::keys, Hj212Codecs.Role.DEVICE,
                                Hj212Codecs.PlaintextPolicy.ACCEPT_WITH_ANOMALY);
                        ch.pipeline().addLast(new Inbound());
                    }
                });
        b.connect(opt.host(), opt.port()).addListener(f -> {
            if (!f.isSuccess()) {
                log.info("{} cannot connect to {}:{}, retry in {}s", name(), opt.host(), opt.port(),
                        opt.reconnectSeconds());
                loop.schedule(this::connect, opt.reconnectSeconds(), TimeUnit.SECONDS);
                return;
            }
            Channel ch = ((io.netty.channel.ChannelFuture) f).channel();
            channel = ch;
            log.info("{} connected {}", name(), ch.localAddress());
            ch.closeFuture().addListener(x -> onDisconnected());
            if (activated()) {
                flushBacklog();
            } else {
                requestActivation();
            }
        });
    }

    private void onDisconnected() {
        channel = null;
        if (!running) {
            return;
        }
        log.info("{} disconnected", name());
        if (!forcedOffline) {
            loop.schedule(this::connect, opt.reconnectSeconds(), TimeUnit.SECONDS);
        }
    }

    /** 断线场景：断开一段时间，期间的数据留着，重连后补传。 */
    private void goOffline() {
        if (!running) {
            return;
        }
        forcedOffline = true;
        log.info("{} going offline for {}s (scenario)", name(), opt.offlineSeconds());
        Channel ch = channel;
        if (ch != null) {
            ch.close();
        }
        loop.schedule(() -> {
            forcedOffline = false;
            connect();
            loop.schedule(this::goOffline, opt.offlineAfterSeconds(), TimeUnit.SECONDS);
        }, opt.offlineSeconds(), TimeUnit.SECONDS);
    }

    // ---------------- 上行 ----------------

    private void rtdTick() {
        if (!activated()) {
            return;
        }
        Hj212Packet p = data(Hj212Commands.REALTIME, LocalDateTime.now(GMT8).truncatedTo(ChronoUnit.SECONDS));
        values.realtime().forEach((code, fields) -> fields.forEach((k, v) -> p.putFactor(code, k, v)));
        upload(p);
    }

    private void minuteTick() {
        if (!activated()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(GMT8);
        // DataTime 是时段开始时间：上一分钟
        LocalDateTime minute = now.truncatedTo(ChronoUnit.MINUTES).minusMinutes(1);
        upload(statistics(Hj212Commands.MINUTE, minute, 60));
        LocalDateTime hour = now.truncatedTo(ChronoUnit.HOURS).minusHours(1);
        if (lastHour == null) {
            lastHour = hour;
        } else if (hour.isAfter(lastHour)) {
            lastHour = hour;
            upload(statistics(Hj212Commands.HOUR, hour, 3600));
        }
        LocalDateTime day = now.truncatedTo(ChronoUnit.DAYS).minusDays(1);
        if (lastDay == null) {
            lastDay = day;
        } else if (day.isAfter(lastDay)) {
            lastDay = day;
            upload(statistics(Hj212Commands.DAY, day, 86400));
        }
    }

    private Hj212Packet statistics(String cn, LocalDateTime dataTime, long seconds) {
        Hj212Packet p = data(cn, dataTime);
        values.statistics(seconds).forEach((code, fields) -> fields.forEach((k, v) -> p.putFactor(code, k, v)));
        return p;
    }

    private void heartbeat() {
        if (activated() && connected() && !forcedOffline) {
            write(base("9015", Hj212Packet.ST_SYSTEM).setFlag(versionCode << 2 | Hj212Packet.FLAG_NEED_ACK));
        }
    }

    /** 2025 版没激活：上传硬件序号 1001（附录 C.2），平台回 9013，等管理员赋码后下发 1002。 */
    private void requestActivation() {
        if (activated() || !connected()) {
            return;
        }
        Hj212Packet p = base(Hj212Commands.HARDWARE_SN, st).setFlag(versionCode << 2 | Hj212Packet.FLAG_NEED_ACK)
                .putFactor("i23005", "Info", hardwareSn)
                .putFactor("i23006", "Info", "A800200A" + hardwareSn.substring(hardwareSn.length() - 4))
                .putFactor("i23007", "Info", "E86A643C" + hardwareSn.substring(hardwareSn.length() - 4));
        log.info("{} sending 1001 hardware SN {}, waiting for activation", name(), hardwareSn);
        write(p);
    }

    private Hj212Packet data(String cn, LocalDateTime dataTime) {
        return base(cn, st).setFlag(versionCode << 2 | Hj212Packet.FLAG_NEED_ACK).putParam("DataTime",
                dataTime.format(TIME));
    }

    private Hj212Packet base(String cn, String systemCode) {
        return new Hj212Packet().setQn(nextQn()).setSt(systemCode).setCn(cn).setPw(password).setMn(mn);
    }

    /** 上报数据：在线就发，断线就缓存，重连后补传。 */
    private void upload(Hj212Packet p) {
        if (connected() && !forcedOffline) {
            write(p);
            return;
        }
        if (backlog.size() >= MAX_BACKLOG) {
            backlog.pollFirst();
        }
        backlog.addLast(p);
    }

    private void flushBacklog() {
        int n = 0;
        while (!backlog.isEmpty() && connected()) {
            Hj212Packet p = backlog.pollFirst();
            // 2025 版补传带 RF=1（表 4）；之前的版本没有这个标志，原样重发
            if (versionCode == 2) {
                p.setRefill(true);
            }
            write(p);
            n++;
        }
        if (n > 0) {
            refilled.addAndGet(n);
            log.info("{} resent {} cached packets", name(), n);
        }
    }

    private void write(Hj212Packet p) {
        Channel ch = channel;
        if (ch == null || !ch.isActive()) {
            return;
        }
        if (versionCode == 2 && opt.encrypt() && key != null
                && Hj212Crypto.mustEncrypt(p.getCn(), Hj212Crypto.Direction.UPLINK, versionCode)) {
            p.encryptWith(key);
        }
        ch.writeAndFlush(p);
        sent.incrementAndGet();
    }

    // ---------------- 下行 ----------------

    private final class Inbound extends SimpleChannelInboundHandler<Hj212Packet> {
        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Hj212Packet p) {
            String cn = p.getCn();
            if (Hj212Packet.CN_DATA_ACK.equals(cn)) {
                dataAcks.incrementAndGet();
                return;
            }
            if (Hj212Packet.CN_NOTIFY_ACK.equals(cn)) {
                notifyAcks.incrementAndGet();
                return;
            }
            commands.incrementAndGet();
            onRequest(p);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            log.info("{} connection error: {}", name(), cause.toString());
            ctx.close();
        }
    }

    private void onRequest(Hj212Packet req) {
        String cn = req.getCn();
        switch (cn) {
            case Hj212Commands.SET_MN -> {
                // 1002：用新 MN 回 9011、9012（附录 C.3），之后按新 MN 上报
                if (!hardwareSn.equals(infoOf(req, "i23005"))) {
                    replyQn(req, 2);
                    return;
                }
                mn = req.getMn();
                replyQn(req, 1);
                replyExe(req, 1);
                log.info("{} activated, MN={}", name(), mn);
                flushBacklog();
            }
            case Hj212Commands.GET_TIME -> {
                replyQn(req, 1);
                Hj212Packet data = req.dataReply();
                if (req.getParam("PolId") != null) {
                    data.putParam("PolId", req.getParam("PolId"));
                }
                data.putParam("SystemTime", LocalDateTime.now(GMT8).format(TIME));
                write(data);
                replyExe(req, 1);
            }
            case Hj212Commands.GET_RTD_INTERVAL, Hj212Commands.GET_MIN_INTERVAL -> {
                replyQn(req, 1);
                Hj212Packet data = req.dataReply();
                if (Hj212Commands.GET_RTD_INTERVAL.equals(cn)) {
                    data.putParam("RtdInterval", Integer.toString(rtdInterval));
                } else {
                    data.putParam("MinInterval", Integer.toString(Math.max(1, minuteInterval / 60)));
                }
                write(data);
                replyExe(req, 1);
            }
            case Hj212Commands.SET_RTD_INTERVAL -> {
                // 1062：秒，2017 是 30~3600，2025 放宽到 1~3600；改完马上按新间隔上报
                replyQn(req, 1);
                int seconds = parseInt(req.getParam("RtdInterval"), -1);
                if (seconds < (versionCode == 2 ? 1 : 30) || seconds > 3600) {
                    replyExe(req, 3);
                    return;
                }
                rtdInterval = seconds;
                rtdTask = reschedule(rtdTask, this::rtdTick, rtdInterval);
                replyExe(req, 1);
                log.info("{} real-time data interval set to {}s", name(), rtdInterval);
            }
            case Hj212Commands.SET_MIN_INTERVAL -> {
                // 1064：分钟，只能取标准列出的几个值；改完马上按新间隔上报
                replyQn(req, 1);
                int minutes = parseInt(req.getParam("MinInterval"), -1);
                if (!MIN_INTERVALS.contains(minutes)) {
                    replyExe(req, 3);
                    return;
                }
                minuteInterval = minutes * 60;
                minuteTask = reschedule(minuteTask, this::minuteTick, minuteInterval);
                replyExe(req, 1);
                log.info("{} minute data interval set to {} min", name(), minutes);
            }
            case Hj212Commands.SET_PASSWORD -> {
                // 1072：回 9011、9012 之后改用新密码上报（9011、9012 还带着原来的密码）
                String newPw = req.getParam("NewPW");
                if (newPw == null || newPw.isEmpty()) {
                    replyQn(req, 2);
                    return;
                }
                replyQn(req, 1);
                replyExe(req, 1);
                password = newPw;
                log.info("{} switched to the new access password", name());
            }
            case Hj212Commands.SECRET_KEY -> {
                // 1014：平台用旧密钥加密下发新密钥（附录 C.8），执行成功后换用新密钥
                String newKey = req.getParam("NewSK");
                if (newKey == null || newKey.length() != Hj212Crypto.KEY_LENGTH) {
                    replyQn(req, 2);
                    return;
                }
                replyQn(req, 1);
                replyExe(req, 1);
                previousKey = key;
                key = newKey.getBytes(StandardCharsets.US_ASCII);
                log.info("{} switched to the new key", name());
            }
            case Hj212Commands.MINUTE, Hj212Commands.HOUR, Hj212Commands.DAY -> fetch(req);
            default -> {
                // 其他命令：接受并报告执行成功
                replyQn(req, 1);
                replyExe(req, 1);
            }
        }
    }

    /** 换掉一个定时上报任务的间隔：取消旧的，按新间隔重新排（停止后不再排）。 */
    private ScheduledFuture<?> reschedule(ScheduledFuture<?> old, Runnable task, int seconds) {
        if (old != null) {
            old.cancel(false);
            tasks.remove(old);
        }
        return running ? schedule(task, seconds) : null;
    }

    /**
     * 提取历史数据：BeginTime~EndTime 内每个时段一条（每条新 QN），最后 9012。时段数超过 {@value #MAX_FETCH} 的
     * 不回数据，9012 回 ExeRtn=3，让平台缩小时间段再取。
     */
    private void fetch(Hj212Packet req) {
        LocalDateTime begin = parseTime(req.getParam("BeginTime"));
        LocalDateTime end = parseTime(req.getParam("EndTime"));
        if (begin == null || end == null || end.isBefore(begin)) {
            replyQn(req, 2);
            return;
        }
        replyQn(req, 1);
        Duration step = switch (req.getCn()) {
            case Hj212Commands.HOUR -> Duration.ofHours(1);
            case Hj212Commands.DAY -> Duration.ofDays(1);
            default -> Duration.ofMinutes(1);
        };
        long periods = Duration.between(begin, end).toSeconds() / step.toSeconds() + 1;
        if (periods > MAX_FETCH) {
            log.info("{} {} asks for {} periods, more than {}: rejected", name(), req.getCn(), periods, MAX_FETCH);
            replyExe(req, 3);
            return;
        }
        int n = 0;
        for (LocalDateTime t = begin; !t.isAfter(end); t = t.plus(step), n++) {
            write(statistics(req.getCn(), t, step.toSeconds()));
        }
        replyExe(req, n > 0 ? 1 : 100);
    }

    private void replyQn(Hj212Packet req, int qnRtn) {
        if (req.needAck()) {
            write(req.reply(Hj212Packet.CN_REQUEST_ACK).putParam("QnRtn", Integer.toString(qnRtn)));
        }
    }

    private void replyExe(Hj212Packet req, int exeRtn) {
        write(req.reply(Hj212Packet.CN_EXEC_RESULT).putParam("ExeRtn", Integer.toString(exeRtn)));
    }

    // ---------------- 工具 ----------------

    private List<byte[]> keys(String ignored) {
        List<byte[]> out = new ArrayList<>(2);
        if (key != null) {
            out.add(key);
        }
        if (previousKey != null) {
            out.add(previousKey);
        }
        return out;
    }

    private String nextQn() {
        long now = LocalDateTime.now(GMT8).atZone(GMT8).toInstant().toEpochMilli();
        lastQn = Math.max(lastQn + 1, now);
        return java.time.Instant.ofEpochMilli(lastQn).atZone(GMT8).format(QN);
    }

    private static String infoOf(Hj212Packet p, String code) {
        Map<String, String> f = p.getFactors().get(code);
        return f == null ? null : f.get("Info");
    }

    private static LocalDateTime parseTime(String s) {
        if (s == null || s.length() < 14) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.substring(0, 14), TIME);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static int parseInt(String s, int fallback) {
        try {
            return s == null ? fallback : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private String name() {
        return activated() ? mn : "[" + hardwareSn + "]";
    }

    @Override
    public String toString() {
        return name() + " connected=" + connected() + " sent=" + sent + " 9014=" + dataAcks + " 9013=" + notifyAcks
                + " requests=" + commands + " refilled=" + refilled;
    }
}
