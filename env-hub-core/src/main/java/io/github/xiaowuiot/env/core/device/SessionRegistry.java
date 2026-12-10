package io.github.xiaowuiot.env.core.device;

import java.util.Collection;
import java.util.List;

/**
 * 在线会话登记表：MN → 会话。同一 MN 允许多条连接。
 * 单机实现直接读接入服务的会话；集群实现放在共享存储里，记录数采仪连在哪个节点。
 */
public interface SessionRegistry {

    /** 某个 MN 当前的全部连接，不在线返回空列表。 */
    List<DeviceSession> find(String mn);

    default boolean isOnline(String mn) {
        return !find(mn).isEmpty();
    }

    Collection<DeviceSession> all();

    int count();

    /** 主动断开某个 MN 的全部连接（例如档案被删除、停用）。数采仪不在本节点时由实现转发。 */
    boolean disconnect(String mn, String reason);
}
