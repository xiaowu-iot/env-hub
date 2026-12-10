package io.github.xiaowuiot.env.platform.audit;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.security.AuthPrincipal;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import io.github.xiaowuiot.env.platform.web.ClientInfo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link Audited} 的切面。操作对象的 SpEL 表达式编译一次后缓存；表达式求值出错只记日志，不影响业务。
 */
@Slf4j
@Aspect
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AuditAspect {

    private static final SpelExpressionParser PARSER = new SpelExpressionParser();
    private static final ParameterNameDiscoverer NAMES = new DefaultParameterNameDiscoverer();

    private final AuditRecorder recorder;
    private final Map<String, Expression> expressions = new ConcurrentHashMap<>();

    @Around("@annotation(audited)")
    public Object around(ProceedingJoinPoint pjp, Audited audited) throws Throwable {
        long start = System.nanoTime();
        Optional<AuthPrincipal> user = SecurityContexts.principal();
        ClientInfo client = ClientInfo.current();
        Object result = null;
        Throwable failure = null;
        try {
            result = pjp.proceed();
            return result;
        } catch (Throwable t) {
            failure = t;
            throw t;
        } finally {
            long ms = (System.nanoTime() - start) / 1_000_000;
            String target = target(pjp, audited, result);
            recorder.audit(user.map(AuthPrincipal::userId).orElse(null),
                    user.map(AuthPrincipal::username).orElse("system"),
                    audited.module(), audited.action(), target, failure == null, describe(failure), ms, client);
        }
    }

    private String target(ProceedingJoinPoint pjp, Audited audited, Object result) {
        if (audited.target().isBlank()) {
            return null;
        }
        try {
            MethodSignature sig = (MethodSignature) pjp.getSignature();
            var ctx = new MethodBasedEvaluationContext(pjp.getTarget(), sig.getMethod(), pjp.getArgs(), NAMES);
            ctx.setVariable("result", result);
            Object value = expressions.computeIfAbsent(audited.target(), PARSER::parseExpression).getValue(ctx);
            return value == null ? null : value.toString();
        } catch (RuntimeException e) {
            log.debug("审计对象表达式求值失败：{}，{}", audited.target(), e.toString());
            return null;
        }
    }

    /** 业务异常记录错误文案，其他异常只记类型，不把内部细节写进审计。 */
    private static String describe(Throwable t) {
        return switch (t) {
            case null -> null;
            case BizException b -> b.getMessage();
            case AccessDeniedException a -> Messages.get("platform.audit.noPermission");
            default -> t.getClass().getSimpleName();
        };
    }
}
