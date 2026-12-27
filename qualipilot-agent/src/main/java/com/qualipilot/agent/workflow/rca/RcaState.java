package com.qualipilot.agent.workflow.rca;

import com.qualipilot.rag.model.KnowledgeChunk;
import com.qualipilot.spi.model.DqDomainModels.ActionResult;
import com.qualipilot.spi.model.DqDomainModels.ApprovalDecision;
import com.qualipilot.spi.model.DqDomainModels.DqIncidentEvent;
import com.qualipilot.spi.model.DqDomainModels.RcaReport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Workflow B：数据质量异常多智能体根因排查状态对象
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RcaState {

    private String threadId;
    private String traceRunId;
    private DqIncidentEvent incident;

    /** RAG 检索到的历史相似故障复盘 */
    private List<KnowledgeChunk> similarPlaybooks;

    /** 并行分支 1：血缘与上游表健康度排查结果 */
    private String lineageEvidence;

    /** 并行分支 2：同步/ETL 任务日志与 Schema 变更排查结果 */
    private String jobAndSchemaEvidence;

    /** 并行分支 3：脏数据维度切片画像排查结果 */
    private String dirtyDataEvidence;

    /** SynthesisAgent 汇总后的结构化根因报告 */
    private RcaReport rcaReport;

    /** 人工确认是否发送告警/创建工单 */
    private ApprovalDecision approval;
    private ActionResult actionResult;
}
