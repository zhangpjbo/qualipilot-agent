package com.qualipilot.adapter.builtin.joblog;

import com.qualipilot.spi.model.LineageGraph.JobExecutionSummary;
import com.qualipilot.spi.provider.JobLogProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 开箱即用的内置同步/ETL 任务日志提供者（查询 dq_job_execution 表）
 */
@RequiredArgsConstructor
public class LocalJobLogProvider implements JobLogProvider {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public String providerType() {
        return "builtin-local-joblog";
    }

    @Override
    public List<JobExecutionSummary> getRecentExecutions(String targetTable, int lookbackHours) {
        int safeHours = Math.min(Math.max(lookbackHours, 1), 168);
        String sql = """
                SELECT id, job_name, job_type, target_table, status, rows_read, rows_written,
                       LEFT(COALESCE(error_log, ''), 500) AS error_summary, started_at, finished_at
                FROM dq_job_execution
                WHERE target_table = ?
                  AND started_at >= NOW() - (? * INTERVAL '1 hour')
                ORDER BY started_at DESC
                LIMIT 10
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> JobExecutionSummary.builder()
                .executionId(String.valueOf(rs.getLong("id")))
                .jobName(rs.getString("job_name"))
                .jobType(rs.getString("job_type"))
                .targetTable(rs.getString("target_table"))
                .status(rs.getString("status"))
                .rowsRead(rs.getObject("rows_read", Long.class))
                .rowsWritten(rs.getObject("rows_written", Long.class))
                .errorSummary(rs.getString("error_summary"))
                .startedAt(rs.getObject("started_at", OffsetDateTime.class))
                .finishedAt(rs.getObject("finished_at", OffsetDateTime.class))
                .build(), targetTable, safeHours);
    }

    @Override
    public String getErrorLogSnippet(String executionId, int maxLines) {
        String sql = "SELECT COALESCE(error_log, '') FROM dq_job_execution WHERE id = ?";
        List<String> rows = jdbcTemplate.queryForList(sql, String.class, Long.parseLong(executionId));
        if (rows.isEmpty()) {
            return "";
        }
        String fullLog = rows.get(0);
        if (fullLog.length() > 4000) {
            return fullLog.substring(0, 4000) + "\n...[日志已截断]";
        }
        return fullLog;
    }
}
