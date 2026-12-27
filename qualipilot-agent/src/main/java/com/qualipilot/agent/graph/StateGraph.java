package com.qualipilot.agent.graph;

import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 轻量级 Agent StateGraph 编排引擎
 * <p>特性：有向图节点编排、条件路由与自愈回环、最大步数保护、Human-in-the-Loop 中断与 Checkpointer 断点恢复、SSE 事件流。</p>
 */
@Slf4j
public class StateGraph<S> {

    public static final String END = "__END__";

    private final String workflowType;
    private final String entryNode;
    private final int maxTransitions;
    private final Map<String, NodeAction<S>> nodes = new HashMap<>();
    private final Map<String, Function<S, String>> transitions = new HashMap<>();
    private final Set<String> interruptBeforeNodes = new HashSet<>();

    public StateGraph(String workflowType, String entryNode, int maxTransitions) {
        this.workflowType = workflowType;
        this.entryNode = entryNode;
        this.maxTransitions = maxTransitions;
    }

    public StateGraph<S> addNode(String name, NodeAction<S> action) {
        nodes.put(name, action);
        return this;
    }

    public StateGraph<S> addEdge(String from, String to) {
        transitions.put(from, state -> to);
        return this;
    }

    public StateGraph<S> addConditionalEdge(String from, Function<S, String> router) {
        transitions.put(from, router);
        return this;
    }

    public StateGraph<S> interruptBefore(String nodeName) {
        interruptBeforeNodes.add(nodeName);
        return this;
    }

    public ExecutionResult<S> run(String threadId, S initialState, CheckpointStore store, GraphEvent.Listener listener) {
        return runFromNode(threadId, entryNode, initialState, store, listener, false);
    }

    public ExecutionResult<S> resume(String threadId, String resumeNode, S resumedState,
                                     CheckpointStore store, GraphEvent.Listener listener) {
        return runFromNode(threadId, resumeNode, resumedState, store, listener, true);
    }

    private ExecutionResult<S> runFromNode(String threadId, String startNode, S state,
                                           CheckpointStore store, GraphEvent.Listener listener, boolean skipFirstInterrupt) {
        String current = startNode;
        boolean skipInterruptOnce = skipFirstInterrupt;
        int steps = 0;

        while (current != null && !END.equals(current)) {
            if (++steps > maxTransitions) {
                throw new BizException(ErrorCode.AGENT_LOOP_LIMIT_EXCEEDED,
                        "Graph 状态机超过最大流转次数(" + maxTransitions + ")");
            }

            if (interruptBeforeNodes.contains(current) && !skipInterruptOnce) {
                store.save(threadId, workflowType, current, "INTERRUPTED", state);
                emit(listener, threadId, current, "INTERRUPTED", "工作流已挂起，等待人工审批确认", state);
                return ExecutionResult.<S>builder()
                        .threadId(threadId)
                        .status("INTERRUPTED")
                        .currentNode(current)
                        .state(state)
                        .build();
            }
            skipInterruptOnce = false;

            NodeAction<S> action = nodes.get(current);
            if (action == null) {
                throw new BizException(ErrorCode.WORKFLOW_STATE_INVALID, "未注册的 Graph 节点: " + current);
            }

            emit(listener, threadId, current, "NODE_START", "开始执行节点: " + current, null);
            try {
                state = action.execute(state, listener);
                store.save(threadId, workflowType, current, "RUNNING", state);
                emit(listener, threadId, current, "NODE_END", "节点执行完成: " + current, null);
            } catch (Exception e) {
                log.error("Graph 节点执行异常 workflow={}, threadId={}, node={}", workflowType, threadId, current, e);
                store.save(threadId, workflowType, current, "FAILED", state);
                emit(listener, threadId, current, "ERROR", "节点异常: " + e.getMessage(), null);
                throw e;
            }

            Function<S, String> router = transitions.get(current);
            current = (router == null) ? END : router.apply(state);
        }

        store.save(threadId, workflowType, END, "COMPLETED", state);
        emit(listener, threadId, END, "COMPLETED", "工作流执行完成", state);
        return ExecutionResult.<S>builder()
                .threadId(threadId)
                .status("COMPLETED")
                .currentNode(END)
                .state(state)
                .build();
    }

    private void emit(GraphEvent.Listener listener, String threadId, String node, String type, String msg, Object payload) {
        if (listener == null) {
            return;
        }
        listener.onEvent(GraphEvent.builder()
                .threadId(threadId)
                .workflowType(workflowType)
                .nodeName(node)
                .eventType(type)
                .message(msg)
                .payload(payload)
                .timestamp(OffsetDateTime.now())
                .build());
    }

    @FunctionalInterface
    public interface NodeAction<S> {
        S execute(S state, GraphEvent.Listener listener);
    }

    @Data
    @Builder
    @AllArgsConstructor
    public static class ExecutionResult<S> {
        private String threadId;
        private String status;
        private String currentNode;
        private S state;
    }
}
