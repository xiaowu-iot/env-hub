package io.github.xiaowuiot.env.ai.log;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface AiCallLogRepository extends JpaRepository<AiCallLog, Long>, JpaSpecificationExecutor<AiCallLog> {

    @Modifying
    @Query("delete from AiCallLog l where l.occurredAt < :before")
    int deleteBefore(@Param("before") Instant before);
}
