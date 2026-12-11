package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.integration.IntegrationProperties;
import io.github.xiaowuiot.env.integration.support.Backoff;
import io.github.xiaowuiot.env.integration.support.OutboundGuard;
import io.netty.channel.EventLoopGroup;

import java.time.Clock;
import java.time.ZoneId;

/**
 * 各上级平台运行时共用的东西。
 *
 * @param protocolZone 报文里时间的时区（北京时间）
 * @param keys         上级 1014 换钥后保存新密钥
 */
record ForwardContext(IntegrationProperties.Forward props, OutboxStore store, HistoryReader history,
                      ForwardDevices devices, OutboundGuard guard, EventLoopGroup group, Clock clock,
                      ZoneId protocolZone, QnGenerator qn, Backoff reconnectBackoff, Backoff retryBackoff,
                      KeyStore keys) {

    /** 上级下发新密钥（1014）后写库。 */
    interface KeyStore {
        /** @return 写库成功 */
        boolean saveUpstreamKey(long bindingId, String newKey, String skCreateTime);
    }
}
