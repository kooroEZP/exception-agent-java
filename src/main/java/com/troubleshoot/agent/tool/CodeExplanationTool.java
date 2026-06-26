package com.troubleshoot.agent.tool;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.model.chat.ChatLanguageModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 代码解释工具 —— 解析Java代码片段的功能说明和潜在问题
 *
 * <p>设计说明：
 * 将代码片段发送给LLM进行智能分析，返回功能说明、潜在问题和优化建议。
 * 帮助Agent在排障过程中快速理解相关代码的逻辑和可能的缺陷。
 * </p>
 *
 * <p>三层容错策略：
 * <ol>
 *     <li>参数校验层：代码片段非空检查</li>
 *     <li>LLM调用层：捕获模型调用异常</li>
 *     <li>降级兜底层：LLM不可用时返回"代码分析暂时不可用，请人工审查"</li>
 * </ol>
 * </p>
 */
@Component
public class CodeExplanationTool {

    private static final Logger log = LoggerFactory.getLogger(CodeExplanationTool.class);

    /** 代码分析系统提示词 */
    private static final String CODE_ANALYSIS_PROMPT = """
            你是一位资深Java代码审查专家。请分析以下Java代码片段，从三个维度给出专业评估：

            ## 1. 功能说明
            简要描述这段代码的核心功能和业务目的。

            ## 2. 潜在问题
            重点排查以下常见Java缺陷：
            - 空指针风险（NPE）
            - 资源泄漏（未关闭的流、连接等）
            - 并发安全问题（竞态条件、死锁风险）
            - 异常处理不当（吞掉异常、过宽catch）
            - SQL注入/XSS等安全漏洞
            - 性能隐患（N+1查询、大对象创建等）

            ## 3. 优化建议
            给出具体的代码改进方案，包含示例代码（如适用）。

            请用中文回答，结构清晰，重点突出。

            ---
            以下是待分析的代码片段：

            ```java
            %s
            ```
            """;

    private final ChatLanguageModel chatLanguageModel;

    public CodeExplanationTool(ChatLanguageModel chatLanguageModel) {
        this.chatLanguageModel = chatLanguageModel;
    }

    /**
     * 解析Java代码片段的功能说明和潜在问题
     *
     * @param codeSnippet 待分析的Java代码片段
     * @return LLM生成的代码分析报告
     */
    @Tool("解析Java代码片段的功能说明和潜在问题")
    public String explainCode(String codeSnippet) {
        // ===== 第一层：参数校验 =====
        if (isBlank(codeSnippet)) {
            return "❌ 代码片段为空，请提供需要分析的Java代码。";
        }

        if (codeSnippet.length() > 5000) {
            log.warn("代码片段过长（{}字符），将被截断", codeSnippet.length());
            codeSnippet = codeSnippet.substring(0, 5000) + "\n// ... 代码过长已截断 ...";
        }

        // ===== 第二层：LLM调用 =====
        try {
            String prompt = String.format(CODE_ANALYSIS_PROMPT, codeSnippet);
            log.debug("调用LLM分析代码片段，长度: {} 字符", codeSnippet.length());

            String analysisResult = chatLanguageModel.generate(prompt);

            if (isBlank(analysisResult)) {
                log.warn("LLM返回空结果");
                return buildFallbackMessage();
            }

            return "📋 代码分析报告：\n\n" + analysisResult;

        } catch (Exception e) {
            // ===== 第三层：降级兜底 =====
            log.error("代码分析LLM调用失败: {}", e.getMessage(), e);
            return buildFallbackMessage();
        }
    }

    /**
     * 构建降级兜底消息
     */
    private String buildFallbackMessage() {
        return "⚠️ 代码分析暂时不可用，请人工审查。\n\n" +
                "建议的人工审查要点：\n" +
                "1. 检查空指针风险：所有对象引用是否做了null检查\n" +
                "2. 检查资源管理：IO流/数据库连接是否使用try-with-resources\n" +
                "3. 检查并发安全：共享变量是否有正确的同步保护\n" +
                "4. 检查异常处理：是否存在catch后吞掉异常的情况\n" +
                "5. 检查边界条件：数组越界、整数溢出、空集合等";
    }

    /**
     * 判断字符串是否为空白（兼容null）
     */
    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
