package com.troubleshoot.agent.tool;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.model.chat.ChatLanguageModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Linux排查命令生成工具 —— 根据排障场景生成对应的Linux运维命令
 *
 * <p>设计说明：
 * Java服务端问题排查离不开Linux系统层面的诊断。此工具根据用户描述的问题场景，
 * 调用LLM生成对应的Linux排查命令及说明，覆盖以下常见类别：
 * <ul>
 *     <li>日志查看类：grep / tail / awk / sed</li>
 *     <li>进程检查类：ps / top / jstack / jmap</li>
 *     <li>网络诊断类：netstat / curl / ss / tcpdump</li>
 *     <li>磁盘空间类：df / du / lsof</li>
 *     <li>系统诊断类：dmesg / sysctl / sar</li>
 * </ul>
 * </p>
 *
 * <p>三层容错策略：
 * <ol>
 *     <li>参数校验层：场景描述非空检查</li>
 *     <li>LLM调用层：捕获模型调用异常</li>
 *     <li>降级兜底层：LLM不可用时返回常用命令速查表</li>
 * </ol>
 * </p>
 */
@Component
public class LinuxCommandTool {

    private static final Logger log = LoggerFactory.getLogger(LinuxCommandTool.class);

    /** Linux命令生成系统提示词 */
    private static final String COMMAND_GEN_PROMPT = """
            你是一位资深Linux运维工程师和Java SRE专家。根据用户描述的问题排查场景，
            生成最相关的Linux排查命令及其详细说明。

            请按以下格式输出：

            ## 场景分析
            简要分析当前问题可能涉及的系统层面原因。

            ## 推荐命令
            按优先级排列，每条命令包含：
            - 命令本身（可直接复制执行）
            - 命令说明：这条命令做什么
            - 预期输出：正常情况下应该看到什么
            - 异常判断：什么输出表示有问题

            ## 命令类别参考
            根据场景选择合适的命令类别：
            - 日志查看：grep, tail, awk, sed, less, zgrep
            - 进程检查：ps, top, jstack, jmap, jstat, jcmd
            - 网络诊断：netstat, ss, curl, ping, tcpdump, strace
            - 磁盘IO：df, du, iostat, lsof, iotop
            - 系统诊断：dmesg, sysctl, sar, vmstat, free

            请用中文回答，确保命令可直接在生产环境安全执行（避免rm -rf等危险操作）。

            ---
            排查场景描述：
            %s
            """;

    /** 降级兜底：常用命令速查表 */
    private static final String FALLBACK_COMMANDS = """
            ⚠️ 命令生成暂时不可用，以下是常用排查命令速查表：

            ## 日志查看
            ```bash
            # 实时查看日志最后100行
            tail -100f /path/to/app.log

            # 搜索错误关键词（前后5行上下文）
            grep -n -B5 -A5 'ERROR\\|Exception' /path/to/app.log

            # 按时间段过滤日志
            awk '/2024-01-01 10:00/,/2024-01-01 11:00/' /path/to/app.log
            ```

            ## 进程检查
            ```bash
            # 查看Java进程
            ps -ef | grep java

            # 查看线程CPU占用（找到高CPU线程后配合jstack）
            top -Hp <pid>

            # 导出线程堆栈
            jstack <pid> > thread_dump.txt

            # JVM内存概览
            jmap -heap <pid>
            ```

            ## 网络诊断
            ```bash
            # 查看端口占用
            ss -tlnp | grep <port>

            # 测试远程服务连通性
            curl -v -o /dev/null -w '%{http_code} %{time_total}s' http://target:port/api

            # 查看TCP连接状态
            ss -s
            ```

            ## 磁盘空间
            ```bash
            # 磁盘使用概览
            df -h

            # 查找大文件（>100MB）
            find / -type f -size +100M -exec ls -lh {} \\;

            # 查看目录空间占用
            du -sh /path/to/dir/*  | sort -rh | head -20
            ```

            ## 系统诊断
            ```bash
            # 查看内核日志（OOM等）
            dmesg | tail -50

            # 查看系统负载
            uptime && free -h

            # 查看文件描述符限制
            ulimit -a
            ```
            """;

    private final ChatLanguageModel chatLanguageModel;

    public LinuxCommandTool(ChatLanguageModel chatLanguageModel) {
        this.chatLanguageModel = chatLanguageModel;
    }

    /**
     * 根据排查场景生成对应的Linux排查命令
     *
     * @param scenario 问题排查场景描述，如"线上服务CPU飙高"、"数据库连接池耗尽"
     * @return 格式化的Linux排查命令及说明
     */
    @Tool("根据排查场景生成对应的Linux排查命令")
    public String generateLinuxCommands(String scenario) {
        // ===== 第一层：参数校验 =====
        if (isBlank(scenario)) {
            return "❌ 排查场景描述为空，请描述你遇到的具体问题，例如：'线上Java服务CPU使用率突然飙高到90%'。";
        }

        if (scenario.length() > 2000) {
            scenario = scenario.substring(0, 2000);
        }

        // ===== 第二层：LLM调用 =====
        try {
            String prompt = String.format(COMMAND_GEN_PROMPT, scenario);
            log.debug("调用LLM生成Linux排查命令，场景: {}", scenario);

            String commands = chatLanguageModel.generate(prompt);

            if (isBlank(commands)) {
                log.warn("LLM返回空结果");
                return FALLBACK_COMMANDS;
            }

            return "🖥️ Linux排查命令推荐：\n\n" + commands;

        } catch (Exception e) {
            // ===== 第三层：降级兜底 =====
            log.error("Linux命令生成LLM调用失败: {}", e.getMessage(), e);
            return FALLBACK_COMMANDS;
        }
    }

    /**
     * 判断字符串是否为空白（兼容null）
     */
    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
