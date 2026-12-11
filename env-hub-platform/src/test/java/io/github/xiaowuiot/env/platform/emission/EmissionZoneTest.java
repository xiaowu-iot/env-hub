package io.github.xiaowuiot.env.platform.emission;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.validity.rule.SourceKind;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 业务时区不是北京时间时，日排放量按日数据的 DataTime 所在的业务日去匹配上报值（设备按北京时间 0 点报日数据）。
 */
class EmissionZoneTest extends IntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void reportedDayDataIsMatchedByBusinessDay() throws Exception {
        ZoneId hcm = ZoneId.of("Asia/Ho_Chi_Minh");
        long siteId = Ids.next();
        long dauId = Ids.next();
        LocalDate day = LocalDate.of(2026, 11, 10);
        // 业务日 11-10（胡志明市）= [11-09T17:00Z, 11-10T17:00Z)；北京时间 11-11 0 点 = 11-10T16:00Z 落在里面
        Instant hour = Instant.parse("2026-11-10T00:00:00Z");
        Instant reportedAt = Instant.parse("2026-11-10T16:00:00Z");
        Object now = DbTimes.toDb(clock.instant());
        jdbc.update("insert into eh_emission_hour (dau_id, factor_code, hour_at, site_id, avg_value, volume, "
                + "volume_source, calc_cou, reported_cou, unit, method, status, calc_at) values (?, 'w01018', ?, ?, "
                + "10, 5, 'COU', 0.05, null, 'kg', 'D.5', 'VALID', ?)", dauId, DbTimes.toDb(hour), siteId, now);
        jdbc.update("insert into eh_stat_day (dau_id, site_id, factor_code, data_time, v_avg, v_cou, source, "
                + "received_at, updated_at) values (?, ?, 'w01018', ?, 10.5, 7.5, 'UPLOAD', ?, ?)", dauId, siteId,
                DbTimes.toDb(reportedAt), now, now);

        EmissionService service = new EmissionService(jdbc, null, hcm, clock);
        Method recompute = EmissionService.class.getDeclaredMethod("recomputeDay", long.class, SourceKind.class,
                LocalDate.class, Instant.class);
        recompute.setAccessible(true);
        recompute.invoke(service, siteId, SourceKind.WATER, day, clock.instant());

        BigDecimal reported = jdbc.queryForObject("select reported_cou from eh_emission_day where dau_id = ? "
                + "and factor_code = 'w01018'", BigDecimal.class, dauId);
        assertThat(reported).isEqualByComparingTo("7.5");
    }
}
