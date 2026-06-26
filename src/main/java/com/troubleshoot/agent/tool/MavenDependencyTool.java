package com.troubleshoot.agent.tool;

import dev.langchain4j.agent.tool.Tool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.Map;

/**
 * Maven依赖查询工具 —— 根据包名查询最新版本号和标准依赖坐标
 *
 * <p>设计说明：
 * 当用户在排障过程中需要确认某个依赖的最新版本或正确的Maven坐标时，
 * Agent可调用此工具实时查询Maven Central仓库，返回标准XML依赖片段。
 * </p>
 *
 * <p>三层容错策略：
 * <ol>
 *     <li>参数校验层：groupId/artifactId非空检查</li>
 *     <li>超时+重试层：5秒超时，失败后最多重试2次</li>
 *     <li>降级兜底层：API不可用时返回友好提示，引导用户手动查询</li>
 * </ol>
 * </p>
 */
@Component
public class MavenDependencyTool {

    private static final Logger log = LoggerFactory.getLogger(MavenDependencyTool.class);

    /** Maven Central Solr搜索API基础URL */
    private static final String MAVEN_SEARCH_URL =
            "https://search.maven.org/solrsearch/select?q=g:%s+AND+a:%s&rows=1&wt=json";

    /** 单次请求超时时间（毫秒） */
    private static final int TIMEOUT_MS = 5000;

    /** 最大重试次数 */
    private static final int MAX_RETRIES = 2;

    private final RestTemplate restTemplate;

    public MavenDependencyTool() {
        // 配置带超时的RestTemplate
        this.restTemplate = createRestTemplateWithTimeout();
    }

    /**
     * 根据Maven包名查询最新版本号和标准依赖坐标
     *
     * @param groupId    Maven groupId，如 org.apache.commons
     * @param artifactId Maven artifactId，如 commons-lang3
     * @return 格式化的Maven依赖XML片段，或友好的错误提示
     */
    @Tool("根据Maven包名查询最新版本号和标准依赖坐标")
    public String queryMavenDependency(String groupId, String artifactId) {
        // ===== 第一层：参数校验 =====
        if (isBlank(groupId) || isBlank(artifactId)) {
            log.warn("Maven查询参数无效: groupId={}, artifactId={}", groupId, artifactId);
            return "❌ 参数不完整：groupId和artifactId均不能为空，请提供完整的Maven坐标信息。";
        }

        // ===== 第二层：超时 + 重试 =====
        String url = String.format(MAVEN_SEARCH_URL, groupId.trim(), artifactId.trim());
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try {
                log.debug("查询Maven Central (第{}次): {}", attempt, url);
                ResponseEntity<Map> response = restTemplate.getForEntity(url, Map.class);

                if (response.getBody() != null) {
                    return parseMavenResponse(response.getBody(), groupId.trim(), artifactId.trim());
                }
            } catch (Exception e) {
                log.warn("Maven Central查询失败 (第{}次): {}", attempt, e.getMessage());
                if (attempt < MAX_RETRIES) {
                    // 短暂等待后重试
                    sleepQuietly(500);
                }
            }
        }

        // ===== 第三层：降级兜底 =====
        log.error("Maven Central查询最终失败，groupId={}, artifactId={}", groupId, artifactId);
        return String.format(
                "⚠️ Maven Central查询暂时不可用，请手动确认依赖信息：\n" +
                "1. 访问 https://mvnrepository.com/artifact/%s/%s 查看最新版本\n" +
                "2. 或访问 https://search.maven.org 搜索 '%s %s'\n" +
                "3. 确认版本号后，使用以下格式添加到pom.xml：\n" +
                "<dependency>\n" +
                "    <groupId>%s</groupId>\n" +
                "    <artifactId>%s</artifactId>\n" +
                "    <version>最新版本号</version>\n" +
                "</dependency>",
                groupId, artifactId, groupId, artifactId, groupId, artifactId
        );
    }

    /**
     * 解析Maven Central API的JSON响应，提取版本号并格式化输出
     */
    @SuppressWarnings("unchecked")
    private String parseMavenResponse(Map<String, Object> responseBody, String groupId, String artifactId) {
        try {
            Map<String, Object> response = (Map<String, Object>) responseBody.get("response");
            if (response == null) {
                return formatNotFoundMessage(groupId, artifactId);
            }

            int numFound = ((Number) response.get("numFound")).intValue();
            if (numFound == 0) {
                return formatNotFoundMessage(groupId, artifactId);
            }

            // 提取搜索结果中的第一条记录
            java.util.List<Map<String, Object>> docs =
                    (java.util.List<Map<String, Object>>) response.get("docs");
            if (docs == null || docs.isEmpty()) {
                return formatNotFoundMessage(groupId, artifactId);
            }

            Map<String, Object> doc = docs.get(0);
            String latestVersion = (String) doc.get("latestVersion");
            String packaging = (String) doc.getOrDefault("p", "jar");

            return String.format(
                    "✅ Maven依赖查询结果：\n\n" +
                    "坐标: %s:%s:%s\n" +
                    "最新版本: %s\n" +
                    "打包类型: %s\n\n" +
                    "pom.xml依赖配置：\n" +
                    "<dependency>\n" +
                    "    <groupId>%s</groupId>\n" +
                    "    <artifactId>%s</artifactId>\n" +
                    "    <version>%s</version>\n" +
                    "</dependency>",
                    groupId, artifactId, latestVersion,
                    latestVersion,
                    packaging,
                    groupId, artifactId, latestVersion
            );
        } catch (Exception e) {
            log.error("Maven响应解析异常: {}", e.getMessage(), e);
            return formatNotFoundMessage(groupId, artifactId);
        }
    }

    /**
     * 格式化"未找到"提示信息
     */
    private String formatNotFoundMessage(String groupId, String artifactId) {
        return String.format(
                "⚠️ 在Maven Central中未找到 %s:%s\n" +
                "请检查groupId和artifactId是否正确，或访问 https://mvnrepository.com 手动搜索。",
                groupId, artifactId
        );
    }

    /**
     * 创建带超时配置的RestTemplate
     */
    private RestTemplate createRestTemplateWithTimeout() {
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(TIMEOUT_MS));
        factory.setReadTimeout(Duration.ofMillis(TIMEOUT_MS));
        return new RestTemplate(factory);
    }

    /**
     * 判断字符串是否为空白（兼容null）
     */
    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * 安静地休眠指定毫秒数，忽略中断异常
     */
    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
