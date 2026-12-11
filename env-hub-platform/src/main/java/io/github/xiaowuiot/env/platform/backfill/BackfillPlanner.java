package io.github.xiaowuiot.env.platform.backfill;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * 补采时段的整理：选中的小时或时间段 → 对齐到周期 → 相邻的合并 → 按每条命令的上限切块
 * （小时数据每条命令不超过 24 小时、分钟数据 2 小时、日数据 31 天）。都是纯计算，方便单独测试。
 */
public final class BackfillPlanner {

    private BackfillPlanner() {
    }

    public enum Period {
        MINUTE("2051", Duration.ofMinutes(1), 120),
        HOUR("2061", Duration.ofHours(1), 24),
        DAY("2031", Duration.ofDays(1), 31);

        /** 提取命令 */
        public final String cn;
        final Duration step;
        /** 每条命令最多几个时段 */
        final int maxPoints;

        Period(String cn, Duration step, int maxPoints) {
            this.cn = cn;
            this.step = step;
            this.maxPoints = maxPoints;
        }

        public static Period parse(String s) {
            try {
                return valueOf(s.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (RuntimeException e) {
                throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.periodInvalid", String.valueOf(s));
            }
        }
    }

    /** 一段要提取的时段，begin、end 都是时段开始时间，含两端。 */
    public record Range(Instant begin, Instant end) {
    }

    /** 时刻对齐到所在时段的开始；日数据按协议时区（北京时间）的 0 点。 */
    static Instant floor(Period p, Instant t, ZoneId zone) {
        return switch (p) {
            case MINUTE -> t.truncatedTo(ChronoUnit.MINUTES);
            case HOUR -> t.truncatedTo(ChronoUnit.HOURS);
            case DAY -> t.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
        };
    }

    /** 选中的小时 → 时段：分钟数据是这一小时的 60 分钟，小时数据是这一小时，日数据是所在的那一天。 */
    public static List<Range> fromHours(Period p, Collection<Instant> hours, ZoneId zone) {
        List<Range> out = new ArrayList<>();
        for (Instant h : hours) {
            Instant hour = h.truncatedTo(ChronoUnit.HOURS);
            out.add(switch (p) {
                case MINUTE -> new Range(hour, hour.plus(Duration.ofMinutes(59)));
                case HOUR -> new Range(hour, hour);
                case DAY -> {
                    Instant d = floor(p, hour, zone);
                    yield new Range(d, d);
                }
            });
        }
        return out;
    }

    /** 任意时间段 → 对齐到周期。 */
    public static List<Range> align(Period p, Collection<Range> ranges, ZoneId zone) {
        List<Range> out = new ArrayList<>();
        for (Range r : ranges) {
            if (r.begin() == null || r.end() == null || r.end().isBefore(r.begin())) {
                throw BizException.i18n(CommonError.BAD_REQUEST, "platform.data.rangeInvalid");
            }
            out.add(new Range(floor(p, r.begin(), zone), floor(p, r.end(), zone)));
        }
        return out;
    }

    /** 相邻（差一个周期）或重叠的合并成一段。 */
    public static List<Range> merge(Period p, List<Range> ranges) {
        List<Range> sorted = new ArrayList<>(ranges);
        sorted.sort(Comparator.comparing(Range::begin));
        List<Range> out = new ArrayList<>();
        Range cur = null;
        for (Range r : sorted) {
            if (cur != null && !r.begin().isAfter(next(p, cur.end()))) {
                cur = new Range(cur.begin(), r.end().isAfter(cur.end()) ? r.end() : cur.end());
            } else {
                if (cur != null) {
                    out.add(cur);
                }
                cur = r;
            }
        }
        if (cur != null) {
            out.add(cur);
        }
        return out;
    }

    /**
     * 切块前先算会切出多少块（不生成列表）：调用方据此先判断上限，超大时间段不会把内存和 CPU 耗在切块上。
     * ranges 要先对齐、合并过。
     */
    public static long estimate(Period p, List<Range> ranges) {
        long total = 0;
        long stepMillis = p.step.toMillis();
        for (Range r : ranges) {
            long points = Math.max(0, r.end().toEpochMilli() - r.begin().toEpochMilli()) / stepMillis + 1;
            total += (points + p.maxPoints - 1) / p.maxPoints;
        }
        return total;
    }

    /** 按每条命令的上限切块。 */
    public static List<Range> chunk(Period p, List<Range> ranges) {
        List<Range> out = new ArrayList<>();
        for (Range r : ranges) {
            Instant b = r.begin();
            while (!b.isAfter(r.end())) {
                Instant e = b;
                for (int i = 1; i < p.maxPoints && next(p, e).compareTo(r.end()) <= 0; i++) {
                    e = next(p, e);
                }
                out.add(new Range(b, e));
                b = next(p, e);
            }
        }
        return out;
    }

    private static Instant next(Period p, Instant t) {
        return t.plus(p.step);
    }

    /**
     * 现在是否在整点前后的回避时段里。
     *
     * @param spec {@code 起始分-结束分}，如 {@code 58-5}（跨整点）、{@code 0-5}；空表示不回避
     */
    public static boolean avoid(String spec, LocalTime time) {
        if (spec == null || spec.isBlank()) {
            return false;
        }
        String[] parts = spec.trim().split("-");
        if (parts.length != 2) {
            return false;
        }
        int from = Integer.parseInt(parts[0].trim());
        int to = Integer.parseInt(parts[1].trim());
        int m = time.getMinute();
        return from <= to ? m >= from && m <= to : m >= from || m <= to;
    }
}
