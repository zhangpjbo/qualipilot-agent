package com.qualipilot.mcp.tools;

import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.rag.service.KnowledgeBaseService;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * MCP 工具组 4：数据标准与历史故障复盘知识检索工具
 */
@Component
@RequiredArgsConstructor
public class KnowledgeRagMcpTools {

    private final KnowledgeBaseService knowledgeBaseService;

    @Tool(name = "search_data_standards", description = "检索企业数据标准库（字段命名规范、正则表达式、码表枚举值、质量阈值模板）")
    public String searchDataStandards(
            @ToolParam(description = "检索词，如表名、字段名或业务术语") String query,
            @ToolParam(description = "返回条数，默认 5") Integer topK) {
        int k = topK == null ? 5 : topK;
        return JsonUtil.toJson(knowledgeBaseService.hybridSearch("DATA_STANDARD", query, k));
    }

    @Tool(name = "search_incident_playbooks", description = "检索历史相似数据质量故障复盘与根因排查手册")
    public String searchIncidentPlaybooks(
            @ToolParam(description = "故障现象描述，如空值率飙升、主键重复、GMV 骤降") String symptom,
            @ToolParam(description = "返回条数，默认 3") Integer topK) {
        int k = topK == null ? 3 : topK;
        return JsonUtil.toJson(knowledgeBaseService.hybridSearch("INCIDENT_PLAYBOOK", symptom, k));
    }
}
