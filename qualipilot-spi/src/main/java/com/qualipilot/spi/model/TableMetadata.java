package com.qualipilot.spi.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 表结构元数据模型
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TableMetadata {

    private String schemaName;
    private String tableName;
    private String tableComment;
    private Long estimatedRows;
    private List<String> primaryKeys;
    private List<ColumnMetadata> columns;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ColumnMetadata {
        private String columnName;
        private String dataType;
        private Integer columnSize;
        private boolean nullable;
        private boolean primaryKey;
        private String defaultValue;
        private String comment;
    }
}
