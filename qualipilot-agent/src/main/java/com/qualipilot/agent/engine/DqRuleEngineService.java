package com.qualipilot.agent.engine;

import com.fasterxml.jackson.core.type.TypeReference;
import com.qualipilot.adapter.builtin.jdbc.SafeJdbcSandboxExecutor;
import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.spi.model.DatasourceConfig;
import com.qualipilot.spi.model.DqDomainModels.DqIncidentEvent;
import com.qualipilot.spi.provider.DatasourceConfigResolver;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * 轻量级数据质量规则巡检引擎
 * <p>执行已激活的 dq_rule，计算 7 日历史基线与环比波动，落库 dq_rule_run 并在违背阈值时自动生成 dq_incident。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DqRuleEngineService {

    private final JdbcTemplate jdbcTemplate;
    private final DatasourceConfigResolver datasourceResolver;
    private final SafeJdbcSandboxExecutor sandboxExecutor;

    public RuleRunOutcome executeRule(Long ruleId, LocalDate bizDate) {
        LocalDate date = bizDate == null ? LocalDate.now() : bizDate;
        Map<String, Object> rule = jdbcTemplate.queryForMap("""
                SELECT id, datasource_id, table_name, column_name, rule_name, dimension,
                       check_sql, operator, threshold_json::text AS threshold_text
                FROM dq_rule WHERE id = ?
                """, ruleId);

        Long datasourceId = ((Number) rule.get("datasource_id")).longValue();
        String tableName = (String) rule.get("table_name");
        String columnName = (String) rule.get("column_name");
        String ruleName = (String) rule.get("rule_name");
        String dimension = (String) rule.get("dimension");
        String checkSql = (String) rule.get("check_sql");
        String operator = (String) rule.get("operator");
        Map<String, Object> threshold = JsonUtil.fromJson((String) rule.get("threshold_text"), new TypeReference<>() {
        });

        Double baseline = fetchSevenDayBaseline(ruleId, date);
        DatasourceConfig ds = datasourceResolver.resolveById(datasourceId);

        long start = System.currentTimeMillis();
        Double metricValue = null;
        boolean passed = false;
        String errorMsg = null;

        try {
            metricValue = sandboxExecutor.executeSingleMetric(ds, checkSql);
            passed = evaluateThreshold(operator, metricValue, baseline, threshold);
        } catch (Exception e) {
            errorMsg = e.getMessage();
            log.error("规则执行异常 ruleId={}: {}", ruleId, e.getMessage());
        }

        int durationMs = (int) (System.currentTimeMillis() - start);
        jdbcTemplate.update("""
                INSERT INTO dq_rule_run (rule_id, biz_date, metric_value, baseline_value, passed, error_message, duration_ms)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, ruleId, date, metricValue, baseline, passed, errorMsg, durationMs);

        DqIncidentEvent incident = null;
        if (!passed) {
            String symptom = (errorMsg != null)
                    ? "规则 [" + ruleName + "] 执行失败: " + errorMsg
                    : String.format("规则 [%s] 触发告警: 当前指标值=%.4f, 历史基线=%s, 阈值=%s",
                    ruleName, metricValue == null ? -1.0 : metricValue, baseline, threshold);

            Map<String, Object> snapshot = Map.of(
                    "actualValue", metricValue == null ? "null" : metricValue,
                    "baselineValue", baseline == null ? "null" : baseline,
                    "threshold", threshold == null ? Map.of() : threshold,
                    "bizDate", date.toString()
            );

            Long incidentId = jdbcTemplate.queryForObject("""
                    INSERT INTO dq_incident (
                        source_platform, datasource_id, rule_id, table_name, symptom_summary, metric_snapshot, status
                    ) VALUES ('builtin', ?, ?, ?, ?, CAST(? AS jsonb), 'OPEN')
                    RETURNING id
                    """, Long.class, datasourceId, ruleId, tableName, symptom, JsonUtil.toJson(snapshot));

            incident = DqIncidentEvent.builder()
                    .incidentId(incidentId)
                    .sourcePlatform("builtin")
                    .datasourceId(datasourceId)
                    .ruleId(ruleId)
                    .tableName(tableName)
                    .columnName(columnName)
                    .dimension(dimension)
                    .symptomSummary(symptom)
                    .actualValue(metricValue)
                    .baselineValue(baseline)
                    .occurredAt(OffsetDateTime.now())
                    .build();
        }

        return RuleRunOutcome.builder()
                .ruleId(ruleId)
                .ruleName(ruleName)
                .passed(passed)
                .metricValue(metricValue)
                .baselineValue(baseline)
                .durationMs(durationMs)
                .errorMessage(errorMsg)
                .triggeredIncident(incident)
                .build();
    }

    private Double fetchSevenDayBaseline(Long ruleId, LocalDate bizDate) {
        List<Double> list = jdbcTemplate.queryForList("""
                SELECT AVG(metric_value) FROM dq_rule_run
                WHERE rule_id = ? AND passed = TRUE
                  AND biz_date >= ? - INTERVAL '7 day' AND biz_date < ?
                """, Double.class, ruleId, bizDate, bizDate);
        return list.isEmpty() ? null : list.get(0);
    }

    private boolean evaluateThreshold(String operator, Double actual, Double baseline, Map<String, Object> threshold) {
        if (actual == null || threshold == null) {
            return false;
        }
        double max = num(threshold.get("max"), Double.MAX_VALUE);
        double min = num(threshold.get("min"), -Double.MAX_VALUE);
        return switch (operator.toUpperCase()) {
            case "LT" -> actual < max;
            case "LTE" -> actual <= max;
            case "GT" -> actual > min;
            case "GTE" -> actual >= min;
            case "BETWEEN" -> actual >= min && actual <= max;
            case "DRIFT_PCT" -> {
                if (baseline == null || baseline == 0) {
                    yield true;
                }
                double pct = (actual - baseline) / Math.abs(baseline);
                double minDrop = num(threshold.get("minDropPct"), -0.3);
                double maxRise = num(threshold.get("maxRisePct"), 0.5);
                yield pct >= minDrop && pct <= maxRise;
            }
            default -> actual <= max;
        };
    }

    private double num(Object obj, double defaultVal) {
        if (obj instanceof Number n) {
            return n.doubleValue();
        }
        if (obj instanceof String s && !s.isBlank()) {
            return Double.parseDouble(s);
        }
        return defaultVal;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RuleRunOutcome {
        private Long ruleId;
        private String ruleName;
        private boolean passed;
        private Double metricValue;
        private Double baselineValue;
        private int durationMs;
        private String errorMessage;
        private DqIncidentEvent triggeredIncident;
    }
}
