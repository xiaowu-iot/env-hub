package io.github.xiaowuiot.env.platform.validity.rule;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * 数采仪在某个小时是不是「在用」（在用的才记缺数）：按启用 / 停用记录还原出停用区间。
 * <ul>
 *   <li>整个小时都在用才算：小时中间停用、或小时中间才重新启用的，这一小时不记缺数（现场机那一小时可能本来就没连着）。</li>
 *   <li>第一条记录之前的状态：第一条是停用，之前就是在用；第一条是启用，之前就是停用。</li>
 *   <li>没有任何启用 / 停用记录（老数据、直接改库的）：按当前状态。</li>
 * </ul>
 * 登记时间（数采仪建档时间、2025 版的激活时间）之前的小时在调用方另外排除。
 */
public final class DauActivity {

    /** 一条启用 / 停用记录：在 at 时刻变成 active。 */
    public record Change(Instant at, boolean active) {
    }

    private final boolean currentlyActive;
    private final List<Change> changes;

    /**
     * @param changes 启用 / 停用记录（顺序不限）
     */
    public DauActivity(boolean currentlyActive, List<Change> changes) {
        this.currentlyActive = currentlyActive;
        this.changes = changes.stream().sorted(Comparator.comparing(Change::at)).toList();
    }

    /** [hour, hour + 1h) 整段都在用。 */
    public boolean activeThroughout(Instant hour) {
        if (changes.isEmpty()) {
            return currentlyActive;
        }
        Instant end = hour.plus(Duration.ofHours(1));
        boolean state = !changes.getFirst().active();
        for (Change c : changes) {
            if (!c.at().isAfter(hour)) {
                state = c.active();
            } else if (c.at().isBefore(end)) {
                // 小时中间停用，或小时开始时还停着、中间才启用：都不算整段在用
                if (!c.active() || !state) {
                    return false;
                }
            } else {
                break;
            }
        }
        return state;
    }
}
