package com.qualipilot.web.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

@Data
@TableName("dq_rule")
public class DqRuleEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long datasourceId;
    private String tableName;
    private String columnName;
    private String ruleName;
    private String dimension;
    private String checkSql;
    private String operator;
    private String thresholdJson;
    private String standardRef;
    private String severity;
    private String source;
    private String status;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
