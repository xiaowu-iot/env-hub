package io.github.xiaowuiot.env.ai.log;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface AiToolLogRepository extends JpaRepository<AiToolLog, Long>, JpaSpecificationExecutor<AiToolLog> {

    @Modifying
    @Query("delete from AiToolLog l where l.occurredAt < :before")
    int deleteBefore(@Param("before") Instant before);
}
