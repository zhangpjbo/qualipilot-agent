# QualiPilot-Agent

> 开源企业级 **AI 数据质量治理与异常根因排查 Multi-Agent 平台**  
> 基于 **Java 17 + Spring Boot 3.5 + Spring AI 1.1 + Spring AI Alibaba Graph + MCP + PostgreSQL (可选 PGVector) + MyBatis-Plus + Knife4j 5** 构建。

## 核心能力

1. **标准驱动的智能建规 Agent（Workflow A）**
   * 自动读取表结构与脱敏统计画像 → 混合检索《企业数据标准库》（PGVector 向量 + 全文检索 RRF 融合；无 `pgvector` 扩展时自动平滑降级为全文关键词检索）→ 生成结构化质量校验 SQL → 沙箱 AST 校验与试跑自愈 → Human-in-the-Loop 人工审批入库。
2. **多智能体异常根因排查（Workflow B）**
   * 质量规则巡检告警或外部平台 Webhook 触发后，基于官方 **Spring AI Alibaba Graph**（`StateGraph` + `CompiledGraph` + `OverAllState`）通过**原生 Fan-Out / Fan-In 并行图节点**拉起 **血缘溯源 Agent + 任务日志与 Schema 变更 Agent + 脏数据维度画像 Agent**，交叉验证输出结构化根因报告与修复方案，经 `PostgresCheckpointSaver`（实现官方 `BaseCheckpointSaver`）挂起等待人工确认，审批后通过 `CompiledGraph.updateState` 恢复断点分发通知/工单。
3. **通用开箱即用 + SPI/MCP 插件化企业适配**
   * 内置纯 JDBC、SQL 血缘解析、本地日志默认实现（通过 `BuiltinAdapterAutoConfiguration` 自动装配），无需重型大数据集群即可运行；
   * 抽象 5 大 Java SPI 接口与 10 个标准 MCP Server Tools，企业现有平台（DolphinScheduler / DataWorks / OpenMetadata / DataVines / 自研平台）可作为 Sidecar 无侵入挂载。
4. **生产级安全护栏（Zero-PII-to-LLM）**
   * `JSqlParser` SQL AST 静态审查（只放行 `SELECT`、拦截危险函数、强制 `LIMIT`、`EXPLAIN` 成本控制）+ 敏感字段双层脱敏（列名规则 + 值正则）+ `recursionLimit` / `AgentLoopGuard` 死循环与步数熔断。
5. **全链路可观测与自动化评测**
   * 记录每步 `Thought / Tool Call / Token / Latency` 到数据库；内置 `qualipilot-eval` 评测框架（5 类数仓故障基准种子用例 + LLM-as-a-Judge 评分）、官方 Graph Mermaid 拓扑图导出与 5 类故障一键注入脚本。

## 编排引擎与分支说明

* **`feat/spring-ai-alibaba-graph` 分支（当前）**：基于官方 **Spring AI Alibaba Graph**（`com.alibaba.cloud.ai:spring-ai-alibaba-graph-core:1.1.2.4-security-fix`）构建，完整接入官方 `StateGraph` / `CompiledGraph` / `OverAllState` / `KeyStrategyFactory`、原生三路并行 Fan-Out/Fan-In 节点、自定义 `PostgresCheckpointSaver`（继承 `MemorySaver` 实现 `BaseCheckpointSaver` 持久化至 `agent_checkpoint` JSONB）、`GraphLifecycleListener` SSE 事件桥接与 Mermaid 图导出。
* **`main` 分支**：采用零图框架耦合的**自研轻量级 `StateGraph<S>` 编排引擎**（基于 Spring Boot 3.4 + Spring AI 1.0），逻辑透明、依赖极简，便于理解底层状态机原理与对照选型。

## 技术栈一览

| 维度 | 实际技术栈 |
| :--- | :--- |
| 核心框架 | Java 17、Spring Boot 3.5.8、Spring MVC (SSE)、MyBatis-Plus 3.5.12、Knife4j 5.0 |
| AI 与编排 | Spring AI 1.1.2（OpenAI 兼容协议 + MCP Server）、**Spring AI Alibaba Graph 1.1.2.4**（`StateGraph` / `CompiledGraph` / 原生并行节点 / `BaseCheckpointSaver`） |
| 安全与解析 | JSqlParser 4.9（SQL AST 护栏与表血缘解析）、双层 PII 脱敏器、AES-GCM 密钥加密 |
| 数据与检索 | PostgreSQL 16+（可选 `pgvector` 扩展）、Flyway 11 数据库迁移、Redis 7（可选预留扩展） |
| 前端控制台 | 零构建原生 HTML / CSS / JavaScript（自动托管于 `web-ui/`，支持 SSE 实时流式推送） |

## 模块结构

```text
qualipilot-agent/
├── docs/
│   ├── ARCHITECTURE.md                   # 完整架构设计文档
│   ├── ADAPTER_GUIDE.md                  # 企业适配器模式速览
│   ├── USAGE_AND_INTEGRATION_GUIDE.md    # 使用与企业现有系统集成实战手册
│   └── WORKFLOW_SCHEDULER_INTEGRATION.md # 自研工作流与调度体系接入方案
├── qualipilot-common/            # 通用返回体、异常码、加解密与 JSON 工具
├── qualipilot-spi/               # 核心领域模型与企业适配 SPI 接口（零重依赖）
├── qualipilot-guardrail/         # SQL AST 安全护栏、PII 脱敏、Agent 死循环守卫（含单元测试）
├── qualipilot-adapter-builtin/   # 开箱即用默认 SPI 实现（JDBC、SQL 血缘、Webhook、自动装配）
├── qualipilot-adapter-examples/  # 开源生态适配示例（DolphinScheduler / DataVines / OpenMetadata）
├── qualipilot-rag/               # 数据标准 & 故障案例混合 RAG（PGVector + 全文 + RRF，支持自动降级）
├── qualipilot-mcp-server/        # 标准 MCP Server Tools（元数据/SQL沙箱/血缘日志/RAG）
├── qualipilot-agent/             # Spring AI Alibaba Graph 编排、PostgresCheckpointSaver、规则引擎、Trace 可观测
├── qualipilot-web/               # Spring Boot 启动入口、MyBatis-Plus DAO、REST/SSE 控制器
├── qualipilot-eval/              # 自动化评测框架与 5 类故障基准用例集（含 LLM-as-a-Judge）
├── web-ui/                       # 零构建轻量控制台（SSE 流式监控 + 审批卡片 + Trace 回放）
└── demo-env/                     # Docker Compose + 模拟数仓 + 5 类故障注入脚本
```

## 快速开始

1. 启动演示基础设施（PostgreSQL + PGVector + Redis + 模拟数仓）：
   ```bash
   cd demo-env && docker compose up -d
   ```
2. 配置大模型 API Key（兼容 DeepSeek / 阿里百炼 DashScope / OpenAI / Ollama）：
   ```bash
   export OPENAI_API_KEY=your-api-key
   export OPENAI_BASE_URL=https://api.deepseek.com
   export OPENAI_CHAT_MODEL=deepseek-chat
   ```
3. 在 IntelliJ IDEA 中导入根目录 `pom.xml`，启动 `QualiPilotApplication`：
   * 访问演示控制台：`http://localhost:8080/`（无需 Node/npm 构建，自动托管 `web-ui/`）
   * 访问 Knife4j 接口文档：`http://localhost:8080/doc.html`

详细文档请参阅 [架构设计](docs/ARCHITECTURE.md)、[使用与系统集成实战手册](docs/USAGE_AND_INTEGRATION_GUIDE.md) 与 [企业适配器速览](docs/ADAPTER_GUIDE.md)。
