package io.github.xiaowuiot.env.platform.validity;

import java.util.Set;

/**
 * 小时数据的数据标记 → 完整性状态（简化规则）。
 * <p>
 * 2025 版设备在废水、废气站点上按附录 G 的完整算法判定（{@link io.github.xiaowuiot.env.platform.validity.rule.HourJudge}）；
 * 2017 / 2005 版设备（这两版标准没有附录 G）和其他类型的站点（环境空气、地表水等，附录 G 只管固定污染源）用这里的规则：
 * <ul>
 *   <li>N（或没有标记）→ VALID</li>
 *   <li>停运、维护、校准类 → STOPPED</li>
 *   <li>其他标记 → INVALID</li>
 * </ul>
 * 停运 / 维护 / 校准类按版本取：
 * <ul>
 *   <li>2017（表 8，2005 同）：F 停运、M 维护、C 校准。B 是「与数采仪通讯异常」，算无效</li>
 *   <li>2025（表 10 设备标记、表 11 生产工况标记）：M 日常维护、C 校准、F 停运 / 停排、Sd 停炉（机）、B 闷炉。
 *   D 故障、T 超量程、Td 关键工况参数故障、St / Stc / Sth 启动、Sr 故障 / 事故算无效</li>
 * </ul>
 */
public final class FlagRules {

    private FlagRules() {
    }

    public enum Status {
        VALID, INVALID, STOPPED, MISSING,
        /** 有效，值按 8.1.1 b）/ 8.2.1 b）修正过（负值、零值、超量程），原值和修正值都保留 */
        CORRECTED;

        /** 一个小时里多个因子取最差的：MISSING &gt; INVALID &gt; STOPPED &gt; CORRECTED &gt; VALID。 */
        public int severity() {
            return switch (this) {
                case VALID -> 1;
                case CORRECTED -> 2;
                case STOPPED -> 3;
                case INVALID -> 4;
                case MISSING -> 5;
            };
        }

        /** 算有效（修正过的也算）。 */
        public boolean valid() {
            return this == VALID || this == CORRECTED;
        }
    }

    static final Set<String> STOPPED_2017 = Set.of("F", "M", "C");
    static final Set<String> STOPPED_2025 = Set.of("M", "C", "F", "Sd", "B");

    /**
     * @param version 数采仪的协议版本（2005 / 2017 / 2025），未知按 2017
     */
    public static Status of(String flag, String version) {
        if (flag == null || flag.isBlank() || "N".equals(flag)) {
            return Status.VALID;
        }
        Set<String> stopped = "2025".equals(version) ? STOPPED_2025 : STOPPED_2017;
        return stopped.contains(flag) ? Status.STOPPED : Status.INVALID;
    }
}
