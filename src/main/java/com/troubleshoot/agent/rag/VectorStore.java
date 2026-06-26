package com.troubleshoot.agent.rag;

import com.troubleshoot.agent.model.RetrievalResult;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import redis.clients.jedis.JedisPooled;
import redis.clients.jedis.args.SortingOrder;
import redis.clients.jedis.exceptions.JedisDataException;
import redis.clients.jedis.search.*;
import redis.clients.jedis.search.schemafields.SchemaField;
import redis.clients.jedis.search.schemafields.TextField;
import redis.clients.jedis.search.schemafields.VectorField;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

/**
 * 向量存储组件 —— 基于 Redis Stack (RediSearch) 的向量检索引擎
 *
 * <p>设计说明：
 * Redis Stack 内置了 RediSearch 模块，原生支持 HNSW 向量索引和 KNN 近邻检索。
 * 相较于 Milvus/Pinecone 等独立向量数据库，Redis Stack 的优势在于：
 * <ul>
 *     <li>与项目已有的 Redis 基础设施复用，零额外运维成本</li>
 *     <li>HASH 数据类型同时存储元数据和向量，避免跨系统数据一致性问题</li>
 *     <li>FT.SEARCH 支持混合检索（向量+关键词过滤），天然适配混合检索场景</li>
 * </ul>
 *
 * <h3>数据模型</h3>
 * 每个文档存储为一个 Redis HASH，key 格式为 {@code doc:{docId}}：
 * <pre>
 *   HSET doc:123
 *     title       "异常处理最佳实践"
 *     content     "当遇到NullPointerException时..."
 *     embedding   [0.012, -0.034, ...] (FLOAT32二进制向量)
 * </pre>
 *
 * <h3>向量索引</h3>
 * 使用 HNSW（Hierarchical Navigable Small World）算法构建向量索引：
 * <ul>
 *     <li>距离度量：COSINE（余弦相似度，取值范围[-1,1]，越接近1越相似）</li>
 *     <li>数据类型：FLOAT32（平衡精度和存储，1536维向量仅需6KB）</li>
 *     <li>索引名称：通过 {@code redis.stack.index-name} 配置</li>
 * </ul>
 *
 * @author troubleshoot-agent
 * @version 1.0
 */
@Component
public class VectorStore {

    private static final Logger log = LoggerFactory.getLogger(VectorStore.class);

    // ==================== 依赖注入 ====================

    private final JedisPooled jedisPooled;
    private final EmbeddingModel embeddingModel;

    // ==================== 配置注入 ====================

    /** Redis向量索引名称 */
    @Value("${redis.stack.index-name:knowledge_vectors}")
    private String indexName;

    /** 向量维度，必须与EmbeddingModel输出维度一致 */
    @Value("${redis.stack.embedding-dim:1536}")
    private int embeddingDim;

    /** HASH key前缀 */
    private static final String KEY_PREFIX = "doc:";

    // ==================== 构造函数 ====================

    public VectorStore(JedisPooled jedisPooled, EmbeddingModel embeddingModel) {
        this.jedisPooled = jedisPooled;
        this.embeddingModel = embeddingModel;
    }

    // ==================== 初始化 ====================

    /**
     * 应用启动时创建向量索引（如果不存在）
     *
     * <p>索引创建策略：
     * <ul>
     *     <li>幂等设计：如果索引已存在，捕获异常后静默跳过</li>
     *     <li>前缀过滤：只索引 {@code doc:} 前缀的 HASH 键</li>
     *     <li>字段定义：title(TEXT) + content(TEXT) + embedding(VECTOR/HNSW/FLOAT32/COSINE)</li>
     * </ul>
     *
     * <p>注意事项：
     * FT.CREATE 是同步操作，对于大规模已有数据可能耗时较长。
     * 生产环境建议在低峰期首次启动时创建索引。
     */
    @PostConstruct
    public void initIndex() {
        if (indexExists()) {
            log.info("向量索引已存在，跳过创建: indexName={}", indexName);
            return;
        }

        try {
            // 构建索引字段定义
            List<SchemaField> fields = new ArrayList<>();

            // 文本字段：标题（参与全文检索）
            fields.add(TextField.of("title").weight(2.0));

            // 文本字段：内容（参与全文检索）
            fields.add(TextField.of("content").weight(1.0));

            // 向量字段：使用HNSW算法，FLOAT32精度，COSINE距离度量
            // Jedis 5.x VectorField API: builder(fieldName, algo).attrs(map).build()
            Map<String, Object> vectorAttrs = new HashMap<>();
            vectorAttrs.put("TYPE", "FLOAT32");
            vectorAttrs.put("DIM", embeddingDim);
            vectorAttrs.put("DISTANCE_METRIC", "COSINE");
            fields.add(
                    VectorField.builder()
                            .fieldName("embedding")
                            .algorithm(VectorField.VectorAlgorithm.HNSW)
                            .attributes(vectorAttrs)
                            .build()
            );

            // 索引选项：指定数据类型为HASH，键前缀为 doc:
            FTCreateParams createParams = FTCreateParams.createParams()
                    .on(IndexDataType.HASH)
                    .prefix(KEY_PREFIX);

            jedisPooled.ftCreate(indexName, createParams, fields.toArray(new SchemaField[0]));
            log.info("向量索引创建成功: indexName={}, dim={}, fields={}",
                    indexName, embeddingDim, fields.size());

        } catch (JedisDataException e) {
            if (e.getMessage() != null && e.getMessage().contains("Index already exists")) {
                log.info("向量索引已存在（并发创建场景）: indexName={}", indexName);
            } else {
                log.error("创建向量索引失败: indexName={}", indexName, e);
                throw e;
            }
        }
    }

    // ==================== 公共API ====================

    /**
     * 存储文档及其向量到 Redis
     *
     * <p>使用 HSET 原子性地设置文档的所有字段，包括：
     * <ul>
     *     <li>title — 文档标题（TEXT类型）</li>
     *     <li>content — 文档内容（TEXT类型）</li>
     *     <li>embedding — FLOAT32向量二进制数据</li>
     * </ul>
     *
     * @param docId     文档唯一标识
     * @param title     文档标题
     * @param content   文档内容
     * @param embedding 向量数据（float数组，长度必须等于 embeddingDim）
     */
    public void store(String docId, String title, String content, float[] embedding) {
        if (docId == null || embedding == null) {
            log.warn("存储文档失败：docId或embedding为null");
            return;
        }

        if (embedding.length != embeddingDim) {
            log.error("向量维度不匹配：期望{}，实际{}", embeddingDim, embedding.length);
            throw new IllegalArgumentException(
                    "向量维度不匹配：期望" + embeddingDim + "，实际" + embedding.length);
        }

        String key = KEY_PREFIX + docId;
        byte[] vectorBytes = floatsToBytes(embedding);

        Map<String, String> fields = new HashMap<>();
        fields.put("title", title != null ? title : "");
        fields.put("content", content != null ? content : "");

        // 写入文档字段和向量
        jedisPooled.hset(key, fields);
        jedisPooled.hset(key.getBytes(), "embedding".getBytes(), vectorBytes);

        log.debug("文档已存储: docId={}, title={}, vectorDim={}", docId, title, embedding.length);
    }

    /**
     * 生成文本的向量表示并存储到 Redis
     *
     * <p>便捷方法：先调用 EmbeddingModel 生成向量，再调用 {@link #store} 存储。</p>
     *
     * @param docId   文档唯一标识
     * @param title   文档标题
     * @param content 文档内容
     */
    public void storeWithEmbedding(String docId, String title, String content) {
        // 将标题和内容拼接作为向量化输入，标题加权
        String embeddingText = (title != null ? title + " " : "") + (content != null ? content : "");
        TextSegment segment = TextSegment.from(embeddingText);
        Embedding embedding = embeddingModel.embed(segment).content();
        store(docId, title, content, embedding.vector());
    }

    /**
     * 基于向量的 KNN 近邻检索
     *
     * <p>使用 FT.SEARCH 执行 KNN 向量检索：
     * <ol>
     *     <li>构建 KNN 查询：{* => [KNN topK @embedding $BLOB]}</li>
     *     <li>将查询向量转为 FLOAT32 二进制</li>
     *     <li>执行检索并解析结果</li>
     *     <li>Redis返回的距离是 1-cosine_similarity，需转换为相似度得分</li>
     * </ol>
     *
     * @param queryEmbedding 查询向量
     * @param topK           返回结果数量
     * @return 检索结果列表（按相似度降序排列）
     */
    public List<RetrievalResult> search(float[] queryEmbedding, int topK) {
        if (queryEmbedding == null || queryEmbedding.length != embeddingDim) {
            log.warn("查询向量无效：null或维度不匹配");
            return Collections.emptyList();
        }

        byte[] queryVector = floatsToBytes(queryEmbedding);

        try {
            // 构建 KNN 查询语句
            String knnQuery = "* => [KNN " + topK + " @embedding $BLOB AS vector_score]";

            // 查询参数
            Map<String, Object> params = new HashMap<>();
            params.put("BLOB", queryVector);

            // 执行检索
            SearchResult result = jedisPooled.ftSearch(indexName,
                    knnQuery,
                    FTSearchParams.searchParams()
                            .params(params)
                            .sortBy("vector_score", SortingOrder.ASC)  // 升序（距离越小越好）
                            .limit(0, topK)
                            .dialect(2));

            // 解析结果
            List<RetrievalResult> results = new ArrayList<>();
            for (Document doc : result.getDocuments()) {
                String docId = extractDocId(doc.getId());
                String title = getField(doc, "title");
                String content = getField(doc, "content");

                // Redis返回的vector_score是距离（1-cosine_sim），转为相似度
                double distance = parseDouble(getField(doc, "vector_score"));
                double similarity = 1.0 - distance; // cosine相似度 [-1,1]
                double score = Math.max(0, similarity); // 截断负值为0

                results.add(RetrievalResult.builder()
                        .docId(docId)
                        .title(title)
                        .content(content)
                        .vectorScore(score)
                        .build());
            }

            log.debug("向量检索完成: topK={}, results={}", topK, results.size());
            return results;

        } catch (JedisDataException e) {
            log.error("向量检索失败: indexName={}", indexName, e);
            return Collections.emptyList();
        }
    }

    /**
     * 删除指定文档
     *
     * <p>从 Redis 中删除文档 HASH 键。
     * 注意：删除操作是即时的，但向量索引的更新是异步的（通常毫秒级延迟）。</p>
     *
     * @param docId 文档唯一标识
     */
    public void delete(String docId) {
        if (docId == null) {
            return;
        }
        String key = KEY_PREFIX + docId;
        long deleted = jedisPooled.del(key);
        log.debug("文档删除: docId={}, deleted={}", docId, deleted > 0);
    }

    /**
     * 检查向量索引是否存在
     *
     * @return true 如果索引已创建
     */
    public boolean indexExists() {
        try {
            jedisPooled.ftInfo(indexName);
            return true;
        } catch (JedisDataException e) {
            if (e.getMessage() != null && e.getMessage().contains("Unknown index name")) {
                return false;
            }
            // 其他异常（如连接失败）向上抛出
            throw e;
        }
    }

    // ==================== 内部辅助方法 ====================

    /**
     * float数组转byte数组（FLOAT32小端序二进制格式）
     *
     * <p>Redis向量索引要求向量以二进制字节数组形式存储。
     * 每个float占4字节，使用小端序（Redis默认字节序）。</p>
     *
     * @param floats float数组
     * @return 对应的byte数组（长度 = floats.length * 4）
     */
    private byte[] floatsToBytes(float[] floats) {
        ByteBuffer buffer = ByteBuffer.allocate(floats.length * Float.BYTES);
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        for (float f : floats) {
            buffer.putFloat(f);
        }
        return buffer.array();
    }

    /**
     * 从文档键名中提取docId
     * 例如 "doc:abc-123" → "abc-123"
     *
     * @param redisKey Redis键名
     * @return 文档ID
     */
    private String extractDocId(String redisKey) {
        if (redisKey != null && redisKey.startsWith(KEY_PREFIX)) {
            return redisKey.substring(KEY_PREFIX.length());
        }
        return redisKey;
    }

    /**
     * 安全获取文档字段值
     *
     * @param doc       Redis搜索结果文档
     * @param fieldName 字段名
     * @return 字段值，不存在时返回null
     */
    private String getField(Document doc, String fieldName) {
        Object value = doc.get(fieldName);
        return value != null ? value.toString() : null;
    }

    /**
     * 安全解析double值
     *
     * @param value 字符串值
     * @return double值，解析失败返回0.0
     */
    private double parseDouble(String value) {
        if (value == null || value.isBlank()) {
            return 0.0;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }
}
