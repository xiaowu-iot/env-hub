package io.github.xiaowuiot.env.platform.common;

import io.github.xiaowuiot.env.core.common.BizException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

import java.util.Comparator;
import java.util.Set;

/**
 * 手动校验表单（导入时每行组装出表单对象，走和接口一样的约束）。
 */
public final class Forms {

    private Forms() {
    }

    public static <T> T validate(Validator validator, T form) {
        Set<ConstraintViolation<T>> violations = validator.validate(form);
        if (!violations.isEmpty()) {
            ConstraintViolation<T> first = violations.stream()
                    .min(Comparator.comparing(v -> v.getPropertyPath().toString())).orElseThrow();
            throw BizException.badRequest(first.getPropertyPath() + " " + first.getMessage());
        }
        return form;
    }
}
