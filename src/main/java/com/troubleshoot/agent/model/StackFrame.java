package com.troubleshoot.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 调用栈帧 —— 异常堆栈中单行方法调用信息的结构化表示
 *
 * <p>设计说明：将 "at com.example.Foo.bar(Foo.java:42)" 拆解为独立字段，
 * 便于后续精准检索（按类名、方法名、文件名分别匹配知识库）。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StackFrame {

    /** 完整类名，如 com.example.service.UserService */
    private String className;

    /** 方法名，如 getUserById */
    private String methodName;

    /** 源文件名，如 UserService.java */
    private String fileName;

    /** 行号，-1 表示 Native Method 或 Unknown Source */
    private int lineNumber;

    /**
     * 是否为应用内部代码（非JDK/第三方库）
     * <p>用于检索时加权：内部代码帧的匹配结果优先级更高</p>
     */
    private boolean applicationFrame;

    /**
     * 将帧信息还原为可读字符串
     */
    public String toReadableString() {
        String location = lineNumber > 0
                ? fileName + ":" + lineNumber
                : (fileName != null ? fileName : "Unknown Source");
        return className + "." + methodName + "(" + location + ")";
    }
}
