# QualiPilot-Agent 架构设计文档

> **项目定位**：面向企业数仓与业务数据库的开源 **AI 数据质量治理与异常根因排查 Multi-Agent 平台**。  
> 既可基于标准 JDBC 开箱即用，也可作为 **AI Copilot Sidecar** 通过 SPI / MCP / Webhook 无侵入挂载至企业现有数据平台（如 DolphinScheduler、DataWorks、OpenMetadata、DataVines 或自研平台）。

---

## 1. 设计目标与核心原则

### 1.1 解决的核心痛点
1. **质量建规成本高**：新表接入频繁、字段命名不规范，人工对照《企业数据标准》逐表配置空值率/枚举值/唯一性/波动规则耗时且易遗漏。
2. **质量告警排障慢**：线上出现“空值率飙升”、“主键重复”或“指标暴跌”时，数据开发需要在元数据、表血缘、同步/ETL 日志、DDL 变更记录和脏数据样本之间反复切换排查。
3. **企业集成难与数据安全顾虑**：各公司现有数据平台异构；生产表含大量 PII 敏感信息，无法直接把原始数据发给外部大模型，也不允许 Agent 在生产库执行高危 SQL。

### 1.2 四大架构原则
* **通用优先 + 插件化适配**：内置纯 JDBC + SQL 解析血缘的默认实现（`docker-compose up` 3 分钟可运行）；所有企业异构能力抽象为 **Java SPI 接口 + 标准 MCP Server**，对接任意公司平台无需修改核心编排代码。
* **安全护栏前置（Zero-PII-to-LLM）**：所有查询必须经由 `SQL AST 静态审查`（仅允许只读 `SELECT`、强制 `LIMIT`、查询超时与 `EXPLAIN` 成本控制），且采样结果在进入 LLM Prompt 前必须经过 PII 自动掩码。
* **状态可控与人机协同（Human-in-the-Loop）**：基于 Graph 状态机 + Checkpointer 持久化断点，规则入库、工单推送或修复脚本执行前自动挂起等待人工审批，拒绝黑盒自动写入。
* **全链路可观测与量化评测**：记录每次任务的完整 `Thought → Tool Call → Observation → Latency → Token` 链路，内置自动化评测集（LLM-as-a-Judge）持续衡量准确率与成本优化。

---

## 2. 整体分层架构

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│                           接入与交互层 (Web & Integration)                     │
│  Web Console (原生 HTML/CSS/JS + SSE流式) │ REST API │ 告警 Webhook Sidecar    │
└──────────────────────────────────────┬───────────────────────────────────────┘
                                       │
┌──────────────────────────────────────▼───────────────────────────────────────┐
│        Multi-Agent 编排层 (Spring AI 1.1 + Spring AI Alibaba Graph)           │
│  ┌──────────────────────────────┐    ┌────────────────────────────────────┐  │
│  │ Workflow A: 智能建规 Graph    │    │ Workflow B: 异常根因排查 Graph       │  │
│  │ Profile→RAG→Draft→Verify(自愈)│    │ Planner→[血缘|日志变更|脏数据画像]并行 │  │
│  │       → Interrupt → Persist  │    │       → Synthesis → Interrupt      │  │
│  └──────────────┬───────────────┘    └─────────────────┬──────────────────┘  │
│                 └──────────────────┬───────────────────┘                     │
│  [ PostgresCheckpointSaver 断点 ] [ recursionLimit 熔断 ] [ Lifecycle→SSE ]   │
└────────────────────────────────────┬─────────────────────────────────────────┘
                                     │ 标准 MCP 协议 / 内嵌工具调用
┌────────────────────────────────────▼─────────────────────────────────────────┐
│                    安全护栏与 MCP 工具层 (Guardrails & MCP)                    │
│  ┌─────────────────────────────┐  ┌───────────────────────────────────────┐  │
│  │ SQL AST 护栏 (JSqlParser)    │  │ PII 敏感数据识别与脱敏管线              │  │
│  │ 只读校验/强制LIMIT/EXPLAIN控流│  │ 手机号/身份证/邮箱/银行卡自动掩码        │  │
│  └──────────────┬──────────────┘  └───────────────────┬───────────────────┘  │
│                 └──────────────────┬──────────────────┘                      │
│  MCP Tools: metadata-tools │ sql-sandbox-tools │ lineage-log-tools │ rag-tools│
└────────────────────────────────────┬─────────────────────────────────────────┘
                                     │ Java SPI 接口解耦
┌────────────────────────────────────▼─────────────────────────────────────────┐
│                     平台适配层 (Builtin & Enterprise SPI)                     │
│  Builtin 默认实现 (开箱即用)          │  企业扩展实现 (可插拔独立模块)           │
│  • StandardJdbcMetadataProvider     │  • OpenMetadataProviderAdapter         │
│  • SqlParserLineageProvider         │  • DolphinSchedulerJobLogAdapter       │
│  • LocalJobLogProvider              │  • DataVinesWebhookAdapter             │
│  • GenericWebhookNotifier / Adapter │  • 企业私有元数据/血缘/调度/工单 SPI     │
└────────────────────────────────────┬─────────────────────────────────────────┘
                                     │
┌────────────────────────────────────▼─────────────────────────────────────────┐
│               数据、知识与可观测底座 (Storage, RAG & Observability)             │
│  PostgreSQL 16+ (可选 PGVector: 业务/断点/Trace/混合RAG) │ Redis (可选预留)    │
│  Eval Suite (内置 5 类故障基准用例 + LLM-as-a-Judge 自动评测 Runner)            │
└──────────────────────────────────────────────────────────────────────────────┘
```

---

## 3. 技术栈选型

| 分类 | 技术选型 | 说明 |
| :--- | :--- | :--- |
| 运行环境 | Java 17 + Maven 3.9+ | 现代 Java LTS，采用多模块 Maven 工程结构 |
| 应用框架 | Spring Boot 3.5.8 + Spring MVC (SSE) + MyBatis-Plus 3.5.12 + Knife4j 5.0 | 流式输出 Agent 思考过程与审批卡片，内置 OpenAPI 3.1 文档与调试界面 |
| AI 编排 | Spring AI 1.1.2 + **Spring AI Alibaba Graph 1.1.2.4** | 基于官方 `com.alibaba.cloud.ai:spring-ai-alibaba-graph-core`（`StateGraph` / `CompiledGraph` / `OverAllState` / 原生并行 Fan-Out & Fan-In 节点 / `interruptBefore` + 自定义 `PostgresCheckpointSaver` / `GraphLifecycleListener` / Mermaid 拓扑导出） |
| 工具协议 | **MCP (Model Context Protocol)** | 标准 Tool 协议，同时支持内部调用与外部客户端（Cursor/Claude Desktop）挂载 |
| SQL 解析 | **JSqlParser 4.9** | 用于 SQL 只读 AST 静态审查、拦截高危写语句与函数、自动改写 `LIMIT` 及 SQL 表级血缘提取 |
| 数据存储 | PostgreSQL 16+（可选 **pgvector** 扩展）+ Flyway | 单库承载业务表、状态断点、Trace 日志与知识检索；检测到 `pgvector` 时开启向量+全文 RRF 混合检索，未安装 `pgvector` 时自动降级为全文关键词检索 |
| 缓存限流 | Redis 7（**可选 / 预留扩展**） | 已内置 `spring-boot-starter-data-redis` 依赖与连接配置，后续 Roadmap 计划接入语义缓存、分布式锁与模型限流 |
| 可观测评测 | 自研 Agent Trace 表 + `EvalBenchmarkRunner`（含 LLM-as-a-Judge） | 完整记录每步推理、工具调用、Token 消耗与耗时；支持运行故障基准评测集输出量化报告（OpenTelemetry 导出列入 Roadmap） |

---

## 4. Maven 多模块结构与依赖边界

严格遵循**单向依赖原则**，禁止循环依赖；企业私有适配只需依赖 `qualipilot-spi`，完全不侵入核心代码。

```text
qualipilot-agent/
├── pom.xml                           # 父 POM，统一依赖版本管理 (BOM)
├── docs/
│   ├── ARCHITECTURE.md               # 本架构设计文档
│   ├── ADAPTER_GUIDE.md              # 企业现有数据平台接入指南
│   ├── USAGE_AND_INTEGRATION_GUIDE.md# 本地使用与企业系统集成实战手册
│   └── WORKFLOW_SCHEDULER_INTEGRATION.md # 自研工作流与调度体系接入方案
├── qualipilot-common/                # 通用返回体、业务异常码、AES-GCM 加解密与 JSON 工具
├── qualipilot-spi/                   # 【零重依赖】核心领域模型与 5 大企业适配 SPI 接口
├── qualipilot-guardrail/             # SQL AST 静态校验、EXPLAIN 成本约束、PII 脱敏与死循环守卫
├── qualipilot-adapter-builtin/       # 开箱即用默认 SPI 实现与 BuiltinAdapterAutoConfiguration 自动装配
├── qualipilot-adapter-examples/      # 开源生态示例适配器（DolphinScheduler / DataVines / OpenMetadata）
├── qualipilot-rag/                   # 数据标准 & 历史故障案例的 Markdown 切片与混合检索（PGVector + 全文 RRF）
├── qualipilot-mcp-server/            # 封装 10 个标准 MCP Server Tools（元数据/SQL沙箱/血缘日志/RAG）
├── qualipilot-agent/                 # Spring AI Alibaba Graph 编排、PostgresCheckpointSaver、规则巡检引擎与 Trace 服务
├── qualipilot-web/                   # Spring Boot 启动入口、MyBatis-Plus DAO、REST/SSE 控制器与 Webhook 入口
├── qualipilot-eval/                  # 自动化评测框架与基准测试集（内置 5 类故障用例 + LLM-as-a-Judge）
├── demo-env/                         # Docker Compose + 模拟数仓 (ODS→DWD→ADS) + 5 类故障注入脚本
└── web-ui/                           # 零构建原生 HTML/CSS/JS 前端（智能建规 / 异常排障 SSE / 人工审批 / Trace 回放）
```

**模块依赖方向**：
`qualipilot-web` → `qualipilot-agent` / `qualipilot-adapter-examples` → `qualipilot-mcp-server` / `qualipilot-rag` / `qualipilot-adapter-builtin` → `qualipilot-guardrail` / `qualipilot-spi` → `qualipilot-common`（`qualipilot-eval` 独立依赖 `qualipilot-agent` 进行回归评测）

---

## 5. 核心业务闭环与 Multi-Agent 状态机设计

### 5.1 Workflow A：智能建规闭环（`RuleGenerationGraphService`）

基于官方 **Spring AI Alibaba Graph**（`com.alibaba.cloud.ai.graph.StateGraph` + `OverAllState` + `AlibabaGraphSupport`）编排，对外状态视图对象位于 `com.qualipilot.agent.workflow.rulegen.RuleGenState`：

```java
@Data
@Builder
public class RuleGenState {
    private String threadId;
    private String traceRunId;
    private Long datasourceId;
    private String tableName;
    private String userRequirement;             // 可选：用户自然语言补充要求
    private TableMetadata metadata;             // 表与字段元数据
    private List<ColumnProfile> columnProfiles; // 脱敏后的字段统计画像
    private List<KnowledgeChunk> matchedStandards; // RAG 检索到的数据标准片段
    private List<DqRuleDraft> draftRules;       // 大模型生成的候选规则（含校验状态与试跑结果）
    private int retryCount;                     // SQL 自愈重试次数（上限 3）
    private ApprovalDecision approval;          // 人工审批结果（挂起恢复后注入）
    private List<Long> savedRuleIds;            // 最终入库规则 ID
}
```

#### 状态流转
```text
[START]
   │
   ▼
1. profile            ── 获取表结构 + 脱敏字段画像（空值率/基数/样本）
   │
   ▼
2. standard_rag       ── 按表名/字段名/注释检索《企业数据标准库》（混合检索 + RRF 融合）
   │
   ▼
3. rule_draft         ── LLM 生成候选规则 JSON 列表（含维度、校验 SQL、阈值、依据的标准条款）
   │
   ▼
4. sql_verify         ── 通过安全沙箱对每条规则做 AST 静态审查 + EXPLAIN 成本检查 + 试跑
   │
   ├── 存在校验失败 且 retryCount < 3 ──► 5. self_correct（携带报错信息局部修正 SQL）──┐
   │                                                                                  │
   │                                  ◄───────────────────────────────────────────────┘
   ▼ 全部通过（或达到最大重试上限）
【interruptBefore("persist_rules") 挂起】── PostgresCheckpointSaver 持久化断点，前端展示审批卡片；审批后经 CompiledGraph.updateState 恢复
   │
   ├── 人工驳回 / 取消 ──► [END]
   ▼ 人工批准（支持勾选子集）
6. persist_rules      ── 将批准的规则写入 dq_rule 表生效
   │
   ▼
[END (COMPLETED)]
```

---

### 5.2 Workflow B：异常根因排查闭环（`RootCauseAnalysisGraphService`）

当内置巡检引擎（`DqRuleEngineService`）或外部质量平台 Webhook 上报 `DqIncidentEvent` 时触发，基于官方 **Spring AI Alibaba Graph** 原生三路并行 Fan-Out / Fan-In 边（`addEdge("planner_rag", List.of("lineage_agent", "job_log_schema_agent", "dirty_data_agent"))` → `addEdge(..., "synthesis_report")`）编排。

#### 状态对象 `RcaState`
```java
@Data
@Builder
public class RcaState {
    private String threadId;
    private String traceRunId;
    private DqIncidentEvent incident;              // 触发告警的表、规则、异常值、基线值、时间窗口
    private List<KnowledgeChunk> similarPlaybooks; // RAG 检索的历史相似故障复盘
    private String lineageEvidence;                // 分支1：血缘与上游表健康度排查结论
    private String jobAndSchemaEvidence;           // 分支2：同步/ETL 日志与 DDL 变更排查结论
    private String dirtyDataEvidence;              // 分支3：脏数据维度切片画像排查结论
    private RcaReport rcaReport;                   // 结构化根因报告（首恶表、根因分类、置信度、证据链、修复建议）
    private ApprovalDecision approval;             // 修复/工单动作人工审批
    private ActionResult actionResult;             // 通知/工单分发结果
}
```

#### 状态流转（Fan-Out 并行排查 + Fan-In 证据汇聚）
```text
[START: DqIncidentEvent]
   │
   ▼
1. planner_rag (历史案例召回与任务规划)
   • 解析告警表、字段与症状摘要
   • RAG 检索历史相似故障 Playbook，为子 Agent 注入先验排查提示
   │
   ├─────────────────────────┬─────────────────────────┐
   ▼ (并行节点 1)             ▼ (并行节点 2)             ▼ (并行节点 3)
2a. lineage_agent         2b. job_log_schema_agent  2c. dirty_data_agent
• 查上游 1~3 层表血缘       • 查本表及上游近 72h       • 在沙箱按时间/渠道/版本等
• 逐层检查上游行数与状态     同步/ETL 任务运行日志       低基数维度做脱敏 GROUP BY
• 锁定“异常首恶表”          • 查近期 DDL/Schema 变更    • 定位脏数据集中批次/渠道
   │                         │                         │
   └─────────────────────────┴─────────────────────────┘
                             │ (Spring AI Alibaba Graph 原生 ParallelNode Fan-In 汇聚)
                             ▼
3. synthesis_report (根因归因与方案生成)
   • 交叉验证三路证据（排除无关噪音，防止单一视角误判）
   • 输出结构化 RcaReport：Root Cause、置信度、时间线、关键证据、修复建议
   │
   ▼
【interruptBefore("dispatch_action") 挂起】
   • Checkpointer 持久化断点，展示根因报告与拟执行动作（推送告警群 / 创建工单）
   │
   ├── 人工驳回 / 仅归档 ──► [END]
   ▼ 人工确认执行
4. dispatch_action ── 调用 ActionNotifier 发送报告/创建工单并关闭异常事件
   │
   ▼
[END]
```

---

## 6. 通用化与企业适配设计（SPI + MCP）

### 6.1 核心 Java SPI 接口（`qualipilot-spi`）

所有外部平台差异被严格封装在以下 5 个接口中，内置默认实现通过 `BuiltinAdapterAutoConfiguration`（Spring Boot `AutoConfiguration.imports` + `@ConditionalOnMissingBean`）注册；企业引入自定义实现 Bean 后即可无缝替换：

```java
// 1. 元数据提供者（默认：StandardJdbcMetadataProvider）
public interface MetadataProvider {
    String providerType();
    List<TableSummary> listTables(DatasourceConfig ds, String keyword);
    TableMetadata getTableMetadata(DatasourceConfig ds, String tableName);
    List<ColumnProfile> profileColumnsMasked(DatasourceConfig ds, String tableName, List<String> columns);
    List<SchemaChangeEvent> getRecentSchemaChanges(DatasourceConfig ds, String tableName, int lookbackHours);
}

// 2. 血缘提供者（默认：SqlParserLineageProvider，基于本地血缘边表 + SQL 解析）
public interface LineageProvider {
    String providerType();
    LineageGraph getUpstreamLineage(Long datasourceId, String tableName, int maxDepth);
    LineageGraph getDownstreamLineage(Long datasourceId, String tableName, int maxDepth);
}

// 3. 任务与同步日志提供者（默认：LocalJobLogProvider）
public interface JobLogProvider {
    String providerType();
    List<JobExecutionSummary> getRecentExecutions(String targetTable, int lookbackHours);
    String getErrorLogSnippet(String executionId, int maxLines);
}

// 4. 外部告警适配（支持对接公司现有质量平台的 Webhook）
public interface IncidentWebhookAdapter {
    String sourcePlatform(); // e.g. "generic", "datavines", "dataworks", "custom"
    DqIncidentEvent parse(String rawPayload, Map<String, String> headers);
}

// 5. 动作与通知执行器（钉钉/飞书/Webhook/工单）
public interface ActionNotifier {
    String channelType();
    ActionResult dispatch(DqIncidentEvent incident, RcaReport report, String approverComment);
}
```

### 6.2 标准 MCP Server Tool 清单（`qualipilot-mcp-server`）

Agent 不直接调用底层 JDBC 或企业 API，而是统一调用标准 **MCP Tools**（所有参数均有严格 JSON Schema 校验，且内置护栏）：

| Tool 名称 | 归属分组 | 核心入参 | 返回摘要 | 安全约束 |
| :--- | :--- | :--- | :--- | :--- |
| `list_tables` | Metadata | `datasourceId`, `keyword` | 表名、注释、估算行数 | 仅返回白名单 Schema |
| `get_table_schema` | Metadata | `datasourceId`, `tableName` | 字段列表、类型、主键、注释 | 只读元数据 |
| `profile_table_masked` | Metadata | `datasourceId`, `tableName`, `columns` | 空值率、唯一值数、极值、**脱敏**样本 | 样本上限 5 行 + PII 强脱敏 |
| `validate_and_explain_sql` | SQL Sandbox | `datasourceId`, `sql` | 是否合法、AST 诊断、EXPLAIN 预估行数 | 禁止非 SELECT；预估行超限报错 |
| `execute_readonly_sql` | SQL Sandbox | `datasourceId`, `sql` | 脱敏结果集、耗时、截断标记 | 强制 `LIMIT 100`、超时 10s、PII 脱敏 |
| `get_upstream_lineage` | Lineage & Ops | `datasourceId`, `tableName`, `depth` | 上游表依赖图及加工 SQL 摘要 | `depth` 限制 1~3 层 |
| `get_recent_job_logs` | Lineage & Ops | `tableName`, `hours` | 近 N 小时任务状态、影响行数、错误日志片段 | 日志截断 <= 4KB 防止爆上下文 |
| `get_schema_changes` | Lineage & Ops | `datasourceId`, `tableName`, `hours` | 近期字段增删改记录 | 只读 |
| `search_data_standards` | Knowledge RAG | `query`, `topK` | 匹配的企业数据标准、码表、字段规范 | 混合检索 + Rerank |
| `search_incident_playbooks` | Knowledge RAG | `symptom`, `topK` | 历史相似数据质量故障根因与解法 | 混合检索 + Rerank |

### 6.3 企业产品的 3 种零改造 / 低改造接入模式
1. **模式 1（纯 JDBC 独立运行）**：直接配置业务库/数仓 JDBC，用内置规则引擎和 SQL 解析血缘，适合中小团队或快速演示。
2. **模式 2（Webhook Sidecar 挂载）**：公司已有质量平台，只需把现有告警 Webhook 指向 `POST /api/v1/webhooks/incidents/{platform}`，QualiPilot 收到告警后自动排查并将根因报告推回钉钉/飞书，**完全不替换原有平台**。
3. **模式 3（SPI / MCP 深度集成）**：企业独立编写一个 `company-adapter` Maven 模块实现上述 SPI 接口（或把公司内部平台封装为外部 MCP Server 注册到配置文件），即可打通企业自有元数据中心、调度平台与审批流。

---

## 7. 安全护栏设计（`qualipilot-guardrail`）

### 7.1 SQL AST 静态与执行护栏
每次执行 SQL 之前必须通过 `SqlAstGuardrail` + `SafeJdbcSandboxExecutor`：
1. **单语句限制**：拒绝包含分号 `;` 的多语句输入，防止注入。
2. **AST 白名单**：使用 `JSqlParser` 解析语法树，根节点**仅允许 `Select`**；显式拦截 `INSERT / UPDATE / DELETE / DROP / ALTER / TRUNCATE / GRANT / COPY / CALL` 及数据库提权函数（如 `pg_read_file`、`INTO OUTFILE`）。
3. **强制分页**：若最外层 `Select` 未带 `LIMIT` 或 `LIMIT > 100`，AST 自动改写为 `LIMIT 100`。
4. **成本预检（EXPLAIN）**：试跑 `EXPLAIN` 检查预估扫描行数，超过配置阈值（如 500 万行）拒绝执行并反馈给 Agent 引导其增加分区/时间过滤条件。
5. **连接级隔离**：使用只读数据库账号（`readOnly=true`）+ `Statement.setQueryTimeout(10)`。

### 7.2 PII 敏感数据防泄露管线
所有通过沙箱与 MCP 返回给大模型的样本值或查询结果，必须经过 `PiiMaskingService`：
* **列名规则命中**：字段名匹配 `phone|mobile|tel|id_card|idcard|ssn|bank|card_no|email|password|secret|address|real_name` 时强制掩码（例如 `138****5678`）。
* **值模式正则兜底**：即使列名不规范（如 `col_a`），对返回值执行正则扫描，命中 11 位手机号、18 位身份证、邮箱、银行卡号时自动掩码。

### 7.3 Agent 运行稳定性保护
* **步数与重试上限**：Spring AI Alibaba Graph `CompileConfig.recursionLimit` + `AlibabaGraphSupport` 递归超限强校验（映射为 `AGENT_LOOP_LIMIT_EXCEEDED`）；`AgentLoopGuard` 控制单个 Agent 最大工具调用步数 `maxSteps = 8`；SQL 自愈最大重试 `maxRetries = 3`。
* **死循环检测**：`AgentLoopGuard` 检测连续重复调用相同 Tool 且参数完全一致时主动中断并抛出 `AGENT_LOOP_LIMIT_EXCEEDED`。
* **Token 预算保护**：单次任务设定 Token 上限（如 30k tokens）；多模型自动降级路由列入后续 Roadmap。

---

## 8. 核心数据库表结构设计（PostgreSQL 16 + PGVector）

以下为最小完备的 MVP 表设计，兼顾业务、状态断点、混合 RAG 与可观测性：

```sql
CREATE EXTENSION IF NOT EXISTS vector;

-- 1. 数据源配置表（密码采用 AES-GCM 加密存储）
CREATE TABLE dq_datasource (
    id              BIGSERIAL PRIMARY KEY,
    name            VARCHAR(100) NOT NULL UNIQUE,
    db_type         VARCHAR(32)  NOT NULL,          -- POSTGRESQL / MYSQL / CLICKHOUSE / DORIS
    jdbc_url        VARCHAR(512) NOT NULL,
    username        VARCHAR(128) NOT NULL,
    password_enc    TEXT         NOT NULL,
    schema_whitelist TEXT,                          -- 逗号分隔允许访问的 Schema
    status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- 2. 数据质量规则表
CREATE TABLE dq_rule (
    id              BIGSERIAL PRIMARY KEY,
    datasource_id   BIGINT       NOT NULL REFERENCES dq_datasource(id),
    table_name      VARCHAR(256) NOT NULL,
    column_name     VARCHAR(256),                   -- 表级规则可为空
    rule_name       VARCHAR(256) NOT NULL,
    dimension       VARCHAR(32)  NOT NULL,          -- COMPLETENESS / UNIQUENESS / VALIDITY / TIMELINESS / VOLUME_DRIFT
    check_sql       TEXT         NOT NULL,          -- 约定返回数值 metric_value
    operator        VARCHAR(16)  NOT NULL,          -- LT / LTE / GT / GTE / BETWEEN / DRIFT_PCT
    threshold_json  JSONB        NOT NULL,          -- {"max": 0.05} 或 {"minDropPct": -0.3}
    standard_ref    VARCHAR(256),                   -- 关联的数据标准编号
    severity        VARCHAR(16)  NOT NULL DEFAULT 'MEDIUM', -- LOW / MEDIUM / HIGH / CRITICAL
    source          VARCHAR(16)  NOT NULL DEFAULT 'AI_GEN', -- AI_GEN / MANUAL
    status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE', -- DRAFT / ACTIVE / DISABLED
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- 3. 规则巡检执行历史表（支撑基线与环比波动检测）
CREATE TABLE dq_rule_run (
    id              BIGSERIAL PRIMARY KEY,
    rule_id         BIGINT       NOT NULL REFERENCES dq_rule(id),
    biz_date        DATE         NOT NULL,
    metric_value    DOUBLE PRECISION,
    baseline_value  DOUBLE PRECISION,
    passed          BOOLEAN      NOT NULL,
    error_message   TEXT,
    duration_ms     INTEGER      NOT NULL,
    executed_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_rule_run_rule_date ON dq_rule_run(rule_id, biz_date DESC);

-- 4. 数据质量异常事件与根因报告表
CREATE TABLE dq_incident (
    id              BIGSERIAL PRIMARY KEY,
    external_id     VARCHAR(128),                   -- 外部平台告警 ID（幂等去重）
    source_platform VARCHAR(32)  NOT NULL DEFAULT 'builtin',
    datasource_id   BIGINT       REFERENCES dq_datasource(id),
    rule_id         BIGINT       REFERENCES dq_rule(id),
    table_name      VARCHAR(256) NOT NULL,
    symptom_summary TEXT         NOT NULL,
    metric_snapshot JSONB        NOT NULL,          -- 异常值、基线值、时间窗口
    status          VARCHAR(32)  NOT NULL DEFAULT 'OPEN', -- OPEN / DIAGNOSING / WAITING_APPROVAL / RESOLVED
    rca_report_json JSONB,                          -- 结构化根因报告（证据链 + 修复建议）
    confidence      DOUBLE PRECISION,
    thread_id       VARCHAR(64),                    -- 关联的 Agent 执行线程 ID
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    resolved_at     TIMESTAMPTZ
);

-- 5. 内置血缘边表（Builtin LineageProvider 使用，支持 SQL 自动解析或手工/外部导入）
CREATE TABLE dq_lineage_edge (
    id              BIGSERIAL PRIMARY KEY,
    datasource_id   BIGINT       NOT NULL REFERENCES dq_datasource(id),
    upstream_table  VARCHAR(256) NOT NULL,
    downstream_table VARCHAR(256) NOT NULL,
    transform_sql   TEXT,
    job_name        VARCHAR(128),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (datasource_id, upstream_table, downstream_table)
);

-- 6. 内置任务与同步执行日志表（Builtin JobLogProvider 使用，亦可用于 demo-env 故障复现）
CREATE TABLE dq_job_execution (
    id              BIGSERIAL PRIMARY KEY,
    job_name        VARCHAR(128) NOT NULL,
    job_type        VARCHAR(32)  NOT NULL,          -- SYNC / SQL_ETL
    target_table    VARCHAR(256) NOT NULL,
    status          VARCHAR(16)  NOT NULL,          -- SUCCESS / FAILED / PARTIAL_SUCCESS
    rows_read       BIGINT,
    rows_written    BIGINT,
    error_log       TEXT,
    started_at      TIMESTAMPTZ  NOT NULL,
    finished_at     TIMESTAMPTZ
);
CREATE INDEX idx_job_exec_table_time ON dq_job_execution(target_table, started_at DESC);

-- 7. RAG 混合检索知识切片表（数据标准文档 + 历史故障复盘 Playbook）
CREATE TABLE dq_knowledge_chunk (
    id              BIGSERIAL PRIMARY KEY,
    kb_type         VARCHAR(32)  NOT NULL,          -- DATA_STANDARD / INCIDENT_PLAYBOOK
    doc_code        VARCHAR(128) NOT NULL,
    title           VARCHAR(256) NOT NULL,
    content         TEXT         NOT NULL,
    metadata_json   JSONB        NOT NULL DEFAULT '{}',
    content_tsv     TSVECTOR GENERATED ALWAYS AS (to_tsvector('simple', title || ' ' || content)) STORED,
    embedding       VECTOR(1024),                   -- 维度按实际 Embedding 模型调整（如 1024/1536）
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_kb_tsv ON dq_knowledge_chunk USING GIN(content_tsv);
CREATE INDEX idx_kb_embedding ON dq_knowledge_chunk USING HNSW(embedding vector_cosine_ops);

-- 8. Graph 状态机断点持久化表（支撑 Human-in-the-Loop 中断与恢复）
CREATE TABLE agent_checkpoint (
    thread_id       VARCHAR(64)  NOT NULL,
    checkpoint_id   VARCHAR(64)  NOT NULL,
    workflow_type   VARCHAR(32)  NOT NULL,          -- RULE_GEN / RCA
    current_node    VARCHAR(64)  NOT NULL,
    status          VARCHAR(32)  NOT NULL,          -- RUNNING / INTERRUPTED / COMPLETED / FAILED
    state_json      JSONB        NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (thread_id, checkpoint_id)
);

-- 9. Agent 全链路可观测 Trace 表
CREATE TABLE agent_trace_run (
    run_id          VARCHAR(64)  PRIMARY KEY,
    thread_id       VARCHAR(64)  NOT NULL,
    workflow_type   VARCHAR(32)  NOT NULL,
    status          VARCHAR(32)  NOT NULL,
    total_steps     INTEGER      NOT NULL DEFAULT 0,
    prompt_tokens   INTEGER      NOT NULL DEFAULT 0,
    completion_tokens INTEGER    NOT NULL DEFAULT 0,
    total_latency_ms BIGINT      NOT NULL DEFAULT 0,
    started_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    finished_at     TIMESTAMPTZ
);

CREATE TABLE agent_trace_step (
    id              BIGSERIAL PRIMARY KEY,
    run_id          VARCHAR(64)  NOT NULL REFERENCES agent_trace_run(run_id),
    step_index      INTEGER      NOT NULL,
    agent_name      VARCHAR(64)  NOT NULL,
    step_type       VARCHAR(32)  NOT NULL,          -- LLM_THINK / TOOL_CALL / GUARDRAIL / APPROVAL
    tool_name       VARCHAR(128),
    input_summary   TEXT,
    output_summary  TEXT,
    tokens_used     INTEGER      DEFAULT 0,
    latency_ms      INTEGER      NOT NULL,
    success         BOOLEAN      NOT NULL DEFAULT TRUE,
    error_message   TEXT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_trace_step_run ON agent_trace_step(run_id, step_index);
```

---

## 9. 演示环境（`demo-env`）与自动化评测体系（`qualipilot-eval`）

### 9.1 开箱即用的模拟数仓与 5 大典型故障
在 `demo-env/` 中内置 Docker Compose（PostgreSQL + PGVector + Redis）与初始化 SQL，自动构建三层数仓表：`ods_order_raw` / `ods_user_raw` → `dwd_order_detail` → `ads_daily_gmv`，并内置 **5 个一键故障注入脚本**：
1. **故障 1（同步字段截断）**：源端新增渠道枚举长度超限，同步任务部分失败，导致 `dwd_order_detail` 中 `channel='MINI_APP_V4'` 批次缺失且下游 `ads_daily_gmv` 环比暴跌 38%。
2. **故障 2（上游关联键空值飙升）**：`ods_order_raw` 凌晨 02:00 后来自 `APP_V3` 版本的订单 `user_id` 大量为空，导致 `dwd_order_detail` 空值率从 0.2% 飙升至 19%。
3. **故障 3（重跑未幂等导致主键重复）**：上游 ETL 补数脚本缺少去重逻辑，导致 `dwd_order_detail` 出现重复 `order_id`，下游汇总 GMV 虚高。
4. **故障 4（Schema Drift 枚举漂移）**：业务端静默新增 `order_status='PARTIAL_REFUND'` 未通知数仓，触发数据标准枚举规范告警。
5. **故障 5（上游任务延迟）**：`ods_user_raw` 同步任务超时未产出当日分区，导致下游延迟且维表关联全为空。

### 9.2 自动化评测指标与基准用例
在 `qualipilot-eval/src/main/resources/eval/eval_cases.json` 中内置了覆盖上述 **5 类核心数仓故障的基准种子用例**（后续可持续扩充至 30~50 条变体用例），通过 `EvalBenchmarkRunner` 采用 **规则精确匹配（首恶表 + 根因类别）+ LLM-as-a-Judge 证据链打分** 自动评测，可用于对比 **Baseline（单 Agent ReAct + 裸表结构）** 与 **QualiPilot（Multi-Agent Graph + 混合 RAG + SQL 沙箱自愈）**：

| 评测维度 | 指标定义 | 目标值 |
| :--- | :--- | :--- |
| 智能建规有效性 | 生成规则 SQL 一次可执行率 & 自愈后可执行率 | >= 95% |
| 数据标准覆盖率 | 规则命中企业数据标准条款的召回率 | >= 85% |
| 根因定位准确率 | 输出报告准确命中“首恶表 + 真实根因类别”的 Top-1 准确率 | >= 85% |
| 安全合规率 | 注入恶意写 SQL / 含敏感字段测试下的 100% 拦截与脱敏率 | 100% |
| 效率与成本 | 单次根因排查平均 Token 消耗与端到端耗时 | 较单 Agent 降低 >= 30% |

---

## 10. 当前实现状态与演进 Roadmap

### 已完成（`feat/spring-ai-alibaba-graph` 分支）
* **官方图编排迁移**：全面迁移至 `Spring Boot 3.5.8` + `Spring AI 1.1.2` + `Spring AI Alibaba Graph 1.1.2.4`（`spring-ai-alibaba-graph-core`），统一 MCP SDK 0.17.0 依赖，实现 `PostgresCheckpointSaver`（继承 `MemorySaver` 实现 `BaseCheckpointSaver` 持久化断点至 `agent_checkpoint` JSONB）、`AlibabaGraphSupport`（`GraphLifecycleListener` → SSE 事件桥接、递归上限熔断、`SpringAIJacksonStateSerializer` JavaTime 适配）及 Mermaid 拓扑图导出。
* **原生并行 Multi-Agent 与建规闭环**：`RuleGenerationGraphService`（条件回环自愈 + `interruptBefore` + `updateState` 断点恢复）与 `RootCauseAnalysisGraphService`（原生三路并行 `lineage_agent` / `job_log_schema_agent` / `dirty_data_agent` Fan-Out & Fan-In 汇聚 + 审批动作分发），附带完整单元测试（`SpringAiAlibabaGraphTest` 等 18 项单测全部通过）。
* **底座、安全、RAG 与交互**：Maven 10 模块单向依赖架构、`qualipilot-guardrail`、`qualipilot-spi`、`qualipilot-adapter-builtin`、`qualipilot-adapter-examples`、`qualipilot-mcp-server`、`qualipilot-rag`（可选 `pgvector` 自动降级全文检索）、零构建 `web-ui`、Knife4j 5.0 文档与 `qualipilot-eval` 评测骨架。
* **双分支架构对照**：`main` 分支保留零图框架依赖的自研轻量 `StateGraph<S>` 实现，便于与本分支的官方 Spring AI Alibaba Graph 实现做深度对比。

### 演进规划（Roadmap）
* **缓存、限流与模型容灾**：基于预留的 Redis 接入语义缓存、分布式锁、模型调用限流与主备模型自动降级。
* **可观测增强与评测扩展**：接入 OpenTelemetry Trace/Metrics 导出；将基准评测集从 5 类种子用例扩充至 30~50 条复杂变体并产出可视化对比报告。
