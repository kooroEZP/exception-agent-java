package com.troubleshoot.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.troubleshoot.agent.model.AnalysisRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@EnableScheduling
public class LogMonitorService {

    private static final Logger log = LoggerFactory.getLogger(LogMonitorService.class);
    private final RestTemplate restTemplate;
    private final ExceptionAnalysisService analysisService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${elasticsearch.url:http://localhost:9200}")
    private String esUrl;

    @Value("${monitor.enabled:true}")
    private boolean monitorEnabled;

    @Value("${monitor.scan-interval-ms:60000}")
    private long scanIntervalMs;

    // 记录上次扫描的时间戳，避免重复处理
    private Instant lastScanTime = Instant.now().minus(5, ChronoUnit.MINUTES);

    // 已处理过的日志文档ID集合（防止重复分析）
    private final Set<String> processedDocIds = Collections.synchronizedSet(new LinkedHashSet<>() {
        @Override
        public boolean add(String s) {
            // 保持集合大小在合理范围内
            if (size() > 1000) {
                Iterator<String> it = iterator();
                for (int i = 0; i < 200 && it.hasNext(); i++) {
                    it.next();
                    it.remove();
                }
            }
            return super.add(s);
        }
    });

    public LogMonitorService(
            @Qualifier("esRestTemplate") RestTemplate restTemplate,
            ExceptionAnalysisService analysisService) {
        this.restTemplate = restTemplate;
        this.analysisService = analysisService;
    }

    @Scheduled(fixedDelayString = "${monitor.scan-interval-ms:60000}")
    public void scanAndAnalyze() {
        if (!monitorEnabled) {
            return;
        }

        try {
            log.debug("开始扫描 Elasticsearch 错误日志...");

            // 1. 构建 ES 查询：查找 ERROR 级别 + 包含 stack_trace 的新文档
            String query = buildEsQuery(lastScanTime);

            // 2. 执行查询（设置正确的 Content-Type）
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            HttpEntity<String> entity = new HttpEntity<>(query, headers);
            String response = restTemplate.postForObject(
                    esUrl + "/app-logs-*/_search",
                    entity,
                    String.class
            );

            if (response == null) {
                log.warn("ES 查询返回空结果");
                return;
            }

            // 3. 解析结果
            JsonNode root = objectMapper.readTree(response);
            JsonNode hits = root.path("hits").path("hits");

            if (hits.isEmpty()) {
                log.debug("未发现新的错误日志");
                lastScanTime = Instant.now();
                return;
            }

            log.info("发现 {} 条新的错误日志", hits.size());

            // 4. 逐条分析
            for (JsonNode hit : hits) {
                String docId = hit.path("_id").asText();

                // 跳过已处理的文档
                if (processedDocIds.contains(docId)) {
                    continue;
                }

                JsonNode source = hit.path("_source");
                String stackTrace = source.path("stack_trace").asText("");
                String message = source.path("message").asText("");
                String serviceName = source.path("service").asText("unknown");

                if (stackTrace.isBlank()) {
                    // 没有堆栈信息，只记录消息
                    log.debug("日志无堆栈，跳过: {}", message);
                    processedDocIds.add(docId);
                    continue;
                }

                try {
                    // 构建系统会话ID：system:{serviceName}:{date}
                    String sessionId = "system:" + serviceName + ":" +
                            Instant.now().toString().substring(0, 10);

                    // 构建分析请求，适配 ExceptionAnalysisService.analyze(AnalysisRequest) 签名
                    AnalysisRequest request = AnalysisRequest.builder()
                            .userId(sessionId)
                            .stackTrace(stackTrace)
                            .question("自动采集的异常日志\n服务: " + serviceName + "\n日志消息: " + message)
                            .enableRag(true)
                            .topK(5)
                            .build();

                    // 调用分析服务
                    log.info("开始自动分析异常: service={}, message={}", serviceName, message);
                    analysisService.analyze(request);

                    processedDocIds.add(docId);
                    log.info("自动分析完成: docId={}", docId);

                } catch (Exception e) {
                    log.error("自动分析失败: docId={}, error={}", docId, e.getMessage());
                    processedDocIds.add(docId); // 避免反复重试同一个
                }
            }

            // 5. 更新扫描时间
            lastScanTime = Instant.now();

        } catch (Exception e) {
            log.error("日志监控扫描失败: {}", e.getMessage(), e);
        }
    }

    private String buildEsQuery(Instant since) {
        return """
            {
                "size": 50,
                "sort": [{"@timestamp": {"order": "asc"}}],
                "query": {
                    "bool": {
                        "must": [
                            {"term": {"level": "ERROR"}},
                            {"exists": {"field": "stack_trace"}},
                            {"range": {"@timestamp": {"gte": "%s"}}}
                        ]
                    }
                }
            }
            """.formatted(since.toString());
    }
}
