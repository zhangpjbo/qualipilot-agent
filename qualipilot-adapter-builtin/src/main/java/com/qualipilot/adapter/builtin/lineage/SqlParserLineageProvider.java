package com.qualipilot.adapter.builtin.lineage;

import com.qualipilot.spi.model.LineageGraph;
import com.qualipilot.spi.model.LineageGraph.LineageEdge;
import com.qualipilot.spi.provider.LineageProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;

/**
 * 开箱即用的内置血缘提供者
 * <p>支持：1) 基于 dq_lineage_edge 表多跳 BFS 溯源；2) 通过 JSqlParser 从加工 SQL 自动提取上游表并登记血缘。</p>
 */
@Slf4j
@RequiredArgsConstructor
public class SqlParserLineageProvider implements LineageProvider {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public String providerType() {
        return "builtin-sql-lineage";
    }

    @Override
    public LineageGraph getUpstreamLineage(Long datasourceId, String tableName, int maxDepth) {
        return traverse(datasourceId, tableName, Math.min(Math.max(maxDepth, 1), 3), true);
    }

    @Override
    public LineageGraph getDownstreamLineage(Long datasourceId, String tableName, int maxDepth) {
        return traverse(datasourceId, tableName, Math.min(Math.max(maxDepth, 1), 3), false);
    }

    /**
     * 解析加工 SQL 自动登记上游表血缘
     */
    public Set<String> registerLineageFromSql(Long datasourceId, String targetTable, String jobName, String transformSql) {
        try {
            Set<String> tables = TablesNamesFinder.findTables(transformSql);
            tables.removeIf(t -> t.equalsIgnoreCase(targetTable));
            String upsert = """
                    INSERT INTO dq_lineage_edge (datasource_id, upstream_table, downstream_table, transform_sql, job_name, updated_at)
                    VALUES (?, ?, ?, ?, ?, NOW())
                    ON CONFLICT (datasource_id, upstream_table, downstream_table)
                    DO UPDATE SET transform_sql = EXCLUDED.transform_sql, job_name = EXCLUDED.job_name, updated_at = NOW()
                    """;
            for (String upstream : tables) {
                jdbcTemplate.update(upsert, datasourceId, upstream, targetTable, transformSql, jobName);
            }
            return tables;
        } catch (Exception e) {
            log.warn("解析 SQL 血缘失败 target={}: {}", targetTable, e.getMessage());
            return Set.of();
        }
    }

    private LineageGraph traverse(Long datasourceId, String rootTable, int maxDepth, boolean upstream) {
        List<LineageEdge> collected = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        Queue<String> queue = new ArrayDeque<>();
        queue.add(rootTable);
        visited.add(rootTable);

        String querySql = upstream
                ? "SELECT upstream_table, downstream_table, job_name, LEFT(COALESCE(transform_sql, ''), 300) AS sql_snippet " +
                "FROM dq_lineage_edge WHERE datasource_id = ? AND downstream_table = ?"
                : "SELECT upstream_table, downstream_table, job_name, LEFT(COALESCE(transform_sql, ''), 300) AS sql_snippet " +
                "FROM dq_lineage_edge WHERE datasource_id = ? AND upstream_table = ?";

        int level = 0;
        while (!queue.isEmpty() && level < maxDepth) {
            int size = queue.size();
            for (int i = 0; i < size; i++) {
                String current = queue.poll();
                List<LineageEdge> edges = jdbcTemplate.query(querySql, (rs, rowNum) -> LineageEdge.builder()
                        .upstreamTable(rs.getString("upstream_table"))
                        .downstreamTable(rs.getString("downstream_table"))
                        .jobName(rs.getString("job_name"))
                        .transformSqlSnippet(rs.getString("sql_snippet"))
                        .build(), datasourceId, current);

                for (LineageEdge edge : edges) {
                    collected.add(edge);
                    String next = upstream ? edge.getUpstreamTable() : edge.getDownstreamTable();
                    if (visited.add(next)) {
                        queue.add(next);
                    }
                }
            }
            level++;
        }

        return LineageGraph.builder()
                .rootTable(rootTable)
                .depth(maxDepth)
                .edges(collected)
                .build();
    }
}
