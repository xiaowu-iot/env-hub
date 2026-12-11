package io.github.xiaowuiot.env.integration.push.outbox;

import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.integration.push.PushMessage;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

/**
 * 推送 outbox：投递不出去的消息落库，按退避时间重发；超过次数标为死信。
 * <p>
 * 集群下多个节点可能同时扫同一个目标，{@link #claimDue} 用「租约」保证一条记录同一时刻只被一个节点发送。
 */
public interface OutboxStore {

    String PENDING = "PENDING";
    String DEAD = "DEAD";

    /** 新消息落库：待重发（内存队列满、熔断、就地重试用完）或直接死信（对端明确拒收）。 */
    void save(List<Entry> entries);

    /**
     * @param message       消息（attempts 为已失败次数）
     * @param dead          直接进死信
     * @param nextAttemptAt 下次重试时间，空表示立即
     * @param error         最近一次错误
     */
    record Entry(PushMessage message, boolean dead, Instant nextAttemptAt, String error) {

        public static Entry pending(PushMessage message, Instant nextAttemptAt, String error) {
            return new Entry(message, false, nextAttemptAt, error);
        }

        public static Entry dead(PushMessage message, String error) {
            return new Entry(message, true, null, error);
        }
    }

    /** 取出到期的待重发消息并加租约，返回本节点拿到的（按 ID 升序，即大致按时间先后）。 */
    List<PushMessage> claimDue(long targetId, Instant now, int limit, Duration lease);

    /** 投递成功，删除。 */
    void delete(Collection<Long> ids);

    /** 又失败了：更新次数和下次重试时间，释放租约。 */
    void reschedule(long id, int attempts, Instant nextAttemptAt, String error);

    /** 释放租约，不计次数（这一轮没轮到发就熔断了）。 */
    void release(Collection<Long> ids);

    void markDead(long id, int attempts, String error);

    /** 待重发（不含死信）的条数。 */
    long countPending(long targetId);

    long countDead(Long targetId);

    default PageResult<DeadLetter> deadLetters(Long targetId, Instant from, Instant to, int page, int size) {
        return deadLetters(targetId, from, to, page, size, null);
    }

    /**
     * 死信，按组织过滤。
     *
     * @param orgIds 只要这些组织的站点的消息（没挂站点的不要）；null 表示不限
     */
    PageResult<DeadLetter> deadLetters(Long targetId, Instant from, Instant to, int page, int size,
                                       Collection<Long> orgIds);

    /**
     * 投递日志（outbox 里的记录：待重发和死信），新的在前。
     *
     * @param status PENDING / DEAD，空表示都要
     * @param from   落库时间不早于
     * @param to     落库时间早于
     */
    default PageResult<Record> page(Long targetId, String status, Instant from, Instant to, int page, int size) {
        return page(targetId, status, from, to, page, size, null);
    }

    /**
     * 投递日志，按组织过滤。
     *
     * @param orgIds 只要这些组织的站点的消息（没挂站点的不要）；null 表示不限
     */
    PageResult<Record> page(Long targetId, String status, Instant from, Instant to, int page, int size,
                            Collection<Long> orgIds);

    /** 单条死信重新投递：次数清零、立即到期。返回是否找到。 */
    boolean redeliver(long id, Instant now);

    /** 按时间段（死信产生时间）批量重新投递，返回条数。 */
    int redeliver(Long targetId, Instant from, Instant to, Instant now);

    /**
     * 立即重试一条：死信次数清零重新排队，待重发的提前到现在。返回所属目标，没找到为空。
     */
    Long retryNow(long id, Instant now);

    /** 删除目标时清理它的全部消息。 */
    int deleteByTarget(long targetId);

    /**
     * 一条死信。
     *
     * @param id        消息 ID
     * @param createdAt 第一次落库时间
     * @param updatedAt 进死信的时间
     */
    record DeadLetter(long id, long targetId, Long subscriptionId, String eventType, String mn, Long siteId,
                      Instant occurredAt, int attempts, String lastError, String payload, Instant createdAt,
                      Instant updatedAt) {
    }

    /**
     * outbox 里的一条记录。
     *
     * @param status        PENDING 待重发 / DEAD 死信
     * @param nextAttemptAt 下次重试时间（死信无意义）
     */
    record Record(long id, long targetId, Long subscriptionId, String eventType, String mn, Long siteId,
                  Instant occurredAt, String status, int attempts, Instant nextAttemptAt, String lastError,
                  String payload, Instant createdAt, Instant updatedAt) {
    }
}
