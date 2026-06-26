package com.troubleshoot.agent.rag;

import com.troubleshoot.agent.model.RetrievalResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 结果重排序器 —— 对混合检索结果进行二次精排
 *
 * <p>设计说明：
 * 混合检索（BM25 + 向量融合）的初步排序结果可能不够精准，需要重排序器进行二次精排。
 * 本组件采用轻量级的规则增强策略，在不引入额外模型开销的前提下提升排序质量：
 *
 * <h3>重排序策略</h3>
 * <ol>
 *     <li><b>内容相关性得分</b>：统计查询词在文档内容中的命中数量，
 *         命中越多说明内容与查询越相关</li>
 *     <li><b>代码块加成</b>：包含代码块（反引号包裹或缩进代码）的文档
 *         在技术排障场景下更有价值，给予额外加分</li>
 *     <li><b>异常类名加成</b>：文档中包含Java异常类名（如 NullPointerException、
 *         SQLException 等）的，说明内容与异常排障直接相关，给予额外加分</li>
 * </ol>
 *
 * <h3>得分计算</h3>
 * <pre>
 *   finalScore = originalScore * (1 + contentRelevance * 0.3 + codeBonus * 0.15 + exceptionBonus * 0.15)
 * </pre>
 * 其中 originalScore 是混合检索的融合得分，各加成项为 [0, 1] 范围的归一化值。
 *
 * <h3>设计取舍</h3>
 * <ul>
 *     <li>为什么不用 Cross-Encoder 重排模型？
 *         —— 重排模型需要额外的API调用和延迟，对于实时排障场景不够友好。
 *         规则增强方案零延迟、可解释、易调参。</li>
 *     <li>后续可升级为 Cross-Encoder 重排（通过配置开关切换）</li>
 * </ul>
 *
 * @author troubleshoot-agent
 * @version 1.0
 */
@Component
public class ResultReranker {

    private static final Logger log = LoggerFactory.getLogger(ResultReranker.class);

    // ==================== 正则模式定义 ====================

    /**
     * 代码块检测模式
     * 匹配反引号包裹的代码块（```code```）或 `inline code`
     */
    private static final Pattern CODE_BLOCK_PATTERN = Pattern.compile(
            "```[\\s\\S]*?```|`[^`]+`"
    );

    /**
     * 缩进代码行检测模式
     * 匹配以4个空格或1个Tab开头的行（Markdown代码块格式）
     */
    private static final Pattern INDENTED_CODE_PATTERN = Pattern.compile(
            "^(?:    |\\t)\\S", Pattern.MULTILINE
    );

    /**
     * Java异常类名检测模式
     * 匹配常见的Java异常/错误类名，用于判断文档是否与异常排障相关
     */
    private static final Pattern EXCEPTION_CLASS_PATTERN = Pattern.compile(
            "\\b(?:[A-Z][a-z]+)*(?:Exception|Error|Throwable|Failure|Fault)\\b"
    );

    /**
     * 常见Java异常类名集合（用于精确匹配加分）
     */
    private static final Set<String> COMMON_EXCEPTIONS = Set.of(
            "NullPointerException", "IllegalArgumentException", "IllegalStateException",
            "IndexOutOfBoundsException", "ClassCastException", "ArithmeticException",
            "ConcurrentModificationException", "UnsupportedOperationException",
            "StackOverflowError", "OutOfMemoryError", "NoClassDefFoundError",
            "ClassNotFoundException", "NoSuchMethodException", "NoSuchFieldException",
            "IOException", "FileNotFoundException", "SocketException", "SocketTimeoutException",
            "SQLException", "DataAccessException", "TransactionException",
            "HttpServerErrorException", "HttpClientErrorException", "RestClientException",
            "TimeoutException", "InterruptedException", "ExecutionException",
            "RuntimeException", "Throwable", "AssertionError"
    );

    // ==================== 加权参数 ====================

    /** 内容相关性加成系数上限 */
    private static final double CONTENT_RELEVANCE_WEIGHT = 0.3;

    /** 代码块加成系数 */
    private static final double CODE_BONUS_WEIGHT = 0.15;

    /** 异常类名加成系数 */
    private static final double EXCEPTION_BONUS_WEIGHT = 0.15;

    // ==================== 公共API ====================

    /**
     * 对检索结果进行重排序
     *
     * <p>重排序流程：
     * <ol>
     *     <li>提取查询词集合（分词）</li>
     *     <li>对每个结果计算三项增强得分：内容相关性、代码块加成、异常类名加成</li>
     *     <li>将增强得分与原始融合得分结合，计算最终排序得分</li>
     *     <li>按最终得分降序排列，返回前 topK 个结果</li>
     * </ol>
     *
     * @param query   用户查询文本
     * @param results 混合检索返回的初步结果列表
     * @param topK    重排序后返回的最大结果数
     * @return 重排序后的结果列表
     */
    public List<RetrievalResult> rerank(String query, List<RetrievalResult> results, int topK) {
        if (results == null || results.isEmpty()) {
            return Collections.emptyList();
        }

        if (query == null || query.isBlank()) {
            // 无查询词时保持原始排序
            return results.stream().limit(topK).collect(Collectors.toList());
        }

        // 提取查询词（简单分词：按空白和标点切割，转小写）
        Set<String> queryTerms = extractQueryTerms(query);

        // 提取查询中的异常类名（保留原始大小写用于精确匹配）
        Set<String> queryExceptions = extractExceptionNames(query);

        log.debug("重排序开始: 结果数={}, 查询词数={}, topK={}", results.size(), queryTerms.size(), topK);

        // 计算每个结果的增强得分
        List<ScoredResult> scoredResults = new ArrayList<>();
        for (RetrievalResult result : results) {
            double originalScore = result.computeFusionScore(0.3, 0.7);

            // 1. 内容相关性得分
            double contentRelevance = computeContentRelevance(result.getContent(), queryTerms);

            // 2. 代码块加成
            double codeBonus = computeCodeBonus(result.getContent());

            // 3. 异常类名加成
            double exceptionBonus = computeExceptionBonus(result.getContent(), queryExceptions);

            // 最终得分 = 原始得分 * (1 + 各项加成)
            double boostMultiplier = 1.0
                    + contentRelevance * CONTENT_RELEVANCE_WEIGHT
                    + codeBonus * CODE_BONUS_WEIGHT
                    + exceptionBonus * EXCEPTION_BONUS_WEIGHT;

            double finalScore = originalScore * boostMultiplier;

            scoredResults.add(new ScoredResult(result, finalScore,
                    contentRelevance, codeBonus, exceptionBonus));
        }

        // 按最终得分降序排序
        scoredResults.sort((a, b) -> Double.compare(b.finalScore, a.finalScore));

        // 截取topK并还原为RetrievalResult
        List<RetrievalResult> reranked = scoredResults.stream()
                .limit(topK)
                .map(sr -> sr.result)
                .collect(Collectors.toList());

        if (log.isDebugEnabled()) {
            log.debug("重排序完成:");
            for (int i = 0; i < Math.min(topK, scoredResults.size()); i++) {
                ScoredResult sr = scoredResults.get(i);
                log.debug("  #{}: docId={}, finalScore={}, content={}, code={}, exception={}",
                        i + 1, sr.result.getDocId(),
                        String.format("%.4f", sr.finalScore),
                        String.format("%.2f", sr.contentRelevance),
                        String.format("%.2f", sr.codeBonus),
                        String.format("%.2f", sr.exceptionBonus));
            }
        }

        return reranked;
    }

    // ==================== 内部评分方法 ====================

    /**
     * 计算内容相关性得分
     *
     * <p>统计查询词在文档内容中的命中比例。
     * 例如查询词有5个，其中3个出现在内容中，则得分为 3/5 = 0.6。</p>
     *
     * @param content   文档内容
     * @param queryTerms 查询词集合（小写）
     * @return 相关性得分 [0, 1]
     */
    private double computeContentRelevance(String content, Set<String> queryTerms) {
        if (content == null || content.isBlank() || queryTerms.isEmpty()) {
            return 0.0;
        }

        String lowerContent = content.toLowerCase();
        int matchCount = 0;
        for (String term : queryTerms) {
            if (lowerContent.contains(term)) {
                matchCount++;
            }
        }

        return (double) matchCount / queryTerms.size();
    }

    /**
     * 计算代码块加成得分
     *
     * <p>检测文档内容中是否包含代码块：
     * <ul>
     *     <li>反引号包裹的代码块（```或`）：加成 1.0</li>
     *     <li>缩进代码行（4空格或Tab开头）：加成 0.5</li>
     *     <li>无代码块：加成 0.0</li>
     * </ul>
     * 两者可叠加，最高 1.0。</p>
     *
     * @param content 文档内容
     * @return 代码块加成 [0, 1]
     */
    private double computeCodeBonus(String content) {
        if (content == null || content.isBlank()) {
            return 0.0;
        }

        double bonus = 0.0;

        // 检测反引号代码块
        if (CODE_BLOCK_PATTERN.matcher(content).find()) {
            bonus += 0.7;
        }

        // 检测缩进代码行
        if (INDENTED_CODE_PATTERN.matcher(content).find()) {
            bonus += 0.3;
        }

        return Math.min(1.0, bonus);
    }

    /**
     * 计算异常类名加成得分
     *
     * <p>检测文档内容中是否包含Java异常类名：
     * <ul>
     *     <li>包含查询中提到的异常类名（精确匹配）：加成 1.0</li>
     *     <li>包含常见异常类名（非查询中的）：加成 0.5</li>
     *     <li>包含泛化的Exception/Error模式：加成 0.3</li>
     * </ul>
     * 取最高加成值。</p>
     *
     * @param content         文档内容
     * @param queryExceptions 查询中提到的异常类名集合
     * @return 异常类名加成 [0, 1]
     */
    private double computeExceptionBonus(String content, Set<String> queryExceptions) {
        if (content == null || content.isBlank()) {
            return 0.0;
        }

        double bonus = 0.0;

        // 1. 精确匹配查询中的异常类名（最高优先级）
        if (!queryExceptions.isEmpty()) {
            for (String exName : queryExceptions) {
                if (content.contains(exName)) {
                    return 1.0; // 直接返回最高加成
                }
            }
        }

        // 2. 匹配常见异常类名
        for (String commonEx : COMMON_EXCEPTIONS) {
            if (content.contains(commonEx)) {
                bonus = Math.max(bonus, 0.5);
                break;
            }
        }

        // 3. 泛化匹配：包含 Exception/Error 后缀的类名
        if (bonus < 0.3 && EXCEPTION_CLASS_PATTERN.matcher(content).find()) {
            bonus = Math.max(bonus, 0.3);
        }

        return bonus;
    }

    // ==================== 工具方法 ====================

    /**
     * 提取查询词集合（简单分词）
     *
     * @param query 查询文本
     * @return 小写化的查询词集合
     */
    private Set<String> extractQueryTerms(String query) {
        String[] tokens = query.toLowerCase().split("[\\s,;:!?()\\[\\]{}\"'`/\\\\|@#$%^&*+=<>~]+");
        Set<String> terms = new LinkedHashSet<>();
        for (String token : tokens) {
            // 按点号拆分Java包名
            String[] subTokens = token.split("\\.");
            for (String sub : subTokens) {
                String trimmed = sub.trim();
                if (trimmed.length() >= 2) {
                    terms.add(trimmed);
                }
            }
        }
        return terms;
    }

    /**
     * 从查询文本中提取异常类名
     *
     * @param query 查询文本
     * @return 异常类名集合（保持原始大小写）
     */
    private Set<String> extractExceptionNames(String query) {
        Set<String> names = new LinkedHashSet<>();
        java.util.regex.Matcher matcher = EXCEPTION_CLASS_PATTERN.matcher(query);
        while (matcher.find()) {
            names.add(matcher.group());
        }
        return names;
    }

    // ==================== 内部数据结构 ====================

    /**
     * 带评分的重排序中间结果
     */
    private static class ScoredResult {
        final RetrievalResult result;
        final double finalScore;
        final double contentRelevance;
        final double codeBonus;
        final double exceptionBonus;

        ScoredResult(RetrievalResult result, double finalScore,
                     double contentRelevance, double codeBonus, double exceptionBonus) {
            this.result = result;
            this.finalScore = finalScore;
            this.contentRelevance = contentRelevance;
            this.codeBonus = codeBonus;
            this.exceptionBonus = exceptionBonus;
        }
    }
}
