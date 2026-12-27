package com.qualipilot.web.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

@Data
@TableName("dq_incident")
public class DqIncidentEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String externalId;
    private String sourcePlatform;
    private Long datasourceId;
    private Long ruleId;
    private String tableName;
    private String symptomSummary;
    private String metricSnapshot;
    private String status;
    private String rcaReportJson;
    private Double confidence;
    private String threadId;
    private OffsetDateTime createdAt;
    private OffsetDateTime resolvedAt;
}
