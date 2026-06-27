package com.troubleshoot.agent.tool;

import dev.langchain4j.agent.tool.Tool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.http.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.fasterxml.jackson.databind.*;

/**
 * GitLab源码查询工具 —— 根据异常堆栈中的类名和方法名，从GitLab源码仓库中查找对应的源代码
 *
 * <p>设计说明：
 * 当用户在排障过程中需要查看异常发生的具体代码逻辑时，Agent可调用此工具，
 * 根据Java全限定类名推断文件路径，然后从GitLab获取文件内容，并提取相关方法的上下文代码。
 * </p>
 *
 * <p>三层容错策略：
 * <ol>
 *     <li>参数校验层：类名非空检查、Token配置检查</li>
 *     <li>核心逻辑层：路径推断 + GitLab API调用 + Base64解码 + 方法上下文提取</li>
 *     <li>降级兜底层：404时提示可能来自第三方库，其他异常引导用户手动搜索</li>
 * </ol>
 * </p>
 */
@Component
public class GitLabSourceTool {

    private static final Logger log = LoggerFactory.getLogger(GitLabSourceTool.class);
    private final RestTemplate restTemplate = new RestTemplate();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${gitlab.url:http://localhost:8929}")
    private String gitlabUrl;

    @Value("${gitlab.token:}")
    private String gitlabToken;

    @Value("${gitlab.project-id:1}")
    private String projectId;

    /**
     * 根据异常堆栈中的类全限定名和方法名，从GitLab源码仓库中查找对应的Java源代码。
     *
     * 工具会根据Java全限定类名推断文件路径（如 com.example.service.UserService → src/main/java/com/example/service/UserService.java），
     * 然后从GitLab获取文件内容，并提取相关方法的上下文代码。
     *
     * @param className  类的全限定名（如 com.example.service.UserService）
     * @param methodName 方法名（如 processOrder）
     * @return 方法源代码及上下文，或友好的错误提示
     */
    @Tool("根据异常堆栈中的类全限定名和方法名，从GitLab源码仓库中查找对应的Java源代码。输入类的全限定名(如com.example.service.UserService)和方法名(如processOrder)，返回该方法的源代码及上下文。当需要分析异常发生的具体代码逻辑时使用此工具。")
    public String searchSourceCode(String className, String methodName) {
        // ===== 第一层：参数校验 =====
        if (className == null || className.isBlank()) {
            return "❌ 类名不能为空，请提供异常堆栈中的完整类名（如 com.example.service.UserService）";
        }
        if (gitlabToken == null || gitlabToken.isBlank()) {
            return "⚠️ GitLab 访问令牌未配置（GITLAB_TOKEN），无法查询源码。请联系管理员配置。";
        }

        // ===== 第二层：核心逻辑 =====
        try {
            // 1. 根据类名推断文件路径
            String filePath = classNameToPath(className);
            log.info("推断源码路径: {} -> {}", className, filePath);

            // 2. 从 GitLab 获取文件内容
            String encodedPath = URLEncoder.encode(filePath, StandardCharsets.UTF_8);
            String apiUrl = gitlabUrl + "/api/v4/projects/" + projectId + "/repository/files/" + encodedPath;

            HttpHeaders headers = new HttpHeaders();
            headers.set("PRIVATE-TOKEN", gitlabToken);
            HttpEntity<String> entity = new HttpEntity<>(headers);

            ResponseEntity<String> response = restTemplate.exchange(
                    apiUrl + "?ref=main",
                    HttpMethod.GET,
                    entity,
                    String.class
            );

            if (response.getStatusCode() != HttpStatus.OK || response.getBody() == null) {
                // 尝试 master 分支
                response = restTemplate.exchange(
                        apiUrl + "?ref=master",
                        HttpMethod.GET,
                        entity,
                        String.class
                );
            }

            if (response.getStatusCode() != HttpStatus.OK || response.getBody() == null) {
                return "⚠️ 未能在 GitLab 中找到文件: " + filePath + "。可能该代码不在版本库中，或分支名称不同。";
            }

            // 3. 解析响应，提取文件内容（GitLab API 返回 Base64 编码的内容）
            JsonNode jsonNode = objectMapper.readTree(response.getBody());
            String base64Content = jsonNode.get("content").asText();
            String fileContent = new String(Base64.getMimeDecoder().decode(base64Content), StandardCharsets.UTF_8);

            // 4. 如果提供了方法名，提取方法上下文
            if (methodName != null && !methodName.isBlank()) {
                String methodContext = extractMethodContext(fileContent, methodName.trim());
                if (methodContext != null) {
                    return "📁 文件: " + filePath + "\n📌 方法: " + methodName + "\n\n```java\n" + methodContext + "\n```";
                }
            }

            // 5. 返回完整文件（截取前 200 行避免过长）
            String[] lines = fileContent.split("\n");
            StringBuilder sb = new StringBuilder();
            sb.append("📁 文件: ").append(filePath).append(" (").append(lines.length).append(" 行)\n\n```java\n");
            int maxLines = Math.min(lines.length, 200);
            for (int i = 0; i < maxLines; i++) {
                sb.append(lines[i]).append("\n");
            }
            if (lines.length > 200) {
                sb.append("// ... 省略 ").append(lines.length - 200).append(" 行 ...\n");
            }
            sb.append("```");
            return sb.toString();

        // ===== 第三层：降级兜底 =====
        } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) {
            return "⚠️ 未在 GitLab 中找到源文件: " + classNameToPath(className) + "。该异常可能来自第三方库而非项目自身代码。";
        } catch (Exception e) {
            log.error("GitLab 源码查询失败: {}", e.getMessage(), e);
            return "⚠️ GitLab 源码查询失败: " + e.getMessage() + "。请手动在 GitLab 中搜索类 " + className;
        }
    }

    /**
     * 将 Java 全限定类名转换为源码文件路径
     * com.example.service.UserService -> src/main/java/com/example/service/UserService.java
     */
    private String classNameToPath(String className) {
        // 去除内部类标记（如 UserService$1 -> UserService）
        String cleanName = className.contains("$") ? className.substring(0, className.indexOf("$")) : className;
        return "src/main/java/" + cleanName.replace(".", "/") + ".java";
    }

    /**
     * 从文件内容中提取指定方法及其上下文（前后各 5 行）
     */
    private String extractMethodContext(String fileContent, String methodName) {
        String[] lines = fileContent.split("\n");
        int targetLine = -1;

        // 搜索方法定义行
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            // 匹配方法签名：包含方法名 + 左括号
            if (trimmed.contains(methodName + "(") && !trimmed.startsWith("//") && !trimmed.startsWith("*")) {
                targetLine = i;
                break;
            }
        }

        if (targetLine == -1) {
            return null; // 方法未找到
        }

        // 提取方法上下文（前 5 行 + 方法体 + 后 5 行），最多 60 行
        int start = Math.max(0, targetLine - 5);
        int end = Math.min(lines.length, targetLine + 55);

        StringBuilder sb = new StringBuilder();
        for (int i = start; i < end; i++) {
            String lineNum = String.format("%4d | ", i + 1);
            String marker = (i == targetLine) ? ">>>" : "   ";
            sb.append(marker).append(lineNum).append(lines[i]).append("\n");
        }
        return sb.toString();
    }
}
