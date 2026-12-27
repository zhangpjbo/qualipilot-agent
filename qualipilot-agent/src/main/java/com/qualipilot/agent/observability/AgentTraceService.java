package com.qualipilot.agent.observability;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Agent 全链路可观测追踪服务（记录每次推理、工具调用耗时与 Token 成本）
 */
@Service
@RequiredArgsConstructor
public class AgentTraceService {

    private final JdbcTemplate jdbcTemplate;

    public String startRun(String threadId, String workflowType) {
        String runId = "run_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbcTemplate.update("""
                INSERT INTO agent_trace_run (run_id, thread_id, workflow_type, status, started_at)
                VALUES (?, ?, ?, 'RUNNING', NOW())
                """, runId, threadId, workflowType);
        return runId;
    }

    public void recordStep(String runId, int stepIndex, String agentName, String stepType,
                           String toolName, String inputSummary, String outputSummary,
                           int promptTokens, int completionTokens, long latencyMs,
                           boolean success, String errorMessage) {
        int totalTokens = Math.max(0, promptTokens) + Math.max(0, completionTokens);
        jdbcTemplate.update("""
                INSERT INTO agent_trace_step (
                    run_id, step_index, agent_name, step_type, tool_name,
                    input_summary, output_summary, tokens_used, latency_ms, success, error_message
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                runId, stepIndex, agentName, stepType, toolName,
                truncate(inputSummary, 1000), truncate(outputSummary, 1500),
                totalTokens, (int) latencyMs, success, truncate(errorMessage, 500));

        jdbcTemplate.update("""
                UPDATE agent_trace_run
                SET total_steps = total_steps + 1,
                    prompt_tokens = prompt_tokens + ?,
                    completion_tokens = completion_tokens + ?,
                    total_latency_ms = total_latency_ms + ?
                WHERE run_id = ?
                """, Math.max(0, promptTokens), Math.max(0, completionTokens), latencyMs, runId);
    }

    public void finishRun(String runId, String status) {
        jdbcTemplate.update("""
                UPDATE agent_trace_run SET status = ?, finished_at = NOW() WHERE run_id = ?
                """, status, runId);
    }

    public List<TraceRunView> listRecentRuns(int limit) {
        String sql = """
                SELECT run_id, thread_id, workflow_type, status, total_steps,
                       prompt_tokens, completion_tokens, total_latency_ms, started_at, finished_at
                FROM agent_trace_run
                ORDER BY started_at DESC
                LIMIT ?
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> TraceRunView.builder()
                .runId(rs.getString("run_id"))
                .threadId(rs.getString("thread_id"))
                .workflowType(rs.getString("workflow_type"))
                .status(rs.getString("status"))
                .totalSteps(rs.getInt("total_steps"))
                .promptTokens(rs.getInt("prompt_tokens"))
                .completionTokens(rs.getInt("completion_tokens"))
                .totalLatencyMs(rs.getLong("total_latency_ms"))
                .startedAt(rs.getObject("started_at", OffsetDateTime.class))
                .finishedAt(rs.getObject("finished_at", OffsetDateTime.class))
                .build(), Math.min(Math.max(limit, 1), 100));
    }

    public List<TraceStepView> listStepsByRunId(String runId) {
        String sql = """
                SELECT step_index, agent_name, step_type, tool_name, input_summary, output_summary,
                       tokens_used, latency_ms, success, error_message, created_at
                FROM agent_trace_step
                WHERE run_id = ?
                ORDER BY step_index ASC, id ASC
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> TraceStepView.builder()
                .stepIndex(rs.getInt("step_index"))
                .agentName(rs.getString("agent_name"))
                .stepType(rs.getString("step_type"))
                .toolName(rs.getString("tool_name"))
                .inputSummary(rs.getString("input_summary"))
                .outputSummary(rs.getString("output_summary"))
                .tokensUsed(rs.getInt("tokens_used"))
                .latencyMs(rs.getInt("latency_ms"))
                .success(rs.getBoolean("success"))
                .errorMessage(rs.getString("error_message"))
                .createdAt(rs.getObject("created_at", OffsetDateTime.class))
                .build(), runId);
    }

    private String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s;
        }
        return s.substring(0, maxLen) + "...";
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TraceRunView {
        private String runId;
        private String threadId;
        private String workflowType;
        private String status;
        private int totalSteps;
        private int promptTokens;
        private int completionTokens;
        private long totalLatencyMs;
        private OffsetDateTime startedAt;
        private OffsetDateTime finishedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TraceStepView {
        private int stepIndex;
        private String agentName;
        private String stepType;
        private String toolName;
        private String inputSummary;
        private String outputSummary;
        private int tokensUsed;
        private int latencyMs;
        private boolean success;
        private String errorMessage;
        private OffsetDateTime createdAt;
    }
}
