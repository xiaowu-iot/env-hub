package io.github.xiaowuiot.env.access.session;

import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.codec.session.SessionManager;
import io.netty.channel.Channel;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 允许同一个 MN 同时有多条连接的会话表。
 * <p>
 * 协议库默认的会话表一个设备号只留一条连接，新连接上来就关掉旧的；但数采仪多链路上报、重连时新旧连接交叠
 * 在现场很常见，关掉旧连接会让数采仪反复重连。这里每个 MN 保留全部连接，下发命令用最近活跃的那条。
 * <p>
 * 上下线通过 {@link Listener} 通知（每条连接各通知一次），不走协议库的 SessionListener 上下线回调。
 */
@Slf4j
public class MultiSessionManager extends SessionManager {

    /** 连接级的上下线。回调在 Netty IO 线程里，不要做耗时操作。 */
    public interface Listener {
        void onOnline(Session session);

        void onOffline(Session session);
    }

    private static final io.github.xiaowuiot.protocol.codec.util.RateLimitedLog SPREAD_LOG =
            new io.github.xiaowuiot.protocol.codec.util.RateLimitedLog(org.slf4j.LoggerFactory.getLogger(MultiSessionManager.class), 60_000);

    private final Map<String, List<Session>> byMn = new ConcurrentHashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final int maxPerMn;

    public MultiSessionManager() {
        this(0);
    }

    /** @param maxPerMn 同一 MN 最多保留几条连接，超了挤掉最久没有报文的；0 表示不限 */
    public MultiSessionManager(int maxPerMn) {
        this.maxPerMn = Math.max(0, maxPerMn);
    }

    public void addSessionListener(Listener listener) {
        listeners.add(listener);
    }

    @Override
    public Session register(String deviceId, String protocol, Channel channel) {
        Session current = channel.attr(Session.KEY).get();
        if (current != null) {
            if (current.getDeviceId().equals(deviceId) && contains(current)) {
                return current;
            }
            unregister(channel);
        }
        Session session = new Session(deviceId, protocol, channel);
        channel.attr(Session.KEY).set(session);
        // 加入列表要和 unregister 里"删空就移除列表"在同一个原子操作里：否则另一条连接同时下线时，
        // 可能把列表从表里移除之后才加进去，新会话就丢了（查不到、下线也不发事件）
        int[] count = {0};
        Session[] evicted = {null};
        byMn.compute(deviceId, (k, list) -> {
            List<Session> l = list != null ? list : new CopyOnWriteArrayList<>();
            if (maxPerMn > 0 && l.size() >= maxPerMn) {
                // 同一 MN 的连接到上限：挤掉最久没有报文的那条（重连时旧连接还没断的、冒用的空连接）
                Session oldest = null;
                for (Session s : l) {
                    if (oldest == null || s.getLastActiveTime() < oldest.getLastActiveTime()) {
                        oldest = s;
                    }
                }
                evicted[0] = oldest;
            }
            l.add(session);
            count[0] = l.size();
            return l;
        });
        if (evicted[0] != null) {
            log.info("数采仪 {} 的连接超过 {} 条，断开最久没有报文的 {}", deviceId, maxPerMn, evicted[0]);
            SessionManager.closeReason(evicted[0].getChannel(), "同一 MN 连接数超过上限");
            evicted[0].getChannel().close();
        }
        log.info("数采仪上线 {}（这个 MN 现有 {} 条连接）", session, count[0]);
        if (count[0] > 1) {
            warnIfSpread(deviceId);
        }
        for (Listener l : listeners) {
            try {
                l.onOnline(session);
            } catch (RuntimeException e) {
                log.warn("上线事件处理失败 {}", session, e);
            }
        }
        return session;
    }

    @Override
    public void unregister(Channel channel) {
        Session session = channel.attr(Session.KEY).getAndSet(null);
        if (session == null) {
            return;
        }
        boolean[] removed = {false};
        byMn.computeIfPresent(session.getDeviceId(), (k, list) -> {
            removed[0] = list.remove(session);
            return list.isEmpty() ? null : list;
        });
        if (!removed[0]) {
            return;
        }
        log.info("数采仪离线 {}", session);
        for (Listener l : listeners) {
            try {
                l.onOffline(session);
            } catch (RuntimeException e) {
                log.warn("离线事件处理失败 {}", session, e);
            }
        }
    }

    /** 最近活跃的一条连接，下发命令用。 */
    @Override
    public Session get(String deviceId) {
        List<Session> list = byMn.get(deviceId);
        if (list == null) {
            return null;
        }
        Session best = null;
        for (Session s : list) {
            if (s.isActive() && (best == null || s.getLastActiveTime() >= best.getLastActiveTime())) {
                best = s;
            }
        }
        return best;
    }

    /** 这个 MN 的全部连接。 */
    public List<Session> sessionsOf(String deviceId) {
        List<Session> list = byMn.get(deviceId);
        return list == null ? List.of() : List.copyOf(list);
    }

    @Override
    public Collection<Session> all() {
        List<Session> out = new ArrayList<>();
        byMn.values().forEach(out::addAll);
        return Collections.unmodifiableList(out);
    }

    @Override
    public int size() {
        int n = 0;
        for (List<Session> list : byMn.values()) {
            n += list.size();
        }
        return n;
    }

    @Override
    public void closeAll() {
        closeAll(null);
    }

    @Override
    public void closeAll(String protocol) {
        for (Session s : all()) {
            if (protocol == null || protocol.equals(s.getProtocol())) {
                s.close();
            }
        }
    }

    /**
     * 同一 MN 的连接来自不同的远端 IP：可能有人抓到明文的 MN、PW 另开连接冒充，打告警日志（改密码、换钥在这种情况下会被拒绝）。
     */
    private void warnIfSpread(String mn) {
        java.util.Set<String> hosts = new java.util.TreeSet<>();
        for (Session s : sessionsOf(mn)) {
            if (s.getChannel().remoteAddress() instanceof java.net.InetSocketAddress a) {
                hosts.add(a.getAddress() != null ? a.getAddress().getHostAddress() : a.getHostString());
            }
        }
        if (hosts.size() > 1) {
            SPREAD_LOG.warn("同一 MN 的连接来自不同地址，可能被冒用", mn + " " + hosts, null);
        }
    }

    private boolean contains(Session s) {
        List<Session> list = byMn.get(s.getDeviceId());
        return list != null && list.contains(s);
    }
}
