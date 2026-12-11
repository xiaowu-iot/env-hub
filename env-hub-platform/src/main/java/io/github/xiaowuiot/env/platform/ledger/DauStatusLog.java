package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * 数采仪登记、启用、停用的记录（{@code eh_dau_status_log}）。数据完整性按它还原停用区间：
 * 停用期间不记缺数，停用之前的小时照常算。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class DauStatusLog {

    public static final String REGISTER = "REGISTER";
    public static final String ENABLE = "ENABLE";
    public static final String DISABLE = "DISABLE";

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public DauStatusLog(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** 记一条，和台账的修改在同一个事务里。 */
    public void record(long dauId, String action, String status) {
        jdbc.update("insert into eh_dau_status_log (id, dau_id, action, status, changed_at, operator) "
                        + "values (?, ?, ?, ?, ?, ?)", Ids.next(), dauId, action, status,
                DbTimes.toDb(clock.instant()), SecurityContexts.operatorName());
    }
}
