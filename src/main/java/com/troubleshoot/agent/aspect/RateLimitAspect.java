package com.troubleshoot.agent.aspect;

import com.troubleshoot.agent.config.RedisKeyConstants;
import com.troubleshoot.agent.exception.RateLimitExceededException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

/**
 * 滑动窗口限流切面
 *
 * <p>设计说明：
 * 基于Redis + Lua脚本实现分布式滑动窗口限流，保证多实例部署下的限流一致性。
 * </p>
 *
 * <p>算法原理（滑动窗口）：
 * <pre>
 *   |---已过期---|---当前窗口内请求---|---窗口---|
 *               ↑                    ↑
 *           windowStart           当前时间
 *   Key = rate_limit:{userId}:{windowStart}
 * </pre>
 * 使用固定窗口（按分钟对齐）近似滑动窗口，简单高效且Redis Key会自动过期清理。
 * </p>
 *
 * <p>为什么用Lua脚本而非多次Redis命令？
 * <ul>
 *   <li>原子性：INCR + EXPIRE必须在同一事务中完成，避免Key泄漏</li>
 *   <li>减少网络往返：单次RTT完成判断+计数，降低延迟</li>
 *   <li>竞态安全：高并发下避免"先INCR再判断"导致的超限放行</li>
 * </ul>
 * </p>
 */
@Slf4j
@Aspect
@Component
public class RateLimitAspect {

    private final StringRedisTemplate redisTemplate;

    /** 每分钟最大请求数，从配置读取 */
    @Value("${rate-limit.requests-per-minute:30}")
    private int requestsPerMinute;

    /** 滑动窗口大小（秒），从配置读取 */
    @Value("${rate-limit.window-seconds:60}")
    private int windowSeconds;

    /**
     * Lua脚本：原子化执行"判断限流 + 递增计数 + 设置过期时间"
     *
     * <p>脚本逻辑：
     * <ol>
     *   <li>获取当前Key的计数值</li>
     *   <li>若计数 >= 限流阈值，返回-1表示被限流</li>
     *   <li>否则INCR计数，首次设置TTL，返回新计数值</li>
     * </ol>
     * </p>
     */
    private static final String RATE_LIMIT_LUA_SCRIPT = """
            local key = KEYS[1]
            local limit = tonumber(ARGV[1])
            local current = tonumber(redis.call('GET', key) or '0')
            if current >= limit then
                return -1
            end
            local result = redis.call('INCR', key)
            if result == 1 then
                redis.call('EXPIRE', key, ARGV[2])
            end
            return result
            """;

    private final DefaultRedisScript<Long> redisScript;

    public RateLimitAspect(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.redisScript = new DefaultRedisScript<>();
        this.redisScript.setScriptText(RATE_LIMIT_LUA_SCRIPT);
        this.redisScript.setResultType(Long.class);
    }

    /**
     * 环绕通知：拦截所有标注@RateLimit注解的方法
     *
     * <p>执行流程：
     * <ol>
     *   <li>解析限流Key（注解指定 或 自动生成）</li>
     *   <li>从HTTP请求中提取用户标识（优先userId，降级为客户端IP）</li>
     *   <li>执行Lua脚本进行限流判断</li>
     *   <li>通过则放行，被限流则抛出RateLimitExceededException</li>
     * </ol>
     * </p>
     */
    @Around("@annotation(com.troubleshoot.agent.aspect.RateLimit)")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        // 1. 构建限流Key
        String rateLimitKey = buildRateLimitKey(joinPoint);

        // 2. 提取用户标识
        String userId = extractUserId();

        // 3. 计算当前窗口起始时间（按分钟对齐，实现固定窗口近似）
        long windowStart = System.currentTimeMillis() / 1000 / windowSeconds;
        String redisKey = RedisKeyConstants.RATE_LIMIT_PREFIX + userId + ":" + windowStart;

        // 4. 执行Lua脚本，原子化完成限流判断
        Long result = redisTemplate.execute(
                redisScript,
                Collections.singletonList(redisKey),
                String.valueOf(requestsPerMinute),
                String.valueOf(windowSeconds)
        );

        // 5. 结果判断：-1表示被限流
        if (result != null && result == -1) {
            log.warn("限流触发: userId={}, key={}, limit={}/{} s", userId, rateLimitKey, requestsPerMinute, windowSeconds);
            throw new RateLimitExceededException(requestsPerMinute, requestsPerMinute);
        }

        log.debug("限流通过: userId={}, key={}, currentCount={}", userId, rateLimitKey, result);

        // 6. 放行，继续执行业务逻辑
        return joinPoint.proceed();
    }

    /**
     * 构建限流Key
     *
     * <p>优先使用@RateLimit注解中指定的key，
     * 若为空则按"类名:方法名"自动生成，确保每个接口独立限流。</p>
     */
    private String buildRateLimitKey(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        RateLimit rateLimit = method.getAnnotation(RateLimit.class);

        String key = rateLimit.key();
        if (key == null || key.isBlank()) {
            // 自动生成：类简名 + 方法名
            key = joinPoint.getTarget().getClass().getSimpleName() + ":" + method.getName();
        }
        return key;
    }

    /**
     * 提取用户标识
     *
     * <p>优先级策略：
     * <ol>
     *   <li>HTTP Header中的X-User-Id（适合已通过网关鉴权的请求）</li>
     *   <li>客户端IP地址（降级方案，适合未登录场景或开发调试）</li>
     * </ol>
     * </p>
     */
    private String extractUserId() {
        try {
            ServletRequestAttributes attributes = (ServletRequestAttributes)
                    RequestContextHolder.getRequestAttributes();
            if (attributes != null) {
                HttpServletRequest request = attributes.getRequest();

                // 优先从Header获取用户ID
                String userId = request.getHeader("X-User-Id");
                if (userId != null && !userId.isBlank()) {
                    return userId;
                }

                // 降级为客户端IP
                return getClientIp(request);
            }
        } catch (Exception e) {
            log.debug("提取用户标识失败，使用默认值: {}", e.getMessage());
        }
        return "anonymous";
    }

    /**
     * 获取客户端真实IP
     *
     * <p>依次检查代理头X-Forwarded-For和X-Real-IP，
     * 适配Nginx/SLB等反向代理场景。</p>
     */
    private String getClientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Forwarded-For");
        if (ip != null && !ip.isBlank() && !"unknown".equalsIgnoreCase(ip)) {
            // X-Forwarded-For可能包含多个IP，取第一个（真实客户端IP）
            return ip.split(",")[0].trim();
        }
        ip = request.getHeader("X-Real-IP");
        if (ip != null && !ip.isBlank() && !"unknown".equalsIgnoreCase(ip)) {
            return ip;
        }
        return request.getRemoteAddr();
    }
}
