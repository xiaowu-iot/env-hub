package io.github.xiaowuiot.env.integration.push;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PushTargetRepository extends JpaRepository<PushTarget, Long> {

    boolean existsByName(String name);

    boolean existsByNameAndIdNot(String name, Long id);

    List<PushTarget> findByEnabledTrue();
}
