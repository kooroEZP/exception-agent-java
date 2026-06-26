package com.troubleshoot.agent.controller;

import com.troubleshoot.agent.aspect.RateLimit;
import com.troubleshoot.agent.model.AnalysisRequest;
import com.troubleshoot.agent.model.AnalysisResponse;
import com.troubleshoot.agent.model.ApiResponse;
import com.troubleshoot.agent.service.ExceptionAnalysisService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 异常分析控制器 —— 提供异常排障的核心API入口
 *
 * <p>设计说明：
 * 对外暴露异常分析REST接口，接收异常堆栈文本，返回AI诊断结论。
 * 使用@RateLimit注解进行接口限流，防止恶意调用和突发流量。
 * </p>
 *
 * <p>接口列表：
 * <ul>
 *     <li>POST /v1/analysis/analyze - 提交异常堆栈进行AI诊断</li>
 * </ul>
 * </p>
 */
@RestController
@RequestMapping("/v1/analysis")
public class AnalysisController {

    private static final Logger log = LoggerFactory.getLogger(AnalysisController.class);

    private final ExceptionAnalysisService exceptionAnalysisService;

    public AnalysisController(ExceptionAnalysisService exceptionAnalysisService) {
        this.exceptionAnalysisService = exceptionAnalysisService;
    }

    /**
     * 异常分析接口 —— 提交Java异常堆栈，获取AI诊断结论
     *
     * <p>请求示例：
     * <pre>
     * POST /v1/analysis/analyze
     * {
     *   "userId": "user-001",
     *   "stackTrace": "java.lang.NullPointerException\n  at com.example...",
     *   "question": "为什么会出现空指针？",
     *   "enableRag": true,
     *   "topK": 5
     * }
     * </pre>
     * </p>
     *
     * @param request 分析请求（经过@Valid参数校验）
     * @return 统一格式的API响应，包含诊断结论和结构化信息
     */
    @PostMapping("/analyze")
    @RateLimit
    public ResponseEntity<ApiResponse<AnalysisResponse>> analyze(
            @Valid @RequestBody AnalysisRequest request) {

        long startTime = System.currentTimeMillis();
        log.info("收到异常分析请求: userId={}, stackTrace长度={}, enableRag={}",
                request.getUserId(),
                request.getStackTrace() != null ? request.getStackTrace().length() : 0,
                request.isEnableRag());

        try {
            AnalysisResponse response = exceptionAnalysisService.analyze(request);
            long elapsed = System.currentTimeMillis() - startTime;

            log.info("异常分析完成: userId={}, 耗时={}ms, token消耗={}",
                    request.getUserId(), elapsed,
                    response.getTokenUsage() != null ? response.getTokenUsage().getTotalTokens() : 0);

            return ResponseEntity.ok(ApiResponse.success(response));

        } catch (Exception e) {
            long elapsed = System.currentTimeMillis() - startTime;
            log.error("异常分析失败: userId={}, 耗时={}ms, error={}",
                    request.getUserId(), elapsed, e.getMessage(), e);

            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error(500, "分析服务内部错误: " + e.getMessage()));
        }
    }
}
