package com.qualipilot.agent.workflow.rulegen;

import com.fasterxml.jackson.core.type.TypeReference;
import com.qualipilot.adapter.builtin.jdbc.SafeJdbcSandboxExecutor;
import com.qualipilot.adapter.builtin.jdbc.SafeJdbcSandboxExecutor.ExplainResult;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Workflow A：标准驱动的智能建规 Agent 编排服务
 * <p>流转：ProfileNode → StandardRagNode → RuleDraftNode → SqlVerifyNode ⇄ SelfCorrectNode → [HumanApproval 中断] → PersistRuleNode</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RuleGenerationGraphService {

    private static final String WORKFLOW_TYPE = "RULE_GEN";
    private static final int MAX_SQL_RETRIES = 3;

    private final ChatClient.Builder chatClientBuilder;
    private final DatasourceConfigResolver datasourceResolver;
    private final MetadataProvider metadataProvider;
    private final SafeJdbcSandboxExecutor sandboxExecutor;
    private final KnowledgeBaseService knowledgeBaseService;
    private final CheckpointStore checkpointStore;
    private final AgentTraceService traceService;
    private final JdbcTemplate jdbcTemplate;

    /**
     * 启动智能建规工作流（执行至人工审批节点自动挂起并落库断点）
     */
    public ExecutionResult<RuleGenState> startRuleGeneration(Long datasourceId, String tableName,
                                                             String userRequirement, GraphEvent.Listener listener) {
        String threadId = "rg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String runId = traceService.startRun(threadId, WORKFLOW_TYPE);

        RuleGenState initState = RuleGenState.builder()
                .threadId(threadId)
                .traceRunId(runId)
                .datasourceId(datasourceId)
                .tableName(tableName)
                .userRequirement(userRequirement)
                .retryCount(0)
                .build();

        try {
            ExecutionResult<RuleGenState> result = buildGraph().run(threadId, initState, checkpointStore, listener);
            traceService.finishRun(runId, result.getStatus());
            return result;
        } catch (Exception e) {
            traceService.finishRun(runId, "FAILED");
            throw e;
        }
    }

    /**
     * 人工审批后恢复断点，写入最终批准的质量规则
     */
    public ExecutionResult<RuleGenState> resumeAfterApproval(String threadId, ApprovalDecision decision,
                                                             GraphEvent.Listener listener) {
        CheckpointSnapshot<RuleGenState> snapshot = checkpointStore.loadLatest(threadId, RuleGenState.class)
                .orElseThrow(() -> new BizException(ErrorCode.CHECKPOINT_NOT_FOUND, threadId));
        if (!"INTERRUPTED".equals(snapshot.status())) {
            throw new BizException(ErrorCode.WORKFLOW_STATE_INVALID, "当前状态不是待审批挂起态: " + snapshot.status());
        }

        RuleGenState state = snapshot.state();
        state.setApproval(decision);
        ExecutionResult<RuleGenState> result = buildGraph().resume(
                threadId, snapshot.currentNode(), state, checkpointStore, listener);
        if (state.getTraceRunId() != null) {
            traceService.finishRun(state.getTraceRunId(), result.getStatus());
        }
        return result;
    }

    public RuleGenState getLatestState(String threadId) {
        return checkpointStore.loadLatest(threadId, RuleGenState.class)
                .map(CheckpointSnapshot::state)
                .orElseThrow(() -> new BizException(ErrorCode.CHECKPOINT_NOT_FOUND, threadId));
    }

    private StateGraph<RuleGenState> buildGraph() {
        StateGraph<RuleGenState> graph = new StateGraph<>(WORKFLOW_TYPE, "profile", 15);
        graph.addNode("profile", this::profileNode)
                .addNode("standard_rag", this::standardRagNode)
                .addNode("rule_draft", this::ruleDraftNode)
                .addNode("sql_verify", this::sqlVerifyNode)
                .addNode("self_correct", this::selfCorrectNode)
                .addNode("persist_rules", this::persistRulesNode)
                .addEdge("profile", "standard_rag")
                .addEdge("standard_rag", "rule_draft")
                .addEdge("rule_draft", "sql_verify")
                .addConditionalEdge("sql_verify", state -> {
                    boolean hasFailed = state.getDraftRules().stream().anyMatch(r -> !r.isVerified());
                    if (hasFailed && state.getRetryCount() < MAX_SQL_RETRIES) {
                        return "self_correct";
                    }
                    return "persist_rules";
                })
                .addEdge("self_correct", "sql_verify")
                .interruptBefore("persist_rules")
                .addEdge("persist_rules", StateGraph.END);
        return graph;
    }

    private RuleGenState profileNode(RuleGenState state, GraphEvent.Listener listener) {
        long start = System.currentTimeMillis();
        DatasourceConfig ds = datasourceResolver.resolveById(state.getDatasourceId());
        TableMetadata meta = metadataProvider.getTableMetadata(ds, state.getTableName());
        List<ColumnProfile> profiles = metadataProvider.profileColumnsMasked(ds, state.getTableName(), List.of());

        state.setMetadata(meta);
        state.setColumnProfiles(profiles);
        traceService.recordStep(state.getTraceRunId(), 1, "RuleGenAgent", "TOOL_CALL",
                "profile_table_masked", state.getTableName(),
                "字段数=" + meta.getColumns().size() + ", 估算行数=" + meta.getEstimatedRows(),
                0, 0, System.currentTimeMillis() - start, true, null);
        return state;
    }

    private RuleGenState standardRagNode(RuleGenState state, GraphEvent.Listener listener) {
        long start = System.currentTimeMillis();
        String colQuery = state.getMetadata().getColumns().stream()
                .map(c -> c.getColumnName() + " " + (c.getComment() == null ? "" : c.getComment()))
                .collect(Collectors.joining(" "));
        String query = state.getTableName() + " " + colQuery;

        List<KnowledgeChunk> standards = knowledgeBaseService.hybridSearch("DATA_STANDARD", query, 6);
        state.setMatchedStandards(standards);

        traceService.recordStep(state.getTraceRunId(), 2, "RuleGenAgent", "TOOL_CALL",
                "search_data_standards", query,
                "命中数据标准片段数=" + standards.size(),
                0, 0, System.currentTimeMillis() - start, true, null);
        return state;
    }

    private RuleGenState ruleDraftNode(RuleGenState state, GraphEvent.Listener listener) {
        long start = System.currentTimeMillis();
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
                state.getTableName(),
                state.getUserRequirement() == null ? "无" : state.getUserRequirement(),
                JsonUtil.toJson(state.getMetadata()),
                JsonUtil.toJson(state.getColumnProfiles()),
                JsonUtil.toJson(state.getMatchedStandards())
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
        state.setDraftRules(drafts == null ? new ArrayList<>() : drafts);

        recordLlmStep(state.getTraceRunId(), 3, "RuleDraftAgent", userPrompt, rawContent, response, start);
        return state;
    }

    private RuleGenState sqlVerifyNode(RuleGenState state, GraphEvent.Listener listener) {
        long start = System.currentTimeMillis();
        DatasourceConfig ds = datasourceResolver.resolveById(state.getDatasourceId());
        int passCount = 0;

        for (DqRuleDraft draft : state.getDraftRules()) {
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

        traceService.recordStep(state.getTraceRunId(), 4 + state.getRetryCount() * 2,
                "SqlSandboxVerifier", "GUARDRAIL", "validate_and_explain_sql",
                "待校验规则数=" + state.getDraftRules().size(),
                "通过数=" + passCount + "/" + state.getDraftRules().size(),
                0, 0, System.currentTimeMillis() - start, true, null);
        return state;
    }

    private RuleGenState selfCorrectNode(RuleGenState state, GraphEvent.Listener listener) {
        long start = System.currentTimeMillis();
        state.setRetryCount(state.getRetryCount() + 1);

        List<DqRuleDraft> failed = state.getDraftRules().stream().filter(r -> !r.isVerified()).toList();
        List<DqRuleDraft> passed = new ArrayList<>(state.getDraftRules().stream().filter(DqRuleDraft::isVerified).toList());

        String userPrompt = """
                目标表元数据: %s
                以下规则 SQL 在沙箱验证失败，请逐条修正 checkSql 后返回修正后的 JSON 数组：
                %s
                """.formatted(JsonUtil.toJson(state.getMetadata()), JsonUtil.toJson(failed));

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
        state.setDraftRules(passed);

        recordLlmStep(state.getTraceRunId(), 5 + state.getRetryCount() * 2,
                "SqlSelfCorrectAgent", userPrompt, rawContent, response, start);
        return state;
    }

    private RuleGenState persistRulesNode(RuleGenState state, GraphEvent.Listener listener) {
        ApprovalDecision approval = state.getApproval();
        if (approval == null || !approval.isApproved()) {
            log.info("建规工作流未获人工批准，已取消落库 threadId={}", state.getThreadId());
            return state;
        }

        List<DqRuleDraft> allDrafts = state.getDraftRules();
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
                    state.getDatasourceId(),
                    state.getTableName(),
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
        state.setSavedRuleIds(savedIds);
        traceService.recordStep(state.getTraceRunId(), 99, "ApprovalPersistNode", "APPROVAL",
                "persist_rules", "approver=" + approval.getApprover(),
                "已正式生效规则数=" + savedIds.size(), 0, 0, 10, true, null);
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
