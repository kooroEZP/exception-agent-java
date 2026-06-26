package com.troubleshoot.agent.util;

import dev.langchain4j.data.message.ChatMessage;

import java.util.List;

/**
 * Token计数估算工具
 *
 * <p>设计说明：
 * LLM API按Token计费，但调用前无法精确知道Token数量（需依赖模型tokenizer）。
 * 本工具提供轻量级的Token估算，用于：
 * <ul>
 *   <li>会话管理：判断历史消息是否超出模型上下文窗口</li>
 *   <li>成本控制：预估单次请求的Token消耗</li>
 *   <li>自动压缩：当会话Token接近上限时触发历史摘要</li>
 * </ul>
 * </p>
 *
 * <p>估算策略：
 * 不同语言的字符-Token比例差异显著，因此区分中英文分别估算：
 * <ul>
 *   <li>英文：约4个字符 ≈ 1个Token（基于OpenAI tiktoken的统计均值）</li>
 *   <li>中文：约2个字符 ≈ 1个Token（中文字符信息密度更高，单字通常对应1~2个Token）</li>
 *   <li>混合文本：按字符类型动态分段统计</li>
 * </ul>
 * 注意：此估算存在10~20%的误差，对于精确计费请以API返回的usage字段为准。</p>
 */
public final class TokenCounter {

    private TokenCounter() {
        throw new UnsupportedOperationException("工具类不允许实例化");
    }

    /** 英文字符与Token的换算比例：约4字符/Token */
    private static final double ENGLISH_CHARS_PER_TOKEN = 4.0;

    /** 中文字符与Token的换算比例：约2字符/Token */
    private static final double CHINESE_CHARS_PER_TOKEN = 2.0;

    /**
     * 估算文本的Token数量
     *
     * <p>算法：逐字符判断语言类型，分别统计中英文字符数，
     * 然后按比例换算后求和。比简单的"总字符数/3"更准确。</p>
     *
     * @param text 待估算的文本，null或空串返回0
     * @return 估算的Token数量（向上取整）
     */
    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }

        int englishChars = 0;
        int chineseChars = 0;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isChinese(c)) {
                chineseChars++;
            } else if (!Character.isWhitespace(c)) {
                // 空白字符（空格、换行）不计入英文字符，
                // 因为tokenizer通常将连续空白合并处理
                englishChars++;
            }
        }

        // 分别按比例换算后求和，向上取整避免低估
        double tokens = (englishChars / ENGLISH_CHARS_PER_TOKEN) + (chineseChars / CHINESE_CHARS_PER_TOKEN);
        return (int) Math.ceil(tokens);
    }

    /**
     * 估算一组对话消息的总Token数量
     *
     * <p>遍历所有ChatMessage，将每条消息的文本内容累加估算。
     * 适用于判断多轮对话历史是否超出模型上下文窗口。</p>
     *
     * @param messages 对话消息列表
     * @return 所有消息的Token估算总和
     */
    public static int estimateTokens(List<ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return 0;
        }

        int totalTokens = 0;
        for (ChatMessage message : messages) {
            // ChatMessage.text() 返回消息的文本内容（不同消息类型实现不同）
            if (message.text() != null) {
                totalTokens += estimateTokens(message.text());
            }
        }

        // 每条消息有少量结构化开销（role标记、分隔符等），约+4 Token/条
        totalTokens += messages.size() * 4;

        return totalTokens;
    }

    /**
     * 判断字符是否为中文字符
     *
     * <p>覆盖CJK统一汉字基本区（\u4E00-\u9FFF），
     * 这是现代中文最常用的字符范围。
     * 扩展区（如CJK-A/B/C/D等）在实际日志和文档中极少出现，暂不纳入。</p>
     */
    private static boolean isChinese(char c) {
        return c >= '\u4E00' && c <= '\u9FFF';
    }
}
