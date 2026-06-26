package com.troubleshoot.agent.exception;

import com.troubleshoot.agent.model.ApiResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

/**
 * 全局异常处理器
 *
 * <p>设计说明：
 * 通过@RestControllerAdvice统一拦截所有Controller层异常，将不同类型的异常转换为
 * 标准化的ApiResponse格式返回，避免将堆栈信息暴露给前端。
 * </p>
 *
 * <p>异常分级策略：
 * <ul>
 *   <li>BusinessException — 可预期业务错误，WARN级别日志（非系统故障，无需告警）</li>
 *   <li>RateLimitExceededException — 限流触发，INFO级别日志（正常防护机制）</li>
 *   <li>参数校验异常 — 客户端输入错误，WARN级别日志</li>
 *   <li>未分类异常 — 兜底处理，ERROR级别日志（可能需要关注）</li>
 * </ul>
 * </p>
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 处理业务异常
     *
     * <p>业务异常是代码中主动抛出的可预期错误（如"异常记录不存在"），
     * 使用WARN级别记录，避免触发不必要的告警。</p>
     */
    @ExceptionHandler(BusinessException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleBusinessException(BusinessException e) {
        log.warn("业务异常: code={}, message={}", e.getErrorCode(), e.getMessage());
        return ApiResponse.error(e.getErrorCode(), e.getMessage());
    }

    /**
     * 处理限流异常
     *
     * <p>限流是正常的流量保护机制，不应视为错误。
     * 使用INFO级别日志 + 429状态码，便于监控统计。</p>
     */
    @ExceptionHandler(RateLimitExceededException.class)
    @ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
    public ApiResponse<Void> handleRateLimitException(RateLimitExceededException e) {
        log.info("限流触发: currentCount={}, maxRequests={}", e.getCurrentCount(), e.getMaxRequests());
        return ApiResponse.error(429, e.getMessage());
    }

    /**
     * 处理@RequestBody参数校验异常（@Valid触发）
     *
     * <p>将Spring Validation的多个FieldError聚合为一条可读的错误描述，
     * 格式如："fieldName: 错误信息; fieldName2: 错误信息2"</p>
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleValidationException(MethodArgumentNotValidException e) {
        String errorMessage = e.getBindingResult().getFieldErrors().stream()
                .map(this::formatFieldError)
                .collect(Collectors.joining("; "));
        log.warn("参数校验失败: {}", errorMessage);
        return ApiResponse.error(400, errorMessage);
    }

    /**
     * 处理@Validated方法参数校验异常
     */
    @ExceptionHandler(ConstraintViolationException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleConstraintViolation(ConstraintViolationException e) {
        String errorMessage = e.getConstraintViolations().stream()
                .map(ConstraintViolation::getMessage)
                .collect(Collectors.joining("; "));
        log.warn("约束校验失败: {}", errorMessage);
        return ApiResponse.error(400, errorMessage);
    }

    /**
     * 处理请求体不可读异常（如JSON格式错误）
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleMessageNotReadable(HttpMessageNotReadableException e) {
        log.warn("请求体解析失败: {}", e.getMessage());
        return ApiResponse.error(400, "请求体格式错误，请检查JSON格式");
    }

    /**
     * 兜底异常处理 — 捕获所有未分类异常
     *
     * <p>设计原则：
     * <ul>
     *   <li>返回通用错误信息，不暴露内部堆栈（安全考虑）</li>
     *   <li>ERROR级别日志记录完整异常信息，便于排查</li>
     *   <li>返回500状态码，告知客户端是服务端问题</li>
     * </ul>
     * </p>
     */
    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public ApiResponse<Void> handleException(Exception e) {
        log.error("未预期的系统异常", e);
        return ApiResponse.error(500, "系统内部错误，请稍后重试");
    }

    /**
     * 格式化单个字段校验错误
     *
     * @param fieldError Spring校验框架的字段错误对象
     * @return 格式化的错误描述，如 "modelName: 不能为空"
     */
    private String formatFieldError(FieldError fieldError) {
        return fieldError.getField() + ": " + fieldError.getDefaultMessage();
    }
}
