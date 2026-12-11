package io.github.xiaowuiot.env.ai.patrol;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.lease.Leases;
import org.springframework.stereotype.Component;

/**
 * 定时巡检按平台租约跑：多个 platform 节点里只有拿到 {@link Leases#PATROL} 租约的那个跑，单节点时总能拿到。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class LeasePatrolRunGuard implements PatrolRunGuard {

    private final Leases leases;

    public LeasePatrolRunGuard(Leases leases) {
        this.leases = leases;
    }

    @Override
    public boolean shouldRun(String task) {
        return leases.holds(Leases.PATROL);
    }
}
