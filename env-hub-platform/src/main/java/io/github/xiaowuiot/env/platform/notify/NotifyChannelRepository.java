package io.github.xiaowuiot.env.platform.notify;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface NotifyChannelRepository extends JpaRepository<NotifyChannel, Long>,
        JpaSpecificationExecutor<NotifyChannel> {

    boolean existsByOwnerOrgId(Long orgId);
}
