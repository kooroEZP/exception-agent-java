package com.troubleshoot.agent.controller;

import com.troubleshoot.agent.model.ApiResponse;
import com.troubleshoot.agent.model.KnowledgeDocRequest;
import com.troubleshoot.agent.service.KnowledgeBaseService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 知识库控制器 —— 提供知识文档的上传、删除和列表查询API
 *
 * <p>设计说明：
 * 管理RAG知识库中的文档，支持三种内容类型的文档上传（普通文本、代码片段、异常堆栈），
 * 文档上传后自动进行分块、向量化和双索引建立。
 * </p>
 *
 * <p>接口列表：
 * <ul>
 *     <li>POST /v1/knowledge/upload  - 上传知识文档（自动分块+向量化+索引）</li>
 *     <li>DELETE /v1/knowledge/{docId} - 删除指定文档（清理所有索引）</li>
 *     <li>GET /v1/knowledge/list      - 列出所有已上传的文档</li>
 * </ul>
 * </p>
 */
@RestController
@RequestMapping("/v1/knowledge")
public class KnowledgeController {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeController.class);

    private final KnowledgeBaseService knowledgeBaseService;

    public KnowledgeController(KnowledgeBaseService knowledgeBaseService) {
        this.knowledgeBaseService = knowledgeBaseService;
    }

    /**
     * 上传知识文档
     *
     * <p>请求示例：
     * <pre>
     * POST /v1/knowledge/upload
     * {
     *   "title": "Spring Boot数据库连接池耗尽排查指南",
     *   "content": "# 连接池耗尽排查\n\n## 现象\n...",
     *   "contentType": "NORMAL_TEXT",
     *   "tags": ["Spring Boot", "数据库", "连接池"]
     * }
     * </pre>
     * </p>
     *
     * @param request 知识文档上传请求
     * @return 操作结果
     */
    @PostMapping("/upload")
    public ResponseEntity<ApiResponse<Void>> uploadDocument(
            @Valid @RequestBody KnowledgeDocRequest request) {

        log.info("收到知识文档上传请求: title={}, contentType={}", request.getTitle(), request.getContentType());

        try {
            knowledgeBaseService.uploadDocument(request);
            log.info("知识文档上传成功: title={}", request.getTitle());
            return ResponseEntity.ok(ApiResponse.success(null));

        } catch (Exception e) {
            log.error("知识文档上传失败: title={}, error={}", request.getTitle(), e.getMessage(), e);
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error(500, "文档上传失败: " + e.getMessage()));
        }
    }

    /**
     * 删除知识文档
     *
     * <p>从向量索引、BM25索引和Redis元数据中移除指定文档的所有数据。</p>
     *
     * @param docId 文档唯一标识
     * @return 操作结果
     */
    @DeleteMapping("/{docId}")
    public ResponseEntity<ApiResponse<Void>> deleteDocument(@PathVariable String docId) {
        log.info("收到知识文档删除请求: docId={}", docId);

        try {
            knowledgeBaseService.deleteDocument(docId);
            log.info("知识文档删除成功: docId={}", docId);
            return ResponseEntity.ok(ApiResponse.success(null));

        } catch (Exception e) {
            log.error("知识文档删除失败: docId={}, error={}", docId, e.getMessage(), e);
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error(500, "文档删除失败: " + e.getMessage()));
        }
    }

    /**
     * 列出所有知识文档
     *
     * <p>返回所有已上传文档的标题列表，包含文档ID前缀、内容类型和分块数量。</p>
     *
     * @return 文档标题列表
     */
    @GetMapping("/list")
    public ResponseEntity<ApiResponse<List<String>>> listDocuments() {
        log.debug("查询知识文档列表");

        try {
            List<String> documents = knowledgeBaseService.listDocuments();
            log.debug("知识文档列表查询完成，共{}个文档", documents.size());
            return ResponseEntity.ok(ApiResponse.success(documents));

        } catch (Exception e) {
            log.error("知识文档列表查询失败: {}", e.getMessage(), e);
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error(500, "文档列表查询失败: " + e.getMessage()));
        }
    }
}
