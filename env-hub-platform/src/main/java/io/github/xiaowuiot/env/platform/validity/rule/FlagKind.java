package io.github.xiaowuiot.env.platform.validity.rule;

import java.util.Set;

/**
 * 2025 版数据标记的分类（6.7.4，表 10、表 11）。
 * <p>
 * 附录 G.1 a）说「按表 10 识别自动监测数据的有效性」：数据有没有效只看表 10 的设备标记。表 11 是生产工况标记，
 * 说明的是生产设施的状态，仪器本身正常，测到的数据仍然有效（启动、停炉、闷炉、故障 / 事故时照样在排放）；
 * 其中「停运 / 停排」（F）按 8.1.1 e）不参与统计。
 */
public enum FlagKind {
    /** N 或没有标记 */
    NORMAL,
    /** 表 10：D 故障、C 校准、M 日常维护、Td 关键工况参数故障，数据无效 */
    DEVICE_INVALID,
    /** 表 10：T 超量程。废气按 8.1.1 b）以量程上限修正后有效，废水无效 */
    OVER_RANGE,
    /** 表 11：F 停运（废气）/ 停排（废水），不参与统计 */
    STOPPED,
    /** 表 11：St / Stc / Sth 启动、Sd 停炉（机）、B 闷炉、Sr 故障 / 事故，数据有效 */
    CONDITION,
    /** 2025 版没有的标记（如 2017 版的 S，或地方细化的代码），按无效处理，留给人工核查 */
    UNKNOWN;

    private static final Set<String> DEVICE = Set.of("D", "C", "M", "Td");
    private static final Set<String> CONDITIONS = Set.of("St", "Stc", "Sth", "Sd", "B", "Sr");

    public static FlagKind of(String flag) {
        if (flag == null || flag.isBlank() || "N".equals(flag)) {
            return NORMAL;
        }
        if (DEVICE.contains(flag)) {
            return DEVICE_INVALID;
        }
        if ("T".equals(flag)) {
            return OVER_RANGE;
        }
        if ("F".equals(flag)) {
            return STOPPED;
        }
        return CONDITIONS.contains(flag) ? CONDITION : UNKNOWN;
    }

    /** 这类标记的数据本身算有效（还要再过附录 G 的数值判定和数据组规则）。 */
    public boolean dataValid() {
        return this == NORMAL || this == CONDITION;
    }
}
