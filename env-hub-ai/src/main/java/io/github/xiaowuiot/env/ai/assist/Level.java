package io.github.xiaowuiot.env.ai.assist;

/**
 * 规则结论的级别：报文解读的每项检查、接入诊断的每个原因、巡检的每条发现都用它。
 */
public enum Level {
    /** 正常，或者只是说明 */
    OK,
    /** 有问题但不影响收数，或者需要人核实 */
    WARN,
    /** 会导致收不到、解不开、数据不对 */
    ERROR;

    public static Level max(Level a, Level b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
