package com.qualipilot.spi.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 表摘要信息
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TableSummary {

    private String schemaName;
    private String tableName;
    private String tableComment;
    private Long estimatedRows;

    /**
     * 脱敏后的字段统计画像
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ColumnProfile {
        private String columnName;
        private String dataType;
        private long totalCount;
        private long nullCount;
        private double nullRate;
        private long distinctCount;
        private String minValue;
        private String maxValue;
        /** 经 PII 脱敏后的代表样本（最多 5 条） */
        private List<String> maskedSamples;
    }
}
