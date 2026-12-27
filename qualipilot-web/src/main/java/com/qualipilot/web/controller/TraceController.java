package com.qualipilot.web.controller;

import com.qualipilot.agent.observability.AgentTraceService;
import com.qualipilot.agent.observability.AgentTraceService.TraceRunView;
import com.qualipilot.agent.observability.AgentTraceService.TraceStepView;
import com.qualipilot.common.result.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "6. Agent 全链路可观测与 Token 统计")
@RestController
@RequestMapping("/api/v1/traces")
@RequiredArgsConstructor
public class TraceController {

    private final AgentTraceService traceService;

    @Operation(summary = "查询近期 Agent 执行记录（含总步数、Token 消耗与耗时）")
    @GetMapping
    public Result<List<TraceRunView>> listRuns(@RequestParam(defaultValue = "20") int limit) {
        return Result.ok(traceService.listRecentRuns(limit));
    }

    @Operation(summary = "查询单次执行的全链路步骤回放")
    @GetMapping("/{runId}/steps")
    public Result<List<TraceStepView>> listSteps(@PathVariable String runId) {
        return Result.ok(traceService.listStepsByRunId(runId));
    }
}
