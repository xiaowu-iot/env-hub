package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.platform.data.store.StatRow;

import java.time.Instant;
import java.util.List;

/**
 * 入库过程中的扩展点：补采回包归属到补采任务的命令、统计数据写完后重算完整性。
 * 在入库的写线程里调用，实现里不要做耗时的事。
 */
public interface DataHook {

    /**
     * 平台提取回来（fetched）但没带命令 ID 的统计数据，归属到哪条命令。
     *
     * @return 命令记录 ID，认不出来返回 null
     */
    default Long attribute(long dauId, HubEvent.Period period, Instant dataTime) {
        return null;
    }

    /** 一批统计数据写完：新插入的和被覆盖修改的行。 */
    default void written(List<StatRow> changed) {
    }
}
