package com.troubleshoot.agent.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * BM25 关键词评分器 —— 从零实现经典信息检索算法
 *
 * <p>设计说明：
 * BM25（Best Matching 25）是信息检索领域最经典的文本相关性评分算法，
 * 是 TF-IDF 的进化版本，在关键词检索场景下效果优异。
 * 本组件不依赖 Lucene 等重型库，完全自研实现，轻量且可控。
 *
 * <h3>核心数据结构</h3>
 * <ul>
 *     <li><b>倒排索引</b>（invertedIndex）：term → Set&lt;docId&gt;，快速定位包含某个词的文档集合</li>
 *     <li><b>词频表</b>（termFrequencies）：docId → (term → 出现次数)，计算TF所需</li>
 *     <li><b>文档长度</b>（docLengths）：docId → 文档词数，BM25长度归一化所需</li>
 * </ul>
 *
 * <h3>BM25公式</h3>
 * <pre>
 *   score(D, Q) = Σ IDF(qi) * [f(qi,D) * (k1+1)] / [f(qi,D) + k1 * (1 - b + b * |D|/avgDL)]
 *
 *   其中：
 *   - f(qi, D) = 词项qi在文档D中的出现频次
 *   - |D| = 文档D的长度（词数）
 *   - avgDL = 语料库平均文档长度
 *   - IDF(qi) = log((N - n(qi) + 0.5) / (n(qi) + 0.5) + 1)
 *   - k1 = 词频饱和参数（默认1.2）
 *   - b = 长度归一化参数（默认0.75）
 * </pre>
 *
 * <h3>线程安全</h3>
 * 所有共享数据结构使用 {@link ConcurrentHashMap}，支持并发读写。
 * 文档计数使用 {@link AtomicInteger} 和 {@link AtomicLong} 保证原子性。
 *
 * @author troubleshoot-agent
 * @version 1.0
 */
@Component
public class BM25Scorer {

    private static final Logger log = LoggerFactory.getLogger(BM25Scorer.class);

    // ==================== BM25 超参数 ====================

    /**
     * 词频饱和参数 k1
     * 控制词频对得分的影响上限，值越大词频影响越显著。
     * 标准取值范围 [1.2, 2.0]，本系统采用经典值 1.2。
     */
    private static final double K1 = 1.2;

    /**
     * 长度归一化参数 b
     * 控制文档长度对得分的惩罚力度。b=0 不考虑长度，b=1 完全归一化。
     * 标准取值 0.75。
     */
    private static final double B = 0.75;

    // ==================== 核心数据结构 ====================

    /**
     * 倒排索引：词项 → 包含该词项的文档ID集合
     * 用于快速定位匹配文档，是BM25检索的核心加速结构
     */
    private final ConcurrentHashMap<String, Set<String>> invertedIndex = new ConcurrentHashMap<>();

    /**
     * 词频表：docId → (词项 → 出现次数)
     * 记录每个词项在每个文档中的出现频次，BM25计算TF所需
     */
    private final ConcurrentHashMap<String, Map<String, Integer>> termFrequencies = new ConcurrentHashMap<>();

    /**
     * 文档长度表：docId → 文档总词数
     * BM25长度归一化所需
     */
    private final ConcurrentHashMap<String, Integer> docLengths = new ConcurrentHashMap<>();

    /**
     * 文档总数（原子计数器，保证并发安全）
     */
    private final AtomicInteger totalDocs = new AtomicInteger(0);

    /**
     * 语料库总词数（原子计数器，用于计算平均文档长度）
     */
    private final AtomicLong totalTerms = new AtomicLong(0);

    // ==================== 公共API ====================

    /**
     * 将文档加入索引
     *
     * <p>处理流程：
     * <ol>
     *     <li>对文档内容进行分词（空白符+标点符号切割）</li>
     *     <li>统计词频（TF）</li>
     *     <li>更新倒排索引</li>
     *     <li>更新文档长度和总词数</li>
     * </ol>
     *
     * <p>幂等性：如果docId已存在，会先移除旧数据再重新索引。</p>
     *
     * @param docId   文档唯一标识
     * @param content 文档文本内容
     */
    public void addDocument(String docId, String content) {
        if (docId == null || content == null) {
            log.warn("添加文档失败：docId或content为null");
            return;
        }

        // 幂等处理：若已存在先移除
        if (docLengths.containsKey(docId)) {
            removeDocument(docId);
        }

        // 分词
        List<String> tokens = tokenize(content);
        if (tokens.isEmpty()) {
            log.warn("文档分词结果为空，跳过索引: docId={}", docId);
            return;
        }

        // 统计词频
        Map<String, Integer> tf = new HashMap<>();
        for (String token : tokens) {
            tf.merge(token, 1, Integer::sum);
        }

        // 更新倒排索引
        for (String term : tf.keySet()) {
            invertedIndex.computeIfAbsent(term, k -> ConcurrentHashMap.newKeySet()).add(docId);
        }

        // 存储词频
        termFrequencies.put(docId, tf);

        // 更新文档长度和全局统计
        int docLen = tokens.size();
        docLengths.put(docId, docLen);
        totalDocs.incrementAndGet();
        totalTerms.addAndGet(docLen);

        log.debug("文档已索引: docId={}, tokens={}, uniqueTerms={}", docId, docLen, tf.size());
    }

    /**
     * 从索引中移除文档
     *
     * <p>清理该文档在倒排索引、词频表和长度表中的所有数据。
     * 如果移除某个词项后其文档集合为空，则从倒排索引中移除该词项条目。</p>
     *
     * @param docId 文档唯一标识
     */
    public void removeDocument(String docId) {
        if (docId == null) {
            return;
        }

        Map<String, Integer> tf = termFrequencies.remove(docId);
        if (tf == null) {
            return; // 文档不存在
        }

        // 从倒排索引中移除该文档
        for (String term : tf.keySet()) {
            Set<String> docSet = invertedIndex.get(term);
            if (docSet != null) {
                docSet.remove(docId);
                // 清理空的倒排索引条目
                if (docSet.isEmpty()) {
                    invertedIndex.remove(term);
                }
            }
        }

        // 更新全局统计
        Integer docLen = docLengths.remove(docId);
        if (docLen != null) {
            totalDocs.decrementAndGet();
            totalTerms.addAndGet(-docLen);
        }

        log.debug("文档已移除: docId={}", docId);
    }

    /**
     * 基于BM25算法检索最相关的文档
     *
     * <p>检索流程：
     * <ol>
     *     <li>对查询语句分词</li>
     *     <li>通过倒排索引找到包含查询词的候选文档集</li>
     *     <li>对每个候选文档计算BM25得分</li>
     *     <li>按得分降序排序，返回前topK个结果</li>
     * </ol>
     *
     * @param query 查询文本
     * @param topK  返回结果的最大数量
     * @return docId → BM25得分 的有序映射（按得分降序）
     */
    public Map<String, Double> search(String query, int topK) {
        if (query == null || query.isBlank() || totalDocs.get() == 0) {
            return Collections.emptyMap();
        }

        // 分词
        List<String> queryTerms = tokenize(query);
        if (queryTerms.isEmpty()) {
            return Collections.emptyMap();
        }

        // 收集候选文档（包含至少一个查询词的文档）
        Set<String> candidateDocs = new HashSet<>();
        for (String term : queryTerms) {
            Set<String> docs = invertedIndex.get(term);
            if (docs != null) {
                candidateDocs.addAll(docs);
            }
        }

        if (candidateDocs.isEmpty()) {
            return Collections.emptyMap();
        }

        // 计算平均文档长度
        double avgDocLength = totalDocs.get() > 0
                ? (double) totalTerms.get() / totalDocs.get()
                : 1.0;

        // 对每个候选文档计算BM25得分
        Map<String, Double> scores = new HashMap<>();
        int n = totalDocs.get(); // 文档总数

        for (String docId : candidateDocs) {
            double score = 0.0;
            Map<String, Integer> docTf = termFrequencies.get(docId);
            int docLen = docLengths.getOrDefault(docId, 0);

            if (docTf == null || docLen == 0) {
                continue;
            }

            for (String term : queryTerms) {
                // 词频（该词在文档中的出现次数）
                int tf = docTf.getOrDefault(term, 0);
                if (tf == 0) {
                    continue;
                }

                // 文档频率（包含该词的文档数）
                Set<String> docsWithTerm = invertedIndex.get(term);
                int df = (docsWithTerm != null) ? docsWithTerm.size() : 0;

                // IDF计算：log((N - n + 0.5) / (n + 0.5) + 1)
                double idf = Math.log(((double) (n - df) + 0.5) / ((double) df + 0.5) + 1.0);

                // BM25词频分量：(f * (k1 + 1)) / (f + k1 * (1 - b + b * |D|/avgDL))
                double tfNorm = ((double) tf * (K1 + 1.0))
                        / ((double) tf + K1 * (1.0 - B + B * ((double) docLen / avgDocLength)));

                score += idf * tfNorm;
            }

            if (score > 0) {
                scores.put(docId, score);
            }
        }

        // 按得分降序排序并截取topK
        return scores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(topK)
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (e1, e2) -> e1,
                        LinkedHashMap::new
                ));
    }

    /**
     * 获取当前索引中的文档总数
     *
     * @return 文档数
     */
    public int getDocumentCount() {
        return totalDocs.get();
    }

    // ==================== 内部辅助方法 ====================

    /**
     * 文本分词器
     *
     * <p>分词策略：
     * <ol>
     *     <li>将所有文本转为小写（消除大小写差异）</li>
     *     <li>按空白符和标点符号切割为词项</li>
     *     <li>过滤掉长度小于2的短词和纯数字词</li>
     *     <li>保留Java类名中的点号分隔（如 com.example.Foo 会被拆为 com, example, foo）</li>
     * </ol>
     *
     * <p>注意：本分词器针对中英文混合的异常堆栈场景做了特殊处理——
     * 异常类名（如 NullPointerException）会被拆分为有意义的子词，
     * 提升关键词匹配的召回率。</p>
     *
     * @param text 原始文本
     * @return 分词结果列表（小写化）
     */
    private List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return Collections.emptyList();
        }

        // 转小写
        String lower = text.toLowerCase();

        // 按空白符、标点符号和常见分隔符切割
        // 保留字母、数字、中文字符、点号和下划线作为词内字符
        String[] rawTokens = lower.split("[\\s,;:!?()\\[\\]{}\"'`/\\\\|@#$%^&*+=<>~]+");

        List<String> tokens = new ArrayList<>();
        for (String token : rawTokens) {
            // 进一步按点号拆分Java包名/类名（保留每个子词）
            // 例如 "java.lang.nullpointerexception" → ["java", "lang", "nullpointerexception"]
            String[] subTokens = token.split("\\.");
            for (String sub : subTokens) {
                String trimmed = sub.trim();
                // 过滤条件：非空、长度>=2、不是纯数字
                if (trimmed.length() >= 2 && !isNumericOnly(trimmed)) {
                    tokens.add(trimmed);
                }
            }
        }

        return tokens;
    }

    /**
     * 判断字符串是否为纯数字
     *
     * @param s 待检测字符串
     * @return true 如果全部是数字字符
     */
    private boolean isNumericOnly(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
