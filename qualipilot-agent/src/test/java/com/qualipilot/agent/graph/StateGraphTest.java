package com.qualipilot.agent.graph;

import com.qualipilot.agent.graph.StateGraph.ExecutionResult;
import com.qualipilot.common.exception.BizException;
import lombok.Data;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateGraphTest {

    @Data
    static class DemoState {
        private int retries = 0;
        private boolean verified = false;
        private boolean approved = false;
        private boolean persisted = false;
    }

    /** 内存版 CheckpointStore，用于纯单元测试验证中断与断点恢复 */
    static class InMemoryCheckpointStore implements CheckpointStore {
        private final Map<String, CheckpointSnapshot<Object>> map = new HashMap<>();

        @Override
        public void save(String threadId, String workflowType, String nextNode, String status, Object state) {
            map.put(threadId, new CheckpointSnapshot<>(threadId, "cp-1", workflowType, nextNode, status, state));
        }

        @Override
        @SuppressWarnings("unchecked")
        public <S> Optional<CheckpointSnapshot<S>> loadLatest(String threadId, Class<S> stateClass) {
            CheckpointSnapshot<Object> snap = map.get(threadId);
            if (snap == null) {
                return Optional.empty();
            }
            return Optional.of(new CheckpointSnapshot<>(
                    snap.threadId(), snap.checkpointId(), snap.workflowType(),
                    snap.currentNode(), snap.status(), (S) snap.state()));
        }
    }

    @Test
    @DisplayName("验证条件自愈回环 + Human-in-the-Loop 中断挂起 + 审批断点恢复")
    void shouldSupportSelfCorrectionLoopAndInterruptResume() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        StateGraph<DemoState> graph = new StateGraph<>("TEST_WF", "verify", 10);

        graph.addNode("verify", (s, l) -> {
                    s.setVerified(s.getRetries() >= 2);
                    return s;
                })
                .addNode("fix", (s, l) -> {
                    s.setRetries(s.getRetries() + 1);
                    return s;
                })
                .addNode("persist", (s, l) -> {
                    if (s.isApproved()) {
                        s.setPersisted(true);
                    }
                    return s;
                })
                .addConditionalEdge("verify", s -> s.isVerified() ? "persist" : "fix")
                .addEdge("fix", "verify")
                .interruptBefore("persist")
                .addEdge("persist", StateGraph.END);

        // 1. 首次运行：应自动自愈 2 次后在 persist 节点前挂起
        ExecutionResult<DemoState> paused = graph.run("t-001", new DemoState(), store, null);
        assertEquals("INTERRUPTED", paused.getStatus());
        assertEquals("persist", paused.getCurrentNode());
        assertEquals(2, paused.getState().getRetries());
        assertTrue(paused.getState().isVerified());

        // 2. 注入人工审批意见并恢复断点
        DemoState resumedState = store.loadLatest("t-001", DemoState.class).orElseThrow().state();
        resumedState.setApproved(true);
        ExecutionResult<DemoState> done = graph.resume("t-001", paused.getCurrentNode(), resumedState, store, null);

        assertEquals("COMPLETED", done.getStatus());
        assertTrue(done.getState().isPersisted());
    }

    @Test
    @DisplayName("无限死循环图必须被最大流转次数保护拦截")
    void shouldAbortOnInfiniteGraphLoop() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        StateGraph<DemoState> graph = new StateGraph<>("LOOP_WF", "a", 4);
        graph.addNode("a", (s, l) -> s)
                .addNode("b", (s, l) -> s)
                .addEdge("a", "b")
                .addEdge("b", "a");

        assertThrows(BizException.class, () -> graph.run("t-loop", new DemoState(), store, null));
    }
}
