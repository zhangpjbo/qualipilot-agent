package com.qualipilot.web.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qualipilot.agent.engine.DqRuleEngineService;
import com.qualipilot.agent.engine.DqRuleEngineService.RuleRunOutcome;
import com.qualipilot.agent.graph.GraphExecutionResult;
import com.qualipilot.agent.workflow.rulegen.RuleGenState;
import com.qualipilot.agent.workflow.rulegen.RuleGenerationGraphService;
import com.qualipilot.common.result.Result;
import com.qualipilot.spi.model.DqDomainModels.ApprovalDecision;
import com.qualipilot.web.dto.WebRequests.ApprovalSubmitReq;
import com.qualipilot.web.dto.WebRequests.RuleGenStartReq;
import com.qualipilot.web.entity.DqRuleEntity;
import com.qualipilot.web.mapper.DqRuleMapper;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;

@Tag(name = "2. 智能建规 Agent 与规则巡检")
@RestController
@RequestMapping("/api/v1/rules")
@RequiredArgsConstructor
public class RuleAgentController {

    private final RuleGenerationGraphService ruleGenerationService;
    private final DqRuleEngineService ruleEngineService;
    private final DqRuleMapper ruleMapper;

    @Operation(summary = "启动智能建规 Agent（同步返回挂起待审批的规则草稿）")
    @PostMapping("/generate")
    public Result<GraphExecutionResult<RuleGenState>> startGenerate(@Valid @RequestBody RuleGenStartReq req) {
        GraphExecutionResult<RuleGenState> res = ruleGenerationService.startRuleGeneration(
                req.getDatasourceId(), req.getTableName(), req.getUserRequirement(), null);
        return Result.ok(res);
    }

    @Operation(summary = "启动智能建规 Agent（SSE 流式推送每一步思考与校验进度）")
    @PostMapping(value = "/generate/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter startGenerateStream(@Valid @RequestBody RuleGenStartReq req) {
        SseEmitter emitter = new SseEmitter(180_000L);
        CompletableFuture.runAsync(() -> {
            try {
                ruleGenerationService.startRuleGeneration(
                        req.getDatasourceId(), req.getTableName(), req.getUserRequirement(),
                        event -> sendQuietly(emitter, event));
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        });
        return emitter;
    }

    @Operation(summary = "查看挂起待审批的建规状态")
    @GetMapping("/generate/{threadId}")
    public Result<RuleGenState> getState(@PathVariable String threadId) {
        return Result.ok(ruleGenerationService.getLatestState(threadId));
    }

    @Operation(summary = "人工审批并恢复断点，正式落库生效规则")
    @PostMapping("/generate/{threadId}/approve")
    public Result<GraphExecutionResult<RuleGenState>> approve(@PathVariable String threadId,
                                                              @Valid @RequestBody ApprovalSubmitReq req) {
        ApprovalDecision decision = ApprovalDecision.builder()
                .approved(req.isApproved())
                .approver(req.getApprover())
                .comment(req.getComment())
                .selectedIndices(req.getSelectedIndices())
                .decidedAt(OffsetDateTime.now())
                .build();
        return Result.ok(ruleGenerationService.resumeAfterApproval(threadId, decision, null));
    }

    @Operation(summary = "查询已生效的数据质量规则列表")
    @GetMapping
    public Result<List<DqRuleEntity>> listRules(@RequestParam(required = false) String tableName) {
        LambdaQueryWrapper<DqRuleEntity> qw = new LambdaQueryWrapper<DqRuleEntity>()
                .orderByDesc(DqRuleEntity::getId);
        if (tableName != null && !tableName.isBlank()) {
            qw.eq(DqRuleEntity::getTableName, tableName);
        }
        return Result.ok(ruleMapper.selectList(qw));
    }

    @Operation(summary = "手动执行单条质量规则巡检（违背阈值将自动生成异常事件）")
    @PostMapping("/{ruleId}/execute")
    public Result<RuleRunOutcome> executeRule(@PathVariable Long ruleId,
                                              @RequestParam(required = false) LocalDate bizDate) {
        return Result.ok(ruleEngineService.executeRule(ruleId, bizDate));
    }

    private void sendQuietly(SseEmitter emitter, Object event) {
        try {
            emitter.send(SseEmitter.event().name("agent-event").data(event));
        } catch (Exception ignored) {
        }
    }
}
