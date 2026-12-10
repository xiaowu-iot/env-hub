package io.github.xiaowuiot.env.platform.notify;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;

public interface NotifyPolicyRepository extends JpaRepository<NotifyPolicy, Long>,
        JpaSpecificationExecutor<NotifyPolicy> {

    List<NotifyPolicy> findByEnabledTrue();

    boolean existsByOwnerOrgId(Long orgId);
}
