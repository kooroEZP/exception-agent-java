# Java异常智能排障Agent

## 项目概述

基于LangChain4j构建的Java服务端异常智能排障系统。系统接收Java异常堆栈文本，通过**三级结构化拆分**将异常栈解析为结构化信息，结合**混合RAG检索**（BM25关键词 + 向量语义）从知识库中召回相关文档，再由AI Agent综合所有上下文给出专业的诊断结论、排查步骤和修复方案。

**核心场景**：
- 线上Java服务抛出异常，快速定位根因
- 上传排查经验文档，构建团队知识库
- AI辅助生成排查命令和代码分析

---

## 架构设计

```
┌─────────────────────────────────────────────────────────────┐
│                      REST API 层                             │
│  AnalysisController  KnowledgeController  StatsController   │
└──────────┬──────────────────┬──────────────────┬────────────┘
           │                  │                  │
┌──────────▼──────────────────▼──────────────────▼────────────┐
│                      Service 编排层                          │
│  ExceptionAnalysisService  KnowledgeBaseService  TokenStats │
└──────────┬──────────────────┬──────────────────┬────────────┘
           │                  │                  │
┌──────────▼──────────┐ ┌────▼─────────┐ ┌──────▼──────────┐
│  TroubleshootingAgent│ │  Parser/RAG  │ │    Tool 工具     │
│  (LangChain4j AI     │ │              │ │                 │
│   Service接口)       │ │ StackParser  │ │ Maven查询       │
│                      │ │ HybridRetriev│ │ 日志匹配        │
│ ┌──────────────────┐ │ │ VectorStore  │ │ 代码分析        │
│ │ ChatLanguageModel│ │ │ BM25Scorer   │ │ Linux命令       │
│ │ ChatMemory       │ │ │ DocChunker   │ │                 │
│ │ Tools(4个)       │ │ └──────────────┘ └─────────────────┘
│ │ ContentRetriever │ │
│ └──────────────────┘ │
└──────────┬───────────┘
           │
┌──────────▼──────────────────────────────────────────────────┐
│                      Redis 数据层                            │
│  ┌──────────┐ ┌──────────┐ ┌──────────┐ ┌──────────────┐  │
│  │向量索引   │ │会话缓存   │ │Token统计 │ │文档元数据     │  │
│  │RediSearch│ │Redis List│ │Redis Hash│ │Redis Hash    │  │
│  └──────────┘ └──────────┘ └──────────┘ └──────────────┘  │
└─────────────────────────────────────────────────────────────┘
```

---

## 技术栈

| 组件 | 技术 | 用途 |
|------|------|------|
| 基础框架 | Spring Boot 3.2.5 | Web服务 + 依赖注入 |
| AI框架 | LangChain4j 0.32.0 | AI Service编排 + 工具调用 |
| LLM接口 | OpenAI协议兼容 | 支持豆包/DeepSeek/通义千问 |
| 向量检索 | Redis Stack (RediSearch) | 向量相似度搜索 |
| 关键词检索 | BM25 (自实现) | 关键词匹配打分 |
| 会话存储 | Redis (Lettuce) | 多轮对话上下文管理 |
| 限流 | Redis + AOP | 滑动窗口限流 |
| 构建 | Maven | 依赖管理 + 打包 |
| 容器化 | Docker + Docker Compose | 一键部署 |
| JDK | Eclipse Temurin 17 | 生产级JDK |

---

## 目录结构

```
src/main/java/com/troubleshoot/agent/
├── agent/
│   └── TroubleshootingAgent.java      # AI Agent接口定义（LangChain4j AI Service）
├── aspect/
│   └── RateLimitAspect.java           # 限流切面（@RateLimit注解实现）
├── config/
│   ├── AgentConfig.java               # Agent装配配置（Model+Memory+Tools+RAG）
│   ├── LangChain4jConfig.java         # LangChain4j模型配置
│   └── RedisKeyConstants.java         # Redis Key常量定义
├── controller/
│   ├── AnalysisController.java        # 异常分析API
│   ├── KnowledgeController.java       # 知识库管理API
│   └── StatsController.java           # Token统计API
├── exception/
│   ├── BusinessException.java         # 业务异常
│   └── GlobalExceptionHandler.java    # 全局异常处理
├── model/
│   ├── AnalysisRequest.java           # 分析请求DTO
│   ├── AnalysisResponse.java          # 分析响应DTO
│   ├── ApiResponse.java               # 统一API响应包装
│   ├── CausedByInfo.java              # Caused by链路节点
│   ├── ExceptionInfo.java             # 异常栈结构化信息（三级拆分输出）
│   ├── KnowledgeDocRequest.java       # 知识文档上传请求
│   ├── RetrievalResult.java           # RAG检索结果
│   ├── StackFrame.java                # 调用栈帧
│   └── TokenUsage.java                # Token消耗统计
├── parser/
│   └── ExceptionStackParser.java      # 异常栈三级拆分解析器
├── rag/
│   ├── BM25Scorer.java               # BM25关键词评分器
│   ├── DocumentChunker.java           # 文档分块器
│   ├── HybridRetriever.java           # 混合检索器（BM25+向量融合）
│   └── VectorStore.java              # Redis向量存储
├── service/
│   ├── ExceptionAnalysisService.java  # 异常分析编排服务
│   ├── KnowledgeBaseService.java      # 知识库管理服务
│   ├── SessionMemoryService.java      # 会话记忆服务（Redis持久化）
│   └── TokenStatsService.java         # Token统计服务
├── tool/
│   ├── CodeExplanationTool.java       # 代码解释工具（LLM驱动）
│   ├── LinuxCommandTool.java          # Linux命令生成工具（LLM驱动）
│   ├── LogMatchingTool.java           # 日志正则匹配工具
│   └── MavenDependencyTool.java       # Maven依赖查询工具
└── util/
    └── TokenCounter.java              # Token估算器
```

---

## 本地启动

### 前置条件

- JDK 17+
- Maven 3.8+
- Redis Stack Server 7.4.0+（包含RediSearch模块）
- AI模型API Key（兼容OpenAI协议）

### 步骤

```bash
# 1. 启动Redis Stack
docker run -d --name redis-stack \
  -p 6379:6379 -p 8001:8001 \
  redis/redis-stack-server:7.4.0-v0

# 2. 配置环境变量（或直接修改application.yml中的默认值）
export AI_BASE_URL=https://api.openai.com/v1
export AI_API_KEY=sk-your-api-key
export AI_MODEL_NAME=gpt-4o-mini

# 3. 编译打包
mvn clean package -DskipTests

# 4. 启动应用
java -jar target/exception-agent-java-1.0.0.jar

# 5. 验证启动
curl http://localhost:8080/api/v1/stats/global
```

---

## Docker部署

```bash
# 1. 创建环境变量文件
cat > .env << EOF
AI_BASE_URL=https://api.openai.com/v1
AI_API_KEY=sk-your-api-key
AI_MODEL_NAME=gpt-4o-mini
AI_TEMPERATURE=0.3
AI_MAX_TOKENS=4096
EMBEDDING_DIM=1536
EOF

# 2. 一键启动
docker-compose up -d

# 3. 查看日志
docker-compose logs -f app

# 4. 停止服务
docker-compose down
```

---

## API文档

### 1. 异常分析

**POST** `/api/v1/analysis/analyze`

请求：
```json
{
  "userId": "user-001",
  "stackTrace": "java.lang.NullPointerException: Cannot invoke method on null object\n\tat com.example.service.UserService.getUser(UserService.java:42)\n\tat com.example.controller.UserController.handle(UserController.java:18)\nCaused by: java.sql.SQLException: Connection pool exhausted\n\tat com.zaxxer.hikari.pool.HikariPool.getConnection(HikariPool.java:162)",
  "question": "为什么会出现连接池耗尽？如何调优？",
  "enableRag": true,
  "topK": 5
}
```

响应：
```json
{
  "code": 200,
  "message": "success",
  "data": {
    "diagnosis": "## 问题诊断\n根因是HikariCP连接池耗尽...",
    "exceptionInfo": {
      "exceptionType": "java.lang.NullPointerException",
      "message": "Cannot invoke method on null object",
      "topFrame": { "className": "com.example.service.UserService", "methodName": "getUser" },
      "causedByChain": [{ "exceptionType": "java.sql.SQLException", "message": "Connection pool exhausted" }]
    },
    "relevantDocs": [...],
    "tokenUsage": { "promptTokens": 1200, "completionTokens": 800, "totalTokens": 2000 },
    "sessionId": "user-001",
    "latencyMs": 3500
  },
  "timestamp": 1705248000000
}
```

### 2. 知识文档上传

**POST** `/api/v1/knowledge/upload`

请求：
```json
{
  "title": "HikariCP连接池耗尽排查指南",
  "content": "# 连接池耗尽排查\n\n## 现象\n应用响应变慢，日志出现Connection pool exhausted...",
  "contentType": "NORMAL_TEXT",
  "tags": ["数据库", "连接池", "HikariCP"]
}
```

### 3. 知识文档删除

**DELETE** `/api/v1/knowledge/{docId}`

### 4. 知识文档列表

**GET** `/api/v1/knowledge/list`

### 5. 用户Token统计

**GET** `/api/v1/stats/user/{userId}`

### 6. 全局Token统计

**GET** `/api/v1/stats/global`

响应：
```json
{
  "code": 200,
  "message": "success",
  "data": {
    "scope": "global",
    "promptTokens": 125000,
    "completionTokens": 83000,
    "totalTokens": 208000,
    "requestCount": 150,
    "avgTokensPerRequest": 1386,
    "lastRequestTime": "1705248000000"
  },
  "timestamp": 1705248000000
}
```

---

## 环境变量

| 变量名 | 默认值 | 说明 |
|--------|--------|------|
| `AI_BASE_URL` | `https://api.openai.com/v1` | AI模型API地址 |
| `AI_API_KEY` | `sk-placeholder` | API密钥 |
| `AI_MODEL_NAME` | `gpt-4o-mini` | 模型名称 |
| `AI_TEMPERATURE` | `0.3` | 生成温度（0-1） |
| `AI_MAX_TOKENS` | `4096` | 单次最大生成Token数 |
| `AI_LOG_REQUESTS` | `false` | 是否记录请求日志 |
| `AI_LOG_RESPONSES` | `false` | 是否记录响应日志 |
| `REDIS_HOST` | `localhost` | Redis地址 |
| `REDIS_PORT` | `6379` | Redis端口 |
| `REDIS_PASSWORD` | (空) | Redis密码 |
| `EMBEDDING_DIM` | `1536` | 向量维度 |
| `RAG_KEYWORD_WEIGHT` | `0.3` | BM25关键词权重 |
| `RAG_VECTOR_WEIGHT` | `0.7` | 向量检索权重 |
| `RAG_RERANKING` | `true` | 是否启用重排序 |
| `SESSION_MAX_MESSAGES` | `20` | 最大消息轮数 |
| `SESSION_MAX_TOKENS` | `8000` | 会话Token上限 |
| `SESSION_TTL` | `86400` | 会话过期时间（秒） |
| `RATE_LIMIT_RPM` | `30` | 每分钟请求上限 |
| `LOG_LEVEL` | `DEBUG` | 日志级别 |

---

## 设计亮点

### 1. 异常栈三级拆分

将原始异常堆栈文本拆解为三级结构，而非整段向量化：
- **Level 1 - 异常头**：异常类型 + 错误消息 + 顶层报错位置
- **Level 2 - 调用链**：完整的方法调用栈帧列表（区分应用帧/框架帧）
- **Level 3 - 根因链**：Caused by链路的有序列表（从浅到深，最后一个为根因）

**优势**：结构化信息比原始文本更精准地命中知识库中的相关文档，避免向量检索被无关框架栈帧干扰。

### 2. 混合检索融合

采用 BM25 + 向量检索的双路召回策略：
- **BM25关键词检索**：擅长精确匹配（如异常类名、方法名、错误码）
- **向量语义检索**：擅长语义理解（如"连接池满了"匹配"Connection pool exhausted"）
- **加权融合**：`score = 0.3 * keywordScore + 0.7 * vectorScore`（权重可配置）

**优势**：兼顾精确匹配和语义理解，召回率和准确率均优于单一检索方式。

### 3. 工具三层容错

每个Tool都遵循统一的三层容错模式：
- **第一层 - 参数校验**：入口参数合法性检查，快速失败
- **第二层 - 超时+重试**：外部调用设置超时（5s），失败后重试（最多2次）
- **第三层 - 降级兜底**：最终失败时返回友好的降级信息，引导用户手动操作

**优势**：任何工具调用失败不会中断Agent的对话流程，保证系统整体可用性。

### 4. 上下文窗口管理

基于Redis的会话记忆，实现智能的上下文窗口控制：
- **消息数限制**：保留最近N轮对话（默认20轮），自动淘汰最早消息
- **Token上限控制**：当历史消息的Token总量超过阈值时，自动截断最早的消息
- **TTL过期清理**：长期不活跃的会话自动过期（默认24小时）
- **Redis持久化**：支持多实例部署下的会话共享

**优势**：确保不超出LLM上下文窗口限制，同时保留最相关的对话上下文。
