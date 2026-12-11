package io.github.xiaowuiot.env.platform.validity.rule;

import io.github.xiaowuiot.env.platform.validity.FlagRules;
import io.github.xiaowuiot.env.platform.validity.FlagRules.Status;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一台数采仪一个小时的有效性判定：输入这一小时的小时数据（各因子的值和标记），输出每个因子的状态和原因。
 * 不依赖 Spring 和数据库，可以单独测。
 * <p>
 * 2025 版设备、废水 / 废气站点按 HJ 212—2025 附录 G 判定，步骤：
 * <ol>
 *   <li>单个数据（G.1 a）：按表 10 的标记识别（{@link FlagKind}）；没有标记或标记 N 的按表 G.1 / G.2 的数值条件判定
 *   （{@link UnflaggedChecks}）；再按 8.1.1 b）/ 8.2.1 b）修正负值、零值、超量程（{@link CorrectionRules}），
 *   修正过的状态为 CORRECTED（有效）。</li>
 *   <li>废气流量（表 G.2）：参与流量计算的流速、压力、温度、含湿量任一无效，流量无效。</li>
 *   <li>废水流量为零（表 G.1、8.2.1 f）g））：这一小时所有数据不参与统计、也不算应获得的数据，标 STOPPED。</li>
 *   <li>废气小时数据（G.3 b）：参与小时计算的有效分钟数据不少于 45 个（主要污染物和流量），否则无效。</li>
 *   <li>主要污染物数据组（G.1 b）、G.2 a）、G.3 a））：数据组由浓度（含折算浓度）、流量、排放量组成，任一数据无效或缺失
 *   时整组无效。所以主要污染物的状态还要看同一小时流量的状态；报了折算浓度的，还要看氧含量。</li>
 *   <li>关键生产工况参数（G.4）：炉膛温度按 5 min 均值的到报率判定（{@link ProcessJudge}）。</li>
 * </ol>
 * 2017 / 2005 版设备（标准没有附录 G）和其他类型站点按 {@link FlagRules} 的简化规则判定，原因里写 SIMPLE_RULE。
 * <p>
 * 原因代码（{@link Result#reason()} 用分号连接）：NO_DATA 没有数据、FLAG:x 数据标记、FLAG_UNKNOWN:x 不认识的标记、
 * VALUE_MISSING 有记录没有值、ZERO_DRIFT / BELOW_DETECTION / OVER_RANGE 修正、BEYOND_CONTROL_LIMIT 负值超控制限、
 * PH_RANGE / WATER_TEMP_RANGE / OXYGEN_RANGE / GAS_TEMP_RANGE / HUMIDITY_RANGE 数值不合理、ZERO_FLOW 废水流量为零、
 * FLOW_PARAM_INVALID:x 流量参数无效、MINUTES:n 有效分钟数不足、GROUP_FLOW_MISSING / GROUP_FLOW_INVALID /
 * GROUP_FLOW_STOPPED 数据组里的流量缺失 / 无效 / 停运、GROUP_OXYGEN_INVALID 折算浓度要用的氧含量无效、
 * ZS_NOT_COMPUTABLE 氧含量 ≥ 21% 折算浓度算不出、PROCESS:n/m / PROCESS_LT_90:n/m / ILLOGICAL 工况参数、
 * SIMPLE_RULE 简化规则。
 */
public final class HourJudge {

    /** 折算浓度算不出来的氧含量（8.1.1 d）） */
    static final BigDecimal ZS_OXYGEN_LIMIT = new BigDecimal("21");
    /** 2111 炉膛温度一小时应报几个 5 min 均值 */
    public static final int FIVE_MINUTE_EXPECTED = 12;

    /** 一个因子的小时数据。 */
    public record Value(BigDecimal min, BigDecimal avg, BigDecimal max, BigDecimal cou, BigDecimal zsAvg,
                        String flag) {

        boolean empty() {
            return min == null && avg == null && max == null && cou == null && zsAvg == null;
        }
    }

    /**
     * @param version      数采仪协议版本（2005 / 2017 / 2025，未知为空）
     * @param values       这台数采仪这一小时报的全部因子（含不用判定的，流量、氧含量等要拿来判数据组）
     * @param codes        要判定的因子（站点启用、归这台数采仪的）
     * @param main         主要污染物（按数据组判定）
     * @param rangeUpper   工作量程上限（监测设备台账）
     * @param validMinutes 各因子这一小时的有效分钟数据个数；为空不按 G.3 b）判
     * @param fiveMinute   按 5 min 均值判定的工况参数（炉膛温度）：因子 → 这一小时收到的 5 min 均值
     */
    public record Input(String version, SourceKind kind, Map<String, Value> values, Set<String> codes,
                        Set<String> main, Map<String, BigDecimal> rangeUpper, Map<String, Integer> validMinutes,
                        Map<String, List<ProcessJudge.Sample>> fiveMinute) {
    }

    /**
     * @param originalValue  判定用的原值（小时平均值）
     * @param correctedValue 修正值，没修正为空
     * @param flag           小时数据的标记
     */
    public record Result(String code, Status status, List<String> reasons, BigDecimal originalValue,
                         BigDecimal correctedValue, String flag) {

        public static Result of(String code, Status status, List<String> reasons, BigDecimal originalValue,
                                BigDecimal correctedValue, String flag) {
            return new Result(code, status, List.copyOf(reasons), originalValue, correctedValue, flag);
        }

        /** 原因代码，分号连接；没有为空。 */
        public String reason() {
            return reasons.isEmpty() ? null : String.join(";", reasons);
        }

        /** 参与统计用的值：修正过的用修正值。 */
        public BigDecimal value() {
            return correctedValue != null ? correctedValue : originalValue;
        }
    }

    /** 判定过程中的可变状态。 */
    private static final class Work {
        final String code;
        Status status;
        final List<String> reasons = new ArrayList<>(2);
        BigDecimal original;
        BigDecimal corrected;
        String flag;

        Work(String code) {
            this.code = code;
        }

        Work set(Status s, String reason) {
            status = s;
            if (reason != null) {
                reasons.add(reason);
            }
            return this;
        }

        Result result() {
            return Result.of(code, status, reasons, original, corrected, flag);
        }
    }

    private final CorrectionRules rules;
    private final int requiredMinutes;
    private final boolean oxygenEnriched;

    /**
     * @param requiredMinutes 废气小时数据至少要几个有效分钟数据（G.3 b）是 45）
     * @param oxygenEnriched  富氧燃烧（不按氧含量 &gt; 25% 判无效）
     */
    public HourJudge(CorrectionRules rules, int requiredMinutes, boolean oxygenEnriched) {
        this.rules = rules;
        this.requiredMinutes = requiredMinutes;
        this.oxygenEnriched = oxygenEnriched;
    }

    public HourJudge() {
        this(CorrectionRules.standard(), 45, false);
    }

    /** 用不用附录 G：2025 版设备、废水或废气站点。 */
    public static boolean annexG(String version, SourceKind kind) {
        return "2025".equals(version) && kind != SourceKind.OTHER;
    }

    /** 判定，返回 {@link Input#codes()} 里每个因子的结果（顺序同 codes）。 */
    public Map<String, Result> judge(Input in) {
        Map<String, Result> out = new LinkedHashMap<>();
        if (!annexG(in.version(), in.kind())) {
            for (String code : in.codes()) {
                out.put(code, simple(code, in.values().get(code), in.version()));
            }
            return out;
        }
        Map<String, Work> work = new LinkedHashMap<>();
        Set<String> all = new LinkedHashSet<>(in.codes());
        String flowCode = in.kind().flowCode();
        if (in.values().containsKey(flowCode)) {
            all.add(flowCode);
        }
        if (in.kind() == SourceKind.GAS) {
            for (String p : SourceKind.GAS_FLOW_PARAMS) {
                if (in.values().containsKey(p)) {
                    all.add(p);
                }
            }
            if (in.values().containsKey(SourceKind.OXYGEN)) {
                all.add(SourceKind.OXYGEN);
            }
        }
        for (String code : all) {
            work.put(code, own(in, code));
        }
        Work flow = work.get(flowCode);
        // 废气流量：参与流量计算的参数任一无效（配置了却没报也算）时流量无效
        if (in.kind() == SourceKind.GAS && flow != null && flow.status.valid()) {
            for (String p : SourceKind.GAS_FLOW_PARAMS) {
                Work pw = work.get(p);
                if (pw != null && (pw.status == Status.INVALID || pw.status == Status.MISSING)) {
                    flow.corrected = null;
                    flow.set(Status.INVALID, "FLOW_PARAM_INVALID:" + p);
                    break;
                }
            }
        }
        // 废水流量为零：这一小时的数据都不参与统计
        if (in.kind() == SourceKind.WATER && flow != null && flow.reasons.contains("ZERO_FLOW")) {
            for (Work w : work.values()) {
                if (w != flow && w.status != Status.STOPPED) {
                    w.corrected = null;
                    w.reasons.clear();
                    w.set(Status.STOPPED, "ZERO_FLOW");
                }
            }
        }
        // 废气小时数据的有效分钟数（主要污染物和流量，即数据组里的数据）
        if (in.kind() == SourceKind.GAS && in.validMinutes() != null && requiredMinutes > 0) {
            for (Work w : work.values()) {
                if (w.status.valid() && (in.main().contains(w.code) || w.code.equals(flowCode))) {
                    int n = in.validMinutes().getOrDefault(w.code, 0);
                    if (n < requiredMinutes) {
                        w.set(Status.INVALID, "MINUTES:" + n);
                    }
                }
            }
        }
        // 主要污染物数据组：浓度（含折算浓度）、流量、排放量任一无效或缺失，整组无效
        for (String code : in.codes()) {
            Work w = work.get(code);
            if (!in.main().contains(code) || !w.status.valid()) {
                continue;
            }
            if (flowCode != null && in.codes().contains(flowCode) && !code.equals(flowCode)) {
                Work f = work.get(flowCode);
                if (f.status == Status.MISSING) {
                    w.set(Status.INVALID, "GROUP_FLOW_MISSING");
                } else if (f.status == Status.INVALID) {
                    w.set(Status.INVALID, "GROUP_FLOW_INVALID");
                } else if (f.status == Status.STOPPED) {
                    w.set(Status.STOPPED, "GROUP_FLOW_STOPPED");
                }
            }
            Value v = in.values().get(code);
            Work o = work.get(SourceKind.OXYGEN);
            if (w.status.valid() && in.kind() == SourceKind.GAS && v != null && v.zsAvg() != null && o != null) {
                if (!o.status.valid()) {
                    w.set(Status.INVALID, "GROUP_OXYGEN_INVALID");
                } else if (o.original != null && o.original.compareTo(ZS_OXYGEN_LIMIT) >= 0) {
                    w.set(Status.INVALID, "ZS_NOT_COMPUTABLE");
                }
            }
        }
        for (String code : in.codes()) {
            out.put(code, work.get(code).result());
        }
        return out;
    }

    /** 2017 / 2005 版、其他站点：只看标记。 */
    private static Result simple(String code, Value v, String version) {
        if (v == null) {
            return Result.of(code, Status.MISSING, List.of("NO_DATA"), null, null, null);
        }
        List<String> reasons = new ArrayList<>(2);
        reasons.add("SIMPLE_RULE");
        if (v.flag() != null && !v.flag().isBlank() && !"N".equals(v.flag())) {
            reasons.add("FLAG:" + v.flag());
        }
        return Result.of(code, FlagRules.of(v.flag(), version), reasons, v.avg(), null, v.flag());
    }

    /** 单个因子自身的状态（还没看数据组）。 */
    private Work own(Input in, String code) {
        Work w = new Work(code);
        List<ProcessJudge.Sample> samples = in.fiveMinute() == null ? null : in.fiveMinute().get(code);
        if (samples != null && !samples.isEmpty()) {
            Result r = ProcessJudge.judge(code, samples, FIVE_MINUTE_EXPECTED);
            w.status = r.status();
            w.reasons.addAll(r.reasons());
            w.original = r.originalValue();
            w.flag = r.flag();
            return w;
        }
        Value v = in.values().get(code);
        if (v == null) {
            return w.set(Status.MISSING, "NO_DATA");
        }
        w.original = v.avg();
        w.flag = v.flag();
        FlagKind fk = FlagKind.of(v.flag());
        BigDecimal range = in.rangeUpper() == null ? null : in.rangeUpper().get(code);
        switch (fk) {
            case STOPPED -> {
                return w.set(Status.STOPPED, "FLAG:" + v.flag());
            }
            case DEVICE_INVALID -> {
                return w.set(Status.INVALID, "FLAG:" + v.flag());
            }
            case UNKNOWN -> {
                return w.set(Status.INVALID, "FLAG_UNKNOWN:" + v.flag());
            }
            case OVER_RANGE -> {
                // 废气超量程：以量程上限修正（8.1.1 b）），不知道量程就没法修正，判无效
                if (in.kind() == SourceKind.GAS && range != null
                        && (v.avg() == null || v.avg().compareTo(range) >= 0)) {
                    w.corrected = range;
                    w.reasons.add("FLAG:T");
                    return w.set(Status.CORRECTED, "OVER_RANGE");
                }
                return w.set(Status.INVALID, "FLAG:T");
            }
            default -> {
                if (fk == FlagKind.CONDITION) {
                    w.reasons.add("FLAG:" + v.flag());
                }
            }
        }
        if (v.empty()) {
            return w.set(Status.INVALID, "VALUE_MISSING");
        }
        String bad = UnflaggedChecks.invalidReason(in.kind(), code, v.min(), v.avg(), v.max(), oxygenEnriched);
        if (bad != null) {
            return w.set(Status.INVALID, bad);
        }
        if (in.kind() == SourceKind.WATER && SourceKind.WATER_FLOW.equals(code) && zeroFlow(v)) {
            return w.set(Status.STOPPED, "ZERO_FLOW");
        }
        CorrectionRules.Result c = rules.apply(in.kind(), code, v.avg(), range);
        return switch (c.outcome()) {
            case CORRECTED -> {
                w.corrected = c.value();
                yield w.set(Status.CORRECTED, c.reason());
            }
            case INVALID -> w.set(Status.INVALID, c.reason());
            case NONE -> w.set(Status.VALID, null);
        };
    }

    /** 废水流量为零：有累计值看累计值，没有看平均值。 */
    static boolean zeroFlow(Value v) {
        if (v.cou() != null) {
            return v.cou().signum() == 0;
        }
        return v.avg() != null && v.avg().signum() == 0;
    }
}
