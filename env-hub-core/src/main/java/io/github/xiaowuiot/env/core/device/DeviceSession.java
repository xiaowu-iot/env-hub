package io.github.xiaowuiot.env.core.device;

import java.time.Instant;

/**
 * 一条在线的数采仪连接。同一个 MN 可以同时有多条连接（数采仪多链路、重连交叠时）。
 *
 * @param connectionId    连接标识，同一 MN 的多条连接靠它区分
 * @param mn              数采仪编码，待激活时为空字符串
 * @param protocolVersion 协议版本：2005 / 2017 / 2025
 * @param encrypted       这条连接上的报文是否加密（2025 SM4）
 * @param nodeId          所在接入节点
 * @param remoteAddress   数采仪地址 ip:port
 * @param connectedAt     连接时间
 * @param lastActiveAt    最后一次收到数据的时间
 */
public record DeviceSession(String connectionId, String mn, String protocolVersion, boolean encrypted, String nodeId,
                            String remoteAddress, Instant connectedAt, Instant lastActiveAt) {
}
