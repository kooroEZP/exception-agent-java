package com.troubleshoot.agent.controller;

import com.troubleshoot.agent.model.AnalysisHistory;
import com.troubleshoot.agent.model.ApiResponse;
import com.troubleshoot.agent.service.HistoryService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 历史记录 REST 接口
 *
 * <pre>
 * GET  /v1/history/list          分页查询（可选按服务筛选）
 * GET  /v1/history/{id}          按ID查询详情
 * GET  /v1/history/services      获取所有服务名称列表
 * GET  /v1/history/session/{id}  按会话ID查询历史
 * </pre>
 */
@RestController
@RequestMapping("/v1/history")
public class HistoryController {

    private final HistoryService historyService;

    public HistoryController(HistoryService historyService) {
        this.historyService = historyService;
    }

    /**
     * 分页查询历史记录，支持按服务名称筛选
     *
     * @param page    页码（默认1）
     * @param size    每页条数（默认20）
     * @param service 服务名称（可选）
     * @return ApiResponse 包装的 { data: [...], total: N, page: P, size: S }
     */
    @GetMapping("/list")
    public ResponseEntity<ApiResponse<Map<String, Object>>> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String service) {
        Map<String, Object> result;
        if (service != null && !service.isBlank()) {
            result = historyService.listByService(service, page, size);
        } else {
            result = historyService.listPaged(page, size);
        }
        return ResponseEntity.ok(ApiResponse.success(result));
    }

    /**
     * 按ID查询单条历史记录详情
     */
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<AnalysisHistory>> getById(@PathVariable Long id) {
        return historyService.getById(id)
                .map(item -> ResponseEntity.ok(ApiResponse.success(item)))
                .orElse(ResponseEntity.notFound().build());
    }

    /**
     * 获取所有服务名称列表（去重）
     */
    @GetMapping("/services")
    public ResponseEntity<ApiResponse<List<String>>> services() {
        return ResponseEntity.ok(ApiResponse.success(historyService.getServices()));
    }

    /**
     * 按会话ID查询历史记录
     */
    @GetMapping("/session/{sessionId}")
    public ResponseEntity<ApiResponse<List<AnalysisHistory>>> getBySession(@PathVariable String sessionId) {
        return ResponseEntity.ok(ApiResponse.success(historyService.getBySession(sessionId)));
    }
}
