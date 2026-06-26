package com.troubleshoot.agent.config;

/**
 * Redis Key常量定义
 *
 * <p>设计说明：
 * 集中管理所有Redis Key前缀，避免硬编码散落导致Key冲突或命名不一致。
 * 命名规范采用"模块:标识"格式，便于在Redis中按前缀扫描和管理。
 * </p>
 *
 * <p>各前缀职责划分：
 * <ul>
 *   <li>SESSION_PREFIX — 多轮对话会话存储，保存用户与Agent的交互历史</li>
 *   <li>RATE_LIMIT_PREFIX — 滑动窗口限流计数器，配合Lua脚本原子操作</li>
 *   <li>VECTOR_INDEX — RediSearch向量索引名称，用于知识文档的语义检索</li>
 *   <li>DOC_PREFIX — 知识文档元数据存储，存储文档的JSON结构化信息</li>
 *   <li>TOKEN_STATS_PREFIX — Token用量统计，用于成本监控和配额管理</li>
 * </ul>
 * </p>
 */
public final class RedisKeyConstants {

    private RedisKeyConstants() {
        // 工具类禁止实例化
        throw new UnsupportedOperationException("常量类不允许实例化");
    }

    /** 会话存储前缀 — 多轮对话历史 */
    public static final String SESSION_PREFIX = "session:";

    /** 限流计数器前缀 — 滑动窗口算法 */
    public static final String RATE_LIMIT_PREFIX = "rate_limit:";

    /** RediSearch向量索引名称 */
    public static final String VECTOR_INDEX = "knowledge_vectors";

    /** 知识文档元数据前缀 */
    public static final String DOC_PREFIX = "doc:";

    /** Token用量统计前缀 */
    public static final String TOKEN_STATS_PREFIX = "token_stats:";
}
