package io.github.xiaowuiot.env.platform.ops;

import io.micrometer.core.instrument.Measurement;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Statistic;
import io.micrometer.core.instrument.search.Search;

import java.util.Map;
import java.util.TreeMap;

/**
 * 从 Micrometer 读各模块登记的指标：只读、按名字和标签求和。模块没启用时指标不存在，读出来是 0。
 */
final class OpsMetrics {

    private final MeterRegistry registry;

    OpsMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** 同名指标（可按一组标签过滤）的当前值之和：Gauge 取 VALUE，Counter / FunctionCounter 取 COUNT。 */
    double sum(String name, String... tags) {
        Search search = registry.find(name);
        if (tags.length > 0) {
            search = search.tags(tags);
        }
        double total = 0;
        for (Meter m : search.meters()) {
            total += value(m);
        }
        return total;
    }

    /** 按某个标签分组求和，如在线会话按协议版本：{2017=30, 2025=2}。 */
    Map<String, Double> sumBy(String name, String tagKey) {
        Map<String, Double> out = new TreeMap<>();
        for (Meter m : registry.find(name).meters()) {
            String key = m.getId().getTag(tagKey);
            if (key != null) {
                out.merge(key, value(m), Double::sum);
            }
        }
        return out;
    }

    private static double value(Meter m) {
        for (Measurement ms : m.measure()) {
            Statistic s = ms.getStatistic();
            if (s == Statistic.VALUE || s == Statistic.COUNT) {
                double v = ms.getValue();
                return Double.isFinite(v) ? v : 0;
            }
        }
        return 0;
    }
}
