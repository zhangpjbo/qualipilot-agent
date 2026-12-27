package com.qualipilot.guardrail.sql;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * SQL AST 静态审查结果
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SqlGuardrailResult {

    private boolean allowed;
    private String originalSql;
    /** 经护栏改写（例如自动补齐 LIMIT）后的安全 SQL */
    private String safeSql;
    private String rejectReason;

    public static SqlGuardrailResult pass(String originalSql, String safeSql) {
        return SqlGuardrailResult.builder()
                .allowed(true)
                .originalSql(originalSql)
                .safeSql(safeSql)
                .build();
    }

    public static SqlGuardrailResult reject(String originalSql, String reason) {
        return SqlGuardrailResult.builder()
                .allowed(false)
                .originalSql(originalSql)
                .rejectReason(reason)
                .build();
    }
}
