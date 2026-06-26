package com.troubleshoot.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 异常分析响应DTO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AnalysisResponse {

    /** AI诊断结论 */
    private String diagnosis;

    /** 结构化异常信息 */
    private ExceptionInfo exceptionInfo;

    /** RAG检索到的相关文档片段 */
    private List<RetrievalResult> relevantDocs;

    /** 本次请求的Token消耗统计 */
    private TokenUsage tokenUsage;

    /** 会话ID */
    private String sessionId;

    /** 请求耗时（毫秒） */
    private long latencyMs;
}
