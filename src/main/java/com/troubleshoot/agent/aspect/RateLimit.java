package com.troubleshoot.agent.aspect;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 接口限流注解
 *
 * <p>设计说明：
 * 基于滑动窗口算法的声明式限流，通过AOP切面拦截被标注的方法。
 * 底层使用Redis + Lua脚本实现原子计数，保证分布式环境下的限流准确性。
 * </p>
 *
 * <p>使用方式：在Controller方法上标注@RateLimit即可启用限流保护。
 * 限流参数（RPM、窗口大小）统一从application.yml读取，无需在注解中硬编码。</p>
 *
 * <pre>
 * {@literal @}RateLimit
 * {@literal @}PostMapping("/analyze")
 * public ApiResponse<AnalysisResponse> analyze(...) { ... }
 * </pre>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RateLimit {

    /**
     * 限流Key前缀，默认为空时使用"类名:方法名"自动生成。
     * 若多个接口需要共享同一限流配额，可指定相同的key。
     */
    String key() default "";
}
