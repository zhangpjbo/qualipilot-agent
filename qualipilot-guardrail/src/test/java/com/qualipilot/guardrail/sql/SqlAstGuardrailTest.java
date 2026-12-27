package com.qualipilot.guardrail.sql;

import com.qualipilot.guardrail.config.SqlGuardrailProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlAstGuardrailTest {

    private SqlAstGuardrail guardrail;

    @BeforeEach
    void setUp() {
        SqlGuardrailProperties props = new SqlGuardrailProperties();
        props.setMaxResultRows(100);
        guardrail = new SqlAstGuardrail(props);
    }

    @Test
    @DisplayName("合法 SELECT 查询应自动补齐 LIMIT 100")
    void shouldAllowSelectAndInjectLimit() {
        SqlGuardrailResult res = guardrail.validateAndRewrite(
                "SELECT order_id, channel FROM demo_dw.dwd_order_detail WHERE biz_date = CURRENT_DATE", true);
        assertTrue(res.isAllowed());
        assertNotNull(res.getSafeSql());
        assertTrue(res.getSafeSql().toUpperCase().contains("LIMIT 100"));
    }

    @Test
    @DisplayName("超大 LIMIT 应被自动收紧至安全上限 100")
    void shouldClampOversizedLimit() {
        SqlGuardrailResult res = guardrail.validateAndRewrite(
                "SELECT * FROM demo_dw.dwd_order_detail LIMIT 50000", true);
        assertTrue(res.isAllowed());
        assertTrue(res.getSafeSql().toUpperCase().contains("LIMIT 100"));
    }

    @Test
    @DisplayName("非 SELECT 的 DML/DDL 语句必须被拦截")
    void shouldBlockDmlAndDdl() {
        assertFalse(guardrail.validateAndRewrite("DELETE FROM demo_dw.dwd_order_detail", true).isAllowed());
        assertFalse(guardrail.validateAndRewrite("UPDATE demo_dw.dwd_order_detail SET pay_amount = 0", true).isAllowed());
        assertFalse(guardrail.validateAndRewrite("DROP TABLE demo_dw.dwd_order_detail", true).isAllowed());
        assertFalse(guardrail.validateAndRewrite("ALTER TABLE demo_dw.dwd_order_detail DROP COLUMN channel", true).isAllowed());
    }

    @Test
    @DisplayName("多语句分号注入必须被拦截")
    void shouldBlockMultiStatementInjection() {
        SqlGuardrailResult res = guardrail.validateAndRewrite(
                "SELECT 1; DROP TABLE demo_dw.ods_order_raw", true);
        assertFalse(res.isAllowed());
        assertTrue(res.getRejectReason().contains("多语句"));
    }

    @Test
    @DisplayName("危险文件读取与延时函数必须被拦截")
    void shouldBlockDangerousSystemFunctions() {
        assertFalse(guardrail.validateAndRewrite("SELECT pg_read_file('/etc/passwd')", true).isAllowed());
        assertFalse(guardrail.validateAndRewrite("SELECT pg_sleep(30)", true).isAllowed());
        assertFalse(guardrail.validateAndRewrite("SELECT * FROM t INTO OUTFILE '/tmp/a.txt'", true).isAllowed());
    }

    @Test
    @DisplayName("质量规则聚合 SQL 在 enforceLimit=false 时不强行追加 LIMIT")
    void shouldKeepAggregateRuleSqlIntact() {
        SqlGuardrailResult res = guardrail.validateAndRewrite(
                "SELECT COUNT(*) - COUNT(DISTINCT order_id) AS metric_value FROM demo_dw.dwd_order_detail;", false);
        assertTrue(res.isAllowed());
        assertFalse(res.getSafeSql().toUpperCase().contains("LIMIT"));
    }
}
