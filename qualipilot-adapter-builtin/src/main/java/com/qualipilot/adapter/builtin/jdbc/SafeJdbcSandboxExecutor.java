package com.qualipilot.adapter.builtin.jdbc;

import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import com.qualipilot.guardrail.config.SqlGuardrailProperties;
import com.qualipilot.guardrail.pii.PiiMaskingService;
import com.qualipilot.guardrail.sql.SqlAstGuardrail;
import com.qualipilot.guardrail.sql.SqlGuardrailResult;
import com.qualipilot.spi.model.DatasourceConfig;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 安全只读 JDBC 沙箱执行器
 * <p>统一封装只读连接、超时控制、EXPLAIN 预估行数检测与 PII 脱敏输出。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SafeJdbcSandboxExecutor {

    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)?$");
    private static final Pattern PG_EXPLAIN_ROWS = Pattern.compile("rows=(\\d+)");

    private final SqlAstGuardrail sqlAstGuardrail;
    private final PiiMaskingService piiMaskingService;
    private final SqlGuardrailProperties guardrailProperties;

    public Connection openReadOnlyConnection(DatasourceConfig ds) throws SQLException {
        DriverManager.setLoginTimeout(5);
        Connection conn = DriverManager.getConnection(ds.getJdbcUrl(), ds.getUsername(), ds.getPassword());
        try {
            conn.setReadOnly(true);
            conn.setAutoCommit(true);
        } catch (SQLException e) {
            log.debug("数据源 {} 不支持 setReadOnly，已忽略: {}", ds.getName(), e.getMessage());
        }
        return conn;
    }

    public boolean testConnection(DatasourceConfig ds) {
        try (Connection conn = openReadOnlyConnection(ds)) {
            return conn.isValid(5);
        } catch (Exception e) {
            log.warn("数据源 {} 连通性测试失败: {}", ds.getName(), e.getMessage());
            return false;
        }
    }

    /**
     * 校验 SQL 语法并通过 EXPLAIN 检查扫描成本
     */
    public ExplainResult validateAndExplain(DatasourceConfig ds, String rawSql, boolean enforceLimit) {
        SqlGuardrailResult check = sqlAstGuardrail.validateAndRewrite(rawSql, enforceLimit);
        if (!check.isAllowed()) {
            return ExplainResult.builder()
                    .valid(false)
                    .safeSql(null)
                    .message(check.getRejectReason())
                    .build();
        }

        String safeSql = check.getSafeSql();
        try (Connection conn = openReadOnlyConnection(ds);
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(guardrailProperties.getQueryTimeoutSeconds());
            long estimatedRows = 0L;
            StringBuilder planBuilder = new StringBuilder();
            try (ResultSet rs = stmt.executeQuery("EXPLAIN " + safeSql)) {
                ResultSetMetaData meta = rs.getMetaData();
                int colCount = meta.getColumnCount();
                while (rs.next()) {
                    for (int i = 1; i <= colCount; i++) {
                        String line = String.valueOf(rs.getObject(i));
                        planBuilder.append(line).append("\n");
                        Matcher m = PG_EXPLAIN_ROWS.matcher(line);
                        if (m.find()) {
                            estimatedRows = Math.max(estimatedRows, Long.parseLong(m.group(1)));
                        }
                    }
                }
            }

            if (estimatedRows > guardrailProperties.getMaxEstimatedScanRows()) {
                return ExplainResult.builder()
                        .valid(false)
                        .safeSql(safeSql)
                        .estimatedRows(estimatedRows)
                        .explainPlan(planBuilder.toString())
                        .message("EXPLAIN 预估扫描行数(" + estimatedRows + ")超过安全上限("
                                + guardrailProperties.getMaxEstimatedScanRows() + ")，请增加时间/分区过滤条件")
                        .build();
            }

            return ExplainResult.builder()
                    .valid(true)
                    .safeSql(safeSql)
                    .estimatedRows(estimatedRows)
                    .explainPlan(planBuilder.toString())
                    .message("SQL 护栏审查与 EXPLAIN 校验通过")
                    .build();
        } catch (Exception e) {
            return ExplainResult.builder()
                    .valid(false)
                    .safeSql(safeSql)
                    .message("EXPLAIN 执行报错: " + e.getMessage())
                    .build();
        }
    }

    /**
     * 在安全沙箱中执行只读查询，返回脱敏后的结果集
     */
    public QueryResult executeReadOnlyMasked(DatasourceConfig ds, String rawSql, boolean enforceLimit) {
        SqlGuardrailResult check = sqlAstGuardrail.validateAndRewrite(rawSql, enforceLimit);
        if (!check.isAllowed()) {
            throw new BizException(ErrorCode.SQL_GUARDRAIL_BLOCKED, check.getRejectReason());
        }

        long start = System.currentTimeMillis();
        String safeSql = check.getSafeSql();
        try (Connection conn = openReadOnlyConnection(ds);
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(guardrailProperties.getQueryTimeoutSeconds());
            stmt.setMaxRows(guardrailProperties.getMaxResultRows());

            List<Map<String, Object>> rawRows = new ArrayList<>();
            List<String> columns = new ArrayList<>();
            try (ResultSet rs = stmt.executeQuery(safeSql)) {
                ResultSetMetaData meta = rs.getMetaData();
                int colCount = meta.getColumnCount();
                for (int i = 1; i <= colCount; i++) {
                    columns.add(meta.getColumnLabel(i));
                }
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= colCount; i++) {
                        row.put(columns.get(i - 1), rs.getObject(i));
                    }
                    rawRows.add(row);
                }
            }

            List<Map<String, Object>> maskedRows = piiMaskingService.maskRows(rawRows);
            return QueryResult.builder()
                    .safeSql(safeSql)
                    .columns(columns)
                    .rows(maskedRows)
                    .rowCount(maskedRows.size())
                    .durationMs(System.currentTimeMillis() - start)
                    .build();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.SQL_EXECUTE_FAILED, e.getMessage(), e);
        }
    }

    /**
     * 执行单值指标查询（用于数据质量校验 SQL，要求返回第一行第一列为数值）
     */
    public Double executeSingleMetric(DatasourceConfig ds, String rawSql) {
        QueryResult result = executeReadOnlyMasked(ds, rawSql, false);
        if (result.getRows().isEmpty()) {
            return null;
        }
        Object firstVal = result.getRows().get(0).values().iterator().next();
        if (firstVal == null) {
            return null;
        }
        if (firstVal instanceof Number num) {
            return num.doubleValue();
        }
        return Double.parseDouble(String.valueOf(firstVal));
    }

    public String assertSafeIdentifier(String identifier) {
        if (identifier == null || !SAFE_IDENTIFIER.matcher(identifier.trim()).matches()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "非法数据库对象标识符: " + identifier);
        }
        return identifier.trim();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ExplainResult {
        private boolean valid;
        private String safeSql;
        private long estimatedRows;
        private String explainPlan;
        private String message;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class QueryResult {
        private String safeSql;
        private List<String> columns;
        private List<Map<String, Object>> rows;
        private int rowCount;
        private long durationMs;
    }
}
