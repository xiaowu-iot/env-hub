package io.github.xiaowuiot.env.ai.mcp;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface McpKeyRepository extends JpaRepository<McpKey, Long> {

    Optional<McpKey> findByKeyHash(String keyHash);

    List<McpKey> findAllByOrderByIdDesc();

    boolean existsByOrgId(long orgId);

    /** 只更新最后使用时间，不碰版本号：和管理操作并发时不制造乐观锁冲突。 */
    @Modifying
    @Query("update McpKey k set k.lastUsedAt = :at where k.id = :id")
    int touch(@Param("id") long id, @Param("at") Instant at);
}
