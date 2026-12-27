package com.qualipilot.adapter.examples.datavines;

import com.fasterxml.jackson.databind.JsonNode;
import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.spi.model.DqDomainModels.DqIncidentEvent;
import com.qualipilot.spi.provider.IncidentWebhookAdapter;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 示例适配器：接收 DataVines 数据质量平台告警 Webhook（Sidecar 无侵入挂载）
 * <p>接入端点：POST /api/v1/webhooks/incidents/datavines</p>
 */
@Component
public class DataVinesWebhookAdapter implements IncidentWebhookAdapter {

    @Override
    public String sourcePlatform() {
        return "datavines";
    }

    @Override
    public DqIncidentEvent parse(String rawPayload, Map<String, String> headers) {
        try {
            JsonNode root = JsonUtil.mapper().readTree(rawPayload);
            String database = root.path("database").asText("");
            String table = root.path("table").asText("");
            String fullTable = database.isBlank() ? table : database + "." + table;
            if (fullTable.isBlank()) {
                throw new BizException(ErrorCode.WEBHOOK_PARSE_FAILED, "DataVines 告警报文缺少 table 字段");
            }

            String column = root.path("column").asText(null);
            String metricName = root.path("metricName").asText("UNKNOWN_METRIC");
            Double actual = root.hasNonNull("actualValue") ? root.get("actualValue").asDouble() : null;
            Double expected = root.hasNonNull("expectedValue") ? root.get("expectedValue").asDouble() : null;

            String summary = root.hasNonNull("checkSubject")
                    ? root.get("checkSubject").asText()
                    : String.format("DataVines 指标 [%s] 告警: 表 %s 字段 %s 当前值=%s, 期望值=%s",
                    metricName, fullTable, column, actual, expected);

            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("metricName", metricName);
            extra.put("jobExecutionId", root.path("jobExecutionId").asText(""));
            extra.put("checkResult", root.path("checkResult").asText("FAILURE"));

            return DqIncidentEvent.builder()
                    .externalId("dv-" + root.path("jobExecutionId").asText(String.valueOf(System.currentTimeMillis())))
                    .sourcePlatform(sourcePlatform())
                    .datasourceId(root.hasNonNull("qualipilotDatasourceId")
                            ? root.get("qualipilotDatasourceId").asLong() : 1L)
                    .tableName(fullTable)
                    .columnName(column)
                    .dimension(mapDimension(metricName))
                    .symptomSummary(summary)
                    .actualValue(actual)
                    .baselineValue(expected)
                    .extraMetrics(extra)
                    .occurredAt(OffsetDateTime.now())
                    .build();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.WEBHOOK_PARSE_FAILED, "解析 DataVines Webhook 失败: " + e.getMessage(), e);
        }
    }

    private String mapDimension(String metricName) {
        String lower = metricName.toLowerCase();
        if (lower.contains("null") || lower.contains("empty")) {
            return "COMPLETENESS";
        }
        if (lower.contains("unique") || lower.contains("duplicate")) {
            return "UNIQUENESS";
        }
        if (lower.contains("regex") || lower.contains("enum") || lower.contains("range")) {
            return "VALIDITY";
        }
        if (lower.contains("count") || lower.contains("row")) {
            return "VOLUME_DRIFT";
        }
        return "VALIDITY";
    }
}
