package com.qualipilot.spi.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * 数据质量异常事件、候选规则、根因报告与审批模型
 */
public class DqDomainModels {

    private DqDomainModels() {
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DqRuleDraft {
        private String ruleName;
        private String tableName;
        private String columnName;
        /** COMPLETENESS / UNIQUENESS / VALIDITY / TIMELINESS / VOLUME_DRIFT */
        private String dimension;
        /** 必须返回单个数值列 metric_value */
        private String checkSql;
        /** LT / LTE / GT / GTE / BETWEEN / DRIFT_PCT */
        private String operator;
        private Map<String, Object> threshold;
        private String standardRef;
        private String severity;
        private String rationale;
        /** 沙箱校验通过标记 */
        private boolean verified;
        private String verifyMessage;
        private Double sampleMetricValue;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DqIncidentEvent {
        private Long incidentId;
        private String externalId;
        private String sourcePlatform;
        private Long datasourceId;
        private Long ruleId;
        private String tableName;
        private String columnName;
        private String dimension;
        private String symptomSummary;
        private Double actualValue;
        private Double baselineValue;
        private Map<String, Object> extraMetrics;
        private OffsetDateTime occurredAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RcaReport {
        private String rootCauseTable;
        /** SYNC_TRUNCATION / UPSTREAM_NULL_SPIKE / DUPLICATE_RERUN / SCHEMA_ENUM_DRIFT / UPSTREAM_DELAY / UNKNOWN */
        private String rootCauseCategory;
        private double confidence;
        private String executiveSummary;
        private List<String> timeline;
        private List<EvidenceItem> evidenceChain;
        private List<String> remediationSteps;
        private String suggestedFixSqlOrPatch;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvidenceItem {
        private String sourceAgent;
        private String finding;
        private String proofSnippet;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ApprovalDecision {
        private boolean approved;
        private String approver;
        private String comment;
        /** 审批时允许勾选保留的规则下标或修改后的负载 */
        private List<Integer> selectedIndices;
        private String actionChannel;
        private OffsetDateTime decidedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ActionResult {
        private boolean success;
        private String channelType;
        private String externalTicketId;
        private String message;
    }
}
