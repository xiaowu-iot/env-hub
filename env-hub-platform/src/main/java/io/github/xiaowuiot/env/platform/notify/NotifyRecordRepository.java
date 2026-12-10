package io.github.xiaowuiot.env.platform.notify;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface NotifyRecordRepository extends JpaRepository<NotifyRecord, Long>,
        JpaSpecificationExecutor<NotifyRecord> {

    @Modifying
    @Query("delete from NotifyRecord r where r.sentAt < :before")
    int deleteBefore(@Param("before") Instant before);
}
