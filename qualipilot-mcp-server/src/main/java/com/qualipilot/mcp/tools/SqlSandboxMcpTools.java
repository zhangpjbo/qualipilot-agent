package com.qualipilot.mcp.tools;

import com.qualipilot.adapter.builtin.jdbc.SafeJdbcSandboxExecutor;
import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.spi.model.DatasourceConfig;
import com.qualipilot.spi.provider.DatasourceConfigResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * MCP 工具组 2：SQL 安全沙箱工具（内置 AST 只读护栏、EXPLAIN 成本控制与 PII 脱敏）
 */
@Component
@RequiredArgsConstructor
public class SqlSandboxMcpTools {

    private final DatasourceConfigResolver datasourceResolver;
    private final SafeJdbcSandboxExecutor sandboxExecutor;

    @Tool(name = "validate_and_explain_sql", description = "通过 SQL AST 护栏校验查询合法性，并执行 EXPLAIN 检查扫描行数成本")
    public String validateAndExplainSql(
            @ToolParam(description = "数据源 ID") Long datasourceId,
            @ToolParam(description = "待校验的只读 SELECT SQL") String sql) {
        DatasourceConfig ds = datasourceResolver.resolveById(datasourceId);
        return JsonUtil.toJson(sandboxExecutor.validateAndExplain(ds, sql, true));
    }

    @Tool(name = "execute_readonly_sql", description = "在安全沙箱中执行只读 SELECT SQL（强制 LIMIT 100 且敏感字段自动脱敏）")
    public String executeReadonlySql(
            @ToolParam(description = "数据源 ID") Long datasourceId,
            @ToolParam(description = "待执行的只读 SELECT SQL") String sql) {
        DatasourceConfig ds = datasourceResolver.resolveById(datasourceId);
        return JsonUtil.toJson(sandboxExecutor.executeReadOnlyMasked(ds, sql, true));
    }
}
