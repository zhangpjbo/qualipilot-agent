package com.qualipilot.adapter.builtin.webhook;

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
 * 通用告警 Webhook 适配器（任意企业质量平台按标准 JSON 推送即可无侵入触发根因排查）
 */
@Component
public class GenericWebhookAdapter implements IncidentWebhookAdapter {

    @Override
    public String sourcePlatform() {
        return "generic";
    }

    @Override
    public DqIncidentEvent parse(String rawPayload, Map<String, String> headers) {
        try {
            JsonNode root = JsonUtil.mapper().readTree(rawPayload);
            String tableName = text(root, "tableName", "table_name");
            if (tableName == null || tableName.isBlank()) {
                throw new BizException(ErrorCode.WEBHOOK_PARSE_FAILED, "缺少必填字段 tableName");
            }

            Map<String, Object> extra = new LinkedHashMap<>();
            if (root.has("extra") && root.get("extra").isObject()) {
                root.get("extra").fields().forEachRemaining(e -> extra.put(e.getKey(), e.getValue().asText()));
            }

            return DqIncidentEvent.builder()
                    .externalId(text(root, "externalId", "alert_id"))
                    .sourcePlatform(sourcePlatform())
                    .datasourceId(root.has("datasourceId") ? root.get("datasourceId").asLong() : 1L)
                    .tableName(tableName)
                    .columnName(text(root, "columnName", "column_name"))
                    .dimension(defaultIfBlank(text(root, "dimension", "rule_type"), "COMPLETENESS"))
                    .symptomSummary(defaultIfBlank(text(root, "symptomSummary", "message"), "外部平台触发数据质量告警"))
                    .actualValue(root.has("actualValue") ? root.get("actualValue").asDouble() : null)
                    .baselineValue(root.has("baselineValue") ? root.get("baselineValue").asDouble() : null)
                    .extraMetrics(extra)
                    .occurredAt(OffsetDateTime.now())
                    .build();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.WEBHOOK_PARSE_FAILED, e.getMessage(), e);
        }
    }

    private String text(JsonNode root, String primary, String fallback) {
        if (root.hasNonNull(primary)) {
            return root.get(primary).asText();
        }
        if (root.hasNonNull(fallback)) {
            return root.get(fallback).asText();
        }
        return null;
    }

    private String defaultIfBlank(String val, String def) {
        return (val == null || val.isBlank()) ? def : val;
    }
}
