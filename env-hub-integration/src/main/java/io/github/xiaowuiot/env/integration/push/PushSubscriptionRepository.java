package io.github.xiaowuiot.env.integration.push;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, Long> {

    List<PushSubscription> findByEnabledTrue();

    List<PushSubscription> findByTargetId(Long targetId);

    long countByTargetId(Long targetId);
}
