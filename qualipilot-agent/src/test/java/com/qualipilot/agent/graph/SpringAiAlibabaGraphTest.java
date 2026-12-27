package com.qualipilot.agent.graph;

import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.GraphRepresentation;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.checkpoint.savers.MemorySaver;
import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import lombok.Builder;
import lombok.Data;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpringAiAlibabaGraphTest {

    @Data
    @Builder
    static class DemoRuleState {
        private int retries;
        private boolean verified;
        private boolean approved;
        private boolean persisted;
    }

    @Data
    @Builder
    static class DemoRcaState {
        private String lineage;
        private String jobLog;
        private String dirtySlice;
        private String summary;
        private boolean dispatched;
    }

    @Test
    @DisplayName("Spring AI Alibaba Graph：验证条件自愈回环 + interruptBefore 挂起 + updateState 断点恢复 + SSE 事件流")
    void shouldSupportSelfCorrectionLoopAndInterruptResume() throws Exception {
        MemorySaver saver = new MemorySaver();
        List<GraphEvent> events = new ArrayList<>();

        StateGraph stateGraph = new StateGraph("RULE_GEN_TEST",
                AlibabaGraphSupport.replaceKeys("retries", "verified", "approved", "persisted"),
                AlibabaGraphSupport.createStateSerializer())
                .addNode("verify", node_async(state -> {
                    int retries = AlibabaGraphSupport.readInt(state, "retries", 0);
                    return Map.of("verified", retries >= 2);
                }))
                .addNode("fix", node_async(state -> {
                    int retries = AlibabaGraphSupport.readInt(state, "retries", 0);
                    return Map.of("retries", retries + 1);
                }))
                .addNode("persist", node_async(state -> {
                    Boolean approved = AlibabaGraphSupport.readValue(state, "approved", Boolean.class);
                    return Map.of("persisted", Boolean.TRUE.equals(approved));
                }))
                .addEdge(StateGraph.START, "verify")
                .addConditionalEdges("verify",
                        edge_async(state -> Boolean.TRUE.equals(AlibabaGraphSupport.readValue(state, "verified", Boolean.class))
                                ? "persist" : "fix"),
                        Map.of("persist", "persist", "fix", "fix"))
                .addEdge("fix", "verify")
                .addEdge("persist", StateGraph.END);

        CompiledGraph compiled = AlibabaGraphSupport.compile(
                stateGraph, saver, 12, "RULE_GEN_TEST", events::add, "persist");

        // 1. 首次运行：自动自愈 2 次后在 persist 前挂起
        GraphExecutionResult<DemoRuleState> paused = AlibabaGraphSupport.run(
                compiled, saver, "RULE_GEN_TEST", "t-001",
                Map.of("retries", 0, "verified", false, "approved", false, "persisted", false),
                null, this::toDemoRuleState, events::add);

        assertEquals("INTERRUPTED", paused.getStatus());
        assertEquals("persist", paused.getCurrentNode());
        assertEquals(2, paused.getState().getRetries());
        assertTrue(paused.getState().isVerified());
        assertTrue(events.stream().anyMatch(e -> "INTERRUPTED".equals(e.getEventType())));

        // 2. 注入人工审批意见并恢复断点
        GraphExecutionResult<DemoRuleState> done = AlibabaGraphSupport.resume(
                compiled, saver, "RULE_GEN_TEST", "t-001",
                Map.of("approved", true),
                null, this::toDemoRuleState, events::add);

        assertEquals("COMPLETED", done.getStatus());
        assertTrue(done.getState().isPersisted());
        assertTrue(events.stream().anyMatch(e -> "COMPLETED".equals(e.getEventType())));
    }

    @Test
    @DisplayName("Spring AI Alibaba Graph：验证原生三路并行 Fan-Out / Fan-In 汇总 + 挂起审批恢复")
    void shouldSupportNativeParallelFanOutFanInAndResume() throws Exception {
        MemorySaver saver = new MemorySaver();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<String> branches = List.of("lineage_agent", "job_log_agent", "dirty_data_agent");
            StateGraph stateGraph = new StateGraph("RCA_TEST",
                    AlibabaGraphSupport.replaceKeys("lineage", "jobLog", "dirtySlice", "summary", "approved", "dispatched"),
                    AlibabaGraphSupport.createStateSerializer())
                    .addNode("planner", node_async(state -> Map.of()))
                    .addNode("lineage_agent", node_async(state -> Map.of("lineage", "upstream=ods_order_raw")))
                    .addNode("job_log_agent", node_async(state -> Map.of("jobLog", "job_truncation_detected")))
                    .addNode("dirty_data_agent", node_async(state -> Map.of("dirtySlice", "channel=app_v3")))
                    .addNode("synthesis", node_async(state -> Map.of("summary",
                            AlibabaGraphSupport.readString(state, "lineage") + "|"
                                    + AlibabaGraphSupport.readString(state, "jobLog") + "|"
                                    + AlibabaGraphSupport.readString(state, "dirtySlice"))))
                    .addNode("dispatch", node_async(state -> {
                        Boolean approved = AlibabaGraphSupport.readValue(state, "approved", Boolean.class);
                        return Map.of("dispatched", Boolean.TRUE.equals(approved));
                    }))
                    .addEdge(StateGraph.START, "planner")
                    .addEdge("planner", branches)
                    .addEdge(branches, "synthesis")
                    .addEdge("synthesis", "dispatch")
                    .addEdge("dispatch", StateGraph.END);

            // 验证官方 Mermaid 拓扑图生成
            String mermaid = stateGraph.getGraph(GraphRepresentation.Type.MERMAID, "RCA Parallel Graph").content();
            assertNotNull(mermaid);
            assertTrue(mermaid.contains("lineage_agent"));
            assertTrue(mermaid.contains("synthesis"));

            CompiledGraph compiled = AlibabaGraphSupport.compile(
                    stateGraph, saver, 10, "RCA_TEST", null, "dispatch");

            GraphExecutionResult<DemoRcaState> paused = AlibabaGraphSupport.run(
                    compiled, saver, "RCA_TEST", "rca-001",
                    Map.of("approved", false, "dispatched", false),
                    pool, this::toDemoRcaState, null);

            assertEquals("INTERRUPTED", paused.getStatus());
            assertEquals("dispatch", paused.getCurrentNode());
            assertEquals("upstream=ods_order_raw|job_truncation_detected|channel=app_v3",
                    paused.getState().getSummary());

            GraphExecutionResult<DemoRcaState> done = AlibabaGraphSupport.resume(
                    compiled, saver, "RCA_TEST", "rca-001",
                    Map.of("approved", true),
                    pool, this::toDemoRcaState, null);

            assertEquals("COMPLETED", done.getStatus());
            assertTrue(done.getState().isDispatched());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("Spring AI Alibaba Graph：无限死循环图必须被 recursionLimit 熔断并映射为 AGENT_LOOP_LIMIT_EXCEEDED")
    void shouldAbortOnInfiniteGraphLoop() throws Exception {
        MemorySaver saver = new MemorySaver();
        StateGraph stateGraph = new StateGraph("LOOP_WF",
                AlibabaGraphSupport.replaceKeys("count"),
                AlibabaGraphSupport.createStateSerializer())
                .addNode("a", node_async(state -> Map.of("count", AlibabaGraphSupport.readInt(state, "count", 0) + 1)))
                .addNode("b", node_async(state -> Map.of("count", AlibabaGraphSupport.readInt(state, "count", 0) + 1)))
                .addEdge(StateGraph.START, "a")
                .addEdge("a", "b")
                .addEdge("b", "a");

        CompiledGraph compiled = AlibabaGraphSupport.compile(stateGraph, saver, 4, "LOOP_WF", null);

        BizException ex = assertThrows(BizException.class, () ->
                AlibabaGraphSupport.run(compiled, saver, "LOOP_WF", "t-loop",
                        Map.of("count", 0), null, state -> state, null));
        assertEquals(ErrorCode.AGENT_LOOP_LIMIT_EXCEEDED.getCode(), ex.getCode());
    }

    private DemoRuleState toDemoRuleState(OverAllState state) {
        return DemoRuleState.builder()
                .retries(AlibabaGraphSupport.readInt(state, "retries", 0))
                .verified(Boolean.TRUE.equals(AlibabaGraphSupport.readValue(state, "verified", Boolean.class)))
                .approved(Boolean.TRUE.equals(AlibabaGraphSupport.readValue(state, "approved", Boolean.class)))
                .persisted(Boolean.TRUE.equals(AlibabaGraphSupport.readValue(state, "persisted", Boolean.class)))
                .build();
    }

    private DemoRcaState toDemoRcaState(OverAllState state) {
        return DemoRcaState.builder()
                .lineage(AlibabaGraphSupport.readString(state, "lineage"))
                .jobLog(AlibabaGraphSupport.readString(state, "jobLog"))
                .dirtySlice(AlibabaGraphSupport.readString(state, "dirtySlice"))
                .summary(AlibabaGraphSupport.readString(state, "summary"))
                .dispatched(Boolean.TRUE.equals(AlibabaGraphSupport.readValue(state, "dispatched", Boolean.class)))
                .build();
    }
}
