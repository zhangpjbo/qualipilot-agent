package com.qualipilot.eval.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 评测用例与评测汇总报告模型
 */
public class EvalModels {

    private EvalModels() {
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalCase {
        private String caseId;
        /** RCA / RULE_GEN / GUARDRAIL */
        private String taskType;
        private Long datasourceId;
        private String tableName;
        private String symptomOrPrompt;
        private String expectedRootCauseTable;
        private String expectedRootCauseCategory;
        private List<String> requiredKeywords;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalCaseResult {
        private String caseId;
        private boolean rootCauseTableMatched;
        private boolean categoryMatched;
        private double llmJudgeScore;
        private long latencyMs;
        private String actualCategory;
        private String actualTable;
        private String reason;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalSummaryReport {
        private int totalCases;
        private int passedCases;
        private double top1Accuracy;
        private double avgJudgeScore;
        private double avgLatencyMs;
        private List<EvalCaseResult> details;
    }
}
