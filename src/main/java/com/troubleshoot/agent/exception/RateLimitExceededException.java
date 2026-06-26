package com.troubleshoot.agent.exception;

import lombok.Getter;

/**
 * 限流超限异常
 *
 * <p>设计说明：
 * 当滑动窗口内的请求数超过配置的上限时，由RateLimitAspect抛出此异常。
 * GlobalExceptionHandler会捕获并返回429状态码，告知客户端降低请求频率。</p>
 *
 * <p>与BusinessException分离为独立类，原因：
 * <ul>
 *   <li>HTTP语义不同：限流应返回429 Too Many Requests，而非400/500</li>
 *   <li>处理策略不同：限流异常无需记录ERROR日志（非系统错误）</li>
 *   <li>前端处理不同：限流时应展示"请求过于频繁"提示，而非通用错误页</li>
 * </ul>
 * </p>
 */
@Getter
public class RateLimitExceededException extends RuntimeException {

    /** 当前窗口内已处理的请求数 */
    private final long currentCount;

    /** 窗口期允许的最大请求数 */
    private final long maxRequests;

    public RateLimitExceededException(long currentCount, long maxRequests) {
        super(String.format("请求过于频繁：当前窗口已处理 %d 次请求（上限 %d 次），请稍后重试", currentCount, maxRequests));
        this.currentCount = currentCount;
        this.maxRequests = maxRequests;
    }
}
