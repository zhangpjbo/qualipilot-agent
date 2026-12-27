package com.qualipilot.common.exception;

import lombok.Getter;

/**
 * 全局业务错误码枚举
 */
@Getter
public enum ErrorCode {

    SUCCESS(200, "操作成功"),
    BAD_REQUEST(400, "请求参数不合法"),
    NOT_FOUND(404, "资源不存在"),
    INTERNAL_ERROR(500, "系统内部异常"),

    // 数据源与 SQL 护栏错误码 (1xxx)
    DATASOURCE_NOT_FOUND(1001, "数据源不存在或未启用"),
    DATASOURCE_CONNECT_FAILED(1002, "数据源连接失败"),
    SQL_GUARDRAIL_BLOCKED(1003, "SQL 未通过安全护栏审查"),
    SQL_EXECUTE_FAILED(1004, "SQL 沙箱执行失败"),

    // Agent 编排与审批错误码 (2xxx)
    CHECKPOINT_NOT_FOUND(2001, "未找到对应的工作流断点状态"),
    WORKFLOW_STATE_INVALID(2002, "工作流当前状态不允许该操作"),
    AGENT_LOOP_LIMIT_EXCEEDED(2003, "Agent 执行超过最大步数或检测到死循环"),
    LLM_CALL_FAILED(2004, "大模型调用失败"),

    // Webhook 与适配器错误码 (3xxx)
    ADAPTER_NOT_FOUND(3001, "未找到匹配的平台适配器"),
    WEBHOOK_PARSE_FAILED(3002, "外部告警 Webhook 报文解析失败");

    private final int code;
    private final String message;

    ErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }
}
