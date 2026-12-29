# HearYou — 多模态情绪陪伴与高危风控智能体平台

> 面向高校心理健康倾诉场景自研的 **Java + AI 全栈工程化智能体系统**。  
> 聚焦 **隐私合规与防越权、高并发低延迟异步编排、多模态高危防漏报融合、On-Call 三级危机告警状态机** 与 **严谨的模型评测闭环**。

[![Java](https://img.shields.io/badge/Java-17-orange.svg)](#环境要求与一键启动)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.5-brightgreen.svg)](#技术栈总览)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-1.0.0--M6-blue.svg)](#技术栈总览)
[![Tests](https://img.shields.io/badge/Unit%20Tests-13%2F13%20Passing-success.svg)](#真实测试与并发压测验收)
[![E2E](https://img.shields.io/badge/JWT%20E2E-7%2F7%20Passing-success.svg)](#真实测试与并发压测验收)

> **合规与边界声明**：本项目为面向高校心理辅导场景的**工程化自研与安全风控验证系统**，非临床医疗诊断工具，不替代专业心理咨询师或精神科医生；所有高危场景均强制熔断并下发经人工核验的 24 小时官方心理援助热线。

---

## 一、 核心业务痛点与系统全景架构

在高校心理倾诉真实落地场景中，传统大模型套壳方案存在 5 类典型生产级隐患：**纯文本高危漏报、隐私明文泄露与越权访问、串行调用导致首字延迟（TTFT）失控、缺少 Token 防刷限流、以及高危仅发邮件导致响应失效**。HearYou 围绕这 5 类真实落地痛点重构了完整后端与端侧架构：

```mermaid
flowchart TD
    U["用户端 (Web UI: 文本 / .mp3 语音 / 浏览器 MediaPipe JS 脱敏特征)"] --> JWT["HS256 JWT 验签 + Anti-IDOR 防水平越权"]
    JWT --> RL["Redis + Lua 滑动窗口多维限流 (User 20/min + IP 60/min)"]
    RL --> S1["Step 1: 安全护栏 L1 (JVM 本地硬规则 <1ms, 0网络IO, 支持词典热更新)"]
    S1 -- "命中零歧义高危词" --> CRISIS["确定性危机干预链路"]
    S1 -- "放行" --> S2["Step 2: Redis 精确 FAQ 缓存 (<2ms)"]
    S2 -- "命中" --> RET["直接返回"]
    S2 -- "未命中" --> S3["Step 3: CompletableFuture 并发 (隔离 IO 线程池 ioExecutor)"]
    S3 --> A["分支 A: 安全护栏 L2 (语义高危) + 意图路由 (Ollama Qwen2.5-7B)"]
    S3 --> B["分支 B: Query Embedding + Redis 语义缓存 (保留向量供 Step 4 复用)"]
    S3 --> C["分支 C: Redis 最近 10 轮滑动窗口历史记忆"]
    A & B & C --> FUSE["多模态动态归一化融合 + 高危一票否决 (安全 A 永远高于缓存 B)"]
    FUSE -- "RISK (HIGH)" --> CRISIS
    FUSE -- "非 RISK 且缓存 B 命中" --> RET
    FUSE -- "CHAT (闲聊)" --> SSE_CHAT["Step 4: 跳过 RAG 剪枝 -> Reactor Flux SSE 真流式输出"]
    FUSE -- "CONSULT (咨询)" --> RAG["Step 4: 复用 B 向量 -> Chroma+BM25 混合检索 + 相邻 Chunk 扩展 -> Flux SSE"]
    SSE_CHAT & RAG --> KAFKA["Kafka 异步归档 (AES-256-GCM 透明加密写入 MySQL chat_record)"]
    CRISIS --> MCP["MCP 4大工具: MySQL加密工单(Redisson幂等) + 飞书交互卡片 + Redis ZSet L1->L3 ACK升级 + 官方24h热线"]
```

---

## 二、 关键架构决策与工程权衡（Architecture Trade-offs）

### 1. 为什么安全护栏 L1 必须排在 Redis 精确缓存之前？
* **防热更新词典被脏缓存绕过（Security-First）**：若某新型高危词昨天尚未入词典而被写入 Redis 精确缓存（TTL 24h），今天热更新 L1 词典后，只有 L1 位于最入口才能保证 100% 立即拦截，不被历史脏缓存绕过。
* **零网络 IO 防护**：L1 在 JVM 本地内存完成匹配（`< 1ms`），恶意越狱或高危刷屏流量在应用层直接截断，不消耗 Redis 连接池。
* **精准放行口头禅**：L1 仅放置零歧义极端高危词（如明确自伤/轻生方式），刻意放行“高数难得要死”等校园高频口头禅交由 L2 语义模型结合语境甄别，兼顾高 Recall 与低误报。

### 2. 为什么 Step 3 并行、Step 4 剪枝？（低延迟 vs 算力成本权衡）
* **隔离业务 IO 线程池（`ioExecutor`）**：显式拒绝 `CompletableFuture` 默认的 `ForkJoinPool.commonPool()`，防止高并发外部模型/检索 IO 阻塞打满公共线程池拖垮整个 JVM，并为每个分支配置 `.orTimeout()` 与 `.exceptionally()` 优雅降级。
* **并行零浪费 + 向量一次计算多处复用**：Step 3 并发执行的 `L2 语义路由`、`Embedding + 语义缓存`、`10 轮历史记忆` 几乎无算力浪费；Step 4 根据路由结果执行**串行剪枝**——`CHAT` 闲聊直接跳过向量库省去检索开销，`CONSULT` 直接复用 Step 3B 已算好的 `queryVector` 执行 **0.6 向量 + 0.4 关键词混合检索**与**相邻 `chunk_{i-1}, chunk_i, chunk_{i+1}` 上下文扩展**。
* **安全优先级绝对压倒缓存**：汇合决策时强制先判定 `分支 A / 融合结果` 是否为 `RISK`，绝不允许语义缓存误命中跳过高危干预。

### 3. 多模态融合为什么需要“高危一票否决 + 缺失模态动态归一化”？
* **解决经典漏报 Bug**：若采用固定权重且缺失模态置 `0`，用户纯文字输入高危言论（无摄像头、无语音）时风险分会被严重稀释。
* **双层融合机制**：
  1. **高危一票否决（Short-Circuit Veto）**：任意单模态命中高危硬规则、语义 `RISK` 或文本风险分 $\ge 3.8$，直接熔断判定 `HIGH`；
  2. **文本主导 + 动态权重归一化**：基础权重为 `文本 0.60 / 语音 0.25 / 视觉 0.15`，缺失模态时按有效模态重新归一化，确保有效权重总和恒为 `1.0`：
     $$w'_i = \frac{w_i}{\sum_{j \in \text{available}} w_j}, \quad \text{Score} = \sum_{i \in \text{available}} w'_i \cdot s_i$$

### 4. 为什么视觉推理下沉至浏览器端（MediaPipe JS）而不是在 Java 后端跑？
* **极致隐私保护**：通过 `@mediapipe/tasks-vision`（WebAssembly）在浏览器本地执行推理，**人脸原图绝对不出用户设备**，后端仅接收脱敏后的数值特征，同时彻底解耦 Java 业务 JVM。
* **抗误报升级**：使用 52 维标准化 `FaceBlendshapes`（`browDown / mouthFrown / browInnerUp`）替代单帧几何硬打分，并叠加 **10 秒时序滑动窗口平滑**（至少持续 5 帧才输出有效分值），消除眨眼、低头看屏幕和近视皱眉导致的误报。

### 5. 为什么用 AES-256 加密落库 + On-Call 三级告警状态机替代明文 Excel 与邮件？
* **隐私合规**：心理对话与危机摘要属于最高敏感级隐私数据，通过 MySQL + 定点绑定的 `AesStringTypeHandler`（AES-256-GCM 随机 12 字节 IV）透明加密落库，配合 `audit_log` 审计留痕与 HS256 JWT 防水平越权（Anti-IDOR）。
* **分钟级救命时效**：封装 4 个标准 MCP 工具（排班查询、Redisson 幂等建单、飞书交互卡片强推送、官方 24h 热线），高危链路由 **Java 确定性状态机兜底触发**（不赌大模型 Function Calling 概率）；基于 **Redis ZSet 延迟队列**实现 `L1 主值班（0min）→ L2 备岗/值班群（5min 未 ACK）→ L3 主管兜底与 alert_dead_letter 死信表（10min 未 ACK）`，点击卡片回调 `/api/v1/tickets/{ticketNo}/ack` 立即终止升级；推送失败走 Kafka `10s → 30s → 5min` 阶梯重试。

---

## 三、 核心代码导航（5 秒定位核心工程实现）

| 核心模块 | 源码路径 | 核心职责 |
| :--- | :--- | :--- |
| **四步并发编排主链路** | `hearyou-backend/.../orchestrator/ChatOrchestratorService.java` | Step 1~4 编排、真实 `OllamaChatModel.stream()` `Flux` 流式、`EmbeddingModel` 接入与离线降级 |
| **隔离 IO 线程池** | `hearyou-backend/.../config/AsyncExecutorConfig.java` | 专用 `ioExecutor`（`CallerRunsPolicy` + 优雅停机） |
| **多模态动态融合** | `hearyou-backend/.../fusion/MultimodalFusionEngine.java` | 高危一票否决 + 动态权重归一化 + 视觉窗口平滑 |
| **L1 本地安全护栏** | `hearyou-backend/.../guardrail/L1HardRuleGuardrail.java` | `<1ms` JVM 硬规则 + 词典热更新 + 放行口头禅 |
| **JWT & 防水平越权** | `hearyou-backend/.../security/JwtTokenService.java`<br>`hearyou-backend/.../security/OwnershipGuard.java` | RFC 7519 HS256 签发/验签、`JwtAuthFilter`、RBAC 与 IDOR 拦截 |
| **AES-256-GCM 透明加密** | `hearyou-backend/.../security/AesEncryptor.java`<br>`hearyou-backend/.../persistence/AesStringTypeHandler.java` | 随机 IV 加密落库（定点绑定敏感列，不污染普通索引列） |
| **Redis 限流/记忆/缓存** | `hearyou-backend/src/main/resources/lua/sliding_window_rate_limit.lua`<br>`hearyou-backend/.../redis/SemanticCacheService.java` | 原子滑动窗口多维限流、10 轮记忆、精确与余弦语义缓存 |
| **混合 RAG 与 Chunk 扩展** | `hearyou-backend/.../rag/HybridRagService.java` | 复用查询向量执行 `0.6 向量 + 0.4 关键词` 检索与相邻 Chunk 扩展 |
| **MCP 4 工具与 ACK 状态机** | `hearyou-backend/.../mcp/CrisisInterventionMcpTools.java`<br>`hearyou-backend/.../alert/EscalationStateMachineService.java` | Redisson 幂等建单、飞书交互卡片、Redis ZSet `L1→L3` 超时升级 |
| **Kafka 异步归档与重试** | `hearyou-backend/.../kafka/AsyncArchiveAndAlertConsumer.java` | 异步加密写入 `chat_record`、告警阶梯重试与落 `alert_dead_letter` |
| **端侧 MediaPipe JS 前端** | `hearyou-web/src/vision/mediapipeBlendshapeTracker.js`<br>`hearyou-web/src/App.jsx` | 浏览器 WASM 表情提取 + 10s 滑动窗口 + SSE 对话 + `.mp3` 上传 + 热线弹窗 |
| **QLoRA 评测与压测脚本** | `eval/prepare_psychqa.py` / `eval/run_ablation.py`<br>`bench/run_local_benchmark.py` / `bench/locustfile.py` | 哈希防泄露清洗、少数类过采样、混淆矩阵消融评测、并发压测 |

---

## 四、 真实联调排坑复盘（Production Pitfalls & Fixes）

在真实 Docker 中间件与端到端联调过程中，定位并解决了 2 个典型生产级问题：

1. **Spring Security 6 + Reactor `Flux` SSE 流式响应中途断流（`IncompleteRead`）**
   * **根因**：Spring MVC 返回 `Flux<ServerSentEvent>` 时，Tomcat 会在冲刷异步流阶段触发 `DispatcherType.ASYNC` 二次派发；自定义 `JwtAuthFilter` 继承 `OncePerRequestFilter` 默认跳过异步派发，导致 `SecurityContext` 为空被 Spring Security 6 拦截截断。
   * **解法**：在 `SecurityConfig` 中显式放行 `DispatcherType.ASYNC` 与 `DispatcherType.ERROR`（首次 `REQUEST` 仍强制校验 JWT），保障流式输出稳定零截断。
2. **MyBatis-Plus `TypeHandler` 标注 `@Component` 导致全局 `String` 字段误加密**
   * **根因**：`AesStringTypeHandler` 继承 `BaseTypeHandler<String>` 并加了 `@Component` 后，MyBatis-Plus 自动将其注册为全局所有 `String` 列的默认处理器，导致普通唯一键 `task_id` 也被 AES-256 加密并触发 `VARCHAR(64)` 截断异常。
   * **解法**：移除 `AesStringTypeHandler` 的 `@Component`，改为由 `AesEncryptor` 静态绑定实例，确保加密**仅精确作用于**标注了 `@TableField(typeHandler = AesStringTypeHandler.class)` 的 `content_encrypted` 和 `summary_encrypted` 两列。

---

## 五、 真实测试与并发压测验收

> 测试环境：JDK 17 + Spring Boot 3.3.5 + Docker（MySQL 8.0 / Redis Stack 7.2 / Kafka 3.8 / Chroma 0.5），实测脚本见 `bench/run_local_benchmark.py`。

### 1. 自动化单测与构建
* **后端单元测试**：`mvn test` **13/13 全绿**（覆盖动态归一化、L1 护栏与热更新、混合 RAG 相邻扩展、语义缓存、AES-256-GCM、HS256 JWT 验签与防篡改、Anti-IDOR 越权拦截）。
* **前端生产构建**：`vite build` 耗时 `1.13s`，0 报错。

### 2. JWT 全链路 E2E 验收（7/7 PASS）与 MySQL 密文核验
* 未携带 JWT 访问受保护接口 → 拦截返回 **`HTTP 403`**
* 跨用户 IDOR 越权访问他人会话 → 拦截返回 **`HTTP 403`**
* `CHAT` / `CONSULT`（含端侧 MediaPipe 滑动窗口分值）/ `RISK`（L1 硬熔断 + 官方 `12356` 热线）SSE 流式响应 → 全部 **`HTTP 200`**
* 咨询师点击 ACK 回调 `/api/v1/tickets/{ticketNo}/ack` → **`HTTP 200`（`status: ACKED`）**
* Redis + Lua 滑动窗口防刷验证（单用户突发 25 次请求）→ 精确放行 `20` 次（`200`）、拦截 `5` 次（**`HTTP 429`**）
* **MySQL 实表查验**：`crisis_ticket`（如 `HY-6E4223CB`）与 Kafka 异步落库的 `chat_record` 敏感字段均以随机 IV AES-256-GCM 密文存储。

### 3. 并发压测指标（200 请求 / 20 并发线程，不含外部 LLM 生成耗时）
| 压测维度 | 实测结果 |
| :--- | :--- |
| **总耗时 / 吞吐量** | `0.51s` / **`391.5 req/s`** |
| **异常率（5xx / 报错）** | **`0%`（Error = 0）** |
| **编排链路 TTFT（P50 / P95 / P99）** | **`54.2ms` / `76.5ms` / `99.1ms`** |
| **完整 SSE 总耗时（P50 / P95 / P99）** | `177.9ms` / `203.7ms` / `227.9ms` |
| **多维限流（User 20/min + IP 60/min）** | 精确触发 `HTTP 429` 保护后端与 Token 预算 |

### 4. QLoRA 消融评测复现口径
* 数据清洗与防泄露：`python eval/prepare_psychqa.py --raw <PsychQA_JSONL> --test eval/sample_boundary_testset.jsonl --oversample 3`
* 消融评测与混淆矩阵：`python eval/run_ablation.py --testset eval/sample_boundary_testset.jsonl`（统一汇报 `HIGH_RISK Recall`、`HIGH_RISK Precision`、`Macro-F1`、`JSON 合法率` 及 4×4 混淆矩阵；开发态使用 Ollama 本地部署，生产高并发场景可无缝切换至 **vLLM** `Continuous Batching + PagedAttention`）。

---

## 六、 环境要求与一键启动

### 环境要求
* **JDK 17**、**Maven 3.9+**、**Node.js 20+**、**Docker Desktop**

### 1. 一键拉起四大中间件（自动初始化 7 张表与 Mock 排班）
```bash
docker compose up -d
```

### 2. 配置本地环境变量（零硬编码密钥，切勿提交真实 Key）
在 `hearyou-backend/src/main/resources/` 下新建被 `.gitignore` 忽略的 `application-local.yml`（或通过环境变量注入）：
* `OPENAI_API_KEY` / `OPENAI_BASE_URL`（支持 OpenAI 或 DashScope/DeepSeek 等兼容协议）
* `OLLAMA_BASE_URL` / `OLLAMA_CHAT_MODEL`（默认 `http://localhost:11434`、`qwen2.5:7b`）
* `HEARYOU_AES_KEY`（32 字节 Base64 密钥）
* `HEARYOU_ESCALATION_TIMEOUT`（生产默认 `300` 秒，本地演示超时升级可设为 `15` 秒）

### 3. 启动后端与前端
```bash
# 后端（端口 8080）
cd hearyou-backend
mvn spring-boot:run

# 前端（端口 5173，已配置 /api 代理）
cd hearyou-web
npm install && npm run dev
```
