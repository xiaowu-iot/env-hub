package io.github.xiaowuiot.env.integration.forward;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ForwardBindingRepository extends JpaRepository<ForwardBinding, Long> {

    List<ForwardBinding> findByTargetId(Long targetId);

    boolean existsByTargetIdAndDauId(Long targetId, Long dauId);
}
