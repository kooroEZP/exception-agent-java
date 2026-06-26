package com.troubleshoot.agent.parser;

import com.troubleshoot.agent.model.CausedByInfo;
import com.troubleshoot.agent.model.ExceptionInfo;
import com.troubleshoot.agent.model.StackFrame;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/**
 * 异常堆栈状态机解析器 —— 三级拆分算法核心实现
 *
 * <p>设计说明：
 * 本类是整个系统最关键的组件，负责将一段原始Java异常堆栈文本拆解为结构化的
 * {@link ExceptionInfo} 对象，实现三级拆分：
 * <ul>
 *     <li>Level 1 - 异常头：异常类型 + 错误消息 + 顶层报错位置</li>
 *     <li>Level 2 - 调用链：完整的方法调用栈帧列表</li>
 *     <li>Level 3 - 根因链：Caused by链路的有序列表（从浅到深）</li>
 * </ul>
 *
 * <h3>状态机模型</h3>
 * 解析器内部维护一个有限状态自动机（FSM），状态流转如下：
 * <pre>
 *   IDLE ──匹配异常头──→ HEADER
 *   HEADER ──遇到栈帧──→ STACK_FRAMES
 *   STACK_FRAMES ──遇到Caused by──→ CAUSED_BY
 *   STACK_FRAMES ──遇到Suppressed──→ SUPPRESSED
 *   STACK_FRAMES ──遇到省略号──→ ELLIPSIS
 *   CAUSED_BY ──遇到栈帧──→ STACK_FRAMES（Caused by层的帧）
 *   CAUSED_BY ──遇到下一个Caused by──→ CAUSED_BY
 *   CAUSED_BY ──遇到Suppressed──→ SUPPRESSED
 *   ELLIPSIS ──遇到Caused by──→ CAUSED_BY
 *   ELLIPSIS ──遇到栈帧──→ STACK_FRAMES
 * </pre>
 *
 * <h3>应用帧判定</h3>
 * 以第三方库包名前缀黑名单为基准，不在黑名单中的帧标记为 applicationFrame=true，
 * 供后续检索时对内部代码帧进行加权提权。
 *
 * @author troubleshoot-agent
 * @version 1.0
 */
@Component
public class ExceptionStackParser {

    // ==================== 状态枚举 ====================

    /**
     * 解析器有限状态机状态定义
     */
    private enum State {
        /** 初始状态，等待匹配异常头 */
        IDLE,
        /** 已匹配异常头行，准备解析后续内容 */
        HEADER,
        /** 正在解析调用栈帧 */
        STACK_FRAMES,
        /** 正在解析 Caused by 段落 */
        CAUSED_BY,
        /** 正在解析 Suppressed 段落（直接跳过，不采集） */
        SUPPRESSED,
        /** 刚遇到 "... N more" 省略标记 */
        ELLIPSIS
    }

    // ==================== 正则模式定义 ====================

    /**
     * 异常头匹配模式（严格版）
     * 匹配格式：java.lang.NullPointerException: message
     * 分组1：异常类全限定名
     * 分组2：异常消息（可选）
     */
    private static final Pattern STRICT_HEADER_PATTERN = Pattern.compile(
            "^([a-zA-Z][\\w.$]*(?:Exception|Error|Throwable|Failure)(?:\\$[A-Za-z]+)*)(?::\\s*(.*))?$"
    );

    /**
     * 异常头匹配模式（宽松版，兜底）
     * 匹配格式：任意以Exception/Error/Throwable结尾的类名 + 消息
     */
    private static final Pattern LOOSE_HEADER_PATTERN = Pattern.compile(
            "^(.+Exception|.+Error|.+Throwable):?\\s*(.*)$"
    );

    /**
     * 调用栈帧匹配模式
     * 匹配格式：at com.example.Foo.bar(Foo.java:42)
     * 分组1：完整类名（com.example.Foo）
     * 分组2：方法名（bar）
     * 分组3：源文件名（Foo.java），可能为null
     * 分组4：行号（42），可能为null
     */
    private static final Pattern STACK_FRAME_PATTERN = Pattern.compile(
            "^\\s+at\\s+([\\w.$]+)\\.([\\w$]+)\\(([^:)]+)?(?::(\\d+))?\\)"
    );

    /**
     * Caused by 匹配模式
     * 匹配格式：Caused by: java.sql.SQLException: message
     * 分组1：异常类名
     * 分组2：异常消息（可选）
     */
    private static final Pattern CAUSED_BY_PATTERN = Pattern.compile(
            "^Caused by:\\s+([a-zA-Z][\\w.$]*)(?::\\s*(.*))?$"
    );

    /**
     * Suppressed 匹配模式
     * 匹配格式：Suppressed: java.lang.Exception: ...
     */
    private static final Pattern SUPPRESSED_PATTERN = Pattern.compile(
            "^\\s+Suppressed:\\s+.*"
    );

    /**
     * 省略号匹配模式
     * 匹配格式：... 23 more
     * 分组1：省略帧数
     */
    private static final Pattern ELLIPSIS_PATTERN = Pattern.compile(
            "^\\s+\\.\\.\\.\\s+(\\d+)\\s+more"
    );

    // ==================== 第三方库包名前缀黑名单 ====================

    /**
     * 非应用代码的包名前缀集合
     * 凡是以这些前缀开头的栈帧，applicationFrame标记为false
     */
    private static final Set<String> FRAMEWORK_PREFIXES = Set.of(
            "java.",
            "javax.",
            "sun.",
            "jdk.",
            "org.apache.",
            "org.springframework.",
            "com.google.",
            "io.netty.",
            "reactor.",
            "com.mysql.",
            "org.mybatis."
    );

    // ==================== 公共API ====================

    /**
     * 解析异常堆栈文本为结构化异常信息（三级拆分）
     *
     * <p>处理流程：
     * <ol>
     *     <li>逐行扫描，状态机驱动解析</li>
     *     <li>提取顶层异常类型、消息和第一个栈帧（Level 1）</li>
     *     <li>收集完整调用栈帧列表（Level 2）</li>
     *     <li>收集Caused by链路（Level 3）</li>
     *     <li>组装并返回 {@link ExceptionInfo} 对象</li>
     * </ol>
     *
     * @param stackTraceText 原始异常堆栈文本
     * @return 结构化异常信息，不会返回null
     */
    public ExceptionInfo parse(String stackTraceText) {
        if (stackTraceText == null || stackTraceText.isBlank()) {
            return ExceptionInfo.builder()
                    .exceptionType("Unknown")
                    .message("空异常堆栈")
                    .rawText(stackTraceText)
                    .build();
        }

        // 解析过程中的中间数据收集
        String exceptionType = null;
        String message = null;
        StackFrame topFrame = null;
        List<StackFrame> callStack = new ArrayList<>();
        List<CausedByInfo> causedByChain = new ArrayList<>();

        // Caused by层级的临时数据
        String currentCausedByType = null;
        String currentCausedByMessage = null;
        StackFrame currentCausedByFirstFrame = null;

        // 状态机当前状态
        State state = State.IDLE;

        // 逐行扫描
        String[] lines = stackTraceText.split("\\r?\\n");
        for (String line : lines) {
            // 去除尾部空白但保留前导空白（栈帧有缩进）
            String trimmed = line.stripTrailing();

            // 空行跳过
            if (trimmed.isEmpty()) {
                continue;
            }

            // ------ 尝试匹配各种模式 ------

            // 1. 尝试匹配 Caused by（优先于异常头，因为Caused by行也可能匹配异常头模式）
            Matcher causedByMatcher = CAUSED_BY_PATTERN.matcher(trimmed);
            if (causedByMatcher.matches()) {
                // 先保存之前的Caused by节点（如果有）
                if (state == State.CAUSED_BY && currentCausedByType != null) {
                    causedByChain.add(CausedByInfo.builder()
                            .exceptionType(currentCausedByType)
                            .message(currentCausedByMessage)
                            .firstFrame(currentCausedByFirstFrame)
                            .build());
                }
                // 开启新的Caused by段落
                currentCausedByType = causedByMatcher.group(1);
                currentCausedByMessage = causedByMatcher.group(2);
                currentCausedByFirstFrame = null;
                state = State.CAUSED_BY;
                continue;
            }

            // 2. 尝试匹配 Suppressed
            Matcher suppressedMatcher = SUPPRESSED_PATTERN.matcher(trimmed);
            if (suppressedMatcher.matches()) {
                // 先保存之前的Caused by节点（如果有）
                if (state == State.CAUSED_BY && currentCausedByType != null) {
                    causedByChain.add(CausedByInfo.builder()
                            .exceptionType(currentCausedByType)
                            .message(currentCausedByMessage)
                            .firstFrame(currentCausedByFirstFrame)
                            .build());
                    currentCausedByType = null;
                    currentCausedByMessage = null;
                    currentCausedByFirstFrame = null;
                }
                state = State.SUPPRESSED;
                continue;
            }

            // 3. 尝试匹配省略号 "... N more"
            Matcher ellipsisMatcher = ELLIPSIS_PATTERN.matcher(trimmed);
            if (ellipsisMatcher.matches()) {
                // 省略号不改变当前解析上下文，仅记录状态
                state = State.ELLIPSIS;
                continue;
            }

            // 4. 尝试匹配调用栈帧
            Matcher frameMatcher = STACK_FRAME_PATTERN.matcher(trimmed);
            if (frameMatcher.matches()) {
                StackFrame frame = buildStackFrame(frameMatcher);

                if (state == State.HEADER || state == State.STACK_FRAMES || state == State.ELLIPSIS) {
                    // 顶层异常的调用栈
                    callStack.add(frame);
                    if (topFrame == null) {
                        topFrame = frame;
                    }
                    state = State.STACK_FRAMES;
                } else if (state == State.CAUSED_BY) {
                    // Caused by层的调用栈：只取第一个帧
                    if (currentCausedByFirstFrame == null) {
                        currentCausedByFirstFrame = frame;
                    }
                    // Caused by层后续帧也继续处于STACK_FRAMES状态
                    // 但我们需要标记回到CAUSED_BY以便下一个Caused by能正确处理
                    // 这里保持state=CAUSED_BY，让后续帧继续被识别为Caused by层的帧
                }
                continue;
            }

            // 5. 尝试匹配异常头（严格模式优先，宽松模式兜底）
            Matcher strictHeaderMatcher = STRICT_HEADER_PATTERN.matcher(trimmed);
            if (strictHeaderMatcher.matches()) {
                if (state == State.IDLE) {
                    // 首次匹配顶层异常
                    exceptionType = strictHeaderMatcher.group(1);
                    message = strictHeaderMatcher.group(2);
                    state = State.HEADER;
                }
                // 非IDLE状态下的异常头行忽略（可能是日志前缀混入）
                continue;
            }

            Matcher looseHeaderMatcher = LOOSE_HEADER_PATTERN.matcher(trimmed);
            if (looseHeaderMatcher.matches() && state == State.IDLE) {
                exceptionType = looseHeaderMatcher.group(1).trim();
                message = looseHeaderMatcher.group(2);
                if (message != null && message.isBlank()) {
                    message = null;
                }
                state = State.HEADER;
                continue;
            }

            // 6. 不匹配任何模式 —— 可能是多行异常消息的续行或无关日志行
            //    如果还在HEADER状态且异常消息为空，将其追加为消息内容
            if (state == State.HEADER && message == null) {
                message = trimmed;
            }
            // SUPPRESSED状态下所有行直接跳过
        }

        // 循环结束后，保存最后一个Caused by节点
        if (currentCausedByType != null) {
            causedByChain.add(CausedByInfo.builder()
                    .exceptionType(currentCausedByType)
                    .message(currentCausedByMessage)
                    .firstFrame(currentCausedByFirstFrame)
                    .build());
        }

        // 兜底：如果状态机没有匹配到任何异常头，尝试从原始文本第一行提取
        if (exceptionType == null) {
            String firstLine = lines[0].trim();
            int colonIdx = firstLine.indexOf(':');
            if (colonIdx > 0) {
                exceptionType = firstLine.substring(0, colonIdx).trim();
                message = firstLine.substring(colonIdx + 1).trim();
            } else {
                exceptionType = firstLine.length() > 80 ? firstLine.substring(0, 80) : firstLine;
            }
        }

        return ExceptionInfo.builder()
                .exceptionType(exceptionType)
                .message(message)
                .topFrame(topFrame)
                .callStack(callStack)
                .causedByChain(causedByChain)
                .rawText(stackTraceText)
                .build();
    }

    // ==================== 内部辅助方法 ====================

    /**
     * 从正则匹配结果构建栈帧对象
     *
     * @param matcher 已匹配的栈帧正则Matcher
     * @return 构建好的StackFrame对象
     */
    private StackFrame buildStackFrame(Matcher matcher) {
        String className = matcher.group(1);
        String methodName = matcher.group(2);
        String fileName = matcher.group(3);
        int lineNumber = -1;

        // 解析行号（可能不存在，如Native Method / Unknown Source场景）
        if (matcher.group(4) != null) {
            try {
                lineNumber = Integer.parseInt(matcher.group(4));
            } catch (NumberFormatException e) {
                lineNumber = -1;
            }
        }

        // 处理文件名中的特殊标记
        if (fileName != null) {
            if ("Native Method".equals(fileName) || "Unknown Source".equals(fileName)) {
                lineNumber = -1;
            }
        }

        boolean isAppFrame = isApplicationFrame(className);

        return StackFrame.builder()
                .className(className)
                .methodName(methodName)
                .fileName(fileName)
                .lineNumber(lineNumber)
                .applicationFrame(isAppFrame)
                .build();
    }

    /**
     * 判断给定类名是否属于应用内部代码
     *
     * <p>判定逻辑：类名不以第三方库前缀黑名单中的任何一个开头，
     * 则视为应用内部代码帧。这直接影响后续RAG检索时的加权策略。</p>
     *
     * @param className 完整类名
     * @return true表示是应用内部帧，false表示是第三方库/JDK帧
     */
    private boolean isApplicationFrame(String className) {
        if (className == null || className.isEmpty()) {
            return false;
        }
        for (String prefix : FRAMEWORK_PREFIXES) {
            if (className.startsWith(prefix)) {
                return false;
            }
        }
        return true;
    }
}
