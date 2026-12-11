package io.github.xiaowuiot.env.ai.agent;

/**
 * 待确认动作执行后的结果。
 *
 * @param data 执行结果的数据（命令记录 ID、报警处置结果……），可以为空
 */
public record ActionOutcome(boolean success, String message, Object data) {

    public static ActionOutcome ok(String message, Object data) {
        return new ActionOutcome(true, message, data);
    }

    public static ActionOutcome failed(String message) {
        return new ActionOutcome(false, message, null);
    }
}
