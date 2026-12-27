package com.qualipilot.guardrail.agent;

import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;

import java.util.HashMap;
import java.util.Map;

/**
 * Agent 运行防失控守卫（每次工作流/子 Agent 执行持有一个独立实例）
 * <p>保护项：最大步数上限、相同 Tool+参数 死循环检测、Token 预算熔断。</p>
 */
public class AgentLoopGuard {

    private final int maxSteps;
    private final int maxTokenBudget;
    private int currentSteps = 0;
    private int usedTokens = 0;
    private String lastSignature;
    private int consecutiveRepeats = 0;
    private final Map<String, Integer> callCounts = new HashMap<>();

    public AgentLoopGuard(int maxSteps, int maxTokenBudget) {
        this.maxSteps = maxSteps;
        this.maxTokenBudget = maxTokenBudget;
    }

    public void recordToolCall(String toolName, String argsDigest) {
        currentSteps++;
        if (currentSteps > maxSteps) {
            throw new BizException(ErrorCode.AGENT_LOOP_LIMIT_EXCEEDED,
                    "超过单次最大步数限制(" + maxSteps + ")");
        }

        String signature = toolName + "::" + (argsDigest == null ? "" : argsDigest);
        if (signature.equals(lastSignature)) {
            consecutiveRepeats++;
            if (consecutiveRepeats >= 2) {
                throw new BizException(ErrorCode.AGENT_LOOP_LIMIT_EXCEEDED,
                        "检测到连续重复调用同一工具与参数: " + toolName);
            }
        } else {
            lastSignature = signature;
            consecutiveRepeats = 0;
        }

        int totalSame = callCounts.merge(signature, 1, Integer::sum);
        if (totalSame > 3) {
            throw new BizException(ErrorCode.AGENT_LOOP_LIMIT_EXCEEDED,
                    "工具调用疑似陷入循环: " + toolName + " (累计 " + totalSame + " 次)");
        }
    }

    public void recordTokens(int tokens) {
        if (tokens <= 0) {
            return;
        }
        usedTokens += tokens;
        if (usedTokens > maxTokenBudget) {
            throw new BizException(ErrorCode.AGENT_LOOP_LIMIT_EXCEEDED,
                    "超过单次任务 Token 预算上限(" + maxTokenBudget + "), 已消耗: " + usedTokens);
        }
    }

    public int getCurrentSteps() {
        return currentSteps;
    }

    public int getUsedTokens() {
        return usedTokens;
    }
}
