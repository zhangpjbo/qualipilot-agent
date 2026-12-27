# 企业现有数据平台接入指南（Adapter & Sidecar Guide）

> QualiPilot-Agent 的核心定位是 **AI Data Quality Copilot Sidecar**：无需推翻公司现有的数据开发、调度或质量平台，根据企业现状按需选择以下 3 种渐进式接入方案。

---

## 模式一：零代码 Webhook Sidecar 挂载（推荐，10 分钟落地）

适用于：**公司已有 DataVines / DataWorks / 自研数据质量平台，只想给现有告警加上 AI 自动根因排查能力**。

1. 在 QualiPilot 中注册业务库/数仓的**只读账号数据源**（`POST /api/v1/datasources`）。
2. 将公司原有质量平台的告警 Webhook 指向 QualiPilot：
   * 通用格式：`POST http://<qualipilot-host>:8080/api/v1/webhooks/incidents/generic?autoDiagnose=true`
   * DataVines 格式：`POST http://<qualipilot-host>:8080/api/v1/webhooks/incidents/datavines?autoDiagnose=true`
3. 请求报文示例（Generic）：
   ```bash
   curl -X POST "http://localhost:8080/api/v1/webhooks/incidents/generic?autoDiagnose=true" \
     -H "Content-Type: application/json" \
     -d '{
       "externalId": "ALERT-20261220-001",
       "datasourceId": 1,
       "tableName": "demo_dw.dwd_order_detail",
       "columnName": "user_id",
       "dimension": "COMPLETENESS",
       "symptomSummary": "user_id 空值率从 0.2% 飙升至 19%",
       "actualValue": 0.19,
       "baselineValue": 0.002
     }'
   ```
4. QualiPilot 将自动拉起 Multi-Agent 根因排查，并在控制台生成带证据链的根因报告，人工点击审批后推送至钉钉/飞书群机器人。

---

## 模式二：启用内置的开源生态适配器（配置即生效）

如果企业使用了 **Apache DolphinScheduler**、**DataVines** 或 **OpenMetadata**，只需在 `qualipilot-web/pom.xml` 引入 `qualipilot-adapter-examples`，并在 `application.yml` 开启对应开关：

```yaml
qualipilot:
  adapter:
    # 切换任务日志提供者为 DolphinScheduler
    joblog: dolphinscheduler
    dolphinscheduler:
      base-url: http://ds-api.internal:12345/dolphinscheduler
      token: ${DS_API_TOKEN}
      project-code: 1029384756

    # 切换元数据提供者为 OpenMetadata（不配置则默认使用 StandardJdbcMetadataProvider）
    metadata: openmetadata
    openmetadata:
      base-url: http://openmetadata.internal:8585/api/v1
      jwt-token: ${OM_JWT_TOKEN}
      service-prefix: postgres_prod.dw
```

得益于 `BuiltinAdapterAutoConfiguration` 中基于 `@ConditionalOnMissingBean` 的标准 Spring Boot 自动装配机制，只要启用了企业适配器，Spring 容器会自动替换默认实现，**Agent 编排核心代码零改动**。

---

## 模式三：企业私有数据平台深度集成（私有 SPI 模块）

适用于：**公司使用全自研数据中台/治理平台（含私有元数据表、血缘接口、调度接口、内部工单审批）**。

### 推荐做法（物理隔离，保护企业资产不泄露至开源库）
1. 在公司内部私仓新建独立 Maven 工程 `company-qualipilot-adapter`，仅依赖 `com.qualipilot:qualipilot-spi`。
2. 按需实现以下 5 个 SPI 接口中的任意几个：
   * `MetadataProvider`：对接自研元数据中心与 DDL 审计表
   * `LineageProvider`：对接自研血缘图谱（Neo4j / Atlas / 血缘微服务）
   * `JobLogProvider`：对接自研数据同步与调度日志平台
   * `IncidentWebhookAdapter`：解析自研质量告警 JSON 格式
   * `ActionNotifier`：对接公司内部飞书/钉钉/企微卡片或 Jira/自研工单
3. 将私有适配器 Jar 引入部署包并启动，即可无侵入融合进现有数据治理体系。

---

## 补充：通过标准 MCP 协议反哺外部 AI 客户端

QualiPilot 启动后自动通过 Spring AI MCP Server 暴露 10 个带安全护栏与 PII 脱敏的只读工具（端点 `/sse` & `/mcp/message`）。公司内部的数据分析师或开发者也可以直接在 **Cursor / Claude Desktop** 中挂载本服务，安全地查询表结构、数据标准与质量异常。
