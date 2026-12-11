package io.github.xiaowuiot.env.access.command;

import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 命令时间线：一条命令从发出到结束的每一步记进 {@code eh_command_event}，命令中心按时间显示。
 * <ul>
 *   <li>SENT：网关下发时记；之后流水线上看到这条请求第一次写出时绑定 QN（联网激活的 1002 由协议库生成 QN，也这样拿到）</li>
 *   <li>RESENT：同一个 QN 又写出一次（没等到 9011 按设备档案重发）</li>
 *   <li>QN_RTN：收到同 QN 的 9011</li>
 *   <li>DATA：归属到这条命令的回传（同 QN 的参数响应，或者协议库按时间段归属、标了 requested 的历史数据、现场机信息），
 *   每条命令最多记 {@value #MAX_DATA_EVENTS} 条；统计数据只记 DataTime 和因子数，参数类记字段</li>
 *   <li>EXE_RTN / TIMEOUT / ERROR：网关拿到最终结果时记</li>
 * </ul>
 * 收发两头都在 Netty IO 线程上，只改内存、写库排进写库线程（{@link CommandStore} 的实现保证）。
 */
@Slf4j
public final class CommandTimeline {

    static final int MAX_DATA_EVENTS = 200;
    static final long PROGRESS_INTERVAL_MS = 1000;
    static final String HANDLER = "handler";
    static final String NAME = "ehCommandWatch";
    private static final String MASKED = "****************";

    /** 一条进行中的命令。 */
    static final class Tracked {
        final long id;
        final String mn;
        final String cn;
        volatile String qn;
        final AtomicInteger writes = new AtomicInteger();
        final AtomicInteger data = new AtomicInteger();
        final AtomicBoolean accepted = new AtomicBoolean();
        /** 9011 只记一次 */
        final AtomicBoolean qnRtnLogged = new AtomicBoolean();
        volatile Instant acceptedAt;
        /** 命令从哪条连接发出（第一次写出时记下）：回包只认这条连接上来的 */
        volatile Channel channel;
        /** 上次写 RECEIVING 进度的时间（毫秒） */
        volatile long progressAt;
        /** 提取类命令请求的时段（报文里的 BeginTime / EndTime，yyyyMMddHHmmss），没有为空 */
        final String begin;
        final String end;

        Tracked(long id, String mn, String cn, String begin, String end) {
            this.id = id;
            this.mn = mn;
            this.cn = cn;
            this.begin = begin;
            this.end = end;
        }

        /** 回传数据的 DataTime 落在请求的时段里（含两端）；命令没有时段或回包没有 DataTime 时不限。 */
        boolean covers(String dataTime) {
            if (begin == null || end == null || dataTime == null || dataTime.length() < 14) {
                return true;
            }
            String t = dataTime.substring(0, 14);
            return t.compareTo(begin) >= 0 && t.compareTo(end) <= 0;
        }
    }

    private final CommandStore store;
    private final Clock clock;
    private final Map<Long, Tracked> byId = new ConcurrentHashMap<>();
    private final Map<String, List<Tracked>> byMn = new ConcurrentHashMap<>();
    private final Watch watch = new Watch();

    public CommandTimeline(CommandStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /** 网关下发前登记（要在写出之前，回包可能马上就到）。 */
    void track(long id, String mn, String cn) {
        track(id, mn, cn, null);
    }

    /** @param params 下发参数（取 BeginTime / EndTime 判断回传数据的归属），没有为空 */
    void track(long id, String mn, String cn, Map<String, String> params) {
        Tracked t = new Tracked(id, mn, cn, protocolTime(params, "BeginTime"), protocolTime(params, "EndTime"));
        byId.put(id, t);
        byMn.computeIfAbsent(mn, k -> new CopyOnWriteArrayList<>()).add(t);
    }

    private static String protocolTime(Map<String, String> params, String key) {
        String v = params == null ? null : params.get(key);
        return v == null || v.length() < 14 ? null : v.substring(0, 14);
    }

    /**
     * 一条上行数据归哪条命令（标准附录 C 的应答流程）：同 QN 的回包直接归它；协议库按时段归属、标了 requested 的新 QN 回包，
     * 归同设备、同 CN、已收到 9011（ACCEPTED / RECEIVING）且 DataTime 落在请求时段内的那条，有几条时取 QN 最新的。
     * 在 IO 线程上调用，只读内存。
     *
     * @return 命令记录 ID，归不上为空
     */
    public Long owner(Hj212Packet p) {
        String cn = p.getCn();
        String mn = p.getMn();
        if (cn == null || mn == null || byMn.isEmpty()) {
            return null;
        }
        Tracked t = byQn(mn, p.getQn());
        if (t != null) {
            return t.cn.equals(cn) ? t.id : null;
        }
        if (!p.isRequested()) {
            return null;
        }
        List<Tracked> list = byMn.get(mn);
        if (list == null) {
            return null;
        }
        String dataTime = p.getParam("DataTime");
        Tracked best = null;
        for (Tracked x : list) {
            if (x.cn.equals(cn) && x.qn != null && x.accepted.get() && x.covers(dataTime)
                    && (best == null || x.qn.compareTo(best.qn) > 0)) {
                best = x;
            }
        }
        return best == null ? null : best.id;
    }

    /** 命令发出去了（命令记录已插入）：记 SENT，时间用发出时刻（排在 9011 之前）。 */
    void sent(long id, Instant at, Map<String, String> maskedParams) {
        Tracked t = byId.get(id);
        store.event(new CommandStore.Event(id, at, "SENT", "CN=" + (t == null ? "" : t.cn), maskedParams));
    }

    /** 没发出去（同步校验就失败了）：不再跟踪，什么也不记。 */
    void forget(long id) {
        untrack(id);
    }

    /** 收到 9011 准备执行的时间，没收到给 fallback。 */
    Instant acceptedAt(long id, Instant fallback) {
        Tracked t = byId.get(id);
        return t != null && t.acceptedAt != null ? t.acceptedAt : fallback;
    }

    /** 命令结束：记最后一步（kind 为空时不记），不再跟踪。 */
    void finish(long id, String kind, String summary, Map<String, String> data) {
        untrack(id);
        if (kind != null) {
            store.event(new CommandStore.Event(id, clock.instant(), kind, summary, data));
        }
    }

    private void untrack(long id) {
        Tracked t = byId.remove(id);
        if (t != null) {
            List<Tracked> list = byMn.get(t.mn);
            if (list != null) {
                list.remove(t);
                if (list.isEmpty()) {
                    byMn.remove(t.mn, list);
                }
            }
        }
    }

    /** 这条命令收到过几条回传数据（含超过上限没记进时间线的）。 */
    int dataCount(long id) {
        Tracked t = byId.get(id);
        return t == null ? 0 : t.data.get();
    }

    int tracking() {
        return byId.size();
    }

    /** 连接建立时插进流水线（协议库的业务处理器之前）。 */
    public void install(ChannelPipeline p) {
        if (p.get(HANDLER) != null && p.get(NAME) == null) {
            p.addBefore(HANDLER, NAME, watch);
        }
    }

    private Tracked byQn(String mn, String qn) {
        List<Tracked> list = mn == null ? null : byMn.get(mn);
        if (list == null || qn == null) {
            return null;
        }
        for (Tracked t : list) {
            if (qn.equals(t.qn)) {
                return t;
            }
        }
        return null;
    }

    /** 平台写出的请求：没绑定 QN 的同 MN、同 CN 命令按登记顺序绑上第一个。 */
    private Tracked bind(Hj212Packet p) {
        Tracked found = byQn(p.getMn(), p.getQn());
        if (found != null) {
            return found;
        }
        List<Tracked> list = byMn.get(p.getMn());
        if (list == null) {
            return null;
        }
        for (Tracked t : list) {
            if (t.qn == null && t.cn.equals(p.getCn())) {
                synchronized (t) {
                    if (t.qn == null) {
                        t.qn = p.getQn();
                        return t;
                    }
                }
            }
        }
        return null;
    }

    /** 协议库归属给某条命令的新 QN 回包（标了 requested）：同 MN、同 CN、已收到 9011 的，取 QN 最新的。 */
    private Tracked latest(String mn, String cn) {
        List<Tracked> list = byMn.get(mn);
        Tracked best = null;
        if (list != null) {
            for (Tracked t : list) {
                if (t.cn.equals(cn) && t.qn != null && t.accepted.get()
                        && (best == null || t.qn.compareTo(best.qn) > 0)) {
                    best = t;
                }
            }
        }
        return best;
    }

    /**
     * 这一帧能不能算到这条命令上：只认命令发出的那条连接（协议库也只认那条连接上来的 9011 / 9012）。
     * 别的连接（密码错的、冒用 MN 的）发来同 QN 的 9011、回包一律不记，免得往命令记录里写假结果、每帧写一次库。
     * 联网激活的 1002：现场机用新 MN 回 9011 时这条连接上还没有新 MN 的会话，所以按连接认、不按会话认。
     */
    static boolean fromCommandConnection(Tracked t, Channel ch) {
        Channel sentOn = t.channel;
        return sentOn != null && sentOn == ch;
    }

    private void onUp(Hj212Packet p, Channel ch) {
        String cn = p.getCn();
        if (cn == null || byMn.isEmpty()) {
            return;
        }
        if (Hj212Commands.REQUEST_ACK.equals(cn)) {
            Tracked t = byQn(p.getMn(), p.getQn());
            if (t != null && fromCommandConnection(t, ch) && t.qnRtnLogged.compareAndSet(false, true)) {
                String rtn = p.getParam("QnRtn");
                Instant now = clock.instant();
                boolean ready = String.valueOf(Hj212Commands.QN_READY).equals(rtn == null ? null : rtn.trim());
                if (ready && t.accepted.compareAndSet(false, true)) {
                    t.acceptedAt = now;
                    store.progress(new CommandStore.Progress(t.id, t.qn, "ACCEPTED", 1, t.data.get(), now));
                }
                store.event(new CommandStore.Event(t.id, now, "QN_RTN", "QnRtn=" + rtn, Map.of("QnRtn",
                        rtn == null ? "" : rtn)));
            }
            return;
        }
        if (cn.startsWith("90")) {
            return;
        }
        Tracked t = byQn(p.getMn(), p.getQn());
        if (t == null && p.isRequested()) {
            t = latest(p.getMn(), cn);
        }
        if (t == null || !t.cn.equals(cn) || !fromCommandConnection(t, ch)) {
            return;
        }
        int n = t.data.incrementAndGet();
        long now = clock.millis();
        if (n == 1 || now - t.progressAt >= PROGRESS_INTERVAL_MS) {
            // 回包很多时进度合并着写：每条命令每秒最多写一次（结束时命令记录里有最终条数）
            t.progressAt = now;
            store.progress(new CommandStore.Progress(t.id, t.qn, "RECEIVING", null, n, t.acceptedAt));
        }
        if (n <= MAX_DATA_EVENTS) {
            store.event(new CommandStore.Event(t.id, clock.instant(), "DATA", dataSummary(p), dataFields(p)));
        }
    }

    private void onDown(Hj212Packet p, Channel ch) {
        if (p.getCn() == null || p.getCn().startsWith("90") || byMn.isEmpty()) {
            return;
        }
        Tracked t = bind(p);
        if (t != null && t.channel == null) {
            t.channel = ch;
        }
        if (t != null && t.writes.incrementAndGet() > 1) {
            store.event(new CommandStore.Event(t.id, clock.instant(), "RESENT", "QN=" + t.qn + " #" + t.writes.get(),
                    Map.of("attempt", String.valueOf(t.writes.get()))));
        }
    }

    /** 统计数据记 DataTime 和因子数，参数类（没有因子）记 DataTime 以外的字段个数。 */
    static String dataSummary(Hj212Packet p) {
        String time = p.getParam("DataTime");
        int factors = p.getFactors().size();
        StringBuilder sb = new StringBuilder("CN=").append(p.getCn());
        if (time != null) {
            sb.append(" DataTime=").append(time);
        }
        if (factors > 0) {
            sb.append(" factors=").append(factors);
        }
        return sb.toString();
    }

    static Map<String, String> dataFields(Hj212Packet p) {
        Map<String, String> out = new LinkedHashMap<>();
        if (p.getParam("DataTime") != null) {
            out.put("DataTime", p.getParam("DataTime"));
        }
        if (!p.getFactors().isEmpty()) {
            out.put("factors", String.valueOf(p.getFactors().size()));
            if (p.getParam("PolId") != null) {
                out.put("PolId", p.getParam("PolId"));
            }
            // 现场机信息（3020 的 i 编码）、设备标识（3019 的 SN）这类只有一两项的，把值也记下
            if (p.getFactors().size() <= 3) {
                p.getFactors().forEach((code, fields) -> fields.forEach((k, v) -> out.put(code + "-" + k, v)));
            }
        } else {
            p.getParams().forEach((k, v) -> {
                if (!"DataTime".equals(k)) {
                    out.put(k, "NewPW".equals(k) || "NewSK".equals(k) ? MASKED : v);
                }
            });
        }
        return out;
    }

    /**
     * 流水线上看收发（业务处理器之前）。9011 在交给协议库之前记（被拒绝时协议库马上结束命令）；
     * 回传数据等协议库处理完（归属、标 requested）再看。
     */
    @ChannelHandler.Sharable
    final class Watch extends ChannelDuplexHandler {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            Hj212Packet p = msg instanceof Hj212Packet x ? x : null;
            boolean ack = p != null && Hj212Commands.REQUEST_ACK.equals(p.getCn());
            if (ack) {
                observe(p, ctx.channel());
            }
            ctx.fireChannelRead(msg);
            if (p != null && !ack) {
                observe(p, ctx.channel());
            }
        }

        private void observe(Hj212Packet p, Channel ch) {
            try {
                onUp(p, ch);
            } catch (RuntimeException e) {
                log.debug("记录命令时间线失败", e);
            }
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (msg instanceof Hj212Packet p) {
                try {
                    onDown(p, ctx.channel());
                } catch (RuntimeException e) {
                    log.debug("记录命令时间线失败", e);
                }
            }
            ctx.write(msg, promise);
        }
    }
}
