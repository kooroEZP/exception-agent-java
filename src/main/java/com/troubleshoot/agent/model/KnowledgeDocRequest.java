package com.troubleshoot.agent.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 知识文档上传请求DTO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KnowledgeDocRequest {

    /** 文档标题 */
    @NotBlank(message = "文档标题不能为空")
    private String title;

    /** 文档内容（Markdown或纯文本） */
    @NotBlank(message = "文档内容不能为空")
    private String content;

    /**
     * 内容类型，影响分块策略：
     * CODE_SNIPPET - 代码片段（按函数/类边界分块）
     * STACK_TRACE - 异常堆栈（按Caused by链分块）
     * NORMAL_TEXT - 普通文本（按段落+长度分块）
     */
    @Builder.Default
    @JsonProperty("contentType")
    private ContentType contentType = ContentType.NORMAL_TEXT;

    /** 文档标签，用于检索过滤 */
    private List<String> tags;

    public enum ContentType {
        CODE_SNIPPET,
        STACK_TRACE,
        NORMAL_TEXT
    }
}
