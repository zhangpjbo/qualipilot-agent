package com.qualipilot.mcp.config;

import com.qualipilot.mcp.tools.KnowledgeRagMcpTools;
import com.qualipilot.mcp.tools.LineageOpsMcpTools;
import com.qualipilot.mcp.tools.MetadataMcpTools;
import com.qualipilot.mcp.tools.SqlSandboxMcpTools;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring AI MCP Server 工具自动注册配置
 * <p>启动后自动对外暴露标准 MCP SSE 端点，可供本系统 Agent 或外部 Cursor/Claude Desktop 挂载调用。</p>
 */
@Configuration
public class McpServerConfig {

    @Bean
    public ToolCallbackProvider qualiPilotMcpTools(
            MetadataMcpTools metadataMcpTools,
            SqlSandboxMcpTools sqlSandboxMcpTools,
            LineageOpsMcpTools lineageOpsMcpTools,
            KnowledgeRagMcpTools knowledgeRagMcpTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(metadataMcpTools, sqlSandboxMcpTools, lineageOpsMcpTools, knowledgeRagMcpTools)
                .build();
    }
}
