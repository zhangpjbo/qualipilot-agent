package com.qualipilot.guardrail.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 安全护栏配置属性
 */
@Data
@Component
@ConfigurationProperties(prefix = "qualipilot.guardrail")
public class SqlGuardrailProperties {

    /** 沙箱查询默认强制最大返回行数 */
    private int maxResultRows = 100;

    /** 沙箱 SQL 执行超时（秒） */
    private int queryTimeoutSeconds = 10;

    /** EXPLAIN 预估扫描最大允许行数（默认 500 万） */
    private long maxEstimatedScanRows = 5_000_000L;

    /** 单个子 Agent 最大工具调用步数 */
    private int maxAgentSteps = 8;

    /** 单次工作流最大 Token 预算 */
    private int maxTokenBudget = 30_000;
}
