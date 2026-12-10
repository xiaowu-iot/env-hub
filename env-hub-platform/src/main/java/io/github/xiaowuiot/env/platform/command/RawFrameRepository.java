package io.github.xiaowuiot.env.platform.command;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RawFrameRepository extends JpaRepository<RawFrame, Long> {

    List<RawFrame> findTop5000ByCaptureIdOrderByIdDesc(Long captureId);
}
