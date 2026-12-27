package com.qualipilot.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * Web 层请求 DTO 集合
 */
public class WebRequests {

    private WebRequests() {
    }

    @Data
    public static class DatasourceCreateReq {
        @NotBlank(message = "数据源名称不能为空")
        private String name;
        @NotBlank(message = "数据库类型不能为空")
        private String dbType;
        @NotBlank(message = "JDBC URL 不能为空")
        private String jdbcUrl;
        @NotBlank(message = "用户名不能为空")
        private String username;
        @NotBlank(message = "密码不能为空")
        private String password;
        private List<String> schemaWhitelist;
    }

    @Data
    public static class RuleGenStartReq {
        @NotNull(message = "数据源 ID 不能为空")
        private Long datasourceId;
        @NotBlank(message = "目标表名不能为空")
        private String tableName;
        private String userRequirement;
    }

    @Data
    public static class ApprovalSubmitReq {
        private boolean approved;
        @NotBlank(message = "审批人不能为空")
        private String approver;
        private String comment;
        private List<Integer> selectedIndices;
        private String actionChannel;
    }

    @Data
    public static class KnowledgeIngestReq {
        /** DATA_STANDARD / INCIDENT_PLAYBOOK */
        @NotBlank(message = "知识库类型不能为空")
        private String kbType;
        @NotBlank(message = "文档编号不能为空")
        private String docCode;
        @NotBlank(message = "文档标题不能为空")
        private String title;
        @NotBlank(message = "文档内容不能为空")
        private String markdownContent;
        private Map<String, Object> metadata;
    }
}
