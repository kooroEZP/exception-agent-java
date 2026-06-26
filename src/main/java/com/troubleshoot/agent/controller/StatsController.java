package com.troubleshoot.agent.controller;

import com.troubleshoot.agent.model.ApiResponse;
import com.troubleshoot.agent.service.TokenStatsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Token统计控制器 —— 提供用户级和全局的Token消耗统计API
 *
 * <p>设计说明：
 * 为运维和管理员提供Token消耗的监控入口，支持查看单用户统计和系统全局统计。
 * 统计数据来源于TokenStatsService，基于Redis HASH实时累加。
 * </p>
 *
 * <p>接口列表：
 * <ul>
 *     <li>GET /v1/stats/user/{userId} - 查询指定用户的累计Token统计</li>
 *     <li>GET /v1/stats/global       - 查询系统全局Token统计</li>
 * </ul>
 * </p>
 */
@RestController
@RequestMapping("/v1/stats")
public class StatsController {

    private static final Logger log = LoggerFactory.getLogger(StatsController.class);

    private final TokenStatsService tokenStatsService;

    public StatsController(TokenStatsService tokenStatsService) {
        this.tokenStatsService = tokenStatsService;
    }

    /**
     * 查询用户Token统计
     *
     * <p>响应示例：
     * <pre>
     * {
     *   "code": 200,
     *   "message": "success",
     *   "data": {
     *     "scope": "user:user-001",
     *     "promptTokens": 12500,
     *     "completionTokens": 8300,
     *     "totalTokens": 20800,
     *     "requestCount": 15,
     *     "avgTokensPerRequest": 1386,
     *     "lastRequestTime": "1705248000000"
     *   }
     * }
     * </pre>
     * </p>
     *
     * @param userId 用户ID
     * @return 用户维度的Token统计信息
     */
    @GetMapping("/user/{userId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getUserStats(@PathVariable String userId) {
        log.debug("查询用户Token统计: userId={}", userId);

        try {
            Map<String, Object> stats = tokenStatsService.getUserStats(userId);
            return ResponseEntity.ok(ApiResponse.success(stats));

        } catch (Exception e) {
            log.error("用户Token统计查询失败: userId={}, error={}", userId, e.getMessage(), e);
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error(500, "统计查询失败: " + e.getMessage()));
        }
    }

    /**
     * 查询全局Token统计
     *
     * <p>响应示例：
     * <pre>
     * {
     *   "code": 200,
     *   "message": "success",
     *   "data": {
     *     "scope": "global",
     *     "promptTokens": 125000,
     *     "completionTokens": 83000,
     *     "totalTokens": 208000,
     *     "requestCount": 150,
     *     "avgTokensPerRequest": 1386
     *   }
     * }
     * </pre>
     * </p>
     *
     * @return 全局维度的Token统计信息
     */
    @GetMapping("/global")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getGlobalStats() {
        log.debug("查询全局Token统计");

        try {
            Map<String, Object> stats = tokenStatsService.getGlobalStats();
            return ResponseEntity.ok(ApiResponse.success(stats));

        } catch (Exception e) {
            log.error("全局Token统计查询失败: {}", e.getMessage(), e);
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error(500, "统计查询失败: " + e.getMessage()));
        }
    }
}
