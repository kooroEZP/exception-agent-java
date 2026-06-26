package com.troubleshoot.agent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Java异常智能排障Agent - 应用启动入口
 *
 * <p>设计说明：
 * 本项目基于Spring Boot 3.2 + LangChain4j构建，提供AI驱动的Java异常分析与排障能力。
 * 核心功能包括：异常堆栈解析、混合RAG知识检索（BM25 + 向量）、多轮对话排障、Token用量管控。
 * </p>
 *
 * <p>架构概览：
 * <ul>
 *   <li>Web层：RESTful API，统一响应格式，全局异常处理</li>
 *   <li>AI层：LangChain4j驱动LLM调用，支持兼容OpenAI协议的国产模型</li>
 *   <li>存储层：Redis Stack承载向量检索 + 会话缓存 + 接口限流三重职责</li>
 *   <li>RAG层：混合检索策略，融合关键词权重与向量语义匹配</li>
 * </ul>
 * </p>
 */
@SpringBootApplication
public class ExceptionAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(ExceptionAgentApplication.class, args);
    }
}
