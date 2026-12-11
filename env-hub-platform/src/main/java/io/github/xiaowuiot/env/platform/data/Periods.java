package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.platform.data.store.DataTables;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * 接口里的周期参数（RTD / MINUTE / HOUR / DAY，不区分大小写）和查询时间段校验。
 */
public final class Periods {

    private Periods() {
    }

    public static DataTables.Kind parse(String period) {
        if (period == null || period.isBlank()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.periodInvalid", String.valueOf(period));
        }
        try {
            return DataTables.Kind.valueOf(period.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.periodInvalid", period);
        }
    }

    /** 统计周期（不含实时）。 */
    public static DataTables.Kind parseStat(String period) {
        DataTables.Kind k = parse(period);
        if (k == DataTables.Kind.RTD) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.periodInvalid", period);
        }
        return k;
    }

    /** 曲线一次最多查多长：实时 7 天、分钟 31 天、小时 1 年、日 5 年。 */
    public static Duration maxSpan(DataTables.Kind kind) {
        return switch (kind) {
            case RTD -> Duration.ofDays(7);
            case MINUTE -> Duration.ofDays(31);
            case HOUR -> Duration.ofDays(366);
            case DAY -> Duration.ofDays(5 * 366);
        };
    }

    /**
     * 开始、结束都要有，结束不早于开始，都在合法区间内（{@link DataTables#EARLIEST} ~ {@link DataTables#LATEST}，
     * 接口按毫秒数、带符号的扩展年份都能传进来）；给了上限时跨度不能超过。
     */
    public static void check(Instant begin, Instant end, Duration max) {
        if (begin == null || end == null) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.rangeRequired");
        }
        if (end.isBefore(begin)) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.rangeInvalid");
        }
        if (begin.isBefore(DataTables.EARLIEST) || end.isAfter(DataTables.LATEST)) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.rangeOutOfBounds");
        }
        if (max != null && Duration.between(begin, end).compareTo(max) > 0) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.rangeTooLong", max.toDays());
        }
    }
}
