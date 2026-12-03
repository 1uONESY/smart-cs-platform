# Smart CS Platform · 智能客服平台

一个从零手写的智能客服系统后端：**WebSocket 实时双向会话 + 大模型 SSE 流式回复 + RAG 私有知识库 + Redis 多轮对话状态机 + 转人工工单**，纯 Spring Boot 实现，无第三方脚手架。

> 定位：简历项目。重点不是"能跑通"，而是把实时消息、流式输出、检索增强、状态机、人工接管这几条链路的**工程细节**做对，并且讲得清楚为什么这么做。

---

## 一、架构

```mermaid
flowchart LR
    subgraph 前端
        U[用户聊天页<br/>index.html]
        A[坐席工作台<br/>agent.html]
    end

    subgraph 接入层
        WSH[ChatWebSocketHandler<br/>会话池 / 心跳 / 双角色]
        HSI[AuthHandshakeInterceptor<br/>握手期校验 JWT]
    end

    subgraph 业务编排
        LCS[LlmChatService<br/>总编排入口]
        IS[IntentService<br/>意图识别 + 槽位状态机]
        CM[ConversationManager<br/>Redis 上下文]
        RS[RagService<br/>检索 + Prompt 组装]
        TS[TicketService<br/>工单]
    end

    subgraph 基础设施
        VEC[VectorStore<br/>内存向量库]
        EMB[HashEmbeddingModel<br/>512 维特征哈希]
        DS[(DeepSeek<br/>/chat/completions)]
        RD[(Redis)]
        DB[(MySQL)]
    end

    U -->|ws://.../ws/chat?token=| HSI --> WSH
    A -->|ws 同样入口，role=AGENT| HSI
    WSH --> LCS
    LCS --> IS
    LCS --> CM --> RD
    LCS --> RS --> VEC
    VEC --> EMB
    LCS -->|WebClient + bodyToFlux| DS
    LCS -->|转人工事件| TS --> DB
    WSH -->|坐席队列 / 消息转发| A
```

**分层原则**：Handler 只负责"连接与编解码"，所有对话编排逻辑放在 `LlmChatService`，Handler 里不出现一行 prompt 或 RAG 代码。

---

## 二、技术栈

| 层 | 选型 | 说明 |
|---|---|---|
| 框架 | Spring Boot 4.0.10 / Java 21 | 开启虚拟线程，阻塞式 JDBC 不占平台线程 |
| 实时通信 | spring-boot-starter-websocket | 原生 `WebSocketHandler`，不用 STOMP |
| 大模型 | DeepSeek（OpenAI 兼容） | `WebClient` + `bodyToFlux` 消费 SSE |
| 检索 | 自实现向量库 | 512 维特征哈希 + 余弦相似度，零外部依赖 |
| 会话 | Redis | 历史滑窗、槽位状态、幂等状态 |
| 数据 | MySQL + JdbcTemplate | 用户、会话、消息、工单 |
| 鉴权 | 自写 HS256 JWT | 不引 jjwt，理解签名过程 |
| 安全 | DFA 前缀树敏感词 | 用户输入 + 模型输出双过滤 |

刻意**不引**的东西：LangChain4j（会屏蔽掉 RAG 的每一个细节）、jjwt、Jackson（改用自写 `JsonUtil`，控制序列化边界）。

---

## 三、快速开始

### 1. 准备

- JDK 21、Maven 3.9+
- MySQL 8（3306）、Redis（6379）

### 2. 初始化数据库

```bash
mysql -uroot -p < sql/init.sql
```

### 3. 配置

`src/main/resources/application.properties`：

```properties
spring.datasource.url=jdbc:mysql://localhost:3306/smart_cs?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai
spring.datasource.username=boot
spring.datasource.password=123456
spring.data.redis.database=1

# Key 通过环境变量注入，不写进代码库（见下方启动方式）
llm.base-url=https://api.deepseek.com
llm.api-key=${DEEPSEEK_API_KEY:}
llm.model=deepseek-chat
```

> 没配 Key 时 `llm.api-key` 为空，自动降级为内置 Mock 流式回复，方便无 Key 演示打字机效果。

### 4. 启动

```bash
# Windows PowerShell
$env:DEEPSEEK_API_KEY="sk-你的key"
mvn -DskipTests package
java -jar target/smart-cs-platform-0.0.1-SNAPSHOT.jar
```

```bash
# Linux / macOS
export DEEPSEEK_API_KEY="sk-你的key"
mvn -DskipTests package && java -jar target/smart-cs-platform-0.0.1-SNAPSHOT.jar
```

**为什么用环境变量而不是配置文件**：这个仓库是公开的，key 一旦 commit 进历史就永久留在 commit 里，删掉文件也没用（`git log -p` 还能翻出来），GitHub 的 secret scanning 也会推给 Key 提供商触发自动吊销。正确做法就是配置里只留占位符 `${DEEPSEEK_API_KEY:}`，密钥由运行环境注入。

- 用户端：http://localhost:8090/
- 坐席端：http://localhost:8090/agent.html

### 5. 演示账号

| 账号 | 密码 | 角色 | 用途 |
|---|---|---|---|
| user1 | 123456 | USER | 用户端聊天 |
| agent1 | 123456 | AGENT | 坐席工作台接单 |
| admin | 123456 | ADMIN | 坐席 + 管理 |

演示路径：用户端登录 → 问"我的退款到哪了" → 机器人反问订单号 → 输入 `1234567890123` → 连问几轮 → 点"转人工客服" → 另开窗口用 agent1 登录坐席台接单 → 结束会话 → 数据库 `ticket` 表自动生成工单、`chat_message` 表记录完整对话。

---

## 四、核心设计（面试重点）

### 1. WebSocket 长连接的三件事

**心跳保活**：Nginx / NAT 会静默回收空闲连接，且不保证触发 `onClose`，于是服务端以为还在、客户端以为还通。服务端每 25s 发 PING、75s 无活动强制关闭；客户端 18s 发心跳、45s 无消息判定断线。

**断线重连**：指数退避 + 随机抖动（1s → 2s → 4s … 上限 60s）。退避避免断线风暴时全体同时重连压垮服务端，抖动避免客户端在同一毫秒心跳对齐。必须有 `isManualClose` 标记，用户主动关闭后不得再重连。

**并发写**：`WebSocketSession` 不是线程安全的，多个虚拟线程同时 `sendMessage` 会抛 `IllegalStateException: TEXT_PARTIAL_WRITING`。所有写出统一走 `synchronized (session)` 串行化。

会话池用 `ConcurrentHashMap` 建双索引：`bySessionId`（业务会话）与 `byWsId`（连接），坐席推送时按连接找、用户消息按会话找。

### 2. 为什么流式必须用 WebClient 而不是 RestTemplate / Feign

`RestTemplate` 与 `Feign` 都是**阻塞式**：必须等响应体完整接收完毕才返回，天然拿不到中间状态。流式的本质是"收到一段就处理一段"，需要响应式流（`Flux`）或原生 InputStream 逐行读。

`WebClient` 配 `bodyToFlux(String.class)` 消费 `text/event-stream`，注意两点：

- **Spring 会自动剥掉 `data: ` 前缀**，拿到的是纯 JSON 字符串，不要再手动 strip 一次，否则解析恒失败；
- 必须调大 `maxInMemorySize`（本项目 4MB），否则长回复会触发 `DataBufferLimitException`；
- 前端断开时必须 `dispose()` 上游订阅，否则模型还在生成、token 还在烧。

### 3. RAG 五步链路

```
文档 → 切块 → 向量化 → 入库 → 检索 → 拼 Prompt
```

| 步骤 | 本项目做法 | 踩过的坑 |
|---|---|---|
| 切块 | 先按 `##` 语义分节，超长节再滑动窗口（200 字 / 重叠 40） | 纯定长切会把"退款到账时间"这类小标题和正文切断；重叠 20% 是为了避免答案正好跨在两块边界 |
| 向量化 | 字符 uni-gram + bi-gram 特征哈希到 512 维，L2 归一化 | 维度必须入库和查询一致；归一化后点积即余弦，省一次开方 |
| 存储 | `CopyOnWriteArrayList` + 最小堆 top-K | 数据量小，暴力扫描比引 Milvus 更快落地；读多写少用 COW |
| 检索 | 余弦相似度 top-4，分数阈值 0.15 以下丢弃 | 阈值调参是 RAG 质量的核心：0.12 会混进不相关块，0.3 会漏召回 |
| 生成 | 检索结果拼进 system prompt，明确要求"资料没有就说不知道" | 不加这句约束，模型必然用通用知识编造 |

阈值实测：「退货多久到账」0.418、「保修多久」0.335 命中；「你们老板是谁」「今天天气」0 块命中 → 正确判为资料不足。**RAG 的失败模式不是答错，而是该说不知道时硬答**。

### 4. 多轮对话：状态机 + 槽位填充

不是把历史一股脑塞给模型，而是先过一遍规则：

- `IntentService` 识别意图（退款进度 / 物流查询 / 退款政策 / 转人工 / 闲聊）；
- 订单号用正则 `\d{8,20}` 抽取，缺槽位就**直接反问，不调模型**（省一次调用，也避免模型幻觉出假订单号）；
- 进入 `AWAIT_ORDERNO` 阶段后，用户补一句纯数字，能接回原意图；
- 历史只保留最近 10 条（Redis List `trim`），控制 token 与延迟；
- 指代消解靠历史：用户问"那具体几天能到账"，靠上一轮"退款"的上下文才能检索到正确文档。

Redis key：`cs:hist:{sid}`（List，每条 JSON）、`cs:state:{sid}`（Hash：intent / stage / orderNo / fallbackCount），统一 TTL 30 分钟。

### 5. 转人工与工单

触发三策略：用户明确要求 / 负面情绪词命中 / **连续 2 轮 RAG 检索为空**（兜底失败）。

关键设计是**交接不丢上下文**：转人工时把最近 6 条历史压成摘要（截 500 字）、连同已收集的槽位一起写进工单，坐席接单第一眼就能看到用户说过什么，不必重复问。

坐席与用户共用同一个 WebSocket 端点，靠 JWT 里的 role 分流：USER 进机器人链路，AGENT/ADMIN 进坐席池并订阅队列。这个设计省掉一套独立的长连接通道，也保证了消息格式、鉴权、心跳逻辑完全复用。

工单状态机：`PENDING → PROCESSING → RESOLVED → CLOSED`，坐席 `accept` 时置 PROCESSING 并绑定 agent_id，`close` 时置 RESOLVED。

对话消息与会话状态也同步落库 `chat_message` / `chat_session` 表（`ChatMessageRepository`）：Redis 只是 30 分钟热窗口，坐席接单回放从 MySQL 读完整历史，不依赖 Redis 窗口。

### 6. 敏感词：DFA 前缀树

朴素做法是 N 个词逐个 `contains`，复杂度 O(N×L)。DFA 把所有词构建成一棵前缀树，一次扫描 O(L) 就能匹配任意长度的词，与词库规模无关。

本项目做**双向过滤**：用户输入命中就替换 + 系统提示；模型输出在 delta 回调里逐段过滤——因为大模型可能被诱导生成违规内容，只在入口把关是不够的。

---

## 五、接口

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/auth/login` | `{username,password}` → `{token,userId,nickname,role}` |
| GET | `/auth/me` | Bearer token 换取当前用户 |
| GET | `/rag/search?q=` | 调试：看检索命中块与分数 |
| GET | `/rag/stats` | 调试：知识库块数、维度 |
| WS | `/ws/chat?token=` | 用户/坐席统一入口 |

WebSocket 消息协议（JSON）：

```jsonc
// 客户端 → 服务端
{"type":"message","content":"我的退款到哪了"}
{"type":"accept","sessionId":"..."}          // 坐席接单
{"type":"message","sessionId":"...","content":"..."}  // 坐席回复
{"type":"close","sessionId":"..."}           // 坐席结束

// 服务端 → 客户端
{"type":"ready","sessionId":"..."}
{"type":"delta","content":"退"}              // 流式增量
{"type":"done"}
{"type":"system","content":"..."}
{"type":"queue","list":[...]}                // 坐席队列
{"type":"session_joined","history":[...]}    // 坐席接单后补历史
{"type":"agent","content":"..."}             // 坐席消息（用户侧绿气泡）
{"type":"closed"}
```

---

## 六、已知限制

- **Embedding 是哈希特征，不是语义模型**：中文同义改写召回弱（"退款"能中，"钱什么时候回来"未必）。生产应换 bge-large-zh 等模型，接口已抽象成 `EmbeddingModel`，替换只需一个实现类。
- **向量库在内存**：重启重建，不支持增量持久化。数据量上万条后应换 Milvus / pgvector。
- **单机会话池**：多实例部署时 `ConcurrentHashMap` 不共享，需引入 Redis Pub/Sub 或网关层粘性会话。
- **工单只做了状态流转**，没有分配策略、超时回收、坐席在线状态机。
- **订单查询用的是演示表 `demo_order`**，不是真实订单中心；生产应改为订单中心 RPC，查询入口 `OrderRepository` 已隔离。
- **无 Key 时走 Mock 流式**，用于演示打字机效果，不产生真实语义回复。

---

## 七、Roadmap

- [ ] Embedding 换 bge-m3，向量库换 pgvector
- [ ] 转人工队列改 Redis ZSet，按等待时长 + 坐席负载调度
- [ ] 敏感词库热更新（配置中心 / 审核平台回调）
- [ ] 会话质检：模型自动打分 + 工单分类统计
