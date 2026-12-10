package io.github.xiaowuiot.env.platform.command;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface RawCaptureRepository extends JpaRepository<RawCapture, Long> {

    List<RawCapture> findTop50ByDauIdOrderByStartedAtDesc(Long dauId);

    /** 还没到结束时间的任务（帧数满了的也在内） */
    List<RawCapture> findByDauIdAndEndsAtAfter(Long dauId, Instant now);
}
