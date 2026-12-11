package io.github.xiaowuiot.env.integration.forward;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ForwardTargetRepository extends JpaRepository<ForwardTarget, Long> {

    boolean existsByName(String name);

    boolean existsByNameAndIdNot(String name, Long id);

    List<ForwardTarget> findAllByOrderByIdAsc();
}
