package com.qualipilot.agent.workflow.rca;

import com.qualipilot.adapter.builtin.jdbc.SafeJdbcSandboxExecutor;
import com.qualipilot.agent.graph.CheckpointStore;
import com.qualipilot.agent.graph.CheckpointStore.CheckpointSnapshot;
import com.qualipilot.agent.graph.GraphEvent;
import com.qualipilot.agent.graph.StateGraph;
import com.qualipilot.agent.graph.StateGraph.ExecutionResult;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Workflow B：数据质量异常多智能体根因排查服务
 * <p>编排模式：Planner(RAG) → Fan-Out 三路并行子 Agent（血缘溯源 | 日志与变更 | 脏数据画像）→ Fan-In 证据交叉汇总 → 人工审批 → 通知分发</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RootCauseAnalysisGraphService {

    private static final String WORKFLOW_TYPE = "RCA";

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
    private final CheckpointStore checkpointStore;
    private final AgentTraceService traceService;
    private final JdbcTemplate jdbcTemplate;

    private final ExecutorService parallelPool = Executors.newFixedThreadPool(6);

    /**
     * 启动异常根因排查工作流（排查出结构化报告后在动作分发节点前自动挂起等待人工审批）
     */
    public ExecutionResult<RcaState> startDiagnosis(DqIncidentEvent incident, GraphEvent.Listener listener) {
        String threadId = "rca_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String runId = traceService.startRun(threadId, WORKFLOW_TYPE);

        if (incident.getIncidentId() != null) {
            jdbcTemplate.update("UPDATE dq_incident SET status = 'DIAGNOSING', thread_id = ? WHERE id = ?",
                    threadId, incident.getIncidentId());
        }

        RcaState initState = RcaState.builder()
                .threadId(threadId)
                .traceRunId(runId)
                .incident(incident)
                .build();

        try {
            ExecutionResult<RcaState> result = buildGraph().run(threadId, initState, checkpointStore, listener);
            traceService.finishRun(runId, result.getStatus());
            return result;
        } catch (Exception e) {
            traceService.finishRun(runId, "FAILED");
            throw e;
        }
    }

    /**
     * 人工确认后分发根因报告至通知/工单渠道，并关闭异常事件
     */
    public ExecutionResult<RcaState> resumeAfterApproval(String threadId, ApprovalDecision decision,
                                                         GraphEvent.Listener listener) {
        CheckpointSnapshot<RcaState> snapshot = checkpointStore.loadLatest(threadId, RcaState.class)
                .orElseThrow(() -> new BizException(ErrorCode.CHECKPOINT_NOT_FOUND, threadId));
        if (!"INTERRUPTED".equals(snapshot.status())) {
            throw new BizException(ErrorCode.WORKFLOW_STATE_INVALID, "当前工作流非挂起状态: " + snapshot.status());
        }

        RcaState state = snapshot.state();
        state.setApproval(decision);
        ExecutionResult<RcaState> result = buildGraph().resume(
                threadId, snapshot.currentNode(), state, checkpointStore, listener);
        if (state.getTraceRunId() != null) {
            traceService.finishRun(state.getTraceRunId(), result.getStatus());
        }
        return result;
    }

    public RcaState getLatestState(String threadId) {
        return checkpointStore.loadLatest(threadId, RcaState.class)
                .map(CheckpointSnapshot::state)
                .orElseThrow(() -> new BizException(ErrorCode.CHECKPOINT_NOT_FOUND, threadId));
    }

    private StateGraph<RcaState> buildGraph() {
        StateGraph<RcaState> graph = new StateGraph<>(WORKFLOW_TYPE, "planner_rag", 10);
        graph.addNode("planner_rag", this::plannerRagNode)
                .addNode("parallel_investigate", this::parallelInvestigateNode)
                .addNode("synthesis_report", this::synthesisReportNode)
                .addNode("dispatch_action", this::dispatchActionNode)
                .addEdge("planner_rag", "parallel_investigate")
                .addEdge("parallel_investigate", "synthesis_report")
                .addEdge("synthesis_report", "dispatch_action")
                .interruptBefore("dispatch_action")
                .addEdge("dispatch_action", StateGraph.END);
        return graph;
    }

    private RcaState plannerRagNode(RcaState state, GraphEvent.Listener listener) {
        long start = System.currentTimeMillis();
        DqIncidentEvent inc = state.getIncident();
        String query = inc.getTableName() + " " + inc.getDimension() + " " + inc.getSymptomSummary();
        List<KnowledgeChunk> playbooks = knowledgeBaseService.hybridSearch("INCIDENT_PLAYBOOK", query, 3);
        state.setSimilarPlaybooks(playbooks);

        traceService.recordStep(state.getTraceRunId(), 1, "PlannerAgent", "TOOL_CALL",
                "search_incident_playbooks", query, "召回历史故障复盘数=" + playbooks.size(),
                0, 0, System.currentTimeMillis() - start, true, null);
        return state;
    }

    /**
     * Fan-Out / Fan-In：并行启动 3 个专业排查子 Agent
     */
    private RcaState parallelInvestigateNode(RcaState state, GraphEvent.Listener listener) {
        CompletableFuture<String> lineageFuture = CompletableFuture.supplyAsync(
                () -> runLineageAgent(state), parallelPool);
        CompletableFuture<String> jobLogFuture = CompletableFuture.supplyAsync(
                () -> runJobLogSchemaAgent(state), parallelPool);
        CompletableFuture<String> dirtySliceFuture = CompletableFuture.supplyAsync(
                () -> runDirtyDataProfileAgent(state), parallelPool);

        CompletableFuture.allOf(lineageFuture, jobLogFuture, dirtySliceFuture).join();
        state.setLineageEvidence(lineageFuture.join());
        state.setJobAndSchemaEvidence(jobLogFuture.join());
        state.setDirtyDataEvidence(dirtySliceFuture.join());
        return state;
    }

    private String runLineageAgent(RcaState state) {
        long start = System.currentTimeMillis();
        DqIncidentEvent inc = state.getIncident();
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
            traceService.recordStep(state.getTraceRunId(), 2, "LineageAgent", "TOOL_CALL",
                    "get_upstream_lineage", inc.getTableName(), evidence,
                    0, 0, System.currentTimeMillis() - start, true, null);
            return evidence;
        } catch (Exception e) {
            traceService.recordStep(state.getTraceRunId(), 2, "LineageAgent", "TOOL_CALL",
                    "get_upstream_lineage", inc.getTableName(), null,
                    0, 0, System.currentTimeMillis() - start, false, e.getMessage());
            return "血缘排查失败: " + e.getMessage();
        }
    }

    private String runJobLogSchemaAgent(RcaState state) {
        long start = System.currentTimeMillis();
        DqIncidentEvent inc = state.getIncident();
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
            traceService.recordStep(state.getTraceRunId(), 3, "JobLogSchemaAgent", "TOOL_CALL",
                    "get_recent_job_logs", String.join(",", tables), evidence,
                    0, 0, System.currentTimeMillis() - start, true, null);
            return evidence;
        } catch (Exception e) {
            traceService.recordStep(state.getTraceRunId(), 3, "JobLogSchemaAgent", "TOOL_CALL",
                    "get_recent_job_logs", inc.getTableName(), null,
                    0, 0, System.currentTimeMillis() - start, false, e.getMessage());
            return "任务日志排查失败: " + e.getMessage();
        }
    }

    /**
     * 脏数据切片画像子 Agent：通过 Spring AI Tool Calling 自主调用 MCP 只读 SQL 沙箱下钻定位异常维度
     */
    private String runDirtyDataProfileAgent(RcaState state) {
        long start = System.currentTimeMillis();
        DqIncidentEvent inc = state.getIncident();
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
            recordLlmStep(state.getTraceRunId(), 4, "DirtyDataProfileAgent", userPrompt, finding, response, start);
            return finding;
        } catch (Exception e) {
            traceService.recordStep(state.getTraceRunId(), 4, "DirtyDataProfileAgent", "LLM_THINK",
                    "execute_readonly_sql", userPrompt, null,
                    0, 0, System.currentTimeMillis() - start, false, e.getMessage());
            return "脏数据画像子 Agent 执行失败: " + e.getMessage();
        }
    }

    private RcaState synthesisReportNode(RcaState state, GraphEvent.Listener listener) {
        long start = System.currentTimeMillis();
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
                JsonUtil.toJson(state.getIncident()),
                state.getLineageEvidence(),
                state.getJobAndSchemaEvidence(),
                state.getDirtyDataEvidence(),
                JsonUtil.toJson(state.getSimilarPlaybooks())
        );

        ChatResponse response = chatClientBuilder.build().prompt()
                .system(PromptTemplates.RCA_SYNTHESIS_SYSTEM)
                .user(userPrompt)
                .call()
                .chatResponse();

        String raw = extractText(response);
        RcaReport report = JsonUtil.fromJson(JsonUtil.stripMarkdownCodeFence(raw), RcaReport.class);
        state.setRcaReport(report);

        if (state.getIncident().getIncidentId() != null && report != null) {
            jdbcTemplate.update("""
                    UPDATE dq_incident
                    SET status = 'WAITING_APPROVAL',
                        rca_report_json = CAST(? AS jsonb),
                        confidence = ?
                    WHERE id = ?
                    """, JsonUtil.toJson(report), report.getConfidence(), state.getIncident().getIncidentId());
        }

        recordLlmStep(state.getTraceRunId(), 5, "SynthesisAgent", userPrompt, raw, response, start);
        return state;
    }

    private RcaState dispatchActionNode(RcaState state, GraphEvent.Listener listener) {
        ApprovalDecision approval = state.getApproval();
        if (approval == null || !approval.isApproved()) {
            return state;
        }

        String channel = (approval.getActionChannel() == null || approval.getActionChannel().isBlank())
                ? "webhook" : approval.getActionChannel();

        ActionNotifier notifier = actionNotifiers.stream()
                .filter(n -> n.channelType().equalsIgnoreCase(channel))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.ADAPTER_NOT_FOUND, "通知渠道: " + channel));

        ActionResult actionResult = notifier.dispatch(state.getIncident(), state.getRcaReport(), approval.getComment());
        state.setActionResult(actionResult);

        if (state.getIncident().getIncidentId() != null) {
            jdbcTemplate.update("UPDATE dq_incident SET status = 'RESOLVED', resolved_at = NOW() WHERE id = ?",
                    state.getIncident().getIncidentId());
        }

        traceService.recordStep(state.getTraceRunId(), 6, "ActionDispatchNode", "APPROVAL",
                "notify_" + channel, "approver=" + approval.getApprover(),
                JsonUtil.toJson(actionResult), 0, 0, 20, actionResult.isSuccess(), null);
        return state;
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
