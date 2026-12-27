package com.qualipilot.agent.graph;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Spring AI Alibaba Graph 工作流执行结果封装
 * <p>保持与前端及 REST/SSE 接口兼容的统一响应结构（threadId / status / currentNode / state）。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GraphExecutionResult<S> {

    private String threadId;
    /** RUNNING / INTERRUPTED / COMPLETED / FAILED */
    private String status;
    private String currentNode;
    private S state;
}
