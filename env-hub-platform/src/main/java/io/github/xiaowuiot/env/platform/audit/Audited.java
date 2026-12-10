package io.github.xiaowuiot.env.platform.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 操作审计：标在 controller 或 service 方法上，记录谁、什么时候、对什么、做了什么、结果、耗时。
 * <pre>
 * &#64;Audited(module = "site", action = "修改站点", target = "#id")
 * </pre>
 * 审计写入是异步的，不影响接口耗时；方法抛异常也会记录（结果为失败）。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Audited {

    /** 模块，如 {@code site}、{@code command}。 */
    String module();

    /** 动作，中文，如「新增站点」。 */
    String action();

    /** 操作对象的 SpEL，可以引用参数名和 {@code #result}，如 {@code #form.name}。 */
    String target() default "";
}
