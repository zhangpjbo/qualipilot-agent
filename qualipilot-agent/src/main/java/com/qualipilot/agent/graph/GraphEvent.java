package com.qualipilot.agent.graph;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/**
 * Graph 执行流式事件（用于 SSE 实时推送至前端）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GraphEvent {

    private String threadId;
    private String workflowType;
    private String nodeName;
    /** NODE_START / NODE_END / INTERRUPTED / COMPLETED / ERROR */
    private String eventType;
    private String message;
    private Object payload;
    private OffsetDateTime timestamp;

    @FunctionalInterface
    public interface Listener {
        void onEvent(GraphEvent event);
    }
}
