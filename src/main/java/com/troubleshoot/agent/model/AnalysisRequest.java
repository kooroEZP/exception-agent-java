package com.troubleshoot.agent.model;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 异常分析请求DTO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AnalysisRequest {

    /** 用户ID，用于会话隔离 */
    @NotBlank(message = "userId不能为空")
    private String userId;

    /** Java异常堆栈原文 */
    @NotBlank(message = "异常堆栈不能为空")
    private String stackTrace;

    /** 用户补充的问题描述（可选） */
    private String question;

    /** 是否启用RAG知识库检索，默认true */
    @Builder.Default
    private boolean enableRag = true;

    /** 返回的RAG检索结果数量上限 */
    @Builder.Default
    @Min(1)
    @Max(20)
    private int topK = 5;
}
