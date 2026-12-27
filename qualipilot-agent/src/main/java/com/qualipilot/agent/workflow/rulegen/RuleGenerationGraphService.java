package com.qualipilot.agent.workflow.rulegen;

import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.GraphRepresentation;
import com.alibaba.cloud.ai.graph.KeyStrategyFactory;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.checkpoint.BaseCheckpointSaver;
import com.alibaba.cloud.ai.graph.exception.GraphStateException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.qualipilot.adapter.builtin.jdbc.SafeJdbcSandboxExecutor;
import com.qualipilot.adapter.builtin.jdbc.SafeJdbcSandboxExecutor.ExplainResult;
import com.qualipilot.agent.graph.AlibabaGraphSupport;
import com.qualipilot.agent.graph.GraphEvent;
import com.qualipilot.agent.graph.GraphExecutionResult;
import com.qualipilot.agent.observability.AgentTraceService;
import com.qualipilot.agent.prompt.PromptTemplates;
import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.rag.model.KnowledgeChunk;
import com.qualipilot.rag.service.KnowledgeBaseService;
import com.qualipilot.spi.model.DatasourceConfig;
import com.qualipilot.spi.model.DqDomainModels.ApprovalDecision;
import com.qualipilot.spi.model.DqDomainModels.DqRuleDraft;
import com.qualipilot.spi.model.TableMetadata;
import com.qualipilot.spi.model.TableSummary.ColumnProfile;
import com.qualipilot.spi.provider.DatasourceConfigResolver;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;

/**
 * Workflow A：标准驱动的智能建规 Agent 编排服务（基于官方 Spring AI Alibaba Graph）
 * <p>流转：profile → standard_rag → rule_draft → sql_verify ⇄ self_correct → [interruptBefore("persist_rules")] → persist_rules</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RuleGenerationGraphService {

    private static final String WORKFLOW_TYPE = "RULE_GEN";
    private static final int MAX_SQL_RETRIES = 3;
    private static final int MAX_RECURSION_LIMIT = 15;

    private static final String K_WORKFLOW_TYPE = "workflowType";
    private static final String K_THREAD_ID = "threadId";
    private static final String K_TRACE_RUN_ID = "traceRunId";
    private static final String K_DATASOURCE_ID = "datasourceId";
    private static final String K_TABLE_NAME = "tableName";
    private static final String K_USER_REQ = "userRequirement";
    private static final String K_METADATA = "metadata";
    private static final String K_COLUMN_PROFILES = "columnProfiles";
    private static final String K_MATCHED_STANDARDS = "matchedStandards";
    private static final String K_DRAFT_RULES = "draftRules";
    private static final String K_RETRY_COUNT = "retryCount";
    private static final String K_APPROVAL = "approval";
    private static final String K_SAVED_RULE_IDS = "savedRuleIds";

    private final ChatClient.Builder chatClientBuilder;
    private final DatasourceConfigResolver datasourceResolver;
    private final MetadataProvider metadataProvider;
    private final SafeJdbcSandboxExecutor sandboxExecutor;
    private final KnowledgeBaseService knowledgeBaseService;
    private final BaseCheckpointSaver checkpointSaver;
    private final AgentTraceService traceService;
    private final JdbcTemplate jdbcTemplate;

    /**
     * 启动智能建规工作流（执行至 persist_rules 前通过 Spring AI Alibaba Graph interruptBefore 自动挂起并落库断点）
     */
    public GraphExecutionResult<RuleGenState> startRuleGeneration(Long datasourceId, String tableName,
                                                                  String userRequirement, GraphEvent.Listener listener) {
        String threadId = "rg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String runId = traceService.startRun(threadId, WORKFLOW_TYPE);

        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put(K_WORKFLOW_TYPE, WORKFLOW_TYPE);
        inputs.put(K_THREAD_ID, threadId);
        inputs.put(K_TRACE_RUN_ID, runId);
        inputs.put(K_DATASOURCE_ID, datasourceId);
        inputs.put(K_TABLE_NAME, tableName);
        inputs.put(K_USER_REQ, userRequirement == null ? "" : userRequirement);
        inputs.put(K_DRAFT_RULES, new ArrayList<>());
        inputs.put(K_RETRY_COUNT, 0);
        inputs.put(K_SAVED_RULE_IDS, new ArrayList<>());

        try {
            CompiledGraph compiled = compileGraph(listener);
            GraphExecutionResult<RuleGenState> result = AlibabaGraphSupport.run(
                    compiled, checkpointSaver, WORKFLOW_TYPE, threadId, inputs, null,
                    this::toRuleGenState, listener);
            traceService.finishRun(runId, result.getStatus());
            return result;
        } catch (Exception e) {
            traceService.finishRun(runId, "FAILED");
            throw e;
        }
    }

    /**
     * 人工审批后通过 CompiledGraph.updateState 注入审批意见并恢复断点，写入最终批准的质量规则
     */
    public GraphExecutionResult<RuleGenState> resumeAfterApproval(String threadId, ApprovalDecision decision,
                                                                  GraphEvent.Listener listener) {
        CompiledGraph compiled = compileGraph(listener);
        GraphExecutionResult<RuleGenState> result = AlibabaGraphSupport.resume(
                compiled, checkpointSaver, WORKFLOW_TYPE, threadId,
                Map.of(K_APPROVAL, decision), null, this::toRuleGenState, listener);
        if (result.getState() != null && result.getState().getTraceRunId() != null) {
            traceService.finishRun(result.getState().getTraceRunId(), result.getStatus());
        }
        return result;
    }

    public RuleGenState getLatestState(String threadId) {
        CompiledGraph compiled = compileGraph(null);
        return AlibabaGraphSupport.loadLatestState(compiled, threadId, this::toRuleGenState);
    }

    /**
     * 导出官方 Spring AI Alibaba Graph 生成的 Mermaid 拓扑图
     */
    public String getMermaidDiagram() {
        return buildStateGraph().getGraph(GraphRepresentation.Type.MERMAID, "QualiPilot RuleGen Graph").content();
    }

    private CompiledGraph compileGraph(GraphEvent.Listener listener) {
        return AlibabaGraphSupport.compile(
                buildStateGraph(),
                checkpointSaver,
                MAX_RECURSION_LIMIT,
                WORKFLOW_TYPE,
                listener,
                "persist_rules");
    }

    private StateGraph buildStateGraph() {
        KeyStrategyFactory keyStrategyFactory = AlibabaGraphSupport.replaceKeys(
                K_WORKFLOW_TYPE, K_THREAD_ID, K_TRACE_RUN_ID, K_DATASOURCE_ID, K_TABLE_NAME, K_USER_REQ,
                K_METADATA, K_COLUMN_PROFILES, K_MATCHED_STANDARDS, K_DRAFT_RULES,
                K_RETRY_COUNT, K_APPROVAL, K_SAVED_RULE_IDS);

        try {
            return new StateGraph(WORKFLOW_TYPE, keyStrategyFactory, AlibabaGraphSupport.createStateSerializer())
                    .addNode("profile", node_async(this::profileNode))
                    .addNode("standard_rag", node_async(this::standardRagNode))
                    .addNode("rule_draft", node_async(this::ruleDraftNode))
                    .addNode("sql_verify", node_async(this::sqlVerifyNode))
                    .addNode("self_correct", node_async(this::selfCorrectNode))
                    .addNode("persist_rules", node_async(this::persistRulesNode))
                    .addEdge(StateGraph.START, "profile")
                    .addEdge("profile", "standard_rag")
                    .addEdge("standard_rag", "rule_draft")
                    .addEdge("rule_draft", "sql_verify")
                    .addConditionalEdges("sql_verify",
                            edge_async(this::routeAfterSqlVerify),
                            Map.of(
                                    "self_correct", "self_correct",
                                    "persist_rules", "persist_rules"
                            ))
                    .addEdge("self_correct", "sql_verify")
                    .addEdge("persist_rules", StateGraph.END);
        } catch (GraphStateException e) {
            throw new BizException(ErrorCode.WORKFLOW_STATE_INVALID, "构建智能建规 StateGraph 失败: " + e.getMessage());
        }
    }

    private String routeAfterSqlVerify(OverAllState state) {
        List<DqRuleDraft> drafts = readDraftRules(state);
        int retryCount = AlibabaGraphSupport.readInt(state, K_RETRY_COUNT, 0);
        boolean hasFailed = drafts.stream().anyMatch(r -> !r.isVerified());
        if (hasFailed && retryCount < MAX_SQL_RETRIES) {
            return "self_correct";
        }
        return "persist_rules";
    }

    private Map<String, Object> profileNode(OverAllState state) {
        long start = System.currentTimeMillis();
        Long datasourceId = AlibabaGraphSupport.readLong(state, K_DATASOURCE_ID);
        String tableName = AlibabaGraphSupport.readString(state, K_TABLE_NAME);
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);

        DatasourceConfig ds = datasourceResolver.resolveById(datasourceId);
        TableMetadata meta = metadataProvider.getTableMetadata(ds, tableName);
        List<ColumnProfile> profiles = metadataProvider.profileColumnsMasked(ds, tableName, List.of());

        traceService.recordStep(traceRunId, 1, "RuleGenAgent", "TOOL_CALL",
                "profile_table_masked", tableName,
                "字段数=" + meta.getColumns().size() + ", 估算行数=" + meta.getEstimatedRows(),
                0, 0, System.currentTimeMillis() - start, true, null);
        return Map.of(
                K_METADATA, meta,
                K_COLUMN_PROFILES, profiles
        );
    }

    private Map<String, Object> standardRagNode(OverAllState state) {
        long start = System.currentTimeMillis();
        String tableName = AlibabaGraphSupport.readString(state, K_TABLE_NAME);
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);
        TableMetadata meta = AlibabaGraphSupport.readValue(state, K_METADATA, TableMetadata.class);

        String colQuery = meta.getColumns().stream()
                .map(c -> c.getColumnName() + " " + (c.getComment() == null ? "" : c.getComment()))
                .collect(Collectors.joining(" "));
        String query = tableName + " " + colQuery;

        List<KnowledgeChunk> standards = knowledgeBaseService.hybridSearch("DATA_STANDARD", query, 6);

        traceService.recordStep(traceRunId, 2, "RuleGenAgent", "TOOL_CALL",
                "search_data_standards", query,
                "命中数据标准片段数=" + standards.size(),
                0, 0, System.currentTimeMillis() - start, true, null);
        return Map.of(K_MATCHED_STANDARDS, standards);
    }

    private Map<String, Object> ruleDraftNode(OverAllState state) {
        long start = System.currentTimeMillis();
        String tableName = AlibabaGraphSupport.readString(state, K_TABLE_NAME);
        String userRequirement = AlibabaGraphSupport.readString(state, K_USER_REQ);
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);
        TableMetadata meta = AlibabaGraphSupport.readValue(state, K_METADATA, TableMetadata.class);
        List<ColumnProfile> profiles = AlibabaGraphSupport.readValue(state, K_COLUMN_PROFILES, new TypeReference<>() {
        });
        List<KnowledgeChunk> standards = AlibabaGraphSupport.readValue(state, K_MATCHED_STANDARDS, new TypeReference<>() {
        });

        String userPrompt = """
                目标表名: %s
                用户补充要求: %s

                【表结构元数据】:
                %s

                【脱敏字段画像】:
                %s

                【检索到的企业数据标准】:
                %s
                """.formatted(
                tableName,
                (userRequirement == null || userRequirement.isBlank()) ? "无" : userRequirement,
                JsonUtil.toJson(meta),
                JsonUtil.toJson(profiles),
                JsonUtil.toJson(standards)
        );

        ChatResponse response = chatClientBuilder.build().prompt()
                .system(PromptTemplates.RULE_DRAFT_SYSTEM)
                .user(userPrompt)
                .call()
                .chatResponse();

        String rawContent = extractText(response);
        List<DqRuleDraft> drafts = JsonUtil.fromJson(
                JsonUtil.stripMarkdownCodeFence(rawContent),
                new TypeReference<>() {
                });
        List<DqRuleDraft> safeDrafts = drafts == null ? new ArrayList<>() : drafts;

        recordLlmStep(traceRunId, 3, "RuleDraftAgent", userPrompt, rawContent, response, start);
        return Map.of(K_DRAFT_RULES, safeDrafts);
    }

    private Map<String, Object> sqlVerifyNode(OverAllState state) {
        long start = System.currentTimeMillis();
        Long datasourceId = AlibabaGraphSupport.readLong(state, K_DATASOURCE_ID);
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);
        int retryCount = AlibabaGraphSupport.readInt(state, K_RETRY_COUNT, 0);
        List<DqRuleDraft> drafts = new ArrayList<>(readDraftRules(state));

        DatasourceConfig ds = datasourceResolver.resolveById(datasourceId);
        int passCount = 0;

        for (DqRuleDraft draft : drafts) {
            ExplainResult explain = sandboxExecutor.validateAndExplain(ds, draft.getCheckSql(), false);
            if (!explain.isValid()) {
                draft.setVerified(false);
                draft.setVerifyMessage(explain.getMessage());
                continue;
            }
            try {
                Double metricVal = sandboxExecutor.executeSingleMetric(ds, explain.getSafeSql());
                draft.setCheckSql(explain.getSafeSql());
                draft.setVerified(true);
                draft.setSampleMetricValue(metricVal);
                draft.setVerifyMessage("沙箱校验通过，当前试跑指标值=" + metricVal);
                passCount++;
            } catch (Exception e) {
                draft.setVerified(false);
                draft.setVerifyMessage("SQL 试跑失败: " + e.getMessage());
            }
        }

        traceService.recordStep(traceRunId, 4 + retryCount * 2,
                "SqlSandboxVerifier", "GUARDRAIL", "validate_and_explain_sql",
                "待校验规则数=" + drafts.size(),
                "通过数=" + passCount + "/" + drafts.size(),
                0, 0, System.currentTimeMillis() - start, true, null);
        return Map.of(K_DRAFT_RULES, drafts);
    }

    private Map<String, Object> selfCorrectNode(OverAllState state) {
        long start = System.currentTimeMillis();
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);
        int nextRetry = AlibabaGraphSupport.readInt(state, K_RETRY_COUNT, 0) + 1;
        TableMetadata meta = AlibabaGraphSupport.readValue(state, K_METADATA, TableMetadata.class);
        List<DqRuleDraft> drafts = readDraftRules(state);

        List<DqRuleDraft> failed = drafts.stream().filter(r -> !r.isVerified()).toList();
        List<DqRuleDraft> passed = new ArrayList<>(drafts.stream().filter(DqRuleDraft::isVerified).toList());

        String userPrompt = """
                目标表元数据: %s
                以下规则 SQL 在沙箱验证失败，请逐条修正 checkSql 后返回修正后的 JSON 数组：
                %s
                """.formatted(JsonUtil.toJson(meta), JsonUtil.toJson(failed));

        ChatResponse response = chatClientBuilder.build().prompt()
                .system(PromptTemplates.RULE_SQL_FIX_SYSTEM)
                .user(userPrompt)
                .call()
                .chatResponse();

        String rawContent = extractText(response);
        List<DqRuleDraft> fixed = JsonUtil.fromJson(
                JsonUtil.stripMarkdownCodeFence(rawContent),
                new TypeReference<>() {
                });
        if (fixed != null) {
            passed.addAll(fixed);
        }

        recordLlmStep(traceRunId, 5 + nextRetry * 2,
                "SqlSelfCorrectAgent", userPrompt, rawContent, response, start);
        return Map.of(
                K_RETRY_COUNT, nextRetry,
                K_DRAFT_RULES, passed
        );
    }

    private Map<String, Object> persistRulesNode(OverAllState state) {
        String threadId = AlibabaGraphSupport.readString(state, K_THREAD_ID);
        String traceRunId = AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID);
        Long datasourceId = AlibabaGraphSupport.readLong(state, K_DATASOURCE_ID);
        String tableName = AlibabaGraphSupport.readString(state, K_TABLE_NAME);
        ApprovalDecision approval = AlibabaGraphSupport.readValue(state, K_APPROVAL, ApprovalDecision.class);

        if (approval == null || !approval.isApproved()) {
            log.info("建规工作流未获人工批准，已取消落库 threadId={}", threadId);
            return Map.of(K_SAVED_RULE_IDS, List.of());
        }

        List<DqRuleDraft> allDrafts = readDraftRules(state);
        List<DqRuleDraft> toSave = new ArrayList<>();
        if (approval.getSelectedIndices() != null && !approval.getSelectedIndices().isEmpty()) {
            for (Integer idx : approval.getSelectedIndices()) {
                if (idx >= 0 && idx < allDrafts.size() && allDrafts.get(idx).isVerified()) {
                    toSave.add(allDrafts.get(idx));
                }
            }
        } else {
            allDrafts.stream().filter(DqRuleDraft::isVerified).forEach(toSave::add);
        }

        List<Long> savedIds = new ArrayList<>();
        for (DqRuleDraft draft : toSave) {
            Long id = jdbcTemplate.queryForObject("""
                    INSERT INTO dq_rule (
                        datasource_id, table_name, column_name, rule_name, dimension,
                        check_sql, operator, threshold_json, standard_ref, severity, source, status
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, 'AI_GEN', 'ACTIVE')
                    RETURNING id
                    """, Long.class,
                    datasourceId,
                    tableName,
                    draft.getColumnName(),
                    draft.getRuleName(),
                    draft.getDimension(),
                    draft.getCheckSql(),
                    draft.getOperator(),
                    JsonUtil.toJson(draft.getThreshold() == null ? Map.of() : draft.getThreshold()),
                    draft.getStandardRef(),
                    draft.getSeverity() == null ? "MEDIUM" : draft.getSeverity());
            if (id != null) {
                savedIds.add(id);
            }
        }

        traceService.recordStep(traceRunId, 99, "ApprovalPersistNode", "APPROVAL",
                "persist_rules", "approver=" + approval.getApprover(),
                "已正式生效规则数=" + savedIds.size(), 0, 0, 10, true, null);
        return Map.of(K_SAVED_RULE_IDS, savedIds);
    }

    private List<DqRuleDraft> readDraftRules(OverAllState state) {
        List<DqRuleDraft> drafts = AlibabaGraphSupport.readValue(state, K_DRAFT_RULES, new TypeReference<>() {
        });
        return drafts == null ? List.of() : drafts;
    }

    private RuleGenState toRuleGenState(OverAllState state) {
        List<Long> savedIds = AlibabaGraphSupport.readValue(state, K_SAVED_RULE_IDS, new TypeReference<>() {
        });
        return RuleGenState.builder()
                .threadId(AlibabaGraphSupport.readString(state, K_THREAD_ID))
                .traceRunId(AlibabaGraphSupport.readString(state, K_TRACE_RUN_ID))
                .datasourceId(AlibabaGraphSupport.readLong(state, K_DATASOURCE_ID))
                .tableName(AlibabaGraphSupport.readString(state, K_TABLE_NAME))
                .userRequirement(AlibabaGraphSupport.readString(state, K_USER_REQ))
                .metadata(AlibabaGraphSupport.readValue(state, K_METADATA, TableMetadata.class))
                .columnProfiles(AlibabaGraphSupport.readValue(state, K_COLUMN_PROFILES, new TypeReference<>() {
                }))
                .matchedStandards(AlibabaGraphSupport.readValue(state, K_MATCHED_STANDARDS, new TypeReference<>() {
                }))
                .draftRules(new ArrayList<>(readDraftRules(state)))
                .retryCount(AlibabaGraphSupport.readInt(state, K_RETRY_COUNT, 0))
                .approval(AlibabaGraphSupport.readValue(state, K_APPROVAL, ApprovalDecision.class))
                .savedRuleIds(savedIds == null ? new ArrayList<>() : savedIds)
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
