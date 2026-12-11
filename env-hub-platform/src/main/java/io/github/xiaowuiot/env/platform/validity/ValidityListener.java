package io.github.xiaowuiot.env.platform.validity;

import io.github.xiaowuiot.env.platform.validity.rule.HourJudge;
import io.github.xiaowuiot.env.platform.validity.rule.SourceKind;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一个站点一段时间的有效性重算完以后（同一事务里）调用，排放量计算接在这里：排放量要用有效小时浓度。
 */
public interface ValidityListener {

    /**
     * @param start  重算的第一个小时
     * @param last   重算的最后一个小时（含）
     * @param main   主要污染物
     * @param hours  每台数采仪每个判定过的小时
     */
    record SiteHours(long siteId, SourceKind kind, Instant start, Instant last, Set<String> main,
                     List<JudgedHour> hours) {
    }

    /**
     * @param version 数采仪协议版本
     * @param values  这一小时报的小时数据（全部因子）
     * @param results 归这台数采仪的因子的判定结果（只含写进完整性表的）
     */
    record JudgedHour(long dauId, String version, Instant hour, Map<String, HourJudge.Value> values,
                      Map<String, HourJudge.Result> results) {
    }

    void recomputed(SiteHours hours);
}
