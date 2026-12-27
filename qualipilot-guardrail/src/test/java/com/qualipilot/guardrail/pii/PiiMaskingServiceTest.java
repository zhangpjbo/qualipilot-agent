package com.qualipilot.guardrail.pii;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PiiMaskingServiceTest {

    private final PiiMaskingService maskingService = new PiiMaskingService();

    @Test
    @DisplayName("按敏感列名规则脱敏手机号、密码、邮箱与姓名")
    void shouldMaskBySensitiveColumnName() {
        assertEquals("138****5678", maskingService.maskValue("buyer_mobile", "13812345678"));
        assertEquals("******", maskingService.maskValue("user_password", "MySecret123!"));
        assertEquals("zh***@company.com", maskingService.maskValue("contact_email", "zhangsan@company.com"));
        assertTrue(maskingService.maskValue("real_name", "张大爷").contains("*"));
    }

    @Test
    @DisplayName("列名不规范时，值正则兜底识别手机号与 18 位身份证号")
    void shouldMaskByValueRegexFallback() {
        String maskedMobile = maskingService.maskValue("ext_col_01", "联系手机13987654321尽快处理");
        assertTrue(maskedMobile.contains("139****4321"));
        assertFalse(maskedMobile.contains("13987654321"));

        String maskedId = maskingService.maskValue("remark", "身份证11010119900101123X已核验");
        assertTrue(maskedId.contains("110101********123X"));
        assertFalse(maskedId.contains("19900101"));
    }

    @Test
    @DisplayName("结果集脱敏保留数值指标，仅对敏感列与敏感文本掩码")
    void shouldPreserveNumericMetricsWhileMaskingPii() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("channel", "APP_V3");
        row.put("order_cnt", 128);
        row.put("buyer_mobile", "13800138000");

        List<Map<String, Object>> masked = maskingService.maskRows(List.of(row));
        assertEquals(1, masked.size());
        assertEquals("APP_V3", masked.get(0).get("channel"));
        assertEquals(128, masked.get(0).get("order_cnt"));
        assertEquals("138****8000", masked.get(0).get("buyer_mobile"));
    }
}
