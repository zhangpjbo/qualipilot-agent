package com.qualipilot.agent.workflow.rca;

import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.GraphRepresentation;
import com.alibaba.cloud.ai.graph.KeyStrategyFactory;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.checkpoint.BaseCheckpointSaver;
import com.alibaba.cloud.ai.graph.exception.GraphStateException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.qualipilot.adapter.builtin.jdbc.SafeJdbcSandboxExecutor;
import com.qualipilot.agent.graph.AlibabaGraphSupport;
import com.qualipilot.agent.graph.GraphEvent;
import com.qualipilot.agent.graph.GraphExecutionResult;
import com.qualipilot.agent.observability.AgentTraceService;
import com.qualipilot.agent.prompt.PromptTemplates;
import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.mcp.tools.MetadataMcpTools;
import com.qualipilot.mcp.tools.SqlSandboxMcpTools;
import com.qualipilot.rag.model.KnowledgeChunk;
import com.qualipilot.rag.service.KnowledgeBaseService;
import com.qualipilot.spi.model.DatasourceConfig;
import com.qualipilot.spi.model.DqDomainModels.ActionResult;
import com.qualipilot.spi.model.DqDomainModels.ApprovalDecision;
import com.qualipilot.spi.model.DqDomainModels.DqIncidentEvent;
import com.qualipilot.spi.model.DqDomainModels.RcaReport;
import com.qualipilot.spi.model.LineageGraph;
import com.qualipilot.spi.model.LineageGraph.JobExecutionSummary;
import com.qualipilot.spi.model.LineageGraph.LineageEdge;
import com.qualipilot.spi.model.LineageGraph.SchemaChangeEvent;
import com.qualipilot.spi.provider.ActionNotifier;
import com.qualipilot.spi.provider.DatasourceConfigResolver;
import com.qualipilot.spi.provider.JobLogProvider;
import com.qualipilot.spi.provider.LineageProvider;
import com.qualipilot.spi.provider.MetadataProvider;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;

/**
 * Workflow B：数据质量异常多智能体根因排查服务（基于官方 Spring AI Alibaba Graph 原生并行编排）
 * <p>编排模式：planner_rag → Fan-Out 原生三路并行图节点（lineage_agent | job_log_schema_agent | dirty_data_agent）
 * → Fan-In synthesis_report → [interruptBefore("dispatch_action")] → dispatch_action</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RootCauseAnalysisGraphService {

    private static final String WORKFLOW_TYPE = "RCA";
    private static final int MAX_RECURSION_LIMIT = 10;

    private static final String K_WORKFLOW_TYPE = "workflowType";
    private static final String K_THREAD_ID = "threadId";
    private static final String K_TRACE_RUN_ID = "traceRunId";
    private static final String K_INCIDENT = "incident";
    private static final String K_SIMILAR_PLAYBOOKS = "similarPlaybooks";
    private static final String K_LINEAGE_EVIDENCE = "lineageEvidence";
    private static final String K_JOB_SCHEMA_EVIDENCE = "jobAndSchemaEvidence";
    private static final String K_DIRTY_DATA_EVIDENCE = "dirtyDataEvidence";
    private static final String K_RCA_REPORT = "rcaReport";
    private static final String K_APPROVAL = "approval";
    private static final String K_ACTION_RESULT = "actionResult";

    private static final List<String> PARALLEL_AGENT_NODES = List.of(
            "lineage_agent", "job_log_schema_agent", "dirty_data_agent");

    private final ChatClient.Builder chatClientBuilder;
    private final DatasourceConfigResolver datasourceResolver;
    private final LineageProvider lineageProvider;
    private final JobLogProvider jobLogProvider;
    private final MetadataProvider metadataProvider;
    private final SafeJdbcSandboxExecutor sandboxExecutor;
    private final KnowledgeBaseService knowledgeBaseService;
    private final SqlSandboxMcpTools sqlSandboxMcpTools;
    private final MetadataMcpTools metadataMcpTools;
    private final List<ActionNotifier> actionNotifiers;
    private final BaseCheckpointSaver checkpointSaver;
    private final AgentTraceService traceService;
    private final JdbcTemplate jdbcTemplate;

    private final ExecutorService parallelPool = Executors.newFixedThreadPool(6);

    @PreDestroy
    public void shutdownPool() {
        parallelPool.shutdownNow();
    }

    /**
     * 启动异常根因排查工作流（三路子 Agent 并行执行并汇总报告后，在 dispatch_action 前自动挂起等待人工审批）
     */
    public GraphExecutionResult<RcaState> startDiagnosis(DqIncidentEvent incident, GraphEvent.Listener listener) {
        String threadId = "rca_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String runId = traceService.startRun(threadId, WORKFLOW_TYPE);

        if (incident.getIncidentId() != null) {
            jdbcTemplate.update("UPDATE dq_incident SET status = 'DIAGNOSING', thread_id = ? WHERE id = ?",
                    threadId, incident.getIncidentId());
        }

        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put(K_WORKFLOW_TYPE, WORKFLOW_TYPE);
        inputs.put(K_THREAD_ID, threadId);
        inputs.put(K_TRACE_RUN_ID, runId);
        inputs.put(K_INCIDENT, incident);

        try {
            CompiledGraph compiled = compileGraph(listener);
            GraphExecutionResult<RcaState> result = AlibabaGraphSupport.run(
                    compiled, checkpointSaver, WORKFLOW_TYPE, threadId, inputs, parallelPool,
                    this::toRcaState, listener);
            traceService.finishRun(runId, result.getStatus());
            return result;
        } catch (Exception e) {
            traceService.finishRun(runId, "FAILED");
            throw e;
        }
    }

    /**
     * 人工确认后通过 CompiledGraph.updateState 恢复断点，分发根因报告至通知/工单渠道并关闭异常事件
     */
    public GraphExecutionResult<RcaState> resumeAfterApproval(String threadId, ApprovalDecision decision,
                                                              GraphEvent.Listener listener) {
        CompiledGraph compiled = compileGraph(listener);
        GraphExecutionResult<RcaState> result = AlibabaGraphSupport.resume(
                compiled, checkpointSaver, WORKFLOW_TYPE, threadId,
                Map.of(K_APPROVAL, decision), parallelPool, this::toRcaState, listener);
        if (result.getState() != null && result.getState().getTraceRunId() != null) {
            traceService.finishRun(result.getState().getTraceRunId(), result.getStatus());
        }
        return result;
    }

    public RcaState getLatestState(String threadId) {
        CompiledGraph compiled = compileGraph(null);
        return AlibabaGraphSupport.loadLatestState(compiled, threadId, this::toRcaState);
    }

    /**
     * 导出官方 Spring AI Alibaba Graph 生成的 Mermaid 并行 DAG 拓扑图
     */
    public String getMermaidDiagram() {
        return buildStateGraph().getGraph(GraphRepresentation.Type.MERMAID, "QualiPilot RCA Multi-Agent Graph").content();
    }

    private CompiledGraph compileGraph(GraphEvent.Listener listener) {
        return AlibabaGraphSupport.compile(
                buildStateGraph(),
                checkpointSaver,
                MAX_RECURSION_LIMIT,
                WORKFLOW_TYPE,
                listener,
                "dispatch_action");
    }

    private StateGraph buildStateGraph() {
        KeyStrategyFactory keyStrategyFactory = AlibabaGraphSupport.replaceKeys(
                K_WORKFLOW_TYPE, K_THREAD_ID, K_TRACE_RUN_ID, K_INCIDENT, K_SIMILAR_PLAYBOOKS,
                K_LINEAGE_EVIDENCE, K_JOB_SCHEMA_EVIDENCE, K_DIRTY_DATA_EVIDENCE,
                K_RCA_REPORT, K_APPROVAL, K_ACTION_RESULT);

        try {
            return new StateGraph(WORKFLOW_TYPE, keyStrategyFactory, AlibabaGraphSupport.createStateSerializer())
                    .addNode("planner_rag", node_async(this::plannerRagNode))
                    .addNode("lineage_agent", node_async(this::lineageAgentNode))
                    .addNode("job_log_schema_agent", node_async(this::jobLogSchemaAgentNode))
                    .addNode("dirty_data_agent", node_async(this::dirtyDataAgentNode))
                    .addNode("synthesis_report", node_async(this::synthesisReportNode))
                    .addNode("dispatch_action", node_async(this::dispatchActionNode))
                    .addEdge(StateGraph.START, "planner_rag")
                    // Spring AI Alibaba Graph 原生 Fan-Out / Fan-In 三路并行子 Agent
                    .addEdge("planner_rag", PARALLEL_AGENT_NODES)
                    .addEdge(PARALLEL_AGENT_NODES, "synthesis_report")
                    .addEdge("synthesis_report", "dispatch_action")
                    .addEdge("dispatch_action", StateGraph.END);
        } catch (GraphStateException e) {
            throw new BizException(ErrorCode.WORKFLOW_STATE_INVALID, "构建根因排查 StateGraph 失败: " + e.getMessage());
        }
    }

    private Map<String, Object> plannerRagNode(OverAllState state) {
        long start = System.currentTimeMillis();
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);
        DqIncidentEvent inc = AlibabaGraphSupport.readValue(state, K_INCIDENT, DqIncidentEvent.class);

        String query = inc.getTableName() + " " + inc.getDimension() + " " + inc.getSymptomSummary();
        List<KnowledgeChunk> playbooks = knowledgeBaseService.hybridSearch("INCIDENT_PLAYBOOK", query, 3);

        traceService.recordStep(traceRunId, 1, "PlannerAgent", "TOOL_CALL",
                "search_incident_playbooks", query, "召回历史故障复盘数=" + playbooks.size(),
                0, 0, System.currentTimeMillis() - start, true, null);
        return Map.of(K_SIMILAR_PLAYBOOKS, playbooks);
    }

    /**
     * 并行分支 1：血缘与上游表健康度排查子 Agent
     */
    private Map<String, Object> lineageAgentNode(OverAllState state) {
        long start = System.currentTimeMillis();
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);
        DqIncidentEvent inc = AlibabaGraphSupport.readValue(state, K_INCIDENT, DqIncidentEvent.class);
        try {
            DatasourceConfig ds = datasourceResolver.resolveById(inc.getDatasourceId());
            LineageGraph graph = lineageProvider.getUpstreamLineage(inc.getDatasourceId(), inc.getTableName(), 3);

            Set<String> relatedTables = new LinkedHashSet<>();
            relatedTables.add(inc.getTableName());
            for (LineageEdge edge : graph.getEdges()) {
                relatedTables.add(edge.getUpstreamTable());
            }

            List<Map<String, Object>> tableHealth = new ArrayList<>();
            for (String tbl : relatedTables) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("table", tbl);
                try {
                    String safeTbl = sandboxExecutor.assertSafeIdentifier(tbl);
                    Double cnt = sandboxExecutor.executeSingleMetric(ds, "SELECT COUNT(*) AS metric_value FROM " + safeTbl);
                    item.put("rowCount", cnt);
                } catch (Exception e) {
                    item.put("rowCountError", e.getMessage());
                }
                tableHealth.add(item);
            }

            String evidence = JsonUtil.toJson(Map.of("upstreamLineage", graph, "tableHealth", tableHealth));
            traceService.recordStep(traceRunId, 2, "LineageAgent", "TOOL_CALL",
                    "get_upstream_lineage", inc.getTableName(), evidence,
                    0, 0, System.currentTimeMillis() - start, true, null);
            return Map.of(K_LINEAGE_EVIDENCE, evidence);
        } catch (Exception e) {
            traceService.recordStep(traceRunId, 2, "LineageAgent", "TOOL_CALL",
                    "get_upstream_lineage", inc.getTableName(), null,
                    0, 0, System.currentTimeMillis() - start, false, e.getMessage());
            return Map.of(K_LINEAGE_EVIDENCE, "血缘排查失败: " + e.getMessage());
        }
    }

    /**
     * 并行分支 2：同步/ETL 任务日志与 DDL Schema 变更排查子 Agent
     */
    private Map<String, Object> jobLogSchemaAgentNode(OverAllState state) {
        long start = System.currentTimeMillis();
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);
        DqIncidentEvent inc = AlibabaGraphSupport.readValue(state, K_INCIDENT, DqIncidentEvent.class);
        try {
            DatasourceConfig ds = datasourceResolver.resolveById(inc.getDatasourceId());
            LineageGraph graph = lineageProvider.getUpstreamLineage(inc.getDatasourceId(), inc.getTableName(), 3);

            Set<String> tables = new LinkedHashSet<>();
            tables.add(inc.getTableName());
            graph.getEdges().forEach(e -> tables.add(e.getUpstreamTable()));

            Map<String, List<JobExecutionSummary>> logsByTable = new LinkedHashMap<>();
            Map<String, List<SchemaChangeEvent>> ddlByTable = new LinkedHashMap<>();
            for (String tbl : tables) {
                List<JobExecutionSummary> jobs = jobLogProvider.getRecentExecutions(tbl, 72);
                if (!jobs.isEmpty()) {
                    logsByTable.put(tbl, jobs);
                }
                List<SchemaChangeEvent> ddl = metadataProvider.getRecentSchemaChanges(ds, tbl, 72);
                if (!ddl.isEmpty()) {
                    ddlByTable.put(tbl, ddl);
                }
            }

            String evidence = JsonUtil.toJson(Map.of("jobExecutions", logsByTable, "schemaChanges", ddlByTable));
            traceService.recordStep(traceRunId, 3, "JobLogSchemaAgent", "TOOL_CALL",
                    "get_recent_job_logs", String.join(",", tables), evidence,
                    0, 0, System.currentTimeMillis() - start, true, null);
            return Map.of(K_JOB_SCHEMA_EVIDENCE, evidence);
        } catch (Exception e) {
            traceService.recordStep(traceRunId, 3, "JobLogSchemaAgent", "TOOL_CALL",
                    "get_recent_job_logs", inc.getTableName(), null,
                    0, 0, System.currentTimeMillis() - start, false, e.getMessage());
            return Map.of(K_JOB_SCHEMA_EVIDENCE, "任务日志排查失败: " + e.getMessage());
        }
    }

    /**
     * 并行分支 3：脏数据切片画像子 Agent（通过 Spring AI Tool Calling 自主调用 MCP 只读 SQL 沙箱下钻）
     */
    private Map<String, Object> dirtyDataAgentNode(OverAllState state) {
        long start = System.currentTimeMillis();
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);
        DqIncidentEvent inc = AlibabaGraphSupport.readValue(state, K_INCIDENT, DqIncidentEvent.class);

        String userPrompt = """
                数据源 ID: %d
                告警表: %s
                告警字段: %s
                异常维度: %s
                异常现象: %s (当前值=%s, 基线值=%s)

                请先查看表结构，再通过 execute_readonly_sql 做 1~3 次聚合 GROUP BY 下钻，定位脏数据集中在哪些维度或时间段。
                """.formatted(
                inc.getDatasourceId(), inc.getTableName(), inc.getColumnName(),
                inc.getDimension(), inc.getSymptomSummary(), inc.getActualValue(), inc.getBaselineValue()
        );

        try {
            ChatResponse response = chatClientBuilder.build().prompt()
                    .system(PromptTemplates.DIRTY_DATA_PROFILE_SYSTEM)
                    .user(userPrompt)
                    .tools(metadataMcpTools, sqlSandboxMcpTools)
                    .call()
                    .chatResponse();
            String finding = extractText(response);
            recordLlmStep(traceRunId, 4, "DirtyDataProfileAgent", userPrompt, finding, response, start);
            return Map.of(K_DIRTY_DATA_EVIDENCE, finding);
        } catch (Exception e) {
            traceService.recordStep(traceRunId, 4, "DirtyDataProfileAgent", "LLM_THINK",
                    "execute_readonly_sql", userPrompt, null,
                    0, 0, System.currentTimeMillis() - start, false, e.getMessage());
            return Map.of(K_DIRTY_DATA_EVIDENCE, "脏数据画像子 Agent 执行失败: " + e.getMessage());
        }
    }

    /**
     * Fan-In 汇聚节点：交叉验证三路并行证据并生成结构化 RCA 报告
     */
    private Map<String, Object> synthesisReportNode(OverAllState state) {
        long start = System.currentTimeMillis();
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);
        DqIncidentEvent inc = AlibabaGraphSupport.readValue(state, K_INCIDENT, DqIncidentEvent.class);
        List<KnowledgeChunk> playbooks = AlibabaGraphSupport.readValue(state, K_SIMILAR_PLAYBOOKS, new TypeReference<>() {
        });

        String userPrompt = """
                【告警事件】:
                %s

                【分支1 - 血缘与上游表健康度证据】:
                %s

                【分支2 - 同步/ETL 任务日志与 Schema 变更证据】:
                %s

                【分支3 - 脏数据维度切片画像证据】:
                %s

                【历史相似故障 Playbook】:
                %s
                """.formatted(
                JsonUtil.toJson(inc),
                AlibabaGraphSupport.readString(state, K_LINEAGE_EVIDENCE),
                AlibabaGraphSupport.readString(state, K_JOB_SCHEMA_EVIDENCE),
                AlibabaGraphSupport.readString(state, K_DIRTY_DATA_EVIDENCE),
                JsonUtil.toJson(playbooks)
        );

        ChatResponse response = chatClientBuilder.build().prompt()
                .system(PromptTemplates.RCA_SYNTHESIS_SYSTEM)
                .user(userPrompt)
                .call()
                .chatResponse();

        String raw = extractText(response);
        RcaReport report = JsonUtil.fromJson(JsonUtil.stripMarkdownCodeFence(raw), RcaReport.class);

        if (inc.getIncidentId() != null && report != null) {
            jdbcTemplate.update("""
                    UPDATE dq_incident
                    SET status = 'WAITING_APPROVAL',
                        rca_report_json = CAST(? AS jsonb),
                        confidence = ?
                    WHERE id = ?
                    """, JsonUtil.toJson(report), report.getConfidence(), inc.getIncidentId());
        }

        recordLlmStep(traceRunId, 5, "SynthesisAgent", userPrompt, raw, response, start);
        Map<String, Object> updates = new LinkedHashMap<>();
        if (report != null) {
            updates.put(K_RCA_REPORT, report);
        }
        return updates;
    }

    private Map<String, Object> dispatchActionNode(OverAllState state) {
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);
        DqIncidentEvent inc = AlibabaGraphSupport.readValue(state, K_INCIDENT, DqIncidentEvent.class);
        RcaReport report = AlibabaGraphSupport.readValue(state, K_RCA_REPORT, RcaReport.class);
        ApprovalDecision approval = AlibabaGraphSupport.readValue(state, K_APPROVAL, ApprovalDecision.class);

        if (approval == null || !approval.isApproved()) {
            return Map.of();
        }

        String channel = (approval.getActionChannel() == null || approval.getActionChannel().isBlank())
                ? "webhook" : approval.getActionChannel();

        ActionNotifier notifier = actionNotifiers.stream()
                .filter(n -> n.channelType().equalsIgnoreCase(channel))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.ADAPTER_NOT_FOUND, "通知渠道: " + channel));

        ActionResult actionResult = notifier.dispatch(inc, report, approval.getComment());

        if (inc.getIncidentId() != null) {
            jdbcTemplate.update("UPDATE dq_incident SET status = 'RESOLVED', resolved_at = NOW() WHERE id = ?",
                    inc.getIncidentId());
        }

        traceService.recordStep(traceRunId, 6, "ActionDispatchNode", "APPROVAL",
                "notify_" + channel, "approver=" + approval.getApprover(),
                JsonUtil.toJson(actionResult), 0, 0, 20, actionResult.isSuccess(), null);
        return Map.of(K_ACTION_RESULT, actionResult);
    }

    private RcaState toRcaState(OverAllState state) {
        return RcaState.builder()
                .threadId(AlibabaGraphSupport.readString(state, K_THREAD_ID))
                .traceRunId(AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID))
                .incident(AlibabaGraphSupport.readValue(state, K_INCIDENT, DqIncidentEvent.class))
                .similarPlaybooks(AlibabaGraphSupport.readValue(state, K_SIMILAR_PLAYBOOKS, new TypeReference<>() {
                }))
                .lineageEvidence(AlibabaGraphSupport.readString(state, K_LINEAGE_EVIDENCE))
                .jobAndSchemaEvidence(AlibabaGraphSupport.readString(state, K_JOB_SCHEMA_EVIDENCE))
                .dirtyDataEvidence(AlibabaGraphSupport.readString(state, K_DIRTY_DATA_EVIDENCE))
                .rcaReport(AlibabaGraphSupport.readValue(state, K_RCA_REPORT, RcaReport.class))
                .approval(AlibabaGraphSupport.readValue(state, K_APPROVAL, ApprovalDecision.class))
                .actionResult(AlibabaGraphSupport.readValue(state, K_ACTION_RESULT, ActionResult.class))
                .build();
    }

    private String extractText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            throw new BizException(ErrorCode.LLM_CALL_FAILED, "大模型返回为空");
        }
        return response.getResult().getOutput().getText();
    }

    private void recordLlmStep(String runId, int stepIndex, String agentName,
                               String input, String output, ChatResponse response, long startMs) {
        int promptTokens = 0;
        int completionTokens = 0;
        if (response != null && response.getMetadata() != null && response.getMetadata().getUsage() != null) {
            Usage usage = response.getMetadata().getUsage();
            promptTokens = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
            completionTokens = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        }
        traceService.recordStep(runId, stepIndex, agentName, "LLM_THINK", null,
                input, output, promptTokens, completionTokens, System.currentTimeMillis() - startMs, true, null);
    }
}
