# HearYou (听见你) — 多模态情绪陪伴与高危风控智能体平台

面向高校心理健康场景自研的 **Java + AI 全栈工程化系统**。聚焦高并发低延迟编排、隐私合规安全落库、多模态情绪动态融合与 On-Call 三级危机告警状态机。

---

## 核心架构与工程亮点

### 1. 四步安全低延迟编排链路（Security-First + 并发复用 + 意图剪枝）
```text
用户请求
  ▼
【Step 1】安全护栏 L1：本地 JVM 硬规则 (<1ms, 0网络IO, 支持词典热更新, 防止脏缓存绕过)
  ▼ 未命中
【Step 2】Redis 精确缓存查询 (<2ms)
  ▼ 未命中
【Step 3】CompletableFuture 并发执行 (隔离业务 IO 线程池 ioExecutor)
  ├── 分支 A：安全护栏 L2 (语义高危检测) + 意图路由 (RISK / CHAT / CONSULT)
  ├── 分支 B：Query Embedding 计算 ──▶ 查 Redis 语义缓存 (保留向量供 Step 4 复用)
  └── 分支 C：拉取 Redis 最近 10 轮历史记忆
  ▼ 汇合决策 (安全 A 优先级永远高于语义缓存 B)
【Step 4】按意图剪枝分流
  ├── RISK    ──▶ 确定性状态机兜底触发 MCP 工单 + L1→L3 ACK 告警 + 官方24h热线
  ├── CHAT    ──▶ 跳过混合检索，直接 SSE 流式回复
  └── CONSULT ──▶ 复用分支 B 向量执行 Chroma+BM25 混合检索 ──▶ SSE 流式回复 + 旁路异步质检
```

### 2. 五大核心工程设计
1. **多模态融合引擎（`MultimodalFusionEngine`）**：高危一票否决硬熔断 + 缺失模态动态权重归一化（有效权重和恒为 `1.0`），彻底杜绝纯文本输入高危词漏报。
2. **隐私合规与安全落库（`AesEncryptor` + `schema.sql`）**：敏感对话正文与危机摘要采用 **AES-256-GCM** 应用层加密落库，配合 RBAC 权限隔离与操作审计日志表（`audit_log`）。
3. **MCP 外部协同与 On-Call 三级告警状态机（`CrisisInterventionMcpTools` + `EscalationStateMachineService`）**：
   * 封装 4 个标准工具：`query_counselor_schedule`、`create_crisis_ticket`、`send_urgent_alert_card`、`get_crisis_hotline`；
   * Redisson 分布式锁 + `task_id` 唯一键保证幂等防重；
   * Redis ZSet 延迟队列驱动 `L1（主值班）→ L2（备岗/值班群）→ L3（主管兜底/死信表）` 超时自动升级，点击 ACK 立即终止。
4. **前端端侧视觉推理（Phase 3）**：MediaPipe JS（WebAssembly `FaceBlendshapes`）在浏览器端完成表情特征提取，人脸原图不出本地，配合时序滑动窗口平滑消除眨眼/低头误报。
5. **QLoRA 微调与消融评测（Phase 4）**：独立测试集汇报 `RISK` 类 Recall、Precision、Macro-F1 与混淆矩阵，对比 `Zero-shot` vs `Few-shot` vs `QLoRA SFT`。

---

## 本地快速启动

### 环境要求
* **JDK 17**（注意：本项目基于 Spring Boot 3.3.5，请确保 IDEA Project SDK 指向 JDK 17，如 `D:\app\java\JDK`）
* **Maven 3.9+**（可直接使用 IDEA 内置 Maven）
* **Docker Desktop**（一键拉起 MySQL 8 / Redis Stack / Kafka / Chroma）

### 1. 一键启动中间件
```bash
docker compose up -d
```
启动后会自动执行 `sql/schema.sql` 和 `sql/mock_roster_init.sql`（Mock 排班占位数据，不含任何真实密钥）。

### 2. 配置环境变量并启动后端
建议在 IDEA Run Configuration 中配置环境变量（切勿将真实 API Key 或 Webhook 提交到 Git）：
* `HEARYOU_ESCALATION_TIMEOUT=15`（本地演示超时升级时可设为 15 秒，生产默认 300 秒）
* `OPENAI_API_KEY` / `OLLAMA_BASE_URL`
