package io.github.xiaowuiot.env.platform.web;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.stream.Collectors;

/**
 * 全局异常处理：所有错误都转成 {@link ApiResponse}，HTTP 状态码与错误码语义一致。
 * <p>
 * 只有未预期的异常才打堆栈日志；返回给前端的永远是固定文案，不带异常信息和堆栈。
 */
@Slf4j
@Order(Ordered.LOWEST_PRECEDENCE)
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 多条校验错误之间的分隔符（中文用全角分号）。 */
    private static final String SEPARATOR_ZH = "；";
    private static final String SEPARATOR_EN = "; ";

    @ExceptionHandler(BizException.class)
    ResponseEntity<ApiResponse<Void>> biz(BizException e) {
        return respond(e.getError(), e.getMessage());
    }

    /** 请求体字段校验失败（@Valid @RequestBody）、表单绑定失败。 */
    @ExceptionHandler(BindException.class)
    ResponseEntity<ApiResponse<Void>> bind(BindException e) {
        String message = e.getBindingResult().getAllErrors().stream()
                .map(err -> err instanceof FieldError f ? f.getField() + " " + f.getDefaultMessage() : err.getDefaultMessage())
                .collect(Collectors.joining(separator()));
        return respond(CommonError.BAD_REQUEST, message.isEmpty() ? CommonError.BAD_REQUEST.localizedMessage() : message);
    }

    /** 方法参数上的约束（@RequestParam @Min 之类，Spring 7 内置方法校验）。 */
    @ExceptionHandler(HandlerMethodValidationException.class)
    ResponseEntity<ApiResponse<Void>> methodValidation(HandlerMethodValidationException e) {
        String message = e.getParameterValidationResults().stream()
                .flatMap(r -> r.getResolvableErrors().stream()
                        .map(err -> r.getMethodParameter().getParameterName() + " " + err.getDefaultMessage()))
                .collect(Collectors.joining(separator()));
        return respond(CommonError.BAD_REQUEST, message);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<ApiResponse<Void>> constraint(ConstraintViolationException e) {
        String message = e.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + " " + v.getMessage())
                .collect(Collectors.joining(separator()));
        return respond(CommonError.BAD_REQUEST, message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiResponse<Void>> unreadable(HttpMessageNotReadableException e) {
        log.debug("请求体无法解析：{}", e.getMessage());
        return respond(CommonError.BAD_REQUEST, Messages.get("platform.web.bodyUnreadable"));
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiResponse<Void>> badParameter(Exception e) {
        String message = switch (e) {
            case MissingServletRequestParameterException m ->
                    Messages.get("platform.web.missingParameter", m.getParameterName());
            case MethodArgumentTypeMismatchException m -> Messages.get("platform.web.badParameter", m.getName());
            default -> CommonError.BAD_REQUEST.localizedMessage();
        };
        return respond(CommonError.BAD_REQUEST, message);
    }

    /** 来自库代码的参数异常，信息可能带内部细节，只记日志不返回。业务代码应抛 BizException。 */
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiResponse<Void>> illegalArgument(IllegalArgumentException e) {
        log.debug("参数不合法：{}", e.getMessage());
        return respond(CommonError.BAD_REQUEST, CommonError.BAD_REQUEST.localizedMessage());
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ApiResponse<Void>> tooLarge(MaxUploadSizeExceededException e) {
        return respond(CommonError.BAD_REQUEST, Messages.get("platform.web.uploadTooLarge"));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiResponse<Void>> method(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResponse.fail(CommonError.BAD_REQUEST, Messages.get("platform.web.methodNotSupported", e.getMethod())));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiResponse<Void>> mediaType(HttpMediaTypeNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiResponse.fail(CommonError.BAD_REQUEST, Messages.get("platform.web.mediaTypeNotSupported")));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ApiResponse<Void>> notFound(NoResourceFoundException e) {
        return respond(CommonError.NOT_FOUND, Messages.get("platform.web.noResource"));
    }

    /** {@code @PreAuthorize} 不通过（含 Spring Security 7 的 AuthorizationDeniedException）。 */
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiResponse<Void>> denied(AccessDeniedException e) {
        return respond(CommonError.FORBIDDEN, CommonError.FORBIDDEN.localizedMessage());
    }

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ApiResponse<Void>> unauthenticated(AuthenticationException e) {
        return respond(CommonError.UNAUTHORIZED, CommonError.UNAUTHORIZED.localizedMessage());
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ApiResponse<Void>> optimisticLock(OptimisticLockingFailureException e) {
        return respond(CommonError.CONFLICT, Messages.get("platform.web.optimisticLock"));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ApiResponse<Void>> integrity(DataIntegrityViolationException e) {
        log.info("数据完整性冲突：{}", e.getMostSpecificCause().getMessage());
        return respond(CommonError.CONFLICT, CommonError.CONFLICT.localizedMessage());
    }

    /** 客户端已断开（下载、长轮询中途关闭页面），没有必要也没法再写响应。 */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    void clientGone() {
        // 忽略
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiResponse<Void>> unexpected(Exception e, HttpServletRequest request) {
        log.error("接口异常 {} {}", request.getMethod(), request.getRequestURI(), e);
        return respond(CommonError.INTERNAL, CommonError.INTERNAL.localizedMessage());
    }

    private static String separator() {
        return Messages.isChinese() ? SEPARATOR_ZH : SEPARATOR_EN;
    }

    private static ResponseEntity<ApiResponse<Void>> respond(ErrorCode error, String message) {
        return ResponseEntity.status(error.httpStatus()).body(ApiResponse.fail(error, message));
    }
}
