# QualiPilot-Agent 使用与企业系统集成实战手册

本手册面向两类使用场景：
1. **本地完整体验**：如何在开发机上从 0 启动，跑通“智能建规 → 故障注入 → Multi-Agent 根因排查 → Trace 回放”。
2. **集成到你现有的数据平台**：如何与你已有的**数据采集、数据同步、数据开发、数据质量、数据标准**系统无缝对接。

> 相关文档索引：
> * 系统整体架构与表设计：`docs/ARCHITECTURE.md`
> * 企业适配器模式速览：`docs/ADAPTER_GUIDE.md`
> * 本使用与集成手册：`docs/USAGE_AND_INTEGRATION_GUIDE.md`

---

## 一、本地快速启动（5 分钟跑通全流程）

### 1.1 前置环境
* **JDK 17+**（推荐 JDK 17 或 JDK 21）
* **Maven 3.9+**（建议在 `~/.m2/settings.xml` 配置阿里云 Maven 镜像）
* **Docker & Docker Compose**（用于启动 PostgreSQL+PGVector 和 Redis）
* 一个兼容 OpenAI 协议的大模型 API Key（以下三选一即可）：

| 模型平台 | `OPENAI_BASE_URL` | `OPENAI_CHAT_MODEL` | Embedding 建议 |
| :--- | :--- | :--- | :--- |
| **DeepSeek（性价比首选）** | `https://api.deepseek.com` | `deepseek-chat` | `QUALIPILOT_EMBEDDING_ENABLED=false`（自动走全文关键词检索） |
| **阿里百炼 DashScope** | `https://dashscope.aliyuncs.com/compatible-mode` | `qwen-plus` / `qwen-max` | `QUALIPILOT_EMBEDDING_ENABLED=true`，`model=text-embedding-v3` |
| **本地 Ollama（完全内网离线）** | `http://localhost:11434` | `qwen2.5:14b` | `QUALIPILOT_EMBEDDING_ENABLED=true`，`model=bge-m3` |

---

### 1.2 Step 1：启动基础设施与模拟数仓
```bash
cd qualipilot-agent/demo-env
docker compose up -d
```
启动后会自动完成：
* 启动 `PostgreSQL 16 + pgvector`（端口 `5432`，库 `qualipilot`，账号密码 `qualipilot / qualipilot123`）和 `Redis 7`（端口 `6379`）；
* 自动执行 `demo-env/init/01_demo_warehouse.sql`，创建 `demo_dw` 三层模拟数仓（`ods_order_raw`、`ods_user_raw` → `dwd_order_detail` → `ads_daily_gmv`）并写入 1000 条正常基线数据（含模拟手机号/身份证，用于验证 PII 脱敏护栏）。

---

### 1.3 Step 2：启动后端服务
在 IntelliJ IDEA 中打开根目录 `pom.xml`，配置环境变量后直接运行 `com.qualipilot.web.QualiPilotApplication`：

```bash
export OPENAI_API_KEY=你的API_KEY
export OPENAI_BASE_URL=https://api.deepseek.com
export OPENAI_CHAT_MODEL=deepseek-chat
```

启动成功后：
* **Flyway** 会自动执行 `V1__init_schema.sql` 创建全部 9 张平台核心表；
* 访问可视化控制台：`http://localhost:8080/`
* 访问 Knife4j 接口文档：`http://localhost:8080/doc.html`

---

### 1.4 Step 3：跑通完整业务闭环（推荐演练顺序）

1. **注册数据源**：打开控制台 `数据源与标准库` Tab → 直接点「保存数据源」（默认参数已预填好 `demo-warehouse-pg`）→ 点击「测试连通」确认通过（数据源 ID 为 `1`）。
2. **导入企业数据标准**：在同一页面右侧，点击「切片并入库」（也可把 `demo-env/init/02_data_standards.md` 全文粘贴导入）→ 用下方检索框测试混合 RAG 召回效果。
3. **体验 Workflow A（智能建规 Agent）**：
   * 切到 `智能建规 Agent` Tab，表名填 `demo_dw.dwd_order_detail`，点击「🚀 启动 SSE 流式建规」；
   * 观察右侧实时推送：`profile → standard_rag → rule_draft → sql_verify → INTERRUPTED`；
   * 在下方黄色审批卡片中查看每条规则的**沙箱试跑值、命中标准编号和 SQL**，勾选规则点击「✅ 批准勾选规则入库」恢复断点；
   * 在底部「已生效规则」列表点「▶ 立即巡检」，验证正常状态下全部通过。
4. **注入故障 & 体验 Workflow B（Multi-Agent 根因排查）**：
   * 在数据库执行任一故障注入脚本（例如故障 1：同步字段截断导致 GMV 暴跌）：
     ```bash
     docker exec -i qualipilot-postgres psql -U qualipilot -d qualipilot < demo-env/faults/fault_01_sync_truncation.sql
     ```
   * 回到控制台：重新执行规则巡检触发告警（或切到 `异常根因排查` Tab 点击「⚡ 模拟外部平台 Webhook 告警」）；
   * 点击「🔍 启动 Multi-Agent 排查」，实时观看 **血缘溯源 + 任务日志与变更 + 脏数据维度画像** 三路并行排查并输出结构化根因报告；
   * 点击「✅ 批准推送通知/工单」完成闭环。
5. **查看 Trace 可观测**：切到 `Trace 可观测` Tab，查看每次运行的总步数、Prompt/Completion Token 消耗与每一步的耗时回放。

---

## 二、如何集成到你现有的数据处理系统？

如果你公司已经有了一套数据中台/数据治理产品（包含**数据采集、数据同步、数据开发、数据质量、数据标准**），**不需要用 QualiPilot 替换原有系统**，而是把它作为**独立的 AI Copilot 微服务（Sidecar）**部署在旁边，按模块逐个打通：

```text
                ┌────────────────────────────────────────────────┐
                │            你现有的数据治理 / 数据开发产品          │
                │  [数据标准]  [数据采集/同步]  [数据开发/血缘]  [数据质量] │
                └─────┬────────────┬──────────────┬───────────┬──┘
                      │            │              │           │
       ① 推送标准Markdown  ② SPI查日志    ③ SPI查血缘   ④ Webhook告警 + 建规API
                      │            │              │           │
                ┌─────▼────────────▼──────────────▼───────────▼──┐
                │            QualiPilot-Agent (AI Sidecar)       │
                │    RAG标准库  │  MCP安全工具  │  Multi-Agent引擎   │
                └────────────────────────────────────────────────┘
```

### 对接点 1：接入你的「数据标准」模块
* **接入方式**：在你现有数据标准模块每次“发布/更新标准”时，把标准条目拼成 Markdown 文本，调用 QualiPilot 的知识入库接口即可：
  ```bash
  curl -X POST http://<qualipilot-host>:8080/api/v1/knowledge/ingest \
    -H "Content-Type: application/json" \
    -d '{
      "kbType": "DATA_STANDARD",
      "docCode": "STD-ORDER-001",
      "title": "交易域数据标准",
      "markdownContent": "## STD-ORDER-001 订单状态码表\n字段 order_status 仅允许 PAID/REFUNDED/CANCELLED..."
    }'
  ```
* **效果**：智能建规 Agent 会自动引用你公司真实的术语、码表和阈值规范，不再凭空胡编规则。

---

### 对接点 2：接入你的「数据质量」模块（最快见效）
分**事前建规**和**事后排障**两个轻量接口集成，完全不改你原有的质量执行引擎：

1. **事前 AI 辅助建规**：在你现有质量平台的“新建规则”页面加一个「AI 智能推荐规则」按钮：
   * 前端直连 `POST /api/v1/rules/generate/stream`（SSE）实时展示推理过程；
   * 拿到挂起返回的 `draftRules` 列表，用户勾选确认后，既可以落 QualiPilot 库，也可以直接由你现有前端把 `checkSql / operator / threshold` 保存到你**原有系统的规则表**。
2. **事后自动根因排查（Webhook Sidecar）**：
   * 在你原有质量平台触发告警时，增加一个异步 HTTP 回调，把告警 JSON 推给 `POST /api/v1/webhooks/incidents/{your-platform}?autoDiagnose=true`；
   * 若告警字段和默认格式不同，只需实现 1 个 30 行的 `IncidentWebhookAdapter` 解析你系统的告警报文即可。

---

### 对接点 3：接入你的「数据开发 / 血缘」模块
新建一个公司私有适配模块（**不要提交到你的公开 GitHub 仓库**），依赖 `com.qualipilot:qualipilot-spi`，实现 `LineageProvider` 调用你系统的血缘 REST 接口或直接查你系统的血缘元数据库：

```java
@Component
public class CompanyLineageAdapter implements LineageProvider {

    @Override
    public String providerType() {
        return "company-lineage";
    }

    @Override
    public LineageGraph getUpstreamLineage(Long datasourceId, String tableName, int maxDepth) {
        // 调用你公司数据开发平台的血缘查询 API，转换为标准 LineageEdge 列表返回
        List<LineageEdge> edges = callCompanyLineageApi(tableName, maxDepth);
        return LineageGraph.builder()
                .rootTable(tableName)
                .depth(maxDepth)
                .edges(edges)
                .build();
    }

    @Override
    public LineageGraph getDownstreamLineage(Long datasourceId, String tableName, int maxDepth) {
        return LineageGraph.builder().rootTable(tableName).depth(maxDepth).edges(List.of()).build();
    }
}
```
> 只要这个 Bean 注册进 Spring 容器，`BuiltinAdapterAutoConfiguration` 中带 `@ConditionalOnMissingBean` 的默认 `SqlParserLineageProvider` 会自动退让，无需改一行核心代码。

---

### 对接点 4：接入你的「数据采集 / 数据同步」模块
同理，实现 `JobLogProvider` 接口，对接你系统中管理 DataX / SeaTunnel / FlinkCDC / 自研同步任务的执行记录表或调度 API：

```java
@Component
public class CompanySyncJobLogAdapter implements JobLogProvider {

    @Override
    public String providerType() {
        return "company-sync-log";
    }

    @Override
    public List<JobExecutionSummary> getRecentExecutions(String targetTable, int lookbackHours) {
        // 按目标表查询近 N 小时的采集/同步任务状态、读写行数、报错摘要
        return queryCompanySyncTasks(targetTable, lookbackHours);
    }

    @Override
    public String getErrorLogSnippet(String executionId, int maxLines) {
        // 拉取最后 maxLines 行报错日志（建议截断在 4KB 以内防止撑爆大模型上下文）
        return fetchTaskErrorTail(executionId, maxLines);
    }
}
```

---

### 对接点 5：接入你的「通知 / 工单 / 审批」与前端门户
* **通知与工单**：配置 `qualipilot.notify.webhook-url` 可直接推送钉钉/飞书群机器人；若需对接公司自研工单系统，实现 `ActionNotifier` 接口即可。
* **前端集成**：
  * **轻量方式**：在你现有 Vue/React 数据治理后台菜单中通过 `iframe` 嵌入 QualiPilot 控制台页面；
  * **深度融合方式**：复用你现有系统的 UI 组件库，直接调用 QualiPilot 的 REST/SSE 接口（参考 `web-ui/app.js` 中的 `readSseStream` 封装）。

---

## 三、生产环境使用安全清单

1. **数据源最小权限**：注册到 QualiPilot 的业务库/数仓账号，务必在数据库侧授予**严格只读权限（仅 SELECT）**，与代码层的 SQL AST 护栏形成双保险。
2. **保护加密密钥**：启动时务必通过环境变量 `QUALIPILOT_AES_SECRET` 覆盖默认的开发密钥。
3. **内外网大模型切换**：若公司要求数据不出内网，只需把 `OPENAI_BASE_URL` 指向内网部署的 **vLLM / Ollama / 私有 Qwen/DeepSeek** 地址即可，代码零改动。
4. **开源与私有隔离**：如果你同时将 QualiPilot 开源放在个人 GitHub 找工作，请确保**任何包含公司内部表名、域名、私有 API 的 Adapter 代码都放在公司内部私有仓库中**，不要提交到公开 GitHub 仓库。

---

## 四、高频接口速查

| 场景 | 方法与路径 | 说明 |
| :--- | :--- | :--- |
| 注册数据源 | `POST /api/v1/datasources` | 密码自动 AES-GCM 加密存储 |
| 导入标准/复盘 | `POST /api/v1/knowledge/ingest` | 支持 `DATA_STANDARD` 与 `INCIDENT_PLAYBOOK` |
| 启动智能建规 (SSE) | `POST /api/v1/rules/generate/stream` | 流式推送步骤并在审批节点挂起 |
| 审批建规草稿 | `POST /api/v1/rules/generate/{threadId}/approve` | 恢复 Checkpointer 断点并落库生效 |
| 执行规则巡检 | `POST /api/v1/rules/{ruleId}/execute` | 违背阈值自动生成 `dq_incident` |
| 外部告警 Sidecar | `POST /api/v1/webhooks/incidents/{platform}` | 内置支持 `generic` / `datavines` |
| 启动根因排查 (SSE) | `POST /api/v1/incidents/{id}/diagnose/stream` | 三路并行子 Agent 输出根因报告 |
| 审批并分发报告 | `POST /api/v1/incidents/rca/{threadId}/approve` | 推送通知/工单并关闭事件 |
| 查看全链路 Trace | `GET /api/v1/traces` & `/{runId}/steps` | 查看步数、Token 消耗与每步耗时 |
