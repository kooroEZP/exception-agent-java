package com.troubleshoot.agent.config;

import com.troubleshoot.agent.agent.TroubleshootingAgent;
import com.troubleshoot.agent.rag.HybridRetriever;
import com.troubleshoot.agent.service.SessionMemoryService;
import com.troubleshoot.agent.tool.CodeExplanationTool;
import com.troubleshoot.agent.tool.GitLabSourceTool;
import com.troubleshoot.agent.tool.LinuxCommandTool;
import com.troubleshoot.agent.tool.LogMatchingTool;
import com.troubleshoot.agent.tool.MavenDependencyTool;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.service.AiServices;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Agent配置类 —— 编排LangChain4j AI Service的核心组件
 *
 * <p>设计说明：
 * 将ChatLanguageModel、ChatMemory、Tools和RAG检索能力组装为TroubleshootingAgent。
 * AiServices.builder是LangChain4j提供的"装配器"，它会在运行时生成接口的代理实现，
 * 自动处理：记忆注入、工具调用、RAG增强等横切关注点。
 * </p>
 *
 * <p>组件编排关系：
 * <pre>
 * TroubleshootingAgent
 * ├── ChatLanguageModel    ← AI模型（通过OpenAI协议调用）
 * ├── ChatMemoryProvider   ← 会话记忆（Redis持久化）
 * ├── Tools (5个)
 * │   ├── MavenDependencyTool  ← Maven依赖查询
 * │   ├── LogMatchingTool      ← 日志正则匹配
 * │   ├── CodeExplanationTool  ← 代码智能分析
 * │   ├── LinuxCommandTool     ← Linux命令生成
 * │   └── GitLabSourceTool       ← GitLab源码查询
 * └── ContentRetriever     ← RAG内容检索（HybridRetriever适配器）
 * </pre>
 * </p>
 */
@Configuration
public class AgentConfig {

    private static final Logger log = LoggerFactory.getLogger(AgentConfig.class);

    /**
     * 构建TroubleshootingAgent Bean
     *
     * <p>通过AiServices.builder将所有组件编排为一个完整的AI Agent。
     * LangChain4j在运行时为该接口生成动态代理，自动处理：
     * - 每次对话前注入ChatMemory中的历史消息
     * - 工具调用（Function Calling）的自动分发和结果回传
     * - RAG检索内容的自动注入
     * </p>
     *
     * @param chatLanguageModel   聊天语言模型（由langchain4j-spring-boot-starter自动配置）
     * @param sessionMemoryService 会话记忆服务（提供ChatMemoryProvider）
     * @param mavenDependencyTool  Maven依赖查询工具
     * @param logMatchingTool      日志匹配工具
     * @param codeExplanationTool  代码解释工具
     * @param linuxCommandTool     Linux命令生成工具
     * @param gitLabSourceTool     GitLab源码查询工具
     * @param contentRetriever     RAG内容检索器
     * @return 配置完成的TroubleshootingAgent实例
     */
    @Bean
    public TroubleshootingAgent troubleshootingAgent(
            ChatLanguageModel chatLanguageModel,
            SessionMemoryService sessionMemoryService,
            MavenDependencyTool mavenDependencyTool,
            LogMatchingTool logMatchingTool,
            CodeExplanationTool codeExplanationTool,
            LinuxCommandTool linuxCommandTool,
            GitLabSourceTool gitLabSourceTool,
            ContentRetriever contentRetriever) {

        log.info("正在构建TroubleshootingAgent，装配组件：ChatModel + Memory + 5 Tools + RAG");

        ChatMemoryProvider chatMemoryProvider = sessionMemoryService.getChatMemoryProvider();

        return AiServices.builder(TroubleshootingAgent.class)
                .chatLanguageModel(chatLanguageModel)
                .chatMemoryProvider(chatMemoryProvider)
                .tools(List.of(
                        mavenDependencyTool,
                        logMatchingTool,
                        codeExplanationTool,
                        linuxCommandTool,
                        gitLabSourceTool
                ))
                .contentRetriever(contentRetriever)
                .build();
    }

    /**
     * 创建ContentRetriever适配器 —— 将HybridRetriever桥接为LangChain4j标准接口
     *
     * <p>设计说明：
     * HybridRetriever是项目自定义的混合检索器（BM25 + 向量检索融合），
     * 而LangChain4j的AiServices需要ContentRetriever接口。
     * 此适配器将两者桥接，使Agent能自动在对话中触发RAG检索。
     * </p>
     *
     * @param hybridRetriever 项目自有的混合检索器
     * @return LangChain4j兼容的ContentRetriever实现
     */
    @Bean
    public ContentRetriever contentRetriever(HybridRetriever hybridRetriever) {
        return new ContentRetriever() {

            /** RAG检索默认返回的TopK数量 */
            private static final int DEFAULT_TOP_K = 5;

            @Override
            public List<Content> retrieve(Query query) {
                String queryText = query.text();
                log.debug("ContentRetriever触发RAG检索，查询: {}", queryText);

                try {
                    // 调用混合检索器获取结果
                    var retrievalResults = hybridRetriever.retrieve(queryText, DEFAULT_TOP_K);

                    // 将RetrievalResult转换为LangChain4j的Content对象
                    return retrievalResults.stream()
                            .map(result -> Content.from(
                                    TextSegment.from(
                                            String.format("[来源: %s]\n%s",
                                                    result.getTitle(),
                                                    result.getContent())
                                    )
                            ))
                            .collect(Collectors.toList());

                } catch (Exception e) {
                    log.warn("RAG检索失败，返回空结果: {}", e.getMessage());
                    return List.of();
                }
            }
        };
    }
}
