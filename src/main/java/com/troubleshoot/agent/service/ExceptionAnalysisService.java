package com.troubleshoot.agent.service;

import com.troubleshoot.agent.agent.TroubleshootingAgent;
import com.troubleshoot.agent.model.*;
import com.troubleshoot.agent.parser.ExceptionStackParser;
import com.troubleshoot.agent.rag.HybridRetriever;
import com.troubleshoot.agent.rag.ResultReranker;
import com.troubleshoot.agent.util.TokenCounter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;

/**
 * 异常分析服务 —— 排障流程的核心编排引擎
 *
 * <p>设计说明：
 * 作为Controller和Agent之间的业务编排层，协调以下流程：
 * <pre>
 * 请求输入 → 异常栈解析 → RAG检索 → 上下文增强 → Agent对话 → Token统计 → 响应输出
 * </pre>
 * </p>
 *
 * <p>流程详解：
 * <ol>
 *     <li>解析：将原始异常堆栈通过ExceptionStackParser进行三级拆分</li>
 *     <li>检索：如启用RAG，使用结构化摘要作为查询词进行混合检索</li>
 *     <li>增强：将结构化异常信息、RAG结果、用户问题组装为上下文丰富的用户消息</li>
 *     <li>对话：调用TroubleshootingAgent进行AI诊断</li>
 *     <li>统计：记录本次请求的Token消耗到Redis</li>
 *     <li>响应：封装完整的AnalysisResponse返回</li>
 * </ol>
 * </p>
 */
@Service
public class ExceptionAnalysisService {

    private static final Logger log = LoggerFactory.getLogger(ExceptionAnalysisService.class);

    private final ExceptionStackParser exceptionStackParser;
    private final TroubleshootingAgent troubleshootingAgent;
    private final HybridRetriever hybridRetriever;
    private final SessionMemoryService sessionMemoryService;
    private final TokenStatsService tokenStatsService;
    private final ResultReranker resultReranker;
    private final HistoryService historyService;

    /** 是否启用检索结果重排序 */
    @Value("${rag.retrieval.enable-reranking:true}")
    private boolean enableReranking;

    public ExceptionAnalysisService(ExceptionStackParser exceptionStackParser,
                                    TroubleshootingAgent troubleshootingAgent,
                                    HybridRetriever hybridRetriever,
                                    SessionMemoryService sessionMemoryService,
                                    TokenStatsService tokenStatsService,
                                    ResultReranker resultReranker,
                                    HistoryService historyService) {
        this.exceptionStackParser = exceptionStackParser;
        this.troubleshootingAgent = troubleshootingAgent;
        this.hybridRetriever = hybridRetriever;
        this.sessionMemoryService = sessionMemoryService;
        this.tokenStatsService = tokenStatsService;
        this.resultReranker = resultReranker;
        this.historyService = historyService;
    }

    /**
     * 执行异常分析 —— 完整的排障流程编排
     *
     * @param request 分析请求（包含异常堆栈、用户问题、配置参数）
     * @return 包含诊断结论、结构化信息、RAG结果和Token统计的完整响应
     */
    public AnalysisResponse analyze(AnalysisRequest request) {
        long startTime = System.currentTimeMillis();
        String userId = request.getUserId();

        log.info("开始异常分析，userId={}, enableRag={}, topK={}", userId, request.isEnableRag(), request.getTopK());

        // ===== 步骤1：异常栈三级拆分 =====
        ExceptionInfo exceptionInfo;
        try {
            exceptionInfo = exceptionStackParser.parse(request.getStackTrace());
            log.debug("异常栈解析完成：type={}, rootCause={}",
                    exceptionInfo.getExceptionType(),
                    exceptionInfo.getRootCause() != null
                            ? exceptionInfo.getRootCause().getExceptionType() : "N/A");
        } catch (Exception e) {
            log.error("异常栈解析失败: {}", e.getMessage(), e);
            // 解析失败时构建最小化的ExceptionInfo
            exceptionInfo = ExceptionInfo.builder()
                    .exceptionType("ParseError")
                    .message("异常堆栈解析失败: " + e.getMessage())
                    .rawText(request.getStackTrace())
                    .build();
        }

        // ===== 步骤2：RAG知识库检索 =====
        List<RetrievalResult> relevantDocs = Collections.emptyList();
        if (request.isEnableRag()) {
            try {
                String searchQuery = exceptionInfo.toSearchableSummary();
                relevantDocs = hybridRetriever.retrieve(searchQuery, request.getTopK());
                // 如果启用重排序，对RAG结果进行二次排序
                if (enableReranking && !relevantDocs.isEmpty()) {
                    relevantDocs = resultReranker.rerank(searchQuery, relevantDocs, request.getTopK());
                    log.debug("RAG重排序完成");
                }
                log.debug("RAG检索完成，命中{}条相关文档", relevantDocs.size());
            } catch (Exception e) {
                log.warn("RAG检索失败，继续无知识库辅助分析: {}", e.getMessage());
            }
        }

        // ===== 步骤3：构建上下文增强的用户消息 =====
        String enrichedMessage = buildEnrichedMessage(exceptionInfo, relevantDocs, request.getQuestion());

        // ===== 步骤4：调用TroubleshootingAgent进行AI诊断 =====
        String diagnosis;
        try {
            diagnosis = troubleshootingAgent.chat(userId, enrichedMessage);
            log.info("AI诊断完成，userId={}", userId);
        } catch (Exception e) {
            log.error("AI诊断调用失败: {}", e.getMessage(), e);
            diagnosis = String.format(
                    "⚠️ AI诊断暂时不可用（%s），以下是结构化分析结果：\n\n%s",
                    e.getMessage(),
                    exceptionInfo.toSearchableSummary()
            );
        }

        // ===== 步骤5：Token统计 =====
        long latencyMs = System.currentTimeMillis() - startTime;
        TokenUsage tokenUsage = estimateTokenUsage(enrichedMessage, diagnosis);
        try {
            tokenStatsService.recordUsage(userId, tokenUsage);
        } catch (Exception e) {
            log.warn("Token统计记录失败: {}", e.getMessage());
        }

        // ===== 步骤6：组装响应 =====
        AnalysisResponse response = AnalysisResponse.builder()
                .diagnosis(diagnosis)
                .exceptionInfo(exceptionInfo)
                .relevantDocs(relevantDocs)
                .tokenUsage(tokenUsage)
                .sessionId(userId)
                .latencyMs(latencyMs)
                .build();

        // ===== 步骤7：持久化分析历史到MySQL =====
        try {
            historyService.saveFromAnalysis(userId, "MANUAL", request.getStackTrace(), response);
        } catch (Exception e) {
            log.warn("历史记录保存失败（不影响响应返回）: {}", e.getMessage());
        }

        return response;
    }

    /**
     * 构建上下文增强的用户消息
     *
     * <p>将结构化异常信息、RAG检索结果和用户问题整合为一条完整的消息，
     * 供Agent在单次对话中获取全部上下文。</p>
     *
     * @param exceptionInfo  结构化异常信息
     * @param relevantDocs   RAG检索到的相关文档
     * @param userQuestion   用户补充的问题描述
     * @return 增强后的用户消息文本
     */
    private String buildEnrichedMessage(ExceptionInfo exceptionInfo,
                                        List<RetrievalResult> relevantDocs,
                                        String userQuestion) {
        StringBuilder sb = new StringBuilder();

        // 结构化异常信息
        sb.append("## 异常信息（已结构化）\n\n");
        sb.append("```yaml\n");
        sb.append("异常类型: ").append(exceptionInfo.getExceptionType()).append("\n");
        sb.append("错误消息: ").append(exceptionInfo.getMessage()).append("\n");
        if (exceptionInfo.getTopFrame() != null) {
            sb.append("报错位置: ").append(exceptionInfo.getTopFrame().toReadableString()).append("\n");
        }

        // 根因链
        if (exceptionInfo.getCausedByChain() != null && !exceptionInfo.getCausedByChain().isEmpty()) {
            sb.append("根因链:\n");
            exceptionInfo.getCausedByChain().forEach(cb ->
                    sb.append("  - ").append(cb.toReadableString()).append("\n"));
        }

        // 应用内部调用链
        List<StackFrame> appFrames = exceptionInfo.getApplicationFrames();
        if (!appFrames.isEmpty()) {
            sb.append("应用调用链:\n");
            appFrames.forEach(f ->
                    sb.append("  → ").append(f.toReadableString()).append("\n"));
        }
        sb.append("```\n\n");

        // RAG检索结果
        if (!relevantDocs.isEmpty()) {
            sb.append("## 相关知识文档（RAG检索结果）\n\n");
            for (int i = 0; i < relevantDocs.size(); i++) {
                RetrievalResult doc = relevantDocs.get(i);
                sb.append(String.format("### 文档%d: %s (相关度: %.2f)\n",
                        i + 1, doc.getTitle(),
                        doc.computeFusionScore(0.3, 0.7)));
                sb.append(doc.getContent()).append("\n\n");
            }
        }

        // 用户补充问题
        if (userQuestion != null && !userQuestion.isBlank()) {
            sb.append("## 用户补充问题\n");
            sb.append(userQuestion).append("\n\n");
        }

        sb.append("请基于以上信息进行分析诊断。");
        return sb.toString();
    }

    /**
     * 估算本次请求的Token消耗
     *
     * <p>由于AiServices代理不直接暴露TokenUsage，
     * 此处使用TokenCounter对输入输出文本进行估算。</p>
     *
     * @param inputText  输入文本
     * @param outputText 输出文本
     * @return TokenUsage统计
     */
    private TokenUsage estimateTokenUsage(String inputText, String outputText) {
        int promptTokens = TokenCounter.estimateTokens(inputText);
        int completionTokens = TokenCounter.estimateTokens(outputText);
        return TokenUsage.builder()
                .promptTokens(promptTokens)
                .completionTokens(completionTokens)
                .totalTokens(promptTokens + completionTokens)
                .modelName("estimated")
                .latencyMs(0)
                .build();
    }
}
