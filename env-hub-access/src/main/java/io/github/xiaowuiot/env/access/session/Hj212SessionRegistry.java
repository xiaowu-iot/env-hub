package io.github.xiaowuiot.env.access.session;

import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.device.SessionRegistry;
import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.codec.session.SessionManager;

import java.util.Collection;
import java.util.List;

/**
 * 单机的会话登记表（core {@link SessionRegistry} 的实现）：直接读接入服务的会话，同一 MN 可能有多条连接。
 */
public class Hj212SessionRegistry implements SessionRegistry {

    private final Hj212AccessService access;

    public Hj212SessionRegistry(Hj212AccessService access) {
        this.access = access;
    }

    @Override
    public List<DeviceSession> find(String mn) {
        return access.sessions().sessionsOf(mn).stream().map(access::toDeviceSession).toList();
    }

    @Override
    public Collection<DeviceSession> all() {
        return access.sessions().all().stream().map(access::toDeviceSession).toList();
    }

    @Override
    public int count() {
        return access.sessions().size();
    }

    @Override
    public boolean disconnect(String mn, String reason) {
        List<Session> list = access.sessions().sessionsOf(mn);
        for (Session s : list) {
            SessionManager.closeReason(s.getChannel(), reason);
            s.close();
        }
        return !list.isEmpty();
    }
}
