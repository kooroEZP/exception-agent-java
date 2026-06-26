package com.troubleshoot.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Token消耗统计 —— 单次请求的Token使用埋点
 *
 * <p>设计说明：
 * 用于统计每次AI调用的Token消耗，便于成本监控和配额管理。
 * 可通过AOP自动采集，也可在Service层手动记录。
 * </p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TokenUsage {

    /** 用户输入消耗的Token数 */
    private int promptTokens;

    /** 模型输出消耗的Token数 */
    private int completionTokens;

    /** 总Token消耗 */
    private int totalTokens;

    /** 本次调用的模型名称 */
    private String modelName;

    /** 请求耗时（毫秒） */
    private long latencyMs;

    /**
     * 累加另一个TokenUsage（用于多步调用的汇总统计）
     */
    public TokenUsage add(TokenUsage other) {
        return TokenUsage.builder()
                .promptTokens(this.promptTokens + other.promptTokens)
                .completionTokens(this.completionTokens + other.completionTokens)
                .totalTokens(this.totalTokens + other.totalTokens)
                .modelName(this.modelName)
                .latencyMs(this.latencyMs + other.latencyMs)
                .build();
    }
}
