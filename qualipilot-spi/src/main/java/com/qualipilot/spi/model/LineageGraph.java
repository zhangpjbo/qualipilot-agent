package com.qualipilot.spi.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 血缘、任务执行与 Schema 变更运维模型
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LineageGraph {

    private String rootTable;
    private int depth;
    private List<LineageEdge> edges;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LineageEdge {
        private String upstreamTable;
        private String downstreamTable;
        private String jobName;
        private String transformSqlSnippet;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class JobExecutionSummary {
        private String executionId;
        private String jobName;
        private String jobType;
        private String targetTable;
        private String status;
        private Long rowsRead;
        private Long rowsWritten;
        private String errorSummary;
        private OffsetDateTime startedAt;
        private OffsetDateTime finishedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SchemaChangeEvent {
        private String tableName;
        private String changeType; // ADD_COLUMN / ALTER_TYPE / DROP_COLUMN / ENUM_DRIFT
        private String columnName;
        private String detail;
        private OffsetDateTime occurredAt;
    }
}
