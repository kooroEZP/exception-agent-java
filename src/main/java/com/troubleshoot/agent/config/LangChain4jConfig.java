package com.troubleshoot.agent.config;

import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.ollama.OllamaEmbeddingModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * LangChain4j AI模型配置
 *
 * <p>设计说明：
 * 本配置类手动构建ChatLanguageModel和EmbeddingModel两个Bean，
 * 而非依赖langchain4j-spring-boot-starter的自动配置，原因如下：
 * <ul>
 *   <li>需要精确控制超时时间、Token上限等参数</li>
 *   <li>便于后续扩展为多模型路由（如不同场景使用不同模型）</li>
 *   <li>兼容豆包、DeepSeek、通义千问等遵循OpenAI协议的国产模型API</li>
 * </ul>
 * </p>
 *
 * <p>配置项来源：application.yml中langchain4j.open-ai.chat-model前缀</p>
 */
@Slf4j
@Configuration
public class LangChain4jConfig {

    /** API基础URL，兼容所有遵循OpenAI协议的服务端点 */
    @Value("${langchain4j.open-ai.chat-model.base-url}")
    private String baseUrl;

    /** API密钥，生产环境通过环境变量注入，禁止硬编码 */
    @Value("${langchain4j.open-ai.chat-model.api-key}")
    private String apiKey;

    /** 对话模型名称，如gpt-4o-mini、doubao-pro、deepseek-chat等 */
    @Value("${langchain4j.open-ai.chat-model.model-name}")
    private String modelName;

    /** 生成温度，控制输出的随机性。排障场景建议偏低温度(0.2~0.4)以保证准确性 */
    @Value("${langchain4j.open-ai.chat-model.temperature}")
    private Double temperature;

    /** 单次响应最大Token数，用于成本控制和防止输出截断 */
    @Value("${langchain4j.open-ai.chat-model.max-tokens}")
    private Integer maxTokens;

    /** 向量化模型名称，默认使用OpenAI的text-embedding-ada-002 */
    @Value("${langchain4j.open-ai.chat-model.embedding-model-name:text-embedding-ada-002}")
    private String embeddingModelName;

    /** 向量维度，不同模型维度不同（OpenAI=1536, BGE=768等） */
    @Value("${redis.stack.embedding-dim:1536}")
    private Integer dimensions;

    /** Ollama Embedding 服务地址 */
    @Value("${embedding.ollama-url:http://localhost:11434}")
    private String embeddingOllamaUrl;

    /** Ollama Embedding 模型名称 */
    @Value("${embedding.ollama-model:qwen3-embedding:0.6b}")
    private String embeddingOllamaModel;

    /**
     * 对话语言模型Bean
     *
     * <p>超时设置为60秒，考虑到：
     * <ul>
     *   <li>复杂异常分析场景下LLM可能需要较长思考时间</li>
     *   <li>RAG检索 + Prompt组装 + LLM推理的端到端延迟</li>
     *   <li>国产模型API的响应时间通常比OpenAI更长</li>
     * </ul>
     * </p>
     */
    @Bean
    public ChatLanguageModel chatLanguageModel() {
        log.info("初始化ChatLanguageModel: model={}, baseUrl={}, maxTokens={}", modelName, baseUrl, maxTokens);
        return OpenAiChatModel.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(temperature)
                .maxTokens(maxTokens)
                .timeout(Duration.ofSeconds(60))
                .build();
    }

    /**
     * 向量化模型Bean
     *
     * <p>用于RAG知识检索阶段：将用户查询和知识文档转换为向量表示，
     * 然后在Redis Stack中进行近似最近邻(ANN)检索。</p>
     *
     * <p>dimensions参数确保与Redis向量索引的维度配置一致，
     * 否则会触发"vector dimension mismatch"错误。</p>
     */
    @Bean
    public EmbeddingModel embeddingModel() {
        log.info("初始化EmbeddingModel: Ollama url={}, model={}", embeddingOllamaUrl, embeddingOllamaModel);
        return OllamaEmbeddingModel.builder()
                .baseUrl(embeddingOllamaUrl)
                .modelName(embeddingOllamaModel)
                .build();
    }
}
