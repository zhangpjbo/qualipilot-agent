package com.qualipilot.guardrail.agent;

import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AgentLoopGuardTest {

    @Test
    @DisplayName("超过最大步数限制时触发熔断异常")
    void shouldThrowWhenExceedingMaxSteps() {
        AgentLoopGuard guard = new AgentLoopGuard(3, 10_000);
        guard.recordToolCall("tool_a", "1");
        guard.recordToolCall("tool_b", "2");
        guard.recordToolCall("tool_c", "3");

        BizException ex = assertThrows(BizException.class, () -> guard.recordToolCall("tool_d", "4"));
        assertEquals(ErrorCode.AGENT_LOOP_LIMIT_EXCEEDED.getCode(), ex.getCode());
    }

    @Test
    @DisplayName("连续重复调用同一工具与参数时触发死循环保护")
    void shouldDetectConsecutiveRepeatLoop() {
        AgentLoopGuard guard = new AgentLoopGuard(10, 10_000);
        guard.recordToolCall("execute_readonly_sql", "SELECT 1");
        guard.recordToolCall("execute_readonly_sql", "SELECT 1");

        BizException ex = assertThrows(BizException.class,
                () -> guard.recordToolCall("execute_readonly_sql", "SELECT 1"));
        assertEquals(ErrorCode.AGENT_LOOP_LIMIT_EXCEEDED.getCode(), ex.getCode());
    }

    @Test
    @DisplayName("超过 Token 预算上限时触发熔断")
    void shouldThrowWhenExceedingTokenBudget() {
        AgentLoopGuard guard = new AgentLoopGuard(10, 1000);
        guard.recordTokens(600);
        BizException ex = assertThrows(BizException.class, () -> guard.recordTokens(500));
        assertEquals(ErrorCode.AGENT_LOOP_LIMIT_EXCEEDED.getCode(), ex.getCode());
    }
}
