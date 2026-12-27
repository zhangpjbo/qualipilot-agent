package com.qualipilot.agent.workflow.rulegen;

import com.qualipilot.rag.model.KnowledgeChunk;
import com.qualipilot.spi.model.DqDomainModels.ApprovalDecision;
import com.qualipilot.spi.model.DqDomainModels.DqRuleDraft;
import com.qualipilot.spi.model.TableMetadata;
import com.qualipilot.spi.model.TableSummary.ColumnProfile;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Workflow A：智能建规 Graph 状态对象
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RuleGenState {

    private String threadId;
    private String traceRunId;
    private Long datasourceId;
    private String tableName;
    private String userRequirement;

    private TableMetadata metadata;
    private List<ColumnProfile> columnProfiles;
    private List<KnowledgeChunk> matchedStandards;
    @Builder.Default
    private List<DqRuleDraft> draftRules = new ArrayList<>();
    private int retryCount;

    private ApprovalDecision approval;
    @Builder.Default
    private List<Long> savedRuleIds = new ArrayList<>();
}
