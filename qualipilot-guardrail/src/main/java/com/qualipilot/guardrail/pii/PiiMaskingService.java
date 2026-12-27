package com.qualipilot.guardrail.pii;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * PII 敏感数据识别与脱敏管线（Zero-PII-to-LLM 核心防线）
 * <p>采用“列名语义规则 + 值正则兜底”双层策略，确保手机号/身份证/银行卡/邮箱/密码明文永不进入大模型上下文。</p>
 */
@Component
public class PiiMaskingService {

    private static final Pattern SENSITIVE_COL_PATTERN = Pattern.compile(
            "(phone|mobile|tel|id_card|idcard|identity|ssn|bank|card_no|email|mail|password|passwd|secret|token|address|real_name|user_name)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CN_MOBILE_PATTERN = Pattern.compile("(?<!\\d)(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");
    private static final Pattern CN_ID_CARD_PATTERN = Pattern.compile("(?<!\\d)(\\d{6})(\\d{8})(\\d{3}[0-9Xx])(?!\\d)");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("([a-zA-Z0-9._%+-]{1,2})[a-zA-Z0-9._%+-]*(@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,})");
    private static final Pattern BANK_CARD_PATTERN = Pattern.compile("(?<!\\d)(\\d{4})\\d{8,11}(\\d{4})(?!\\d)");

    public boolean isSensitiveColumn(String columnName) {
        return columnName != null && SENSITIVE_COL_PATTERN.matcher(columnName).find();
    }

    /**
     * 对单个字段值进行脱敏
     */
    public String maskValue(String columnName, Object rawValue) {
        if (rawValue == null) {
            return null;
        }
        String text = String.valueOf(rawValue);
        if (text.isEmpty()) {
            return text;
        }

        if (isSensitiveColumn(columnName)) {
            return maskByColumnType(columnName.toLowerCase(Locale.ROOT), text);
        }
        return maskByValuePattern(text);
    }

    /**
     * 对整批查询结果集行进行脱敏
     */
    public List<Map<String, Object>> maskRows(List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> masked = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> safeRow = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                Object val = entry.getValue();
                if (val == null || val instanceof Number || val instanceof Boolean) {
                    if (isSensitiveColumn(entry.getKey()) && val != null) {
                        safeRow.put(entry.getKey(), maskValue(entry.getKey(), val));
                    } else {
                        safeRow.put(entry.getKey(), val);
                    }
                } else {
                    safeRow.put(entry.getKey(), maskValue(entry.getKey(), val));
                }
            }
            masked.add(safeRow);
        }
        return masked;
    }

    private String maskByColumnType(String lowerCol, String val) {
        if (lowerCol.contains("password") || lowerCol.contains("passwd") || lowerCol.contains("secret") || lowerCol.contains("token")) {
            return "******";
        }
        if (lowerCol.contains("phone") || lowerCol.contains("mobile") || lowerCol.contains("tel")) {
            if (val.length() >= 7) {
                return val.substring(0, 3) + "****" + val.substring(val.length() - 4);
            }
            return "***";
        }
        if (lowerCol.contains("email") || lowerCol.contains("mail")) {
            return EMAIL_PATTERN.matcher(val).replaceAll("$1***$2");
        }
        if (val.length() <= 2) {
            return val.charAt(0) + "*";
        }
        if (val.length() <= 6) {
            return val.charAt(0) + "***" + val.charAt(val.length() - 1);
        }
        return val.substring(0, 2) + "****" + val.substring(val.length() - 2);
    }

    private String maskByValuePattern(String val) {
        String s = CN_ID_CARD_PATTERN.matcher(val).replaceAll("$1********$3");
        s = CN_MOBILE_PATTERN.matcher(s).replaceAll("$1****$3");
        s = EMAIL_PATTERN.matcher(s).replaceAll("$1***$2");
        s = BANK_CARD_PATTERN.matcher(s).replaceAll("$1********$2");
        return s;
    }
}
