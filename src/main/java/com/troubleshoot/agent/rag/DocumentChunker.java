package com.troubleshoot.agent.rag;

import com.troubleshoot.agent.model.KnowledgeDocRequest.ContentType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 文档分块器 —— 根据内容类型选择不同分块策略
 *
 * <p>设计说明：
 * RAG检索质量高度依赖文档分块策略。一刀切的固定长度分块会破坏语义完整性，
 * 因此本组件根据内容类型（普通文本/代码片段/异常堆栈）分别实施针对性的分块策略：
 * <ul>
 *     <li>NORMAL_TEXT：按段落拆分，合并过小段落，超限后按最大长度+重叠窗口切割</li>
 *     <li>CODE_SNIPPET：按方法/类边界拆分（检测访问修饰符关键字和列0的右大括号），
 *         保持每个代码块的语义完整性</li>
 *     <li>STACK_TRACE：按"Caused by:"边界拆分，每个块包含一个完整的异常层级信息</li>
 * </ul>
 *
 * <p>分块参数通过 application.yml 中 {@code rag.chunking.*} 配置项注入，
 * 支持运行时通过环境变量覆盖。</p>
 *
 * @author troubleshoot-agent
 * @version 1.0
 */
@Component
public class DocumentChunker {

    private static final Logger log = LoggerFactory.getLogger(DocumentChunker.class);

    // ==================== 配置注入 ====================

    /** 普通文本分块：单个块最大字符数 */
    @Value("${rag.chunking.normal-max-size:500}")
    private int normalMaxSize;

    /** 普通文本分块：相邻块之间的重叠字符数 */
    @Value("${rag.chunking.normal-overlap:50}")
    private int normalOverlap;

    /** 代码片段分块：单个块最大行数 */
    @Value("${rag.chunking.code-max-lines:80}")
    private int codeMaxLines;

    /** 异常堆栈分块：单个块保留的最大帧数 */
    @Value("${rag.chunking.stack-max-frames:30}")
    private int stackMaxFrames;

    // ==================== 正则模式 ====================

    /**
     * 方法/类边界检测模式
     * 匹配行首的访问修饰符（public/private/protected）或 class/interface/enum 声明
     */
    private static final Pattern METHOD_BOUNDARY_PATTERN = Pattern.compile(
            "^(public|private|protected|class|interface|enum|abstract class|final class)\\s+"
    );

    /**
     * 列0的右大括号（表示类/方法的结束）
     */
    private static final Pattern CLOSING_BRACE_PATTERN = Pattern.compile("^\\}");

    // ==================== 内部数据结构 ====================

    /**
     * 文档分块 —— 单个文档切分后的片段
     *
     * <p>包含分块元信息（索引、总数、内容类型），便于检索后的上下文还原和排序。</p>
     */
    public static class DocumentChunk {

        /** 所属文档标题 */
        private final String title;

        /** 分块内容 */
        private final String content;

        /** 当前块索引（从0开始） */
        private final int chunkIndex;

        /** 总分块数 */
        private final int totalChunks;

        /** 内容类型 */
        private final ContentType contentType;

        public DocumentChunk(String title, String content, int chunkIndex,
                             int totalChunks, ContentType contentType) {
            this.title = title;
            this.content = content;
            this.chunkIndex = chunkIndex;
            this.totalChunks = totalChunks;
            this.contentType = contentType;
        }

        public String getTitle() {
            return title;
        }

        public String getContent() {
            return content;
        }

        public int getChunkIndex() {
            return chunkIndex;
        }

        public int getTotalChunks() {
            return totalChunks;
        }

        public ContentType getContentType() {
            return contentType;
        }

        @Override
        public String toString() {
            return "DocumentChunk{title='" + title + "', index=" + chunkIndex
                    + "/" + totalChunks + ", type=" + contentType
                    + ", length=" + content.length() + "}";
        }
    }

    // ==================== 公共API ====================

    /**
     * 根据内容类型对文档进行分块
     *
     * <p>分块策略路由：
     * <ul>
     *     <li>{@code NORMAL_TEXT} → {@link #chunkNormalText(String, String)}</li>
     *     <li>{@code CODE_SNIPPET} → {@link #chunkCodeSnippet(String, String)}</li>
     *     <li>{@code STACK_TRACE} → {@link #chunkStackTrace(String, String)}</li>
     * </ul>
     *
     * @param title   文档标题
     * @param content 文档原始内容
     * @param type    内容类型
     * @return 分块列表，至少包含一个元素
     */
    public List<DocumentChunk> chunk(String title, String content, ContentType type) {
        if (content == null || content.isBlank()) {
            log.warn("文档内容为空，返回空分块列表: title={}", title);
            return List.of();
        }

        List<String> rawChunks = switch (type) {
            case NORMAL_TEXT -> chunkNormalText(title, content);
            case CODE_SNIPPET -> chunkCodeSnippet(title, content);
            case STACK_TRACE -> chunkStackTrace(title, content);
        };

        // 包装为DocumentChunk对象
        int totalChunks = rawChunks.size();
        List<DocumentChunk> result = new ArrayList<>(totalChunks);
        for (int i = 0; i < totalChunks; i++) {
            result.add(new DocumentChunk(title, rawChunks.get(i), i, totalChunks, type));
        }

        log.debug("文档分块完成: title={}, type={}, chunks={}", title, type, totalChunks);
        return result;
    }

    // ==================== NORMAL_TEXT 分块策略 ====================

    /**
     * 普通文本分块：段落感知 + 重叠窗口
     *
     * <p>算法步骤：
     * <ol>
     *     <li>按空行（连续两个换行）拆分为段落</li>
     *     <li>逐段落累积，当累积长度超过 normalMaxSize 时输出一个块</li>
     *     <li>输出块时，将末尾 normalOverlap 个字符作为下一个块的开头（重叠窗口）</li>
     *     <li>过小的段落（< 50字符）优先合并到相邻块，避免碎片化</li>
     * </ol>
     *
     * @param title   文档标题
     * @param content 文本内容
     * @return 分块文本列表
     */
    private List<String> chunkNormalText(String title, String content) {
        List<String> chunks = new ArrayList<>();

        // 按段落拆分（以连续换行为分隔符）
        String[] paragraphs = content.split("\\n\\s*\\n");
        StringBuilder currentChunk = new StringBuilder();

        for (String paragraph : paragraphs) {
            String trimmedPara = paragraph.trim();
            if (trimmedPara.isEmpty()) {
                continue;
            }

            // 单个段落本身就超过最大长度，需要先切割
            if (trimmedPara.length() > normalMaxSize) {
                // 先把当前累积的内容输出
                if (currentChunk.length() > 0) {
                    chunks.add(currentChunk.toString().trim());
                    // 保留重叠窗口
                    currentChunk = extractOverlapTail(currentChunk.toString());
                }
                // 对超长段落按字符窗口切割
                List<String> subChunks = splitByWindowSize(trimmedPara, normalMaxSize, normalOverlap);
                for (int i = 0; i < subChunks.size(); i++) {
                    if (i < subChunks.size() - 1) {
                        chunks.add(subChunks.get(i));
                    } else {
                        // 最后一个子块作为下一轮的累积起点
                        currentChunk = new StringBuilder(subChunks.get(i));
                    }
                }
                continue;
            }

            // 累加后是否超限
            int projectedLength = currentChunk.length()
                    + (currentChunk.length() > 0 ? 2 : 0)  // 段落间空行
                    + trimmedPara.length();

            if (projectedLength > normalMaxSize && currentChunk.length() > 0) {
                // 当前块已满，输出
                chunks.add(currentChunk.toString().trim());
                // 保留重叠窗口作为下一块的开头
                currentChunk = extractOverlapTail(currentChunk.toString());
            }

            // 追加当前段落
            if (currentChunk.length() > 0) {
                currentChunk.append("\n\n");
            }
            currentChunk.append(trimmedPara);
        }

        // 输出最后剩余的内容
        if (currentChunk.length() > 0) {
            chunks.add(currentChunk.toString().trim());
        }

        // 兜底：如果分块为空（不应发生），返回原文
        if (chunks.isEmpty()) {
            chunks.add(content.trim());
        }

        return chunks;
    }

    /**
     * 按固定窗口大小+重叠切割超长文本
     *
     * @param text      待切割文本
     * @param maxSize   窗口大小
     * @param overlap   重叠字符数
     * @return 切割后的文本列表
     */
    private List<String> splitByWindowSize(String text, int maxSize, int overlap) {
        List<String> result = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + maxSize, text.length());
            result.add(text.substring(start, end));
            start = end - overlap;
            if (start >= text.length()) {
                break;
            }
        }
        return result;
    }

    /**
     * 提取重叠窗口：从当前块末尾截取 overlap 个字符作为下一块的开头
     *
     * @param chunkText 当前块文本
     * @return 包含重叠内容的StringBuilder
     */
    private StringBuilder extractOverlapTail(String chunkText) {
        if (normalOverlap <= 0 || chunkText.length() <= normalOverlap) {
            return new StringBuilder();
        }
        String tail = chunkText.substring(chunkText.length() - normalOverlap);
        return new StringBuilder(tail);
    }

    // ==================== CODE_SNIPPET 分块策略 ====================

    /**
     * 代码片段分块：方法/类边界感知
     *
     * <p>算法步骤：
     * <ol>
     *     <li>逐行扫描，检测方法/类声明边界（public/private/protected/class等关键字）</li>
     *     <li>检测列0的右大括号作为代码块结束标记</li>
     *     <li>在边界处切分，确保每个分块是一个语义完整的代码单元</li>
     *     <li>如果单个代码单元超过 codeMaxLines 行，则强制按行数切割</li>
     * </ol>
     *
     * @param title   文档标题
     * @param content 代码内容
     * @return 分块文本列表
     */
    private List<String> chunkCodeSnippet(String title, String content) {
        List<String> chunks = new ArrayList<>();
        String[] lines = content.split("\\n");

        StringBuilder currentBlock = new StringBuilder();
        int currentLineCount = 0;
        boolean inMethod = false;

        for (String line : lines) {
            // 检测方法/类声明边界
            boolean isBoundary = METHOD_BOUNDARY_PATTERN.matcher(line).find();
            // 检测列0的右大括号（代码块结束）
            boolean isClosingBrace = CLOSING_BRACE_PATTERN.matcher(line).find();

            // 如果检测到新的方法/类边界且当前块已经有内容，则切分
            if (isBoundary && currentLineCount > 0 && !inMethod) {
                // 输出当前块
                if (currentBlock.length() > 0) {
                    chunks.add(currentBlock.toString().stripTrailing());
                    currentBlock = new StringBuilder();
                    currentLineCount = 0;
                }
            }

            // 如果当前块行数已达上限，强制切分
            if (currentLineCount >= codeMaxLines && currentBlock.length() > 0) {
                chunks.add(currentBlock.toString().stripTrailing());
                currentBlock = new StringBuilder();
                currentLineCount = 0;
                inMethod = false;
            }

            // 追加当前行
            currentBlock.append(line).append("\n");
            currentLineCount++;

            // 跟踪方法体状态（简化：遇到右大括号认为方法结束）
            if (isBoundary) {
                inMethod = true;
            }
            if (isClosingBrace && inMethod) {
                inMethod = false;
            }
        }

        // 输出剩余内容
        if (currentBlock.length() > 0) {
            chunks.add(currentBlock.toString().stripTrailing());
        }

        if (chunks.isEmpty()) {
            chunks.add(content.trim());
        }

        return chunks;
    }

    // ==================== STACK_TRACE 分块策略 ====================

    /**
     * 异常堆栈分块：Caused by 边界感知
     *
     * <p>算法步骤：
     * <ol>
     *     <li>以 "Caused by:" 为分隔符，将异常堆栈拆分为多个层级段</li>
     *     <li>第一段包含顶层异常头及其调用栈帧</li>
     *     <li>后续每段包含一个 Caused by 及其调用栈帧</li>
     *     <li>如果单个段的帧数超过 stackMaxFrames，截断并附加省略提示</li>
     *     <li>保留 "... N more" 省略信息附加到对应段末尾</li>
     * </ol>
     *
     * @param title   文档标题
     * @param content 异常堆栈文本
     * @return 分块文本列表
     */
    private List<String> chunkStackTrace(String title, String content) {
        List<String> chunks = new ArrayList<>();
        String[] lines = content.split("\\n");

        // 收集所有段落（每个段落 = 一个异常层级）
        List<List<String>> sections = new ArrayList<>();
        List<String> currentSection = new ArrayList<>();

        for (String line : lines) {
            String trimmed = line.stripTrailing();
            if (trimmed.isEmpty()) {
                continue;
            }

            // 遇到 "Caused by:" 开始新的段落
            if (trimmed.startsWith("Caused by:")) {
                if (!currentSection.isEmpty()) {
                    sections.add(currentSection);
                }
                currentSection = new ArrayList<>();
            }

            // Suppressed 段落单独处理，追加到当前section但不作为新段落
            if (trimmed.stripLeading().startsWith("Suppressed:")) {
                continue; // 跳过Suppressed，不影响核心Caused by链
            }

            currentSection.add(trimmed);
        }

        // 最后一段
        if (!currentSection.isEmpty()) {
            sections.add(currentSection);
        }

        // 对每个段落进行帧数限制处理
        for (List<String> section : sections) {
            StringBuilder chunkBuilder = new StringBuilder();
            int frameCount = 0;
            boolean truncated = false;

            for (String line : section) {
                // 判断是否为栈帧行
                boolean isFrame = line.stripLeading().startsWith("at ");
                // 判断是否为省略号行
                boolean isEllipsis = line.stripLeading().startsWith("...");

                if (isFrame) {
                    frameCount++;
                    if (frameCount > stackMaxFrames) {
                        // 超过最大帧数，截断
                        if (!truncated) {
                            chunkBuilder.append("\t... [truncated, ")
                                    .append(section.size() - frameCount)
                                    .append(" more frames]\n");
                            truncated = true;
                        }
                        continue;
                    }
                }

                if (isEllipsis) {
                    // 保留省略号信息
                    chunkBuilder.append(line).append("\n");
                    continue;
                }

                chunkBuilder.append(line).append("\n");
            }

            if (chunkBuilder.length() > 0) {
                chunks.add(chunkBuilder.toString().stripTrailing());
            }
        }

        if (chunks.isEmpty()) {
            chunks.add(content.trim());
        }

        return chunks;
    }
}
