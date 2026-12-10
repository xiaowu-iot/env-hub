package io.github.xiaowuiot.env.core.common;

import io.github.xiaowuiot.env.core.i18n.Messages;

/**
 * 错误码。各模块用自己的枚举实现这个接口，码段约定：
 * <ul>
 *   <li>4xx / 5xx：与 HTTP 语义一致的通用错误，见 {@link CommonError}</li>
 *   <li>10xxx：接入与指令</li>
 *   <li>20xxx：平台业务</li>
 *   <li>30xxx：媒体</li>
 *   <li>40xxx：平台互联与推送</li>
 *   <li>50xxx：AI 与 Agent</li>
 * </ul>
 */
public interface ErrorCode {

    int code();

    /** 中文默认文案。对外返回时用 {@link #localizedMessage()}。 */
    String message();

    /**
     * 按当前语言取文案：资源文件里的 {@code error.<错误码>}，没有配置时用 {@link #message()}。
     */
    default String localizedMessage() {
        return Messages.getOrDefault("error." + code(), message());
    }

    /** 对应的 HTTP 状态码，默认 400。 */
    default int httpStatus() {
        return 400;
    }
}
