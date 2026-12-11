package io.github.xiaowuiot.env.platform.validity.rule;

import java.util.Set;

/**
 * 污染源类别：决定用附录 G 的哪一节、8.1.1 还是 8.2.1、附录 D 的哪种算法。
 * <p>
 * 附录 G、第 8 章只针对固定污染源（废水、废气）。环境空气、地表水、噪声、扬尘等站点没有对应的有效性规则，
 * 归到 {@link #OTHER}，按数据标记简化判定、不算排放量。
 */
public enum SourceKind {
    /** 废水（水污染源），附录 G.2、8.2.1、附录 D.1 */
    WATER,
    /** 废气（大气污染源），附录 G.3、8.1.1、附录 D.2 */
    GAS,
    OTHER;

    /** 废水流量 */
    public static final String WATER_FLOW = "w00000";
    /** pH 值 */
    public static final String PH = "w01001";
    /** 水温 */
    public static final String WATER_TEMP = "w01010";
    /** 废气流量（标干） */
    public static final String GAS_FLOW = "a00000";
    /** 废气流速 */
    public static final String GAS_VELOCITY = "a01011";
    /** 废气温度 */
    public static final String GAS_TEMP = "a01012";
    /** 废气压力 */
    public static final String GAS_PRESSURE = "a01013";
    /** 废气含湿量 */
    public static final String GAS_HUMIDITY = "a01014";
    /** 氧含量 */
    public static final String OXYGEN = "a19001";
    /** 焚烧炉平均温度（2111 炉膛温度 5 min 均值） */
    public static final String FURNACE_TEMP = "a01901";

    /**
     * 表 G.1 列的废水主要污染物：化学需氧量、总有机碳、氨氮、总磷、总氮。原文写了「等」，
     * 站点因子配置里勾了「参与排放量」的因子也按主要污染物算。
     */
    public static final Set<String> MAIN_WATER = Set.of("w01018", "w01020", "w21003", "w21011", "w21001");
    /** 表 G.2 列的废气主要污染物：二氧化硫、氮氧化物、颗粒物、一氧化碳、氯化氢（同样可由站点配置补充）。 */
    public static final Set<String> MAIN_GAS = Set.of("a21026", "a21002", "a34013", "a21005", "a21024");
    /**
     * 参与废气流量计算的参数（表 G.2「废气流速、废气压力等」）：流速、压力，再加上标干流量换算要用的温度、含湿量。
     */
    public static final Set<String> GAS_FLOW_PARAMS = Set.of(GAS_VELOCITY, GAS_TEMP, GAS_PRESSURE, GAS_HUMIDITY);

    /** 站点类型 → 污染源类别：WASTEWATER 废水排口、WASTEGAS 废气排口，其余都是 OTHER。 */
    public static SourceKind ofSiteType(String siteType) {
        if ("WASTEWATER".equals(siteType)) {
            return WATER;
        }
        if ("WASTEGAS".equals(siteType)) {
            return GAS;
        }
        return OTHER;
    }

    /** 这类污染源的流量因子，OTHER 为空。 */
    public String flowCode() {
        return switch (this) {
            case WATER -> WATER_FLOW;
            case GAS -> GAS_FLOW;
            case OTHER -> null;
        };
    }

    /** 内置的主要污染物。 */
    public Set<String> mainPollutants() {
        return switch (this) {
            case WATER -> MAIN_WATER;
            case GAS -> MAIN_GAS;
            case OTHER -> Set.of();
        };
    }
}
