package io.github.xiaowuiot.env.core.common;

import io.github.xiaowuiot.env.core.i18n.Messages;
import lombok.Getter;

import java.io.Serial;

/**
 * 业务异常：带错误码，由全局异常处理转换成 {@link ApiResponse}。不记录堆栈，构造开销小。
 * <p>
 * 文案要多语言：用 {@link #i18n(ErrorCode, String, Object...)} 传资源文件的键，或者传 {@link Messages#get} 取好的文案，
 * 不要直接写中文字符串。只传错误码时用错误码的默认文案（{@link ErrorCode#localizedMessage()}）。
 */
@Getter
public class BizException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient ErrorCode error;

    public BizException(ErrorCode error) {
        this(error, error.localizedMessage(), null);
    }

    public BizException(ErrorCode error, String message) {
        this(error, message, null);
    }

    public BizException(ErrorCode error, String message, Throwable cause) {
        super(message, cause, false, false);
        this.error = error;
    }

    /** 按资源文件的键取当前语言的文案，如 {@code BizException.i18n(CommonError.BAD_REQUEST, "push.template.timezoneInvalid", tz)}。 */
    public static BizException i18n(ErrorCode error, String key, Object... args) {
        return new BizException(error, Messages.get(key, args));
    }

    /** 已经是当前语言的文案，用 String.format 拼参数。 */
    public static BizException of(ErrorCode error, String format, Object... args) {
        return new BizException(error, args.length == 0 ? format : format.formatted(args));
    }

    /** @param what 已经取好当前语言的名称，如 {@code Messages.get("push.subscription")} */
    public static BizException notFound(String what) {
        return new BizException(CommonError.NOT_FOUND, Messages.get("common.notFound", what));
    }

    public static BizException badRequest(String message) {
        return new BizException(CommonError.BAD_REQUEST, message);
    }
}
