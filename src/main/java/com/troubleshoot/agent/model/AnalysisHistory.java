package com.troubleshoot.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 分析历史记录实体类
 *
 * <p>对应数据库表 analysis_history，记录每次异常分析的完整信息，
 * 用于历史查询、统计分析和审计追溯。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AnalysisHistory {

    /** 自增主键 */
    private Long id;

    /** 会话ID（手动分析时为userId，自动采集时为 system:{serviceName}:{date}） */
    private String sessionId;

    /** 服务名称（从 sessionId 中提取或手动传入） */
    private String serviceName;

    /** 来源类型：MANUAL（手动分析）、AUTO_LOG（自动采集）、WEBHOOK */
    private String sourceType;

    /** 原始异常堆栈 */
    private String stackTrace;

    /** 异常类型（从解析结果中提取） */
    private String exceptionType;

    /** AI诊断结论 */
    private String diagnosis;

    /** Prompt Token消耗 */
    private int tokenPrompt;

    /** Completion Token消耗 */
    private int tokenCompletion;

    /** 总Token消耗 */
    private int tokenTotal;

    /** 请求耗时（毫秒） */
    private long latencyMs;

    /** AI原始响应（完整 JSON 或文本） */
    private String rawResponse;

    /** 创建时间 */
    private LocalDateTime createdAt;

    /** 更新时间 */
    private LocalDateTime updatedAt;
}
