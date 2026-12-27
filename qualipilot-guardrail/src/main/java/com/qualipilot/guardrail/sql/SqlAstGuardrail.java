package com.qualipilot.guardrail.sql;

import com.qualipilot.guardrail.config.SqlGuardrailProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 基于 JSqlParser 的 SQL AST 安全护栏
 * <p>核心职责：
 * 1. 禁止多语句执行（拦截分号注入）
 * 2. AST 根节点仅放行 SELECT，阻断 DML/DDL/DCL
 * 3. 拦截危险数据库提权/文件读写函数
 * 4. 强制注入或收紧 LIMIT 上限，防止大表拖库
 * </p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SqlAstGuardrail {

    private static final List<Pattern> FORBIDDEN_PATTERNS = List.of(
            Pattern.compile("\\binto\\s+outfile\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\binto\\s+dumpfile\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bload_file\\s*\\(", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bpg_read_file\\s*\\(", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bpg_read_binary_file\\s*\\(", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bpg_ls_dir\\s*\\(", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bpg_sleep\\s*\\(", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bsleep\\s*\\(", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bcopy\\s+.+\\s+(from|to)\\b", Pattern.CASE_INSENSITIVE)
    );

    private final SqlGuardrailProperties properties;

    /**
     * 校验并改写为安全的只读查询 SQL
     *
     * @param rawSql       大模型或用户传入的原始 SQL
     * @param enforceLimit 是否强制加 LIMIT（对于质量规则聚合查询可传 false，对于明细采样查询必传 true）
     */
    public SqlGuardrailResult validateAndRewrite(String rawSql, boolean enforceLimit) {
        if (rawSql == null || rawSql.isBlank()) {
            return SqlGuardrailResult.reject(rawSql, "SQL 不能为空");
        }

        String cleaned = stripTrailingSemicolons(rawSql.trim());
        if (cleaned.contains(";")) {
            return SqlGuardrailResult.reject(rawSql, "安全护栏拦截：禁止包含分号的多语句 SQL");
        }

        String lower = cleaned.toLowerCase(Locale.ROOT);
        for (Pattern pattern : FORBIDDEN_PATTERNS) {
            if (pattern.matcher(lower).find()) {
                return SqlGuardrailResult.reject(rawSql, "安全护栏拦截：命中高危系统函数或文件操作关键字");
            }
        }

        final Statement statement;
        try {
            statement = CCJSqlParserUtil.parse(cleaned);
        } catch (Exception e) {
            return SqlGuardrailResult.reject(rawSql, "SQL 语法解析失败: " + e.getMessage());
        }

        if (!(statement instanceof Select select)) {
            return SqlGuardrailResult.reject(rawSql,
                    "安全护栏拦截：仅允许只读 SELECT 语句，拒绝执行 " + statement.getClass().getSimpleName());
        }

        if (enforceLimit && select instanceof PlainSelect plainSelect) {
            enforceSafeLimit(plainSelect, properties.getMaxResultRows());
        }

        String safeSql = select.toString();
        return SqlGuardrailResult.pass(rawSql, safeSql);
    }

    private void enforceSafeLimit(PlainSelect plainSelect, int maxRows) {
        Limit currentLimit = plainSelect.getLimit();
        if (currentLimit == null || currentLimit.getRowCount() == null) {
            Limit limit = new Limit();
            limit.setRowCount(new LongValue(maxRows));
            plainSelect.setLimit(limit);
            return;
        }
        if (currentLimit.getRowCount() instanceof LongValue lv && lv.getValue() > maxRows) {
            currentLimit.setRowCount(new LongValue(maxRows));
        }
    }

    private String stripTrailingSemicolons(String sql) {
        String s = sql;
        while (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s;
    }
}
