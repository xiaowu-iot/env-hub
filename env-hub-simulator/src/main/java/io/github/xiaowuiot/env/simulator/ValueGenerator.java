package io.github.xiaowuiot.env.simulator;

import io.github.xiaowuiot.env.simulator.SimulatorOptions.Medium;
import io.github.xiaowuiot.env.simulator.SimulatorOptions.Scenario;
import io.github.xiaowuiot.protocol.hj212.Hj212Factors;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 生成合理的监测数值：围绕基准值做慢变化加小噪声，按场景插入超标值和故障标记。
 * 小数位按编码字典（2025 版附录 B）的数据类型格式化，2005 版换成原编码。
 */
final class ValueGenerator {

    /**
     * 一个因子。
     *
     * @param base      基准值
     * @param amplitude 波动幅度
     * @param limit     限值（超标场景用），没有为 0
     * @param flow      是流量：统计数据带累计量 Cou
     */
    record FactorSpec(String code, double base, double amplitude, double limit, boolean flow) {
    }

    private static final List<FactorSpec> WATER = List.of(
            new FactorSpec("w01018", 35, 10, 100, false),
            new FactorSpec("w21003", 2.0, 1.0, 8, false),
            new FactorSpec("w01001", 7.2, 0.4, 0, false),
            new FactorSpec("w00000", 12, 3, 0, true));

    private static final List<FactorSpec> GAS = List.of(
            new FactorSpec("a34013", 8, 3, 20, false),
            new FactorSpec("a21026", 25, 10, 50, false),
            new FactorSpec("a21002", 60, 20, 100, false),
            new FactorSpec("a19001", 10, 1, 0, false),
            new FactorSpec("a00000", 35, 5, 0, true));

    private final List<FactorSpec> factors;
    private final Scenario scenario;
    private final int versionCode;
    private final double phase = ThreadLocalRandom.current().nextDouble(Math.PI * 2);
    private long tick;

    ValueGenerator(Medium medium, Scenario scenario, int versionCode) {
        this.factors = medium == Medium.GAS ? GAS : WATER;
        this.scenario = scenario;
        this.versionCode = versionCode;
    }

    /** 一条实时数据：编码 → Rtd、Flag。 */
    Map<String, Map<String, String>> realtime() {
        long t = tick++;
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (int i = 0; i < factors.size(); i++) {
            FactorSpec f = factors.get(i);
            double v = sample(f, t, i);
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("Rtd", format(f.code(), v));
            fields.put("Flag", flag(t, i));
            out.put(code(f.code()), fields);
        }
        return out;
    }

    /**
     * 一条统计数据（分钟 / 小时 / 日）：编码 → Min、Avg、Max（流量带 Cou）、Flag。
     *
     * @param seconds 时段长度，算流量累计量用
     */
    Map<String, Map<String, String>> statistics(long seconds) {
        long t = tick++;
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (int i = 0; i < factors.size(); i++) {
            FactorSpec f = factors.get(i);
            double avg = sample(f, t, i);
            double spread = f.amplitude() * 0.2;
            Map<String, String> fields = new LinkedHashMap<>();
            if (f.flow()) {
                // 废水流量 L/s → 时段累计 m³；废气流量 m³/s → 时段累计 m³
                double cou = f.code().startsWith("w") ? avg * seconds / 1000 : avg * seconds;
                fields.put("Cou", BigDecimal.valueOf(cou).setScale(2, RoundingMode.HALF_UP).toPlainString());
            }
            fields.put("Min", format(f.code(), Math.max(0, avg - spread)));
            fields.put("Avg", format(f.code(), avg));
            fields.put("Max", format(f.code(), avg + spread));
            fields.put("Flag", flag(t, i));
            out.put(code(f.code()), fields);
        }
        return out;
    }

    private double sample(FactorSpec f, long t, int index) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        double v = f.base() + f.amplitude() * 0.6 * Math.sin(phase + t / 20.0 + index)
                + f.amplitude() * 0.4 * (r.nextDouble() * 2 - 1);
        // 超标场景：主要因子（第一个有限值的）每 5 条超一次，到限值的 1.3~1.8 倍
        if (scenario == Scenario.OVER_LIMIT && f.limit() > 0 && index == firstLimited() && t % 5 == 4) {
            v = f.limit() * (1.3 + r.nextDouble() * 0.5);
        }
        return Math.max(0, v);
    }

    private int firstLimited() {
        for (int i = 0; i < factors.size(); i++) {
            if (factors.get(i).limit() > 0) {
                return i;
            }
        }
        return 0;
    }

    /** 故障场景：第二个因子每 6 条一次故障 D，全部因子每 10 条一次维护 M。 */
    private String flag(long t, int index) {
        if (scenario != Scenario.FAULT) {
            return "N";
        }
        if (t % 10 == 9) {
            return "M";
        }
        return index == 1 && t % 6 == 3 ? "D" : "N";
    }

    /** 2005 版用两三位的原编码。 */
    private String code(String code) {
        if (versionCode != 0) {
            return code;
        }
        Hj212Factors.Factor f = Hj212Factors.get(code);
        return f != null && f.code2005 != null && !f.code2005.isEmpty() ? f.code2005 : code;
    }

    private static String format(String code, double v) {
        Hj212Factors.Factor f = Hj212Factors.get(code);
        int decimals = f != null ? f.decimals : 2;
        return BigDecimal.valueOf(v).setScale(decimals, RoundingMode.HALF_UP).toPlainString();
    }
}
