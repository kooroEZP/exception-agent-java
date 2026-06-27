package com.troubleshoot.agent.service;

import com.troubleshoot.agent.model.AnalysisHistory;
import com.troubleshoot.agent.model.AnalysisResponse;
import com.troubleshoot.agent.repository.AnalysisHistoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 历史记录服务层
 *
 * <p>在分析流程结束后持久化分析结果，并提供分页查询、按服务筛选等接口。
 * sessionId 格式说明：
 * <ul>
 *     <li>手动分析：由调用方传入的 userId，无固定格式</li>
 *     <li>自动采集：{@code system:{serviceName}:{date}}，需从中提取 serviceName</li>
 * </ul>
 * </p>
 */
@Service
public class HistoryService {

    private static final Logger log = LoggerFactory.getLogger(HistoryService.class);

    private final AnalysisHistoryRepository repository;

    public HistoryService(AnalysisHistoryRepository repository) {
        this.repository = repository;
    }

    /**
     * 从分析响应中提取信息并保存历史记录
     *
     * @param sessionId  会话ID
     * @param sourceType 来源类型（MANUAL / AUTO_LOG / WEBHOOK）
     * @param stackTrace 原始异常堆栈
     * @param response   AI分析响应
     * @return 保存后的记录ID
     */
    public Long saveFromAnalysis(String sessionId, String sourceType,
                                  String stackTrace, AnalysisResponse response) {
        AnalysisHistory history = AnalysisHistory.builder()
                .sessionId(sessionId)
                .serviceName(extractServiceName(sessionId))
                .sourceType(sourceType != null ? sourceType : "MANUAL")
                .stackTrace(stackTrace)
                .exceptionType(response.getExceptionInfo() != null
                        ? response.getExceptionInfo().getExceptionType() : null)
                .diagnosis(response.getDiagnosis())
                .tokenPrompt(response.getTokenUsage() != null
                        ? response.getTokenUsage().getPromptTokens() : 0)
                .tokenCompletion(response.getTokenUsage() != null
                        ? response.getTokenUsage().getCompletionTokens() : 0)
                .tokenTotal(response.getTokenUsage() != null
                        ? response.getTokenUsage().getTotalTokens() : 0)
                .latencyMs(response.getLatencyMs())
                .rawResponse(response.getDiagnosis())
                .build();

        try {
            Long id = repository.save(history);
            log.info("分析历史记录保存成功: id={}, sessionId={}, service={}", id, sessionId, history.getServiceName());
            return id;
        } catch (Exception e) {
            log.error("分析历史记录保存失败: {}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * 按ID查询历史记录
     */
    public Optional<AnalysisHistory> getById(Long id) {
        return repository.findById(id);
    }

    /**
     * 按会话ID查询历史记录列表
     */
    public List<AnalysisHistory> getBySession(String sessionId) {
        return repository.findBySessionId(sessionId);
    }

    /**
     * 分页查询历史记录（含分页元信息）
     *
     * @param page 页码（从1开始）
     * @param size 每页条数
     * @return 包含 data/total/page/size 的Map
     */
    public Map<String, Object> listPaged(int page, int size) {
        List<AnalysisHistory> data = repository.listRecent(page, size);
        long total = repository.count();
        return buildPagedResult(data, total, page, size);
    }

    /**
     * 按服务名称分页查询历史记录
     */
    public Map<String, Object> listByService(String service, int page, int size) {
        List<AnalysisHistory> data = repository.listByService(service, page, size);
        long total = repository.countByService(service);
        return buildPagedResult(data, total, page, size);
    }

    /**
     * 获取所有服务名称列表（去重）
     */
    public List<String> getServices() {
        return repository.listServices();
    }

    /**
     * 从 sessionId 中提取服务名称
     *
     * <p>自动采集的 sessionId 格式为 {@code system:{serviceName}:{date}}，
     * 手动分析时直接使用 sessionId 作为标识，无法提取服务名则返回 null。</p>
     *
     * @param sessionId 会话ID
     * @return 服务名称，无法提取时返回 null
     */
    private String extractServiceName(String sessionId) {
        if (sessionId == null) {
            return null;
        }
        // 自动采集格式: system:{serviceName}:{date}
        if (sessionId.startsWith("system:")) {
            String[] parts = sessionId.split(":", 3);
            if (parts.length >= 2) {
                return parts[1];
            }
        }
        return null;
    }

    /**
     * 构建分页结果Map
     */
    private Map<String, Object> buildPagedResult(List<AnalysisHistory> data, long total, int page, int size) {
        Map<String, Object> result = new HashMap<>();
        result.put("data", data);
        result.put("total", total);
        result.put("page", page);
        result.put("size", size);
        return result;
    }
}
