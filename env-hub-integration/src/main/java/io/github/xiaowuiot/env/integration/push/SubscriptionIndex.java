package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.integration.support.SiteScope;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * 订阅在内存里的编译结果：按事件类型建好的数组索引。一条事件进来只做一次数组查找，
 * 然后对这个类型下的几个订阅判断范围、周期、因子和过滤条件。不可变，配置变更时整体替换（读路径无锁）。
 */
public final class SubscriptionIndex {

    private static final Compiled[] NONE = new Compiled[0];

    /**
     * 编译好的订阅。
     *
     * @param factors  只推这些因子，空表示全部
     * @param periods  统计数据只推这些周期，空表示全部（只对 data.stat 生效）
     * @param filter   过滤条件（并且）编译成的谓词
     * @param template 字段模板，标准报文为 identity
     */
    public record Compiled(long id, String name, long targetId, Set<EventType> types, SiteScope scope,
                           Set<String> factors, Set<HubEvent.Period> periods,
                           Predicate<Map<String, Object>> filter, UnaryOperator<Map<String, Object>> template) {

        /** 周期过滤：只对统计数据生效。 */
        public boolean acceptsPeriod(HubEvent event) {
            return periods.isEmpty() || !(event instanceof HubEvent.StatReported s) || periods.contains(s.period());
        }
    }

    public static final SubscriptionIndex EMPTY = new SubscriptionIndex(List.of());

    private final Map<EventType, Compiled[]> byType = new EnumMap<>(EventType.class);
    private final int size;

    public SubscriptionIndex(Collection<Compiled> subscriptions) {
        Map<EventType, List<Compiled>> lists = new EnumMap<>(EventType.class);
        for (Compiled c : subscriptions) {
            for (EventType t : c.types()) {
                lists.computeIfAbsent(t, k -> new ArrayList<>()).add(c);
            }
        }
        for (EventType t : EventType.values()) {
            List<Compiled> l = lists.get(t);
            byType.put(t, l == null ? NONE : l.toArray(Compiled[]::new));
        }
        this.size = subscriptions.size();
    }

    public Compiled[] forType(EventType type) {
        return byType.get(type);
    }

    public int size() {
        return size;
    }

    /** 有没有订阅原始报文（有才向总线订阅，免得接入层为每帧额外拷贝）。 */
    public boolean wantsRaw() {
        return byType.get(EventType.RAW_FRAME).length > 0;
    }

    /** 把多个过滤条件合成一个「并且」谓词。 */
    public static Predicate<Map<String, Object>> allOf(List<FilterCondition> conditions) {
        if (conditions == null || conditions.isEmpty()) {
            return m -> true;
        }
        List<Predicate<Map<String, Object>>> compiled = conditions.stream().map(FilterCondition::compile).toList();
        if (compiled.size() == 1) {
            return compiled.getFirst();
        }
        return m -> {
            for (Predicate<Map<String, Object>> p : compiled) {
                if (!p.test(m)) {
                    return false;
                }
            }
            return true;
        };
    }
}
