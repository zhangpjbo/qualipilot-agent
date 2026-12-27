package com.qualipilot.mcp.tools;

import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.spi.model.DatasourceConfig;
import com.qualipilot.spi.provider.DatasourceConfigResolver;
import com.qualipilot.spi.provider.MetadataProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * MCP 工具组 1：元数据与脱敏画像工具
 */
@Component
@RequiredArgsConstructor
public class MetadataMcpTools {

    private final DatasourceConfigResolver datasourceResolver;
    private final MetadataProvider metadataProvider;

    @Tool(name = "list_tables", description = "列出指定数据源下白名单 Schema 中的数据表及注释")
    public String listTables(
            @ToolParam(description = "数据源 ID") Long datasourceId,
            @ToolParam(description = "表名关键字，可为空", required = false) String keyword) {
        DatasourceConfig ds = datasourceResolver.resolveById(datasourceId);
        return JsonUtil.toJson(metadataProvider.listTables(ds, keyword));
    }

    @Tool(name = "get_table_schema", description = "获取目标表的字段定义、类型、主键、是否可空及注释")
    public String getTableSchema(
            @ToolParam(description = "数据源 ID") Long datasourceId,
            @ToolParam(description = "完整表名，如 demo_dw.dwd_order_detail") String tableName) {
        DatasourceConfig ds = datasourceResolver.resolveById(datasourceId);
        return JsonUtil.toJson(metadataProvider.getTableMetadata(ds, tableName));
    }

    @Tool(name = "profile_table_masked", description = "统计表的字段空值率、唯一值数、极值及经 PII 脱敏后的样本值")
    public String profileTableMasked(
            @ToolParam(description = "数据源 ID") Long datasourceId,
            @ToolParam(description = "完整表名") String tableName,
            @ToolParam(description = "指定字段列表，为空则统计全部字段", required = false) List<String> columns) {
        DatasourceConfig ds = datasourceResolver.resolveById(datasourceId);
        return JsonUtil.toJson(metadataProvider.profileColumnsMasked(ds, tableName, columns));
    }
}
