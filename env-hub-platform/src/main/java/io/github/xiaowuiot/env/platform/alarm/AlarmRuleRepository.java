package io.github.xiaowuiot.env.platform.alarm;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface AlarmRuleRepository extends JpaRepository<AlarmRule, Long>, JpaSpecificationExecutor<AlarmRule> {

    boolean existsByOwnerOrgId(Long orgId);
}
