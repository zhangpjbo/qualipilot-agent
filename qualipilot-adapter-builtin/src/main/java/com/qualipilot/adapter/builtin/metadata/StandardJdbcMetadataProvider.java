package com.qualipilot.adapter.builtin.metadata;

import com.qualipilot.adapter.builtin.jdbc.SafeJdbcSandboxExecutor;
import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import com.qualipilot.guardrail.pii.PiiMaskingService;
import com.qualipilot.spi.model.DatasourceConfig;
import com.qualipilot.spi.model.LineageGraph.SchemaChangeEvent;
import com.qualipilot.spi.model.TableMetadata;
import com.qualipilot.spi.model.TableMetadata.ColumnMetadata;
import com.qualipilot.spi.model.TableSummary;
import com.qualipilot.spi.model.TableSummary.ColumnProfile;
import com.qualipilot.spi.provider.MetadataProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 开箱即用的标准 JDBC 元数据与脱敏画像提供者
 */
@Slf4j
@RequiredArgsConstructor
public class StandardJdbcMetadataProvider implements MetadataProvider {

    private final SafeJdbcSandboxExecutor sandboxExecutor;
    private final PiiMaskingService piiMaskingService;

    @Override
    public String providerType() {
        return "builtin-jdbc";
    }

    @Override
    public List<TableSummary> listTables(DatasourceConfig ds, String keyword) {
        List<TableSummary> tables = new ArrayList<>();
        List<String> schemas = (ds.getSchemaWhitelist() == null || ds.getSchemaWhitelist().isEmpty())
                ? List.of("public", "demo_dw")
                : ds.getSchemaWhitelist();

        try (Connection conn = sandboxExecutor.openReadOnlyConnection(ds)) {
            DatabaseMetaData meta = conn.getMetaData();
            String tablePattern = (keyword == null || keyword.isBlank()) ? "%" : "%" + keyword.trim() + "%";
            for (String schema : schemas) {
                try (ResultSet rs = meta.getTables(null, schema, tablePattern, new String[]{"TABLE", "VIEW"})) {
                    while (rs.next()) {
                        tables.add(TableSummary.builder()
                                .schemaName(rs.getString("TABLE_SCHEM"))
                                .tableName(rs.getString("TABLE_NAME"))
                                .tableComment(rs.getString("REMARKS"))
                                .build());
                    }
                }
            }
            return tables;
        } catch (Exception e) {
            throw new BizException(ErrorCode.DATASOURCE_CONNECT_FAILED, e.getMessage(), e);
        }
    }

    @Override
    public TableMetadata getTableMetadata(DatasourceConfig ds, String fullTableName) {
        String safeFullName = sandboxExecutor.assertSafeIdentifier(fullTableName);
        String[] parts = splitSchemaAndTable(ds, safeFullName);
        String schema = parts[0];
        String table = parts[1];

        try (Connection conn = sandboxExecutor.openReadOnlyConnection(ds)) {
            DatabaseMetaData meta = conn.getMetaData();

            String tableComment = null;
            try (ResultSet trs = meta.getTables(null, schema, table, new String[]{"TABLE", "VIEW"})) {
                if (trs.next()) {
                    tableComment = trs.getString("REMARKS");
                }
            }

            Set<String> pkSet = new HashSet<>();
            try (ResultSet pkRs = meta.getPrimaryKeys(null, schema, table)) {
                while (pkRs.next()) {
                    pkSet.add(pkRs.getString("COLUMN_NAME"));
                }
            }

            List<ColumnMetadata> columns = new ArrayList<>();
            try (ResultSet colRs = meta.getColumns(null, schema, table, "%")) {
                while (colRs.next()) {
                    String colName = colRs.getString("COLUMN_NAME");
                    columns.add(ColumnMetadata.builder()
                            .columnName(colName)
                            .dataType(colRs.getString("TYPE_NAME"))
                            .columnSize(colRs.getInt("COLUMN_SIZE"))
                            .nullable(colRs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls)
                            .primaryKey(pkSet.contains(colName))
                            .defaultValue(colRs.getString("COLUMN_DEF"))
                            .comment(colRs.getString("REMARKS"))
                            .build());
                }
            }

            Long estimatedRows = fetchQuickRowCount(conn, safeFullName);
            return TableMetadata.builder()
                    .schemaName(schema)
                    .tableName(table)
                    .tableComment(tableComment)
                    .estimatedRows(estimatedRows)
                    .primaryKeys(new ArrayList<>(pkSet))
                    .columns(columns)
                    .build();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.DATASOURCE_CONNECT_FAILED, e.getMessage(), e);
        }
    }

    @Override
    public List<ColumnProfile> profileColumnsMasked(DatasourceConfig ds, String fullTableName, List<String> targetColumns) {
        String safeTable = sandboxExecutor.assertSafeIdentifier(fullTableName);
        TableMetadata metadata = getTableMetadata(ds, safeTable);

        Set<String> filterSet = new HashSet<>();
        if (targetColumns != null) {
            targetColumns.forEach(c -> filterSet.add(c.toLowerCase(Locale.ROOT)));
        }

        List<ColumnProfile> profiles = new ArrayList<>();
        try (Connection conn = sandboxExecutor.openReadOnlyConnection(ds);
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(10);

            for (ColumnMetadata col : metadata.getColumns()) {
                if (!filterSet.isEmpty() && !filterSet.contains(col.getColumnName().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                String safeCol = sandboxExecutor.assertSafeIdentifier(col.getColumnName());
                String statSql = String.format(
                        "SELECT COUNT(*) AS total_cnt, " +
                                "SUM(CASE WHEN %s IS NULL THEN 1 ELSE 0 END) AS null_cnt, " +
                                "COUNT(DISTINCT %s) AS distinct_cnt, " +
                                "CAST(MIN(%s) AS VARCHAR) AS min_val, " +
                                "CAST(MAX(%s) AS VARCHAR) AS max_val " +
                                "FROM (SELECT %s FROM %s LIMIT 50000) t",
                        safeCol, safeCol, safeCol, safeCol, safeCol, safeTable
                );

                long total = 0, nulls = 0, distinct = 0;
                String minVal = null, maxVal = null;
                try (ResultSet rs = stmt.executeQuery(statSql)) {
                    if (rs.next()) {
                        total = rs.getLong("total_cnt");
                        nulls = rs.getLong("null_cnt");
                        distinct = rs.getLong("distinct_cnt");
                        minVal = piiMaskingService.maskValue(safeCol, rs.getString("min_val"));
                        maxVal = piiMaskingService.maskValue(safeCol, rs.getString("max_val"));
                    }
                }

                List<String> samples = new ArrayList<>();
                String sampleSql = String.format(
                        "SELECT DISTINCT %s FROM %s WHERE %s IS NOT NULL LIMIT 5",
                        safeCol, safeTable, safeCol
                );
                try (ResultSet srs = stmt.executeQuery(sampleSql)) {
                    while (srs.next()) {
                        samples.add(piiMaskingService.maskValue(safeCol, srs.getObject(1)));
                    }
                }

                double nullRate = total == 0 ? 0.0 : (double) nulls / total;
                profiles.add(ColumnProfile.builder()
                        .columnName(col.getColumnName())
                        .dataType(col.getDataType())
                        .totalCount(total)
                        .nullCount(nulls)
                        .nullRate(Math.round(nullRate * 10000.0) / 10000.0)
                        .distinctCount(distinct)
                        .minValue(minVal)
                        .maxValue(maxVal)
                        .maskedSamples(samples)
                        .build());
            }
            return profiles;
        } catch (Exception e) {
            throw new BizException(ErrorCode.SQL_EXECUTE_FAILED, "字段画像统计失败: " + e.getMessage(), e);
        }
    }

    @Override
    public List<SchemaChangeEvent> getRecentSchemaChanges(DatasourceConfig ds, String tableName, int lookbackHours) {
        // 标准 JDBC 本身不保存 DDL 变更历史；企业可通过 SPI 覆盖对接 OpenMetadata / DataWorks / DDL 审计表
        return List.of();
    }

    private Long fetchQuickRowCount(Connection conn, String safeTable) {
        try (Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(5);
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + safeTable)) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        } catch (Exception e) {
            log.debug("快速统计行数失败 {}: {}", safeTable, e.getMessage());
        }
        return null;
    }

    private String[] splitSchemaAndTable(DatasourceConfig ds, String fullTableName) {
        if (fullTableName.contains(".")) {
            String[] split = fullTableName.split("\\.", 2);
            return new String[]{split[0], split[1]};
        }
        String defaultSchema = (ds.getSchemaWhitelist() != null && !ds.getSchemaWhitelist().isEmpty())
                ? ds.getSchemaWhitelist().get(0)
                : "public";
        return new String[]{defaultSchema, fullTableName};
    }
}
