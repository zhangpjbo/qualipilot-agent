package com.qualipilot.web.controller;

import com.qualipilot.agent.graph.StateGraph.ExecutionResult;
import com.qualipilot.agent.workflow.rca.RcaState;
import com.qualipilot.agent.workflow.rca.RootCauseAnalysisGraphService;
import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import com.qualipilot.common.result.Result;
import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.spi.model.DqDomainModels.DqIncidentEvent;
import com.qualipilot.spi.provider.IncidentWebhookAdapter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Sidecar 无侵入企业集成入口：接收任意现有数据质量平台的告警 Webhook 并自动触发根因排查
 */
@Tag(name = "4. 企业平台 Sidecar Webhook 接入")
@RestController
@RequestMapping("/api/v1/webhooks")
@RequiredArgsConstructor
public class WebhookController {

    private final List<IncidentWebhookAdapter> adapters;
    private final JdbcTemplate jdbcTemplate;
    private final RootCauseAnalysisGraphService rcaGraphService;

    @Operation(summary = "接收外部质量平台告警并可选自动触发 Multi-Agent 根因排查")
    @PostMapping("/incidents/{platform}")
    public Result<Object> receiveIncident(
            @PathVariable String platform,
            @RequestBody String rawPayload,
            @RequestHeader Map<String, String> headers,
            @RequestParam(defaultValue = "true") boolean autoDiagnose) {

        IncidentWebhookAdapter adapter = adapters.stream()
                .filter(a -> a.sourcePlatform().equalsIgnoreCase(platform))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.ADAPTER_NOT_FOUND, "platform=" + platform));

        DqIncidentEvent event = adapter.parse(rawPayload, headers);
        Long incidentId = jdbcTemplate.queryForObject("""
                INSERT INTO dq_incident (
                    external_id, source_platform, datasource_id, table_name, symptom_summary, metric_snapshot, status
                ) VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), 'OPEN')
                RETURNING id
                """, Long.class,
                event.getExternalId(), event.getSourcePlatform(), event.getDatasourceId(),
                event.getTableName(), event.getSymptomSummary(), JsonUtil.toJson(event));
        event.setIncidentId(incidentId);

        if (!autoDiagnose) {
            return Result.ok(Map.of("incidentId", incidentId, "status", "OPEN"));
        }

        ExecutionResult<RcaState> result = rcaGraphService.startDiagnosis(event, null);
        return Result.ok(result);
    }
}
