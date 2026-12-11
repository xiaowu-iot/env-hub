package io.github.xiaowuiot.env.ai.assist.anomaly;

import io.github.xiaowuiot.env.ai.assist.frame.FrameExplainer;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.protocol.hj212.Hj212Flags;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 数据异常研判规则（纯函数）：给出「仪器问题」还是「真实排放变化」的倾向和依据。
 * <ul>
 *   <li>找异常：恒值（读数长时间一模一样）、突变（单点尖峰、持续偏离），以 中位数 ± 若干倍 MAD 为界，不受异常值本身影响</li>
 *   <li>偏向仪器：异常时段标记是校准 / 维护 / 故障；现场机信息（3020）那段时间仪表处于维护、校准、故障或有报警；
 *   超出仪表量程、出现负值；同站其他因子平稳只有它变；整站数据一起不变（采集卡住）</li>
 *   <li>偏向工况：同站流量、氧含量、温度这些工况参数在同一时段一起变；标记是停运 / 停排期间的恒值</li>
 * </ul>
 * 两边各自打分，一边明显占优才下结论，否则是「不确定」。
 */
public final class AnomalyRules {

    public enum Tendency {
        /** 仪器问题 */
        INSTRUMENT,
        /** 真实排放（工况）变化 */
        PROCESS,
        /** 不确定 */
        UNCERTAIN
    }

    /** 理由站在哪边。 */
    public enum Side {INSTRUMENT, PROCESS, NEUTRAL}

    /** 偏离中位数超过多少倍 MAD（已换算成标准差）算异常 */
    static final double OUTLIER_SIGMA = 6;
    /** 参考因子在异常时段偏离超过多少倍算一起变 */
    static final double REFERENCE_SIGMA = 3;
    /** 连续几个异常点算持续偏离 */
    static final int SUSTAINED = 3;
    /** 下结论要的最低分 */
    static final int DECIDE = 2;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private AnomalyRules() {
    }

    /** 一个数据点：值为空表示这一条没有这个因子的值。 */
    public record Point(Instant t, Double v, String flag) {
    }

    /** 现场机信息（3020）的一条。 */
    public record Info(Instant t, String polId, String infoId, String value) {
    }

    /**
     * 研判用到的事实。
     *
     * @param period     RTD / MINUTE / HOUR / DAY
     * @param version    协议库的版本号（解释标记和 3020 工作状态用）
     * @param references 同站工况参数（流量、氧含量、温度……）：编码 → 序列
     * @param rangeUpper 仪表量程上限（监测设备台账），不知道为空
     */
    public record Facts(long siteId, String factorCode, String factorName, String unit, String period, int version,
                        Instant begin, Instant end, List<Point> points, Map<String, List<Point>> references,
                        List<Info> siteInfo, Double rangeUpper, Double rangeLower) {

        public Facts {
            points = points == null ? List.of() : List.copyOf(points);
            references = references == null ? Map.of() : Map.copyOf(references);
            siteInfo = siteInfo == null ? List.of() : List.copyOf(siteInfo);
        }
    }

    /**
     * 一段异常。
     *
     * @param kind CONSTANT 恒值 / SPIKE 单点尖峰 / SHIFT 持续偏离
     */
    public record Episode(String kind, Instant from, Instant to, int points, Double value) {
    }

    public record Reason(String code, Side side, String message) {
    }

    /**
     * @param stats 这一段的统计：点数、中位数、最小、最大、非有效标记的点数
     */
    public record Result(Tendency tendency, List<Reason> reasons, List<String> evidence, List<Episode> episodes,
                         Map<String, Object> stats) {
    }

    public static Result analyze(Facts f, ZoneId zone) {
        return new Work(f, zone).run();
    }

    private static final class Work {
        final Facts f;
        final ZoneId zone;
        final List<Reason> reasons = new ArrayList<>();
        final List<String> evidence = new ArrayList<>();
        final List<Episode> episodes = new ArrayList<>();
        int instrument;
        int process;

        Work(Facts f, ZoneId zone) {
            this.f = f;
            this.zone = zone;
        }

        Result run() {
            List<Point> pts = f.points().stream().filter(p -> p.v() != null).toList();
            Map<String, Object> stats = new LinkedHashMap<>();
            stats.put("points", pts.size());
            if (pts.size() < 3) {
                reason("NO_DATA", Side.NEUTRAL, 0, pts.size());
                return new Result(Tendency.UNCERTAIN, reasons, evidence, episodes, stats);
            }
            double[] values = pts.stream().mapToDouble(Point::v).toArray();
            double median = median(values);
            double sigma = mad(values, median) * 1.4826;
            stats.put("median", round(median));
            stats.put("min", round(Arrays.stream(values).min().orElse(0)));
            stats.put("max", round(Arrays.stream(values).max().orElse(0)));
            constant(pts);
            outliers(pts, median, sigma);
            flags(pts, stats);
            siteInfo();
            range(pts);
            references(pts);
            if (episodes.isEmpty() && reasons.stream().noneMatch(r -> r.side() != Side.NEUTRAL)) {
                reason("NO_ANOMALY", Side.NEUTRAL, 0, pts.size(), fmt(median), nz(f.unit()));
                return new Result(Tendency.UNCERTAIN, reasons, evidence, episodes, stats);
            }
            Tendency t = instrument > process && instrument >= DECIDE ? Tendency.INSTRUMENT
                    : process > instrument && process >= DECIDE ? Tendency.PROCESS : Tendency.UNCERTAIN;
            stats.put("instrumentScore", instrument);
            stats.put("processScore", process);
            return new Result(t, reasons, evidence, episodes, stats);
        }

        // ---------------- 恒值 ----------------

        int minRun() {
            return switch (f.period() == null ? "" : f.period()) {
                case "RTD", "MINUTE" -> 30;
                case "HOUR" -> 6;
                case "DAY" -> 3;
                default -> 10;
            };
        }

        void constant(List<Point> pts) {
            int min = minRun();
            int start = 0;
            for (int i = 1; i <= pts.size(); i++) {
                boolean same = i < pts.size() && pts.get(i).v().equals(pts.get(start).v());
                if (same) {
                    continue;
                }
                int len = i - start;
                if (len >= min) {
                    Point a = pts.get(start);
                    Point b = pts.get(i - 1);
                    boolean stopped = pts.subList(start, i).stream().allMatch(p -> "F".equals(p.flag()));
                    episodes.add(new Episode("CONSTANT", a.t(), b.t(), len, a.v()));
                    evidence.add(ev("constant", at(a.t()), at(b.t()), len, fmt(a.v()), nz(f.unit())));
                    if (stopped) {
                        reason("CONSTANT_STOPPED", Side.PROCESS, 1, at(a.t()), at(b.t()));
                    } else if (referencesFrozen(a.t(), b.t())) {
                        reason("ALL_FROZEN", Side.INSTRUMENT, 3, at(a.t()), at(b.t()));
                    } else {
                        reason("CONSTANT", Side.INSTRUMENT, 2, at(a.t()), at(b.t()), len, fmt(a.v()));
                    }
                }
                start = i;
            }
        }

        /** 参考因子在这段时间里也一动不动（至少一个参考因子、各自至少 3 个点）。 */
        boolean referencesFrozen(Instant from, Instant to) {
            if (f.references().isEmpty()) {
                return false;
            }
            for (List<Point> ref : f.references().values()) {
                List<Double> in = ref.stream().filter(p -> p.v() != null && !p.t().isBefore(from) && !p.t().isAfter(to))
                        .map(Point::v).toList();
                if (in.size() < 3 || in.stream().distinct().count() > 1) {
                    return false;
                }
            }
            return true;
        }

        // ---------------- 突变 ----------------

        void outliers(List<Point> pts, double median, double sigma) {
            double scale = sigma > 0 ? sigma : Math.abs(median) * 0.1;
            if (scale <= 0) {
                return;
            }
            boolean[] out = new boolean[pts.size()];
            for (int i = 0; i < pts.size(); i++) {
                out[i] = Math.abs(pts.get(i).v() - median) > OUTLIER_SIGMA * scale;
            }
            int i = 0;
            while (i < pts.size()) {
                if (!out[i]) {
                    i++;
                    continue;
                }
                int j = i;
                while (j + 1 < pts.size() && out[j + 1]) {
                    j++;
                }
                int len = j - i + 1;
                Point a = pts.get(i);
                Point b = pts.get(j);
                double peak = pts.subList(i, j + 1).stream().mapToDouble(Point::v)
                        .reduce((x, y) -> Math.abs(x - median) >= Math.abs(y - median) ? x : y).orElse(a.v());
                String kind = len >= SUSTAINED ? "SHIFT" : "SPIKE";
                episodes.add(new Episode(kind, a.t(), b.t(), len, peak));
                evidence.add(ev(kind.equals("SHIFT") ? "shift" : "spike", at(a.t()), at(b.t()), len, fmt(peak),
                        nz(f.unit()), fmt(median)));
                if (kind.equals("SPIKE")) {
                    // 单点尖峰：工况变化一般不会只持续一个点
                    reason("SPIKE", Side.INSTRUMENT, 1, at(a.t()), fmt(peak));
                }
                i = j + 1;
            }
        }

        // ---------------- 标记 ----------------

        void flags(List<Point> pts, Map<String, Object> stats) {
            Map<String, Integer> invalid = new LinkedHashMap<>();
            int bad = 0;
            for (Point p : pts) {
                Hj212Flags.Validity v = Hj212Flags.validity(p.flag(), f.version(), Hj212Flags.Medium.OTHER);
                if (v == Hj212Flags.Validity.INVALID) {
                    bad++;
                    invalid.merge(p.flag(), 1, Integer::sum);
                }
            }
            stats.put("invalidFlags", bad);
            if (bad == 0) {
                return;
            }
            invalid.forEach((flag, n) -> evidence.add(ev("flag", n, flag,
                    FrameExplainer.flagName(flag, f.version(), Hj212Flags.Medium.OTHER))));
            // 异常时段和非有效标记重合：数据本身就是校准、维护、故障期间的
            int overlap = 0;
            for (Episode e : episodes) {
                boolean hit = pts.stream().anyMatch(p -> !p.t().isBefore(e.from()) && !p.t().isAfter(e.to())
                        && Hj212Flags.validity(p.flag(), f.version(), Hj212Flags.Medium.OTHER)
                        == Hj212Flags.Validity.INVALID);
                if (hit) {
                    overlap++;
                }
            }
            if (overlap > 0) {
                reason("FLAGGED_EPISODE", Side.INSTRUMENT, 2, overlap, String.join("、", invalid.keySet()));
            } else if (bad * 2 >= pts.size()) {
                reason("MOSTLY_INVALID", Side.INSTRUMENT, 1, bad, pts.size());
            }
        }

        // ---------------- 现场机信息 ----------------

        void siteInfo() {
            Set<String> abnormal = f.version() >= Hj212Packet.VERSION_2025 ? Set.of("1", "2", "3", "4", "5", "9")
                    : Set.of("1", "2", "3", "5", "6", "8", "10");
            Duration slack = slack();
            int states = 0;
            int alarms = 0;
            for (Info i : f.siteInfo()) {
                if (i.polId() != null && !i.polId().isBlank() && !i.polId().equals(f.factorCode())) {
                    continue;
                }
                String value = i.value() == null ? "" : i.value().trim();
                switch (i.infoId()) {
                    case "i12001" -> {
                        if (abnormal.contains(value)) {
                            String name = Messages.getOrDefault("ai.anomaly.state" + (f.version()
                                    >= Hj212Packet.VERSION_2025 ? "2025." : "2017.") + value, value);
                            evidence.add(ev("workState", at(i.t()), name));
                            if (nearEpisode(i.t(), slack)) {
                                states++;
                            }
                        }
                    }
                    case "i12002" -> {
                        if (!value.isEmpty() && !"0".equals(value)) {
                            evidence.add(ev("instrumentAlarm", at(i.t()), value));
                            if (nearEpisode(i.t(), slack)) {
                                alarms++;
                            }
                        }
                    }
                    case "i11001" -> evidence.add(ev("log", at(i.t()), value));
                    default -> {
                        // 其他参数只在需要时看
                    }
                }
            }
            if (states > 0) {
                reason("MAINTENANCE", Side.INSTRUMENT, 3, states);
            }
            if (alarms > 0) {
                reason("INSTRUMENT_ALARM", Side.INSTRUMENT, 2, alarms);
            }
        }

        /** 时间点落在某段异常附近（前后各放宽一个周期）。没有异常段时看整个研判时段。 */
        boolean nearEpisode(Instant t, Duration slack) {
            if (episodes.isEmpty()) {
                return !t.isBefore(f.begin().minus(slack)) && !t.isAfter(f.end());
            }
            return episodes.stream().anyMatch(e -> !t.isBefore(e.from().minus(slack)) && !t.isAfter(e.to().plus(slack)));
        }

        Duration slack() {
            return switch (f.period() == null ? "" : f.period()) {
                case "RTD", "MINUTE" -> Duration.ofMinutes(30);
                case "DAY" -> Duration.ofDays(1);
                default -> Duration.ofHours(1);
            };
        }

        // ---------------- 量程 ----------------

        void range(List<Point> pts) {
            long negative = pts.stream().filter(p -> p.v() < 0).count();
            if (negative > 0 && !TEMPERATURE.contains(f.factorCode())) {
                reason("NEGATIVE", Side.INSTRUMENT, 2, negative);
            }
            if (f.rangeUpper() != null) {
                long over = pts.stream().filter(p -> p.v() > f.rangeUpper()).count();
                if (over > 0) {
                    reason("OVER_RANGE", Side.INSTRUMENT, 1, over, fmt(f.rangeUpper()), nz(f.unit()));
                }
            }
        }

        // ---------------- 同站工况参数 ----------------

        void references(List<Point> pts) {
            if (f.references().isEmpty()) {
                return;
            }
            Map<Instant, Double> target = new HashMap<>();
            pts.forEach(p -> target.put(p.t(), p.v()));
            for (Map.Entry<String, List<Point>> e : f.references().entrySet()) {
                List<Point> ref = e.getValue().stream().filter(p -> p.v() != null).toList();
                List<double[]> pairs = new ArrayList<>();
                for (Point p : ref) {
                    Double v = target.get(p.t());
                    if (v != null) {
                        pairs.add(new double[]{v, p.v()});
                    }
                }
                if (pairs.size() >= 8) {
                    double r = pearson(pairs);
                    if (!Double.isNaN(r) && Math.abs(r) >= 0.7) {
                        evidence.add(ev("correlation", e.getKey(), fmt(r), pairs.size()));
                    }
                }
            }
            // 每段突变 / 持续偏离时，工况参数有没有一起动
            for (Episode ep : episodes) {
                if (ep.kind().equals("CONSTANT")) {
                    continue;
                }
                List<String> moved = new ArrayList<>();
                for (Map.Entry<String, List<Point>> e : f.references().entrySet()) {
                    if (movedDuring(e.getValue(), ep)) {
                        moved.add(e.getKey());
                    }
                }
                if (!moved.isEmpty()) {
                    reason("REFERENCE_MOVED", Side.PROCESS, 2, at(ep.from()), String.join("、", moved));
                } else {
                    reason("REFERENCE_STABLE", Side.INSTRUMENT, 1, at(ep.from()),
                            String.join("、", f.references().keySet()));
                }
            }
        }

        /** 参考因子在这段时间的值偏离它在这段之外的中位数超过若干倍 MAD。 */
        boolean movedDuring(List<Point> ref, Episode ep) {
            Duration slack = slack();
            List<Double> inside = new ArrayList<>();
            List<Double> outside = new ArrayList<>();
            for (Point p : ref) {
                if (p.v() == null) {
                    continue;
                }
                boolean in = !p.t().isBefore(ep.from().minus(slack)) && !p.t().isAfter(ep.to().plus(slack));
                (in ? inside : outside).add(p.v());
            }
            if (inside.isEmpty() || outside.size() < 3) {
                return false;
            }
            double[] base = outside.stream().mapToDouble(Double::doubleValue).toArray();
            double med = median(base);
            double s = mad(base, med) * 1.4826;
            double scale = s > 0 ? s : Math.abs(med) * 0.1;
            if (scale <= 0) {
                return inside.stream().anyMatch(v -> v != med);
            }
            return inside.stream().anyMatch(v -> Math.abs(v - med) > REFERENCE_SIGMA * scale);
        }

        // ---------------- 工具 ----------------

        void reason(String code, Side side, int weight, Object... args) {
            if (side == Side.INSTRUMENT) {
                instrument += weight;
            } else if (side == Side.PROCESS) {
                process += weight;
            }
            reasons.add(new Reason(code, side, Messages.get("ai.anomaly.reason." + code, str(args))));
        }

        String ev(String key, Object... args) {
            return Messages.get("ai.anomaly.ev." + key, str(args));
        }

        String at(Instant t) {
            return t == null ? "-" : TIME.format(t.atZone(zone));
        }
    }

    /** 温度可以是负的（环境空气、烟温） */
    private static final Set<String> TEMPERATURE = Set.of("a01001", "a01012", "w01010");

    private static Object[] str(Object[] args) {
        return Arrays.stream(args).map(x -> x instanceof Number ? x.toString() : x).toArray();
    }

    static double median(double[] v) {
        double[] s = v.clone();
        Arrays.sort(s);
        int n = s.length;
        return n % 2 == 1 ? s[n / 2] : (s[n / 2 - 1] + s[n / 2]) / 2;
    }

    static double mad(double[] v, double median) {
        double[] d = Arrays.stream(v).map(x -> Math.abs(x - median)).toArray();
        return median(d);
    }

    static double pearson(List<double[]> pairs) {
        int n = pairs.size();
        double mx = pairs.stream().mapToDouble(p -> p[0]).average().orElse(0);
        double my = pairs.stream().mapToDouble(p -> p[1]).average().orElse(0);
        double sxy = 0;
        double sxx = 0;
        double syy = 0;
        for (double[] p : pairs) {
            sxy += (p[0] - mx) * (p[1] - my);
            sxx += (p[0] - mx) * (p[0] - mx);
            syy += (p[1] - my) * (p[1] - my);
        }
        return sxx == 0 || syy == 0 ? Double.NaN : sxy / Math.sqrt(sxx * syy);
    }

    private static double round(double d) {
        return Math.round(d * 1000) / 1000.0;
    }

    static String fmt(Double d) {
        if (d == null) {
            return "-";
        }
        return String.format(Locale.ROOT, "%.3f", d).replaceAll("\\.?0+$", "");
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
