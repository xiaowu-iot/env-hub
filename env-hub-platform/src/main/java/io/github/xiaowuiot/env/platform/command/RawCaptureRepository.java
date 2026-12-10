package io.github.xiaowuiot.env.platform.command;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RawCaptureRepository extends JpaRepository<RawCapture, Long> {

    List<RawCapture> findTop50ByDauIdOrderByStartedAtDesc(Long dauId);
}
