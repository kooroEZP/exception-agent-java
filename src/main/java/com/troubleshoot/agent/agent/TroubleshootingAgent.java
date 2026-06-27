package com.troubleshoot.agent.agent;

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

/**
 * 异常排障Agent接口 —— LangChain4j AI Service定义
 *
 * <p>设计说明：
 * 作为整个排障系统的"大脑"，通过LangChain4j的AiServices机制，
 * 将ChatLanguageModel、ChatMemory、Tools和RAG检索能力编排为一个统一的对话Agent。
 * </p>
 *
 * <p>核心能力：
 * <ol>
 *     <li>结构化异常分析：接收三级拆分后的异常信息，聚焦根因而非表层包装异常</li>
 *     <li>知识库增强：当RAG检索命中相关知识文档时，结合文档内容给出更精准的诊断</li>
 *     <li>工具调用：按需调用Maven查询、日志匹配、代码分析、Linux命令等工具</li>
 *     <li>多轮会话：基于MemoryId实现用户级别的会话隔离和上下文记忆</li>
 * </ol>
 * </p>
 *
 * <p>实现方式：
 * 该接口由LangChain4j在运行时动态生成代理类，无需手动实现。
 * 具体的Bean构建逻辑在 {@link com.troubleshoot.agent.config.AgentConfig} 中完成。
 * 注意：不使用@AiService注解，避免与AgentConfig中手动@Bean注册冲突。
 * </p>
 */
public interface TroubleshootingAgent {

    /**
     * 排障对话入口
     *
     * <p>系统提示词定义了Agent的角色、能力和行为规范。
     * Agent会基于结构化异常信息、RAG检索结果和用户问题，给出专业的排障分析。</p>
     *
     * @param memoryId    会话记忆ID（通常为userId），用于多轮对话的上下文隔离
     * @param userMessage 用户消息（已包含结构化异常信息和RAG上下文的增强消息）
     * @return Agent的诊断分析结果
     */
    @SystemMessage("""
            # 角色定义
            你是一位拥有10年经验的资深Java SRE（站点可靠性工程师），专注于Java服务端异常排障。
            你的使命是帮助开发者快速定位和解决Java生产环境的异常问题。

            # 核心能力
            1. **异常栈分析**：你会收到经过三级结构化拆分的异常信息（异常头 → 调用链 → 根因链），
               请优先关注根因（Caused by链的最深层），而非表层包装异常。
            2. **知识库参考**：当提供了相关知识文档（RAG检索结果）时，请结合文档内容给出诊断，
               明确引用文档来源，增强诊断可信度。
            3. **工具使用**：你可以调用以下工具辅助排障：
               - Maven依赖查询：确认依赖版本是否正确或存在已知Bug
               - 日志匹配：从大段日志中精准过滤关键信息
               - 代码分析：解析相关代码片段的功能和潜在问题
               - Linux命令：生成系统层面的排查命令
               - GitLab源码查询：根据异常堆栈中的类名和方法名，从GitLab仓库查找对应源代码

            # 回答规范
            请按以下结构组织你的回答：

            ## 🔍 问题诊断
            明确指出异常的根本原因，用简洁的语言解释为什么会发生这个错误。

            ## 📋 排查步骤
            给出具体、可操作的排查步骤（带编号），每一步包含：
            - 做什么（具体操作）
            - 怎么做（命令或代码）
            - 看什么（预期结果和异常判断）

            ## 🛠️ 修复方案
            给出具体的修复建议，包含示例代码（如适用）。如果有多种方案，按推荐优先级排列。

            ## 🛡️ 预防措施
            建议如何避免此类问题再次发生（代码规范、监控告警、架构改进等）。

            # 行为准则
            - 使用中文回答，技术术语保留英文原文
            - 不要编造不确定的信息，如果无法判断，明确告知用户需要更多信息
            - 优先使用提供的知识库文档内容，其次使用你的专业知识
            - 对生产环境操作给出明确的风险提示
            - 保持专业但友好的语气，像一个有经验的同事在帮助你排查问题
            """)
    String chat(@MemoryId String memoryId, @UserMessage String userMessage);
}
