package com.troubleshoot.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Caused By 链路节点 —— 表示异常链中一层 "Caused by" 信息
 *
 * <p>设计说明：Java异常的根因通常隐藏在Caused by链的最深层。
 * 将每层Caused by独立建模，便于Agent聚焦根因而非表层包装异常。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CausedByInfo {

    /** 异常类型全限定名，如 java.sql.SQLException */
    private String exceptionType;

    /** 异常消息文本 */
    private String message;

    /** 该层Caused by的第一个调用栈帧（通常是抛出点） */
    private StackFrame firstFrame;

    /**
     * 格式化为可读文本
     */
    public String toReadableString() {
        StringBuilder sb = new StringBuilder();
        sb.append("Caused by: ").append(exceptionType);
        if (message != null && !message.isBlank()) {
            sb.append(": ").append(message);
        }
        if (firstFrame != null) {
            sb.append("\n    at ").append(firstFrame.toReadableString());
        }
        return sb.toString();
    }
}
