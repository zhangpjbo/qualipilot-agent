package com.qualipilot.agent.graph;

import com.alibaba.cloud.ai.graph.CompileConfig;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.GraphLifecycleListener;
import com.alibaba.cloud.ai.graph.KeyStrategy;
import com.alibaba.cloud.ai.graph.KeyStrategyFactory;
import com.alibaba.cloud.ai.graph.KeyStrategyFactoryBuilder;
import com.alibaba.cloud.ai.graph.NodeOutput;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.checkpoint.BaseCheckpointSaver;
import com.alibaba.cloud.ai.graph.checkpoint.config.SaverConfig;
import com.alibaba.cloud.ai.graph.exception.GraphStateException;
import com.alibaba.cloud.ai.graph.serializer.StateSerializer;
import com.alibaba.cloud.ai.graph.serializer.plain_text.jackson.SpringAIJacksonStateSerializer;
import com.alibaba.cloud.ai.graph.state.StateSnapshot;
import com.alibaba.cloud.ai.graph.state.strategy.ReplaceStrategy;
import com.fasterxml.jackson.core.type.TypeReference;
import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import com.qualipilot.common.util.JsonUtil;
import lombok.extern.slf4j.Slf4j;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Function;

/**
 * Spring AI Alibaba Graph 执行与事件桥接工具
 * <p>封装 StateSerializer（兼容 JavaTime）、GraphLifecycleListener → SSE GraphEvent 转换、
 * Human-in-the-Loop 挂起/恢复以及最大递归步数熔断异常映射。</p>
 */
@Slf4j
public final class AlibabaGraphSupport {

    private AlibabaGraphSupport() {
    }

    /**
     * 创建带 JavaTimeModule 的 Jackson StateSerializer（复制 ObjectMapper 避免污染全局单例）
     */
    public static StateSerializer createStateSerializer() {
        return new SpringAIJacksonStateSerializer(OverAllState::new, JsonUtil.mapper().copy());
    }

    /**
     * 按 ReplaceStrategy 批量注册 OverAllState 键策略
     */
    public static KeyStrategyFactory replaceKeys(String... keys) {
        KeyStrategyFactoryBuilder builder = new KeyStrategyFactoryBuilder()
                .defaultStrategy(new ReplaceStrategy());
        for (String key : keys) {
            builder.addStrategy(key, new ReplaceStrategy());
        }
        return builder.build();
    }

    /**
     * 编译 Spring AI Alibaba StateGraph（统一挂载 Checkpointer、interruptBefore、递归步数上限与生命周期监听器）
     */
    public static CompiledGraph compile(StateGraph stateGraph,
                                        BaseCheckpointSaver checkpointSaver,
                                        int recursionLimit,
                                        String workflowType,
                                        GraphEvent.Listener eventListener,
                                        String... interruptBeforeNodes) {
        try {
            CompileConfig.Builder builder = CompileConfig.builder()
                    .saverConfig(SaverConfig.builder().register(checkpointSaver).build())
                    .recursionLimit(recursionLimit)
                    .releaseThread(false);

            if (interruptBeforeNodes != null && interruptBeforeNodes.length > 0) {
                builder.interruptBefore(interruptBeforeNodes);
            }
            if (eventListener != null) {
                builder.withLifecycleListener(toLifecycleListener(workflowType, eventListener));
            }
            return stateGraph.compile(builder.build());
        } catch (GraphStateException e) {
            throw new BizException(ErrorCode.WORKFLOW_STATE_INVALID, "编译 Spring AI Alibaba Graph 失败: " + e.getMessage());
        }
    }

    /**
     * 首次运行 CompiledGraph，直至完成或命中 interruptBefore 挂起
     */
    public static <S> GraphExecutionResult<S> run(CompiledGraph compiledGraph,
                                                  BaseCheckpointSaver checkpointSaver,
                                                  String workflowType,
                                                  String threadId,
                                                  Map<String, Object> inputs,
                                                  Executor parallelExecutor,
                                                  Function<OverAllState, S> stateMapper,
                                                  GraphEvent.Listener listener) {
        RunnableConfig.Builder cfgBuilder = RunnableConfig.builder().threadId(threadId);
        if (parallelExecutor != null) {
            cfgBuilder.defaultParallelExecutor(parallelExecutor);
        }
        RunnableConfig config = cfgBuilder.build();
        return executeAndCollect(compiledGraph, checkpointSaver, workflowType, threadId, inputs, config, stateMapper, listener);
    }

    /**
     * 人工审批后更新断点状态并恢复执行挂起的 CompiledGraph
     */
    public static <S> GraphExecutionResult<S> resume(CompiledGraph compiledGraph,
                                                     BaseCheckpointSaver checkpointSaver,
                                                     String workflowType,
                                                     String threadId,
                                                     Map<String, Object> stateUpdates,
                                                     Executor parallelExecutor,
                                                     Function<OverAllState, S> stateMapper,
                                                     GraphEvent.Listener listener) {
        RunnableConfig.Builder baseBuilder = RunnableConfig.builder().threadId(threadId);
        if (parallelExecutor != null) {
            baseBuilder.defaultParallelExecutor(parallelExecutor);
        }
        RunnableConfig baseConfig = baseBuilder.build();

        StateSnapshot currentSnapshot = compiledGraph.stateOf(baseConfig)
                .orElseThrow(() -> new BizException(ErrorCode.CHECKPOINT_NOT_FOUND, threadId));
        String pendingNext = currentSnapshot.next();
        if (pendingNext == null || StateGraph.END.equals(pendingNext)) {
            throw new BizException(ErrorCode.WORKFLOW_STATE_INVALID, "当前工作流已结束，无法恢复审批: " + threadId);
        }

        RunnableConfig updatedConfig;
        try {
            updatedConfig = compiledGraph.updateState(baseConfig, stateUpdates);
        } catch (Exception e) {
            throw new BizException(ErrorCode.WORKFLOW_STATE_INVALID, "更新断点状态失败: " + e.getMessage());
        }
        if (parallelExecutor != null) {
            updatedConfig = RunnableConfig.builder(updatedConfig)
                    .defaultParallelExecutor(parallelExecutor)
                    .build();
        }
        return executeAndCollect(compiledGraph, checkpointSaver, workflowType, threadId, Map.of(), updatedConfig, stateMapper, listener);
    }

    /**
     * 读取指定线程的最新状态快照
     */
    public static <S> S loadLatestState(CompiledGraph compiledGraph,
                                        String threadId,
                                        Function<OverAllState, S> stateMapper) {
        RunnableConfig config = RunnableConfig.builder().threadId(threadId).build();
        StateSnapshot snapshot = compiledGraph.stateOf(config)
                .orElseThrow(() -> new BizException(ErrorCode.CHECKPOINT_NOT_FOUND, threadId));
        return stateMapper.apply(snapshot.state());
    }

    /**
     * 从 OverAllState 安全读取并转换强类型对象（兼容内存对象与 JSONB 反序列化后的 LinkedHashMap）
     */
    public static <T> T readValue(OverAllState state, String key, Class<T> targetClass) {
        Object raw = state.value(key).orElse(null);
        if (raw == null) {
            return null;
        }
        if (targetClass.isInstance(raw)) {
            return targetClass.cast(raw);
        }
        return JsonUtil.mapper().convertValue(raw, targetClass);
    }

    public static <T> T readValue(OverAllState state, String key, TypeReference<T> typeRef) {
        Object raw = state.value(key).orElse(null);
        if (raw == null) {
            return null;
        }
        return JsonUtil.mapper().convertValue(raw, typeRef);
    }

    public static int readInt(OverAllState state, String key, int defaultVal) {
        Object raw = state.value(key).orElse(null);
        if (raw == null) {
            return defaultVal;
        }
        if (raw instanceof Number num) {
            return num.intValue();
        }
        return Integer.parseInt(String.valueOf(raw));
    }

    public static Long readLong(OverAllState state, String key) {
        Object raw = state.value(key).orElse(null);
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number num) {
            return num.longValue();
        }
        return Long.parseLong(String.valueOf(raw));
    }

    public static String readString(OverAllState state, String key) {
        Object raw = state.value(key).orElse(null);
        return raw == null ? null : String.valueOf(raw);
    }

    private static <S> GraphExecutionResult<S> executeAndCollect(CompiledGraph compiledGraph,
                                                                 BaseCheckpointSaver checkpointSaver,
                                                                 String workflowType,
                                                                 String threadId,
                                                                 Map<String, Object> inputs,
                                                                 RunnableConfig runConfig,
                                                                 Function<OverAllState, S> stateMapper,
                                                                 GraphEvent.Listener listener) {
        List<NodeOutput> outputs;
        try {
            outputs = compiledGraph.stream(inputs, runConfig).collectList().block();
        } catch (Exception e) {
            Throwable cause = unwrap(e);
            if (isMaxIterationsError(cause)) {
                throw new BizException(ErrorCode.AGENT_LOOP_LIMIT_EXCEEDED,
                        "Spring AI Alibaba Graph 超过最大递归流转步数限制: " + cause.getMessage());
            }
            if (cause instanceof BizException biz) {
                throw biz;
            }
            throw new BizException(ErrorCode.WORKFLOW_STATE_INVALID,
                    "Graph 执行异常: " + (cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage()));
        }

        RunnableConfig lookupConfig = RunnableConfig.builder().threadId(threadId).build();
        StateSnapshot latestSnapshot = compiledGraph.stateOf(lookupConfig).orElse(null);

        OverAllState finalOverAllState;
        if (latestSnapshot != null && latestSnapshot.state() != null) {
            finalOverAllState = latestSnapshot.state();
        } else if (outputs != null && !outputs.isEmpty()) {
            finalOverAllState = outputs.get(outputs.size() - 1).state();
        } else {
            finalOverAllState = new OverAllState(inputs);
        }

        S typedState = stateMapper.apply(finalOverAllState);
        String nextNode = latestSnapshot == null ? StateGraph.END : latestSnapshot.next();
        boolean notFinished = nextNode != null && !StateGraph.END.equals(nextNode);

        if (notFinished) {
            boolean expectedInterrupt = isConfiguredInterrupt(compiledGraph, latestSnapshot, nextNode);
            if (!expectedInterrupt) {
                if (checkpointSaver instanceof PostgresCheckpointSaver pgSaver) {
                    pgSaver.markLatestStatus(threadId, "FAILED");
                }
                String msg = "Spring AI Alibaba Graph 超过最大递归流转步数限制("
                        + compiledGraph.getMaxIterations() + ")，已强制熔断于节点: " + nextNode;
                emit(listener, threadId, workflowType, nextNode, "ERROR", msg, null);
                throw new BizException(ErrorCode.AGENT_LOOP_LIMIT_EXCEEDED, msg);
            }
            if (checkpointSaver instanceof PostgresCheckpointSaver pgSaver) {
                pgSaver.markLatestStatus(threadId, "INTERRUPTED");
            }
            emit(listener, threadId, workflowType, nextNode, "INTERRUPTED",
                    "工作流已挂起，等待人工审批确认", typedState);
            return GraphExecutionResult.<S>builder()
                    .threadId(threadId)
                    .status("INTERRUPTED")
                    .currentNode(nextNode)
                    .state(typedState)
                    .build();
        }

        if (checkpointSaver instanceof PostgresCheckpointSaver pgSaver) {
            pgSaver.markLatestStatus(threadId, "COMPLETED");
        }
        emit(listener, threadId, workflowType, StateGraph.END, "COMPLETED", "工作流执行完成", typedState);
        return GraphExecutionResult.<S>builder()
                .threadId(threadId)
                .status("COMPLETED")
                .currentNode(StateGraph.END)
                .state(typedState)
                .build();
    }

    private static GraphLifecycleListener toLifecycleListener(String workflowType, GraphEvent.Listener listener) {
        return new GraphLifecycleListener() {
            @Override
            public void before(String nodeId, Map<String, Object> state, RunnableConfig config, Long curTime) {
                if (isControlNode(nodeId)) {
                    return;
                }
                String threadId = config.threadId().orElse("");
                emit(listener, threadId, workflowType, nodeId, "NODE_START", "开始执行节点: " + nodeId, null);
            }

            @Override
            public void after(String nodeId, Map<String, Object> state, RunnableConfig config, Long curTime) {
                if (isControlNode(nodeId)) {
                    return;
                }
                String threadId = config.threadId().orElse("");
                emit(listener, threadId, workflowType, nodeId, "NODE_END", "节点执行完成: " + nodeId, null);
            }

            @Override
            public void onError(String nodeId, Map<String, Object> state, Throwable ex, RunnableConfig config) {
                String threadId = config.threadId().orElse("");
                String msg = ex == null ? "未知异常" : ex.getMessage();
                emit(listener, threadId, workflowType, nodeId, "ERROR", "节点异常: " + msg, null);
            }
        };
    }

    private static boolean isConfiguredInterrupt(CompiledGraph compiledGraph,
                                                 StateSnapshot snapshot,
                                                 String nextNode) {
        if (compiledGraph.compileConfig == null) {
            return false;
        }
        if (compiledGraph.compileConfig.interruptsBefore() != null
                && compiledGraph.compileConfig.interruptsBefore().contains(nextNode)) {
            return true;
        }
        String lastNode = snapshot == null ? null : snapshot.node();
        return lastNode != null
                && compiledGraph.compileConfig.interruptsAfter() != null
                && compiledGraph.compileConfig.interruptsAfter().contains(lastNode);
    }

    private static boolean isControlNode(String nodeId) {
        return nodeId == null || StateGraph.START.equals(nodeId) || StateGraph.END.equals(nodeId);
    }

    private static void emit(GraphEvent.Listener listener, String threadId, String workflowType,
                             String node, String type, String msg, Object payload) {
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

    private static Throwable unwrap(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur
                && (cur instanceof RuntimeException) && !(cur instanceof BizException)) {
            if (isMaxIterationsError(cur)) {
                return cur;
            }
            cur = cur.getCause();
        }
        return cur;
    }

    private static boolean isMaxIterationsError(Throwable t) {
        Throwable cur = t;
        while (cur != null) {
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase();
                if (lower.contains("maximum number of iterations")
                        || lower.contains("recursion limit")
                        || lower.contains("max iterations")) {
                    return true;
                }
            }
            if (cur.getCause() == cur) {
                break;
            }
            cur = cur.getCause();
        }
        return false;
    }
}
