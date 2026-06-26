package com.troubleshoot.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * RAG检索结果项 —— 统一封装来自不同检索源（BM25/向量）的文档片段
 *
 * <p>设计说明：
 * 混合检索需要统一的结果模型，包含关键词得分和向量相似度两个维度，
 * 供后续的加权融合算法和重排序使用。
 * </p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RetrievalResult {

    /** 文档唯一标识（Redis中的key） */
    private String docId;

    /** 文档标题或来源文件名 */
    private String title;

    /** 文档片段内容 */
    private String content;

    /** BM25关键词检索得分（0~1归一化后），无关键词结果时为0 */
    private double keywordScore;

    /** 向量余弦相似度得分（0~1），无向量结果时为0 */
    private double vectorScore;

    /**
     * 加权融合后的最终得分
     *
     * @param keywordWeight 关键词权重（如0.3）
     * @param vectorWeight  向量权重（如0.7）
     * @return 融合得分
     */
    public double computeFusionScore(double keywordWeight, double vectorWeight) {
        return keywordWeight * keywordScore + vectorWeight * vectorScore;
    }
}
