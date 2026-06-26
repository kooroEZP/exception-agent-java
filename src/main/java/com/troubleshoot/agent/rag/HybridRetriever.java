package com.troubleshoot.agent.rag;

import com.troubleshoot.agent.model.RetrievalResult;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 混合检索器 —— BM25关键词检索 + 向量语义检索的融合引擎
 *
 * <p>设计说明：
 * 单一的检索方式各有盲区：
 * <ul>
 *     <li><b>BM25关键词检索</b>：擅长精确匹配异常类名、方法名等确定性信息，
 *         但缺乏语义理解能力（如 "空指针" 无法匹配 "NullPointerException"）</li>
 *     <li><b>向量语义检索</b>：擅长理解查询意图和语义相似性，
 *         但对精确的类名/方法名匹配可能不如关键词检索准确</li>
 * </ul>
 * 混合检索通过加权融合两种检索结果，取长补短，显著提升检索质量。
 *
 * <h3>融合算法</h3>
 * <ol>
 *     <li>并行执行BM25和向量检索</li>
 *     <li>按docId合并两路结果（同一文档可能同时出现在两路结果中）</li>
 *     <li>Min-Max归一化：将两路得分分别映射到[0,1]区间</li>
 *     <li>加权融合：finalScore = keywordWeight * keywordScore + vectorWeight * vectorScore</li>
 *     <li>按融合得分降序排序，返回topK</li>
 * </ol>
 *
 * <h3>权重配置</h3>
 * 通过 {@code rag.retrieval.keyword-weight} 和 {@code rag.retrieval.vector-weight} 配置。
 * 建议默认值 keywordWeight=0.3, vectorWeight=0.7（向量检索为主，关键词为辅）。
 *
 * @author troubleshoot-agent
 * @version 1.0
 */
@Component
public class HybridRetriever {

    private static final Logger log = LoggerFactory.getLogger(HybridRetriever.class);

    // ==================== 依赖注入 ====================

    private final BM25Scorer bm25Scorer;
    private final VectorStore vectorStore;
    private final EmbeddingModel embeddingModel;

    // ==================== 配置注入 ====================

    /** 关键词检索权重（BM25） */
    @Value("${rag.retrieval.keyword-weight:0.3}")
    private double keywordWeight;

    /** 向量检索权重 */
    @Value("${rag.retrieval.vector-weight:0.7}")
    private double vectorWeight;

    /** 检索返回的默认最大结果数 */
    @Value("${rag.retrieval.default-top-k:5}")
    private int defaultTopK;

    // ==================== 构造函数 ====================

    public HybridRetriever(BM25Scorer bm25Scorer,
                           VectorStore vectorStore,
                           EmbeddingModel embeddingModel) {
        this.bm25Scorer = bm25Scorer;
        this.vectorStore = vectorStore;
        this.embeddingModel = embeddingModel;
    }

    // ==================== 公共API ====================

    /**
     * 执行混合检索：BM25 + 向量 → 加权融合
     *
     * <p>完整的检索流程：
     * <ol>
     *     <li>BM25关键词检索 → 获取 keywordResults（docId → bm25Score）</li>
     *     <li>生成查询向量（通过 EmbeddingModel）</li>
     *     <li>向量 KNN 检索 → 获取 vectorResults（List&lt;RetrievalResult&gt;）</li>
     *     <li>按 docId 合并两路结果</li>
     *     <li>Min-Max 归一化得分到 [0, 1]</li>
     *     <li>加权融合计算最终得分</li>
     *     <li>按最终得分降序排列，返回前 topK 个结果</li>
     * </ol>
     *
     * @param query 用户查询文本（异常信息/问题描述）
     * @param topK  返回结果数量
     * @return 按融合得分排序的检索结果列表
     */
    public List<RetrievalResult> retrieve(String query, int topK) {
        if (query == null || query.isBlank()) {
            log.warn("查询文本为空，返回空结果");
            return Collections.emptyList();
        }

        // 为了候选集充分，检索时多取一些结果（oversampling），融合后再截取topK
        int oversampleK = topK * 3;

        log.debug("开始混合检索: query长度={}, topK={}, oversampleK={}", query.length(), topK, oversampleK);

        // ========== Step 1: BM25关键词检索 ==========
        Map<String, Double> keywordResults = Collections.emptyMap();
        try {
            keywordResults = bm25Scorer.search(query, oversampleK);
            log.debug("BM25检索完成: 候选数={}", keywordResults.size());
        } catch (Exception e) {
            log.error("BM25检索异常，跳过关键词检索", e);
        }

        // ========== Step 2 & 3: 向量检索 ==========
        List<RetrievalResult> vectorResults = Collections.emptyList();
        try {
            // 生成查询向量
            TextSegment querySegment = TextSegment.from(query);
            Embedding queryEmbedding = embeddingModel.embed(querySegment).content();

            // 执行向量KNN检索
            vectorResults = vectorStore.search(queryEmbedding.vector(), oversampleK);
            log.debug("向量检索完成: 候选数={}", vectorResults.size());
        } catch (Exception e) {
            log.error("向量检索异常，跳过向量检索", e);
        }

        // ========== Step 4: 按 docId 合并两路结果 ==========
        Map<String, RetrievalResult> mergedResults = new LinkedHashMap<>();

        // 先填充关键词检索结果
        for (Map.Entry<String, Double> entry : keywordResults.entrySet()) {
            String docId = entry.getKey();
            double rawScore = entry.getValue();
            mergedResults.put(docId, RetrievalResult.builder()
                    .docId(docId)
                    .keywordScore(rawScore)
                    .vectorScore(0.0)
                    .build());
        }

        // 合并向量检索结果
        for (RetrievalResult vr : vectorResults) {
            String docId = vr.getDocId();
            RetrievalResult existing = mergedResults.get(docId);
            if (existing != null) {
                // 同一文档同时出现在两路结果中，合并得分
                existing.setVectorScore(vr.getVectorScore());
                // 补充标题和内容（从向量结果中获取，因为BM25只有docId和得分）
                if (existing.getTitle() == null) {
                    existing.setTitle(vr.getTitle());
                }
                if (existing.getContent() == null) {
                    existing.setContent(vr.getContent());
                }
            } else {
                mergedResults.put(docId, RetrievalResult.builder()
                        .docId(docId)
                        .title(vr.getTitle())
                        .content(vr.getContent())
                        .keywordScore(0.0)
                        .vectorScore(vr.getVectorScore())
                        .build());
            }
        }

        if (mergedResults.isEmpty()) {
            log.info("混合检索无结果: query长度={}", query.length());
            return Collections.emptyList();
        }

        // ========== Step 5: Min-Max 归一化 ==========
        List<RetrievalResult> allResults = new ArrayList<>(mergedResults.values());
        normalizeScores(allResults);

        // ========== Step 6: 加权融合得分计算（在Step 7排序时按需计算） ==========
        log.debug("融合权重配置: keywordWeight={}, vectorWeight={}", keywordWeight, vectorWeight);

        // ========== Step 7: 按融合得分排序并截取 topK ==========
        List<RetrievalResult> finalResults = allResults.stream()
                .sorted((a, b) -> {
                    double scoreA = a.computeFusionScore(keywordWeight, vectorWeight);
                    double scoreB = b.computeFusionScore(keywordWeight, vectorWeight);
                    return Double.compare(scoreB, scoreA); // 降序
                })
                .limit(topK)
                .collect(Collectors.toList());

        log.info("混合检索完成: 总候选数={}, 返回结果数={}, keywordWeight={}, vectorWeight={}",
                mergedResults.size(), finalResults.size(), keywordWeight, vectorWeight);

        return finalResults;
    }

    /**
     * 使用默认topK执行检索
     *
     * @param query 查询文本
     * @return 检索结果列表
     */
    public List<RetrievalResult> retrieve(String query) {
        return retrieve(query, defaultTopK);
    }

    // ==================== 内部辅助方法 ====================

    /**
     * Min-Max 归一化：将两路得分分别映射到 [0, 1] 区间
     *
     * <p>归一化公式：normalized = (score - min) / (max - min)
     * 当 max == min 时（所有得分相同），统一映射为 1.0（避免除零）。</p>
     *
     * <p>分别对 keywordScore 和 vectorScore 进行独立归一化，
     * 确保两路得分在同一量级上进行加权融合。</p>
     *
     * @param results 待归一化的结果列表（原地修改）
     */
    private void normalizeScores(List<RetrievalResult> results) {
        if (results.isEmpty()) {
            return;
        }

        // 收集keywordScore的范围
        double kwMin = Double.MAX_VALUE, kwMax = Double.MIN_VALUE;
        // 收集vectorScore的范围
        double vecMin = Double.MAX_VALUE, vecMax = Double.MIN_VALUE;

        for (RetrievalResult r : results) {
            kwMin = Math.min(kwMin, r.getKeywordScore());
            kwMax = Math.max(kwMax, r.getKeywordScore());
            vecMin = Math.min(vecMin, r.getVectorScore());
            vecMax = Math.max(vecMax, r.getVectorScore());
        }

        // 归一化
        for (RetrievalResult r : results) {
            // keywordScore归一化
            if (kwMax > kwMin) {
                r.setKeywordScore((r.getKeywordScore() - kwMin) / (kwMax - kwMin));
            } else if (r.getKeywordScore() > 0) {
                r.setKeywordScore(1.0); // 所有非零得分相同，统一归一化为1
            }

            // vectorScore归一化
            if (vecMax > vecMin) {
                r.setVectorScore((r.getVectorScore() - vecMin) / (vecMax - vecMin));
            } else if (r.getVectorScore() > 0) {
                r.setVectorScore(1.0);
            }
        }
    }
}
