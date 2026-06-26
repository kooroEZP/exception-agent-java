package com.troubleshoot.agent.exception;

import lombok.Getter;

/**
 * 业务异常 — 可预期的业务逻辑错误
 *
 * <p>设计说明：
 * 用于表达业务层面的可预期异常（如参数校验失败、资源不存在等），
 * 与系统级异常（NPE、IO异常等）区分开，便于GlobalExceptionHandler统一处理并返回标准化错误码。
 * </p>
 *
 * <p>使用示例：
 * <pre>
 *   throw new BusinessException(404, "异常记录不存在");
 *   throw new BusinessException(400, "请求参数不完整");
 * </pre>
 * </p>
 */
@Getter
public class BusinessException extends RuntimeException {

    /** 业务错误码，用于前端差异化处理 */
    private final int errorCode;

    public BusinessException(int errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public BusinessException(int errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }
}
