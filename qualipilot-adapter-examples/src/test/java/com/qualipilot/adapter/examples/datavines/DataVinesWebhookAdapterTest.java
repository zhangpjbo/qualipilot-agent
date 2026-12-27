package com.qualipilot.adapter.examples.datavines;

import com.qualipilot.spi.model.DqDomainModels.DqIncidentEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DataVinesWebhookAdapterTest {

    private final DataVinesWebhookAdapter adapter = new DataVinesWebhookAdapter();

    @Test
    @DisplayName("正确解析 DataVines 告警报文为标准 DqIncidentEvent")
    void shouldParseDataVinesPayload() {
        String payload = """
                {
                  "jobExecutionId": "90081",
                  "database": "demo_dw",
                  "table": "dwd_order_detail",
                  "column": "user_id",
                  "metricName": "column_null_rate",
                  "actualValue": 0.19,
                  "expectedValue": 0.01,
                  "checkSubject": "dwd_order_detail.user_id 空值率超标"
                }
                """;
        DqIncidentEvent event = adapter.parse(payload, Map.of());
        assertEquals("datavines", event.getSourcePlatform());
        assertEquals("dv-90081", event.getExternalId());
        assertEquals("demo_dw.dwd_order_detail", event.getTableName());
        assertEquals("COMPLETENESS", event.getDimension());
        assertEquals(0.19, event.getActualValue());
    }
}
