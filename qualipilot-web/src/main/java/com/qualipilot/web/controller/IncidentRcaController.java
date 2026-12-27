package com.qualipilot.web.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qualipilot.agent.graph.GraphExecutionResult;
import com.qualipilot.agent.workflow.rca.RcaState;
import com.qualipilot.agent.workflow.rca.RootCauseAnalysisGraphService;
import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import com.qualipilot.common.result.Result;
import com.qualipilot.spi.model.DqDomainModels.ApprovalDecision;
import com.qualipilot.spi.model.DqDomainModels.DqIncidentEvent;
import com.qualipilot.web.dto.WebRequests.ApprovalSubmitReq;
import com.qualipilot.web.entity.DqIncidentEntity;
import com.qualipilot.web.mapper.DqIncidentMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;

@Tag(name = "3. 异常事件与 Multi-Agent 根因排查")
@RestController
@RequestMapping("/api/v1/incidents")
@RequiredArgsConstructor
public class IncidentRcaController {

    private final DqIncidentMapper incidentMapper;
    private final RootCauseAnalysisGraphService rcaGraphService;

    @Operation(summary = "质量异常事件列表")
    @GetMapping
    public Result<List<DqIncidentEntity>> list() {
        return Result.ok(incidentMapper.selectList(
                new LambdaQueryWrapper<DqIncidentEntity>().orderByDesc(DqIncidentEntity::getId)));
    }

    @Operation(summary = "启动 Multi-Agent 根因排查（同步返回结构化根因报告并挂起待审批）")
    @PostMapping("/{incidentId}/diagnose")
    public Result<GraphExecutionResult<RcaState>> diagnose(@PathVariable Long incidentId) {
        DqIncidentEvent event = loadIncidentEvent(incidentId);
        return Result.ok(rcaGraphService.startDiagnosis(event, null));
    }

    @Operation(summary = "启动 Multi-Agent 根因排查（SSE 流式推送三路并行子 Agent 进度）")
    @PostMapping(value = "/{incidentId}/diagnose/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter diagnoseStream(@PathVariable Long incidentId) {
        DqIncidentEvent event = loadIncidentEvent(incidentId);
        SseEmitter emitter = new SseEmitter(180_000L);
        CompletableFuture.runAsync(() -> {
            try {
                rcaGraphService.startDiagnosis(event, e -> {
                    try {
                        emitter.send(SseEmitter.event().name("rca-event").data(e));
                    } catch (Exception ignored) {
                    }
                });
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        });
        return emitter;
    }

    @Operation(summary = "人工确认根因报告并分发告警通知/工单")
    @PostMapping("/rca/{threadId}/approve")
    public Result<GraphExecutionResult<RcaState>> approveAction(@PathVariable String threadId,
                                                                @Valid @RequestBody ApprovalSubmitReq req) {
        ApprovalDecision decision = ApprovalDecision.builder()
                .approved(req.isApproved())
                .approver(req.getApprover())
                .comment(req.getComment())
                .actionChannel(req.getActionChannel())
                .decidedAt(OffsetDateTime.now())
                .build();
        return Result.ok(rcaGraphService.resumeAfterApproval(threadId, decision, null));
    }

    private DqIncidentEvent loadIncidentEvent(Long incidentId) {
        DqIncidentEntity entity = incidentMapper.selectById(incidentId);
        if (entity == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "异常事件不存在 id=" + incidentId);
        }
        return DqIncidentEvent.builder()
                .incidentId(entity.getId())
                .externalId(entity.getExternalId())
                .sourcePlatform(entity.getSourcePlatform())
                .datasourceId(entity.getDatasourceId())
                .ruleId(entity.getRuleId())
                .tableName(entity.getTableName())
                .symptomSummary(entity.getSymptomSummary())
                .occurredAt(entity.getCreatedAt())
                .build();
    }
}
