package com.qualipilot.agent.graph;

import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.checkpoint.Checkpoint;
import com.alibaba.cloud.ai.graph.checkpoint.savers.MemorySaver;
import com.fasterxml.jackson.core.type.TypeReference;
import com.qualipilot.common.util.JsonUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

/**
 * 基于 PostgreSQL JSONB 的 Spring AI Alibaba Graph {@link com.alibaba.cloud.ai.graph.checkpoint.BaseCheckpointSaver} 实现
 * <p>复用现有 Flyway {@code agent_checkpoint} 表持久化断点，支撑 Human-in-the-Loop 人工审批挂起与跨重启恢复。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PostgresCheckpointSaver extends MemorySaver {

    private final JdbcTemplate jdbcTemplate;

    @Override
    protected LinkedList<Checkpoint> loadedCheckpoints(RunnableConfig config, LinkedList<Checkpoint> checkpoints) {
        if (!checkpoints.isEmpty()) {
            return checkpoints;
        }
        String threadId = config.threadId().orElse(THREAD_ID_DEFAULT);
        String sql = """
                SELECT checkpoint_id, current_node, state_json::text AS state_text
                FROM agent_checkpoint
                WHERE thread_id = ?
                ORDER BY created_at DESC, checkpoint_id DESC
                """;
        List<Checkpoint> rows = jdbcTemplate.query(sql, (rs, rowNum) -> {
            String checkpointId = rs.getString("checkpoint_id");
            String currentNode = rs.getString("current_node");
            Map<String, Object> envelope = JsonUtil.fromJson(
                    rs.getString("state_text"),
                    new TypeReference<>() {
                    });
            return deserializeCheckpoint(checkpointId, currentNode, envelope);
        }, threadId);
        // MemorySaver 约定头部（index 0）为最新断点（push / peek），ORDER BY created_at DESC 顺序 add 即可对齐
        checkpoints.addAll(rows);
        return checkpoints;
    }

    @Override
    protected void insertedCheckpoint(RunnableConfig config, LinkedList<Checkpoint> checkpoints, Checkpoint checkpoint) {
        upsertCheckpoint(config, checkpoint, resolveStatus(checkpoint));
    }

    @Override
    protected void updatedCheckpoint(RunnableConfig config, LinkedList<Checkpoint> checkpoints, Checkpoint checkpoint) {
        upsertCheckpoint(config, checkpoint, resolveStatus(checkpoint));
    }

    /**
     * 显式更新指定线程最新断点状态（如进入人工审批挂起态 INTERRUPTED）
     */
    public void markLatestStatus(String threadId, String status) {
        jdbcTemplate.update("""
                UPDATE agent_checkpoint
                SET status = ?
                WHERE thread_id = ?
                  AND checkpoint_id = (
                      SELECT checkpoint_id FROM agent_checkpoint
                      WHERE thread_id = ?
                      ORDER BY created_at DESC, checkpoint_id DESC
                      LIMIT 1
                  )
                """, status, threadId, threadId);
    }

    private void upsertCheckpoint(RunnableConfig config, Checkpoint checkpoint, String status) {
        String threadId = config.threadId().orElse(THREAD_ID_DEFAULT);
        Map<String, Object> stateData = checkpoint.getState() == null ? Map.of() : checkpoint.getState();
        String workflowType = String.valueOf(stateData.getOrDefault("workflowType", "GRAPH"));
        String nextNode = checkpoint.getNextNodeId() == null ? StateGraph.END : checkpoint.getNextNodeId();

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("nodeId", checkpoint.getNodeId());
        envelope.put("nextNodeId", checkpoint.getNextNodeId());
        envelope.put("state", stateData);

        String stateJson = JsonUtil.toJson(envelope);
        jdbcTemplate.update("""
                INSERT INTO agent_checkpoint (thread_id, checkpoint_id, workflow_type, current_node, status, state_json)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb))
                ON CONFLICT (thread_id, checkpoint_id) DO UPDATE
                SET current_node = EXCLUDED.current_node,
                    status       = EXCLUDED.status,
                    state_json   = EXCLUDED.state_json
                """, threadId, checkpoint.getId(), workflowType, nextNode, status, stateJson);
    }

    @SuppressWarnings("unchecked")
    private Checkpoint deserializeCheckpoint(String checkpointId, String fallbackNextNode, Map<String, Object> envelope) {
        if (envelope == null) {
            return Checkpoint.builder()
                    .id(checkpointId)
                    .nextNodeId(fallbackNextNode)
                    .state(Map.of())
                    .build();
        }
        String nodeId = envelope.get("nodeId") == null ? null : String.valueOf(envelope.get("nodeId"));
        String nextNodeId = envelope.get("nextNodeId") == null
                ? fallbackNextNode
                : String.valueOf(envelope.get("nextNodeId"));
        Map<String, Object> stateMap = envelope.get("state") instanceof Map<?, ?> raw
                ? (Map<String, Object>) raw
                : envelope;
        return Checkpoint.builder()
                .id(checkpointId)
                .nodeId(nodeId)
                .nextNodeId(nextNodeId)
                .state(stateMap)
                .build();
    }

    private String resolveStatus(Checkpoint checkpoint) {
        String next = checkpoint.getNextNodeId();
        if (next == null || StateGraph.END.equals(next)) {
            return "COMPLETED";
        }
        return "RUNNING";
    }
}
