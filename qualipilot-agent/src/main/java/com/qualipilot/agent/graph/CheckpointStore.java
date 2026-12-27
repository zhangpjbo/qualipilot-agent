package com.qualipilot.agent.graph;

import java.util.Optional;

/**
 * Graph 状态机断点存储接口（支撑 Human-in-the-Loop 人工审批中断与恢复）
 */
public interface CheckpointStore {

    void save(String threadId, String workflowType, String nextNode, String status, Object state);

    <S> Optional<CheckpointSnapshot<S>> loadLatest(String threadId, Class<S> stateClass);

    record CheckpointSnapshot<S>(
            String threadId,
            String checkpointId,
            String workflowType,
            String currentNode,
            String status,
            S state
    ) {
    }
}
