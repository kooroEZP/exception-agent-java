package com.troubleshoot.agent.tool;

import dev.langchain4j.agent.tool.Tool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 日志匹配工具 —— 根据正则表达式从日志文本中过滤匹配相关日志片段
 *
 * <p>设计说明：
 * 在排障过程中，用户往往会提供大段日志文本，Agent可调用此工具通过正则表达式
 * 精准定位关键日志行，并附带上下文（前后各2行），帮助快速定位问题。
 * </p>
 *
 * <p>三层容错策略：
 * <ol>
 *     <li>参数校验层：日志内容和正则表达式非空检查</li>
 *     <li>正则编译+执行层：捕获PatternSyntaxException等异常</li>
 *     <li>降级兜底层：正则不可用时返回友好提示</li>
 * </ol>
 * </p>
 */
@Component
public class LogMatchingTool {

    private static final Logger log = LoggerFactory.getLogger(LogMatchingTool.class);

    /** 匹配行前后附加的上下文行数 */
    private static final int CONTEXT_LINES = 2;

    /** 单次匹配最大返回结果数（防止输出过多） */
    private static final int MAX_RESULTS = 50;

    /**
     * 根据正则表达式从日志文本中过滤匹配相关日志片段
     *
     * @param logContent   原始日志文本内容
     * @param regexPattern 正则表达式模式
     * @return 格式化的匹配结果，包含行号和上下文
     */
    @Tool("根据正则表达式从日志文本中过滤匹配相关日志片段")
    public String matchLogs(String logContent, String regexPattern) {
        // ===== 第一层：参数校验 =====
        if (isBlank(logContent)) {
            return "❌ 日志内容为空，请提供需要过滤的日志文本。";
        }
        if (isBlank(regexPattern)) {
            return "❌ 正则表达式为空，请提供有效的正则匹配模式。";
        }

        // ===== 第二层：正则编译与匹配执行 =====
        try {
            Pattern pattern = Pattern.compile(regexPattern, Pattern.MULTILINE);
            String[] lines = logContent.split("\n");
            List<MatchResult> matches = findAllMatches(pattern, lines);

            if (matches.isEmpty()) {
                return String.format(
                        "🔍 在日志中未找到匹配正则 '%s' 的内容。\n" +
                        "建议：\n" +
                        "1. 检查正则表达式是否正确\n" +
                        "2. 尝试使用更宽泛的匹配模式\n" +
                        "3. 确认日志内容是否包含目标关键词",
                        regexPattern
                );
            }

            return formatMatchResults(matches, lines, regexPattern);

        } catch (PatternSyntaxException e) {
            log.warn("正则表达式语法错误: pattern={}, error={}", regexPattern, e.getMessage());
            return String.format(
                    "❌ 正则表达式语法错误: %s\n" +
                    "错误位置: 第%d个字符附近\n" +
                    "请修正正则表达式后重试。常见错误：\n" +
                    "- 未转义的特殊字符（如 . * + ? 等）\n" +
                    "- 不匹配的括号或方括号\n" +
                    "- 无效的转义序列",
                    e.getDescription(), e.getIndex()
            );
        } catch (Exception e) {
            // ===== 第三层：降级兜底 =====
            log.error("日志匹配执行异常: {}", e.getMessage(), e);
            return String.format(
                    "⚠️ 日志匹配工具执行异常: %s\n" +
                    "请尝试以下替代方案：\n" +
                    "1. 使用 grep 命令手动过滤: grep -n '%s' your-log-file.log\n" +
                    "2. 使用 awk 进行更复杂的日志分析\n" +
                    "3. 缩小日志范围后重新尝试",
                    e.getMessage(), regexPattern
            );
        }
    }

    /**
     * 查找所有匹配行及其上下文范围
     *
     * @param pattern 编译后的正则模式
     * @param lines   日志行数组
     * @return 匹配结果列表
     */
    private List<MatchResult> findAllMatches(Pattern pattern, String[] lines) {
        List<MatchResult> matches = new ArrayList<>();
        int count = 0;

        for (int i = 0; i < lines.length && count < MAX_RESULTS; i++) {
            Matcher matcher = pattern.matcher(lines[i]);
            if (matcher.find()) {
                // 计算上下文范围（前后各CONTEXT_LINES行）
                int contextStart = Math.max(0, i - CONTEXT_LINES);
                int contextEnd = Math.min(lines.length - 1, i + CONTEXT_LINES);

                matches.add(MatchResult.builder()
                        .matchLineNumber(i + 1)  // 行号从1开始
                        .matchedText(lines[i])
                        .contextStart(contextStart)
                        .contextEnd(contextEnd)
                        .build());
                count++;
            }
        }

        return matches;
    }

    /**
     * 格式化匹配结果为可读输出
     */
    private String formatMatchResults(List<MatchResult> matches, String[] lines, String regexPattern) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("🔍 日志匹配结果 (正则: '%s')\n", regexPattern));
        sb.append(String.format("共找到 %d 处匹配：\n", matches.size()));
        sb.append("=".repeat(70)).append("\n");

        int lastContextEnd = -1; // 用于去重相邻匹配的上下文

        for (int idx = 0; idx < matches.size(); idx++) {
            MatchResult match = matches.get(idx);

            // 匹配之间的分隔（避免上下文重叠区域重复输出）
            if (idx > 0 && match.contextStart > lastContextEnd) {
                sb.append("-".repeat(70)).append("\n");
            }

            // 输出上下文和匹配行
            for (int lineIdx = match.contextStart; lineIdx <= match.contextEnd; lineIdx++) {
                int lineNum = lineIdx + 1;
                boolean isMatchLine = (lineIdx == match.matchLineNumber - 1);

                if (isMatchLine) {
                    // 匹配行高亮标记
                    sb.append(String.format(">>> %4d | %s\n", lineNum, lines[lineIdx]));
                } else {
                    sb.append(String.format("    %4d | %s\n", lineNum, lines[lineIdx]));
                }
            }

            lastContextEnd = match.contextEnd;
        }

        sb.append("=".repeat(70)).append("\n");

        if (matches.size() >= MAX_RESULTS) {
            sb.append(String.format("⚠️ 结果已截断（最多显示%d条），请缩小搜索范围。\n", MAX_RESULTS));
        }

        return sb.toString();
    }

    /**
     * 判断字符串是否为空白（兼容null）
     */
    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * 单条匹配结果内部模型
     */
    @lombok.Builder
    @lombok.Data
    private static class MatchResult {
        /** 匹配行号（从1开始） */
        private int matchLineNumber;
        /** 匹配到的文本 */
        private String matchedText;
        /** 上下文起始行索引（从0开始） */
        private int contextStart;
        /** 上下文结束行索引（从0开始） */
        private int contextEnd;
    }
}
