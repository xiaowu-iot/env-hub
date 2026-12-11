package io.github.xiaowuiot.env.ai.agent.action;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface PendingActionRepository extends JpaRepository<PendingAction, Long>, JpaSpecificationExecutor<PendingAction> {

    List<PendingAction> findByRefKeyAndStatusIn(String refKey, Collection<PendingAction.Status> statuses);

    boolean existsByRefKey(String refKey);

    @Modifying
    @Query("update PendingAction a set a.status = :expired, a.updatedAt = :now, a.version = a.version + 1 "
            + "where a.status = :pending and a.expiresAt < :now")
    int expire(@Param("now") Instant now, @Param("pending") PendingAction.Status pending,
               @Param("expired") PendingAction.Status expired);

    /** 执行中被打断（进程重启）的动作标成失败：只动这个进程启动之前就进入执行中的。 */
    @Modifying
    @Query("update PendingAction a set a.status = :failed, a.success = false, a.result = :result, "
            + "a.decidedAt = :now, a.updatedAt = :now, a.version = a.version + 1 "
            + "where a.status = :executing and a.updatedAt < :before")
    int failInterrupted(@Param("before") Instant before, @Param("now") Instant now, @Param("result") String result,
                        @Param("executing") PendingAction.Status executing,
                        @Param("failed") PendingAction.Status failed);
}
