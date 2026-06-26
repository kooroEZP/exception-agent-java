package com.troubleshoot.agent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.troubleshoot.agent.util.TokenCounter;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageType;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话记忆服务 —— 基于Redis的多轮对话上下文管理
 *
 * <p>设计说明：
 * 实现LangChain4j的ChatMemory接口，将对话历史持久化到Redis，
 * 支持多实例部署下的会话共享。每个用户（memoryId）拥有独立的会话窗口。
 * </p>
 *
 * <p>上下文窗口管理策略：
 * <ol>
 *     <li>消息数限制：保留最近N轮对话（默认20轮），超出自动淘汰最早消息</li>
 *     <li>Token上限控制：当历史消息的Token总量超过阈值（默认8000），
 *         自动截断最早的消息，确保不超出模型上下文窗口</li>
 *     <li>TTL过期：会话数据设置过期时间（默认24小时），长期不活跃自动清理</li>
 * </ol>
 * </p>
 */
@Service
public class SessionMemoryService {

    private static final Logger log = LoggerFactory.getLogger(SessionMemoryService.class);

    /** Redis中会话消息的Key前缀 */
    private static final String SESSION_KEY_PREFIX = "session:";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    /** 保留的最大消息轮数 */
    @Value("${session.memory.max-messages:20}")
    private int maxMessages;

    /** Token上限 */
    @Value("${session.memory.max-tokens:8000}")
    private int maxTokens;

    /** 会话过期时间（秒） */
    @Value("${session.memory.ttl-seconds:86400}")
    private int ttlSeconds;

    public SessionMemoryService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = new ObjectMapper();
    }

    /**
     * 获取ChatMemoryProvider —— 为每个memoryId提供独立的ChatMemory实例
     *
     * <p>LangChain4j的AiServices在每次对话时会调用此Provider获取对应memoryId的ChatMemory。
     * 内部使用ConcurrentHashMap缓存已创建的RedisChatMemory实例，避免重复创建。</p>
     *
     * @return ChatMemoryProvider实例
     */
    public ChatMemoryProvider getChatMemoryProvider() {
        return new ChatMemoryProvider() {
            /** 缓存已创建的ChatMemory实例，key为memoryId */
            private final ConcurrentHashMap<Object, RedisChatMemory> memoryCache = new ConcurrentHashMap<>();

            @Override
            public ChatMemory get(Object memoryId) {
                return memoryCache.computeIfAbsent(memoryId,
                        id -> new RedisChatMemory(id.toString(), maxMessages, maxTokens, ttlSeconds));
            }
        };
    }

    /**
     * Redis持久化的ChatMemory实现
     *
     * <p>将ChatMessage序列化为JSON存储在Redis List中，
     * 支持消息数限制和Token上限双重约束。
     * 使用Redis List的RPUSH/LTRIM实现高效的消息追加和截断。</p>
     */
    private class RedisChatMemory implements ChatMemory {

        private final String memoryId;
        private final int maxMessages;
        private final int maxTokens;
        private final int ttlSeconds;
        private final String redisKey;

        RedisChatMemory(String memoryId, int maxMessages, int maxTokens, int ttlSeconds) {
            this.memoryId = memoryId;
            this.maxMessages = maxMessages;
            this.maxTokens = maxTokens;
            this.ttlSeconds = ttlSeconds;
            this.redisKey = SESSION_KEY_PREFIX + memoryId;
        }

        @Override
        public Object id() {
            return memoryId;
        }

        /**
         * 添加新消息到会话历史
         *
         * <p>流程：
         * 1. 将ChatMessage序列化为JSON
         * 2. RPUSH追加到Redis List尾部
         * 3. 检查消息数，超出则LTRIM截断
         * 4. 检查Token总量，超出则进一步截断
         * 5. 刷新TTL
         * </p>
         */
        @Override
        public void add(ChatMessage message) {
            try {
                // 序列化为JSON，工具执行结果消息需要额外保存id和toolName
                ChatMessageRecord record;
                if (message instanceof dev.langchain4j.data.message.ToolExecutionResultMessage toolMsg) {
                    record = new ChatMessageRecord(
                            message.type().name(),
                            message.text(),
                            toolMsg.id(),
                            toolMsg.toolName()
                    );
                } else {
                    record = new ChatMessageRecord(
                            message.type().name(),
                            message.text()
                    );
                }
                String json = objectMapper.writeValueAsString(record);

                // 追加到Redis List
                redisTemplate.opsForList().rightPush(redisKey, json);

                // 消息数限制：保留最新的maxMessages * 2条（每轮=用户消息+AI回复）
                int maxEntries = maxMessages * 2;
                Long currentSize = redisTemplate.opsForList().size(redisKey);
                if (currentSize != null && currentSize > maxEntries) {
                    // 截断：只保留最新的maxEntries条
                    redisTemplate.opsForList().trim(redisKey, currentSize - maxEntries, -1);
                    log.debug("会话[{}]消息数超限，已截断为最新{}条", memoryId, maxEntries);
                }

                // Token上限检查
                ensureTokenCapacity();

                // 刷新TTL
                redisTemplate.expire(redisKey, Duration.ofSeconds(ttlSeconds));

            } catch (JsonProcessingException e) {
                log.error("消息序列化失败: {}", e.getMessage(), e);
            } catch (Exception e) {
                log.error("Redis会话写入失败: {}", e.getMessage(), e);
            }
        }

        /**
         * 获取当前会话的所有消息
         *
         * @return 会话历史消息列表
         */
        @Override
        public List<ChatMessage> messages() {
            List<ChatMessage> result = new ArrayList<>();
            try {
                List<String> jsonList = redisTemplate.opsForList().range(redisKey, 0, -1);
                if (jsonList != null) {
                    for (String json : jsonList) {
                        ChatMessageRecord record = objectMapper.readValue(json, ChatMessageRecord.class);
                        result.add(record.toChatMessage());
                    }
                }
            } catch (Exception e) {
                log.error("Redis会话读取失败: {}", e.getMessage(), e);
            }
            return result;
        }

        /**
         * 清空会话历史
         */
        @Override
        public void clear() {
            redisTemplate.delete(redisKey);
            log.info("会话[{}]已清空", memoryId);
        }

        /**
         * 确保Token总量不超过上限
         *
         * <p>从最新消息向前累计Token数，当超过maxTokens时，截断最早的消息。
         * 注意：始终保留最新的一轮对话（至少2条消息）。</p>
         */
        private void ensureTokenCapacity() {
            try {
                List<String> jsonList = redisTemplate.opsForList().range(redisKey, 0, -1);
                if (jsonList == null || jsonList.size() <= 2) {
                    return; // 消息太少不需要截断
                }

                int totalTokens = 0;
                int keepFromIndex = 0;

                // 从最新消息向前累计Token
                for (int i = jsonList.size() - 1; i >= 0; i--) {
                    ChatMessageRecord record = objectMapper.readValue(jsonList.get(i), ChatMessageRecord.class);
                    int tokens = TokenCounter.estimateTokens(record.getContent());
                    totalTokens += tokens;

                    if (totalTokens > maxTokens) {
                        keepFromIndex = i + 1;
                        break;
                    }
                }

                // 至少保留最新的2条消息（一轮对话）
                keepFromIndex = Math.min(keepFromIndex, jsonList.size() - 2);

                if (keepFromIndex > 0) {
                    redisTemplate.opsForList().trim(redisKey, keepFromIndex, -1);
                    log.debug("会话[{}]Token超限，截断前{}条消息，当前Token约{}",
                            memoryId, keepFromIndex, totalTokens);
                }

            } catch (Exception e) {
                log.warn("Token容量检查失败: {}", e.getMessage());
            }
        }
    }

    /**
     * 聊天消息的序列化记录 —— 用于Redis存储的JSON载体
     *
     * <p>ChatMessage是LangChain4j的接口类型，无法直接序列化，
     * 因此用此POJO桥接，保存消息类型、文本内容以及工具消息所需的元数据。</p>
     */
    private static class ChatMessageRecord {
        private String type;
        private String content;
        /** 工具执行结果消息的ID（仅TOOL_EXECUTION_RESULT类型使用） */
        private String toolId;
        /** 工具执行结果消息的工具名（仅TOOL_EXECUTION_RESULT类型使用） */
        private String toolName;

        public ChatMessageRecord() {}

        public ChatMessageRecord(String type, String content) {
            this.type = type;
            this.content = content;
        }

        public ChatMessageRecord(String type, String content, String toolId, String toolName) {
            this.type = type;
            this.content = content;
            this.toolId = toolId;
            this.toolName = toolName;
        }

        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getContent() { return content; }
        public void setContent(String content) { this.content = content; }
        public String getToolId() { return toolId; }
        public void setToolId(String toolId) { this.toolId = toolId; }
        public String getToolName() { return toolName; }
        public void setToolName(String toolName) { this.toolName = toolName; }

        /**
         * 还原为LangChain4j的ChatMessage对象
         *
         * <p>注意：ToolExecutionResultMessage需要id和toolName两个参数，
         * 从序列化时保存的字段中还原。若缺失则使用默认值（不影响对话语义）。</p>
         */
        public ChatMessage toChatMessage() {
            ChatMessageType msgType = ChatMessageType.valueOf(type);
            return switch (msgType) {
                case USER -> dev.langchain4j.data.message.UserMessage.from(content);
                case AI -> dev.langchain4j.data.message.AiMessage.from(content);
                case SYSTEM -> dev.langchain4j.data.message.SystemMessage.from(content);
                case TOOL_EXECUTION_RESULT -> dev.langchain4j.data.message.ToolExecutionResultMessage.from(
                        toolId != null ? toolId : "unknown",
                        toolName != null ? toolName : "unknown",
                        content
                );
            };
        }
    }
}
