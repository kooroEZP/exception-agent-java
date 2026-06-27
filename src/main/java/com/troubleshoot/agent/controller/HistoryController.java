package com.troubleshoot.agent.controller;

import com.troubleshoot.agent.model.AnalysisHistory;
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
     * @return { data: [...], total: N, page: P, size: S }
     */
    @GetMapping("/list")
    public Map<String, Object> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String service) {
        if (service != null && !service.isBlank()) {
            return historyService.listByService(service, page, size);
        }
        return historyService.listPaged(page, size);
    }

    /**
     * 按ID查询单条历史记录详情
     */
    @GetMapping("/{id}")
    public ResponseEntity<?> getById(@PathVariable Long id) {
        return historyService.getById(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    /**
     * 获取所有服务名称列表（去重）
     */
    @GetMapping("/services")
    public List<String> services() {
        return historyService.getServices();
    }

    /**
     * 按会话ID查询历史记录
     */
    @GetMapping("/session/{sessionId}")
    public List<AnalysisHistory> getBySession(@PathVariable String sessionId) {
        return historyService.getBySession(sessionId);
    }
}
