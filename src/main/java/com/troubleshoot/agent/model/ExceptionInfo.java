package com.troubleshoot.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 异常栈结构化信息 —— 三级拆分算法的最终输出
 *
 * <p>设计说明：
 * 将一段Java异常堆栈文本拆解为三级结构：
 * <ul>
 *     <li>Level 1 - 异常头：异常类型 + 错误消息 + 顶层报错位置</li>
 *     <li>Level 2 - 调用链：完整的方法调用栈帧列表</li>
 *     <li>Level 3 - 根因链：Caused by链路的有序列表（从浅到深）</li>
 * </ul>
 * 禁止将异常栈整段向量化，必须先结构化为该对象再按字段分别处理。
 * </p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExceptionInfo {

    // ========== Level 1: 异常头 ==========

    /** 顶层异常类型，如 java.lang.NullPointerException */
    private String exceptionType;

    /** 顶层异常消息 */
    private String message;

    /** 顶层报错位置（第一个栈帧） */
    private StackFrame topFrame;

    // ========== Level 2: 调用链 ==========

    /** 完整的调用栈帧列表（从顶层到底层） */
    @Builder.Default
    private List<StackFrame> callStack = new ArrayList<>();

    // ========== Level 3: 根因链 ==========

    /** Caused by链路（有序，从浅到深，最后一个为根因） */
    @Builder.Default
    private List<CausedByInfo> causedByChain = new ArrayList<>();

    // ========== 辅助字段 ==========

    /** 原始异常堆栈文本（用于兜底展示） */
    private String rawText;

    /**
     * 获取根因（Caused by链的最深层）
     *
     * @return 根因信息，若无Caused by则返回顶层异常信息
     */
    public CausedByInfo getRootCause() {
        if (causedByChain != null && !causedByChain.isEmpty()) {
            return causedByChain.get(causedByChain.size() - 1);
        }
        // 没有Caused by链时，顶层异常本身就是根因
        return CausedByInfo.builder()
                .exceptionType(exceptionType)
                .message(message)
                .firstFrame(topFrame)
                .build();
    }

    /**
     * 获取所有应用内部栈帧（过滤掉JDK和第三方库帧）
     */
    public List<StackFrame> getApplicationFrames() {
        if (callStack == null) return List.of();
        return callStack.stream()
                .filter(StackFrame::isApplicationFrame)
                .collect(Collectors.toList());
    }

    /**
     * 生成用于RAG检索的结构化摘要文本
     * <p>不包含原始堆栈，只包含结构化后的关键信息</p>
     */
    public String toSearchableSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("异常类型: ").append(exceptionType).append("\n");
        sb.append("错误消息: ").append(message).append("\n");
        if (topFrame != null) {
            sb.append("报错位置: ").append(topFrame.toReadableString()).append("\n");
        }
        if (!getApplicationFrames().isEmpty()) {
            sb.append("应用调用链:\n");
            getApplicationFrames().forEach(f ->
                    sb.append("  → ").append(f.toReadableString()).append("\n"));
        }
        CausedByInfo rootCause = getRootCause();
        if (rootCause != null && !rootCause.getExceptionType().equals(exceptionType)) {
            sb.append("根因: ").append(rootCause.toReadableString()).append("\n");
        }
        return sb.toString();
    }
}
