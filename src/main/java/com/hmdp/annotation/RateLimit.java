package com.hmdp.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 滑动窗口限流注解。
 *
 * 用法：标在 Controller 方法上，AOP 会在方法执行前拦截。
 *
 * 示例：
 *   @RateLimit(limit = 100, window = 60, dimension = RateLimit.Dimension.USER)
 *
 * 注意：多个维度同时生效时，任一维度超限即拒绝。
 * 由于注解无法在同一方法上重复标注多个不同参数，
 * 这里用数组支持一次声明多个维度。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimit {

    /** 窗口内允许的最大请求数 */
    int limit() default 100;

    /** 窗口大小（秒） */
    int window() default 60;

    /** 限流维度，可同时指定多个 */
    Dimension[] dimension() default {Dimension.GLOBAL};

    /** 业务标识，用于拼 key；为空时用「类名.方法名」 */
    String name() default "";

    /** 超限时的提示信息 */
    String message() default "访问过于频繁，请稍后再试";

    enum Dimension {
        /** 全局维度：保护后端总容量 */
        GLOBAL,
        /** IP 维度：防同一台机器批量请求 */
        IP,
        /** 用户维度：防单个用户刷接口（需登录） */
        USER
    }
}