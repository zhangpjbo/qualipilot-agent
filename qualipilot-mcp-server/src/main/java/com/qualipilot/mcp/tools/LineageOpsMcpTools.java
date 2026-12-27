package com.qualipilot.mcp.tools;

import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.spi.model.DatasourceConfig;
import com.qualipilot.spi.provider.DatasourceConfigResolver;
import com.qualipilot.spi.provider.JobLogProvider;
import com.qualipilot.spi.provider.LineageProvider;
import com.qualipilot.spi.provider.MetadataProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * MCP 工具组 3：血缘、同步/ETL 日志与 Schema 变更运维工具
 */
@Component
@RequiredArgsConstructor
public class LineageOpsMcpTools {

    private final DatasourceConfigResolver datasourceResolver;
    private final LineageProvider lineageProvider;
    private final JobLogProvider jobLogProvider;
    private final MetadataProvider metadataProvider;

    @Tool(name = "get_upstream_lineage", description = "获取目标表 1~3 层的上游血缘依赖图及加工 SQL 摘要")
    public String getUpstreamLineage(
            @ToolParam(description = "数据源 ID") Long datasourceId,
            @ToolParam(description = "完整表名") String tableName,
            @ToolParam(description = "向上追溯层数 (1~3)") Integer depth) {
        int d = depth == null ? 2 : depth;
        return JsonUtil.toJson(lineageProvider.getUpstreamLineage(datasourceId, tableName, d));
    }

    @Tool(name = "get_recent_job_logs", description = "查询目标表近期同步或 ETL 任务运行状态、读写行数及报错日志")
    public String getRecentJobLogs(
            @ToolParam(description = "目标表名") String tableName,
            @ToolParam(description = "回溯小时数，默认 48") Integer hours) {
        int h = hours == null ? 48 : hours;
        return JsonUtil.toJson(jobLogProvider.getRecentExecutions(tableName, h));
    }

    @Tool(name = "get_schema_changes", description = "查询目标表近期表结构 DDL 变更事件")
    public String getSchemaChanges(
            @ToolParam(description = "数据源 ID") Long datasourceId,
            @ToolParam(description = "完整表名") String tableName,
            @ToolParam(description = "回溯小时数，默认 72") Integer hours) {
        DatasourceConfig ds = datasourceResolver.resolveById(datasourceId);
        int h = hours == null ? 72 : hours;
        return JsonUtil.toJson(metadataProvider.getRecentSchemaChanges(ds, tableName, h));
    }
}
