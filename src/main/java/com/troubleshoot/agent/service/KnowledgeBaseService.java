package com.troubleshoot.agent.service;

import com.troubleshoot.agent.model.KnowledgeDocRequest;
import com.troubleshoot.agent.model.RetrievalResult;
import com.troubleshoot.agent.rag.BM25Scorer;
import com.troubleshoot.agent.rag.DocumentChunker;
import com.troubleshoot.agent.rag.VectorStore;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 知识库管理服务 —— RAG文档的上传、分块、索引和删除
 *
 * <p>设计说明：
 * 负责知识文档的全生命周期管理。上传文档时，按照内容类型选择合适的分块策略，
 * 对每个分块生成向量嵌入，同时写入向量索引（VectorStore）和关键词索引（BM25Scorer），
 * 实现混合检索的双索引架构。
 * </p>
 *
 * <p>存储架构：
 * <pre>
 * 文档上传 → DocumentChunker分块
 *         → 对每个Chunk:
 *            ├── EmbeddingModel生成向量 → VectorStore（Redis RediSearch向量索引）
 *            ├── BM25Scorer添加倒排索引 → BM25Scorer（内存倒排表）
 *            └── 元数据写入Redis Hash    → Redis Hash（文档管理）
 * </pre>
 * </p>
 */
@Service
public class KnowledgeBaseService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBaseService.class);

    /** Redis中文档元数据的Hash Key */
    private static final String DOC_META_KEY = "knowledge:documents";

    /** Redis中文档分块信息的Key前缀 */
    private static final String DOC_CHUNK_PREFIX = "knowledge:chunk:";

    private final DocumentChunker documentChunker;
    private final VectorStore vectorStore;
    private final BM25Scorer bm25Scorer;
    private final EmbeddingModel embeddingModel;
    private final StringRedisTemplate redisTemplate;

    public KnowledgeBaseService(DocumentChunker documentChunker,
                                VectorStore vectorStore,
                                BM25Scorer bm25Scorer,
                                EmbeddingModel embeddingModel,
                                StringRedisTemplate redisTemplate) {
        this.documentChunker = documentChunker;
        this.vectorStore = vectorStore;
        this.bm25Scorer = bm25Scorer;
        this.embeddingModel = embeddingModel;
        this.redisTemplate = redisTemplate;
    }

    /**
     * 上传并索引知识文档
     *
     * <p>完整流程：
     * <ol>
     *     <li>生成唯一文档ID（UUID）</li>
     *     <li>根据内容类型选择分块策略，将文档拆分为多个Chunk</li>
     *     <li>对每个Chunk：生成Embedding向量 → 写入向量索引 → 写入BM25索引</li>
     *     <li>在Redis Hash中存储文档元数据（docId → title）</li>
     * </ol>
     * </p>
     *
     * @param request 知识文档上传请求
     */
    public void uploadDocument(KnowledgeDocRequest request) {
        String docId = UUID.randomUUID().toString();
        log.info("开始上传知识文档: docId={}, title={}, contentType={}",
                docId, request.getTitle(), request.getContentType());

        try {
            // 步骤1：根据内容类型分块
            List<DocumentChunker.DocumentChunk> chunks = documentChunker.chunk(
                    request.getTitle(),
                    request.getContent(),
                    request.getContentType()
            );
            log.debug("文档分块完成: {} 个分块", chunks.size());

            // 步骤2：对每个分块生成向量并建立索引
            int successCount = 0;
            for (DocumentChunker.DocumentChunk chunk : chunks) {
                try {
                    String chunkId = docId + ":chunk:" + chunk.getChunkIndex();
                    String chunkContent = chunk.getContent();

                    // 2a. 生成Embedding向量
                    Response<Embedding> embeddingResponse = embeddingModel.embed(chunkContent);
                    Embedding embedding = embeddingResponse.content();

                    // 2b. 存入向量索引（VectorStore）
                    // 注意参数顺序：store(docId, title, content, embedding)
                    vectorStore.store(
                            chunkId,
                            request.getTitle(),
                            chunkContent,
                            embedding.vector()
                    );

                    // 2c. 添加到BM25关键词索引
                    bm25Scorer.addDocument(chunkId, chunkContent);

                    // 2d. 记录分块元数据
                    String chunkKey = DOC_CHUNK_PREFIX + docId;
                    redisTemplate.opsForHash().put(chunkKey,
                            String.valueOf(chunk.getChunkIndex()), chunkContent);

                    successCount++;
                } catch (Exception e) {
                    log.error("分块[{}]索引失败: {}", chunk.getChunkIndex(), e.getMessage(), e);
                }
            }

            // 步骤3：存储文档元数据
            redisTemplate.opsForHash().put(DOC_META_KEY, docId,
                    request.getTitle() + "|" + request.getContentType().name() +
                    "|" + chunks.size() + "|" + System.currentTimeMillis());

            // 存储标签（如果有）
            if (request.getTags() != null && !request.getTags().isEmpty()) {
                String tagsKey = "knowledge:tags:" + docId;
                redisTemplate.opsForSet().add(tagsKey, request.getTags().toArray(new String[0]));
            }

            log.info("知识文档上传完成: docId={}, title={}, 分块数={}/{}",
                    docId, request.getTitle(), successCount, chunks.size());

        } catch (Exception e) {
            log.error("知识文档上传失败: docId={}, error={}", docId, e.getMessage(), e);
            // 清理已写入的部分数据
            cleanupFailedUpload(docId);
            throw new RuntimeException("文档上传失败: " + e.getMessage(), e);
        }
    }

    /**
     * 删除知识文档 —— 从所有存储中移除
     *
     * <p>清理范围：
     * <ul>
     *     <li>向量索引（VectorStore）中的所有分块</li>
     *     <li>BM25索引（内存倒排表）—— 注：BM25为内存结构，重启后自动清除</li>
     *     <li>Redis中的文档元数据和分块数据</li>
     *     <li>Redis中的标签数据</li>
     * </ul>
     * </p>
     *
     * @param docId 文档唯一标识
     */
    public void deleteDocument(String docId) {
        log.info("删除知识文档: docId={}", docId);

        try {
            // 获取分块数量
            String chunkKey = DOC_CHUNK_PREFIX + docId;
            Long chunkCount = redisTemplate.opsForHash().size(chunkKey);

            // 删除向量索引中的每个分块
            if (chunkCount != null && chunkCount > 0) {
                for (int i = 0; i < chunkCount; i++) {
                    String chunkId = docId + ":chunk:" + i;
                    vectorStore.delete(chunkId);
                }
            }

            // 删除Redis中的分块数据
            redisTemplate.delete(chunkKey);

            // 删除文档元数据
            redisTemplate.opsForHash().delete(DOC_META_KEY, docId);

            // 删除标签
            redisTemplate.delete("knowledge:tags:" + docId);

            log.info("知识文档删除完成: docId={}, 清理分块数={}", docId, chunkCount);

        } catch (Exception e) {
            log.error("知识文档删除失败: docId={}, error={}", docId, e.getMessage(), e);
            throw new RuntimeException("文档删除失败: " + e.getMessage(), e);
        }
    }

    /**
     * 列出所有知识文档标题
     *
     * @return 文档标题列表（格式：title [contentType, N块]）
     */
    public List<String> listDocuments() {
        Map<Object, Object> allDocs = redisTemplate.opsForHash().entries(DOC_META_KEY);
        List<String> result = new ArrayList<>();

        for (Map.Entry<Object, Object> entry : allDocs.entrySet()) {
            String docId = (String) entry.getKey();
            String meta = (String) entry.getValue();
            // meta格式: title|contentType|chunkCount|timestamp
            String[] parts = meta.split("\\|");
            if (parts.length >= 3) {
                result.add(String.format("[%s] %s (%s, %s个分块)",
                        docId.substring(0, 8), parts[0], parts[1], parts[2]));
            } else {
                result.add(String.format("[%s] %s", docId.substring(0, 8), meta));
            }
        }

        return result;
    }

    /**
     * 上传失败时的清理逻辑 —— 尽可能回滚已写入的数据
     */
    private void cleanupFailedUpload(String docId) {
        try {
            redisTemplate.delete(DOC_CHUNK_PREFIX + docId);
            redisTemplate.opsForHash().delete(DOC_META_KEY, docId);
            redisTemplate.delete("knowledge:tags:" + docId);
            log.debug("已清理上传失败的文档数据: docId={}", docId);
        } catch (Exception cleanupError) {
            log.warn("清理失败文档数据时出错: {}", cleanupError.getMessage());
        }
    }
}
