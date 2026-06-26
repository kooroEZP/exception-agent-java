package com.troubleshoot.agent.service;

import com.troubleshoot.agent.model.TokenUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Token统计服务 —— 基于Redis的用户级和全局Token消耗统计
 *
 * <p>设计说明：
 * 使用Redis HASH结构存储Token统计信息，支持两个维度的统计：
 * <ul>
 *     <li>用户维度：记录每个用户的累计Token消耗，用于配额管理和账单</li>
 *     <li>全局维度：记录系统总体的Token消耗，用于成本监控和容量规划</li>
 * </ul>
 * </p>
 *
 * <p>Redis数据结构：
 * <pre>
 * Key: token_stats:user:{userId}    Hash { promptTokens, completionTokens, totalTokens, requestCount }
 * Key: token_stats:global            Hash { promptTokens, completionTokens, totalTokens, requestCount }
 * </pre>
 * </p>
 */
@Service
public class TokenStatsService {

    private static final Logger log = LoggerFactory.getLogger(TokenStatsService.class);

    /** 用户级统计Key前缀 */
    private static final String USER_STATS_PREFIX = "token_stats:user:";

    /** 全局统计Key */
    private static final String GLOBAL_STATS_KEY = "token_stats:global";

    /** Hash字段名 */
    private static final String FIELD_PROMPT_TOKENS = "promptTokens";
    private static final String FIELD_COMPLETION_TOKENS = "completionTokens";
    private static final String FIELD_TOTAL_TOKENS = "totalTokens";
    private static final String FIELD_REQUEST_COUNT = "requestCount";
    private static final String FIELD_LAST_REQUEST_TIME = "lastRequestTime";
    private static final String FIELD_MODEL_NAME = "modelName";

    private final StringRedisTemplate redisTemplate;

    public TokenStatsService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 记录单次请求的Token消耗
     *
     * <p>同时更新用户维度和全局维度的统计数据。
     * 使用Redis HINCRBY命令实现原子性累加，无需分布式锁。</p>
     *
     * @param userId 用户ID
     * @param usage  本次请求的Token消耗
     */
    public void recordUsage(String userId, TokenUsage usage) {
        if (usage == null || usage.getTotalTokens() <= 0) {
            return;
        }

        String userKey = USER_STATS_PREFIX + userId;
        String timestamp = String.valueOf(System.currentTimeMillis());

        try {
            // 更新用户维度统计（使用HINCRBY原子累加）
            redisTemplate.opsForHash().increment(userKey, FIELD_PROMPT_TOKENS, usage.getPromptTokens());
            redisTemplate.opsForHash().increment(userKey, FIELD_COMPLETION_TOKENS, usage.getCompletionTokens());
            redisTemplate.opsForHash().increment(userKey, FIELD_TOTAL_TOKENS, usage.getTotalTokens());
            redisTemplate.opsForHash().increment(userKey, FIELD_REQUEST_COUNT, 1);
            redisTemplate.opsForHash().put(userKey, FIELD_LAST_REQUEST_TIME, timestamp);
            if (usage.getModelName() != null) {
                redisTemplate.opsForHash().put(userKey, FIELD_MODEL_NAME, usage.getModelName());
            }

            // 更新全局维度统计
            redisTemplate.opsForHash().increment(GLOBAL_STATS_KEY, FIELD_PROMPT_TOKENS, usage.getPromptTokens());
            redisTemplate.opsForHash().increment(GLOBAL_STATS_KEY, FIELD_COMPLETION_TOKENS, usage.getCompletionTokens());
            redisTemplate.opsForHash().increment(GLOBAL_STATS_KEY, FIELD_TOTAL_TOKENS, usage.getTotalTokens());
            redisTemplate.opsForHash().increment(GLOBAL_STATS_KEY, FIELD_REQUEST_COUNT, 1);
            redisTemplate.opsForHash().put(GLOBAL_STATS_KEY, FIELD_LAST_REQUEST_TIME, timestamp);

            log.debug("Token统计已记录: userId={}, tokens={}, 累计全局={}",
                    userId, usage.getTotalTokens(),
                    redisTemplate.opsForHash().get(GLOBAL_STATS_KEY, FIELD_TOTAL_TOKENS));

        } catch (Exception e) {
            // 统计功能不影响主业务流程，仅记录日志
            log.warn("Token统计记录失败: userId={}, error={}", userId, e.getMessage());
        }
    }

    /**
     * 获取用户的累计Token统计
     *
     * @param userId 用户ID
     * @return 包含各项统计指标的Map
     */
    public Map<String, Object> getUserStats(String userId) {
        String userKey = USER_STATS_PREFIX + userId;
        return getStats(userKey, "user:" + userId);
    }

    /**
     * 获取系统全局的Token统计
     *
     * @return 包含各项统计指标的Map
     */
    public Map<String, Object> getGlobalStats() {
        return getStats(GLOBAL_STATS_KEY, "global");
    }

    /**
     * 通用统计读取方法 —— 从Redis Hash读取统计数据并转换为Map
     *
     * @param redisKey  Redis Hash Key
     * @param labelName 统计维度标签（用于返回结果标识）
     * @return 统计结果Map
     */
    private Map<String, Object> getStats(String redisKey, String labelName) {
        Map<String, Object> result = new HashMap<>();
        result.put("scope", labelName);

        try {
            Map<Object, Object> hashEntries = redisTemplate.opsForHash().entries(redisKey);

            if (hashEntries.isEmpty()) {
                // 无统计数据时返回零值
                result.put(FIELD_PROMPT_TOKENS, 0L);
                result.put(FIELD_COMPLETION_TOKENS, 0L);
                result.put(FIELD_TOTAL_TOKENS, 0L);
                result.put(FIELD_REQUEST_COUNT, 0L);
                return result;
            }

            // 转换数值类型
            result.put(FIELD_PROMPT_TOKENS, parseLong(hashEntries.get(FIELD_PROMPT_TOKENS)));
            result.put(FIELD_COMPLETION_TOKENS, parseLong(hashEntries.get(FIELD_COMPLETION_TOKENS)));
            result.put(FIELD_TOTAL_TOKENS, parseLong(hashEntries.get(FIELD_TOTAL_TOKENS)));
            result.put(FIELD_REQUEST_COUNT, parseLong(hashEntries.get(FIELD_REQUEST_COUNT)));
            result.put(FIELD_LAST_REQUEST_TIME, hashEntries.get(FIELD_LAST_REQUEST_TIME));
            result.put(FIELD_MODEL_NAME, hashEntries.get(FIELD_MODEL_NAME));

            // 计算平均每次请求的Token消耗
            long requestCount = parseLong(hashEntries.get(FIELD_REQUEST_COUNT));
            long totalTokens = parseLong(hashEntries.get(FIELD_TOTAL_TOKENS));
            if (requestCount > 0) {
                result.put("avgTokensPerRequest", totalTokens / requestCount);
            }

        } catch (Exception e) {
            log.warn("Token统计读取失败: key={}, error={}", redisKey, e.getMessage());
            result.put("error", "统计数据读取失败");
        }

        return result;
    }

    /**
     * 安全地将Object转换为long
     */
    private long parseLong(Object value) {
        if (value == null) return 0L;
        if (value instanceof Long l) return l;
        if (value instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(value.toString());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
