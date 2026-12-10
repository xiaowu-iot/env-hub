package io.github.xiaowuiot.env.access.registry;

import java.time.Instant;

/**
 * 未登记的数采仪（按策略进了待审核列表或被拒绝）。
 *
 * @param policy 当时的策略：PENDING / REJECT
 */
public record PendingDevice(String mn, String remoteAddress, String policy, Instant firstSeen, Instant lastSeen,
                            long frameCount) {
}
