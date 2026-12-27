package com.qualipilot.eval.runner;

import com.fasterxml.jackson.core.type.TypeReference;
import com.qualipilot.agent.graph.StateGraph.ExecutionResult;
import com.qualipilot.agent.workflow.rca.RcaState;
import com.qualipilot.agent.workflow.rca.RootCauseAnalysisGraphService;
import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.eval.model.EvalModels.EvalCase;
import com.qualipilot.eval.model.EvalModels.EvalCaseResult;
import com.qualipilot.eval.model.EvalModels.EvalSummaryReport;
import com.qualipilot.spi.model.DqDomainModels.DqIncidentEvent;
import com.qualipilot.spi.model.DqDomainModels.RcaReport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 自动化基准评测执行器（支持精确匹配 + LLM-as-a-Judge 证据链质量打分）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalBenchmarkRunner {

    private final RootCauseAnalysisGraphService rcaGraphService;
    private final ChatClient.Builder chatClientBuilder;

    public EvalSummaryReport runRcaBenchmark() throws Exception {
        ClassPathResource resource = new ClassPathResource("eval/eval_cases.json");
        String json = new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        List<EvalCase> cases = JsonUtil.fromJson(json, new TypeReference<>() {
        });

        List<EvalCaseResult> details = new ArrayList<>();
        int passed = 0;
        double scoreSum = 0.0;
        long latencySum = 0L;

        for (EvalCase c : cases) {
            if (!"RCA".equalsIgnoreCase(c.getTaskType())) {
                continue;
            }
            long start = System.currentTimeMillis();
            DqIncidentEvent event = DqIncidentEvent.builder()
                    .sourcePlatform("eval")
                    .datasourceId(c.getDatasourceId())
                    .tableName(c.getTableName())
                    .symptomSummary(c.getSymptomOrPrompt())
                    .occurredAt(OffsetDateTime.now())
                    .build();

            ExecutionResult<RcaState> res = rcaGraphService.startDiagnosis(event, null);
            long latency = System.currentTimeMillis() - start;
            latencySum += latency;

            RcaReport report = res.getState().getRcaReport();
            boolean tableOk = report != null && c.getExpectedRootCauseTable().equalsIgnoreCase(report.getRootCauseTable());
            boolean catOk = report != null && c.getExpectedRootCauseCategory().equalsIgnoreCase(report.getRootCauseCategory());
            double judgeScore = scoreWithLlmJudge(c, report);
            scoreSum += judgeScore;

            if (tableOk && catOk) {
                passed++;
            }

            details.add(EvalCaseResult.builder()
                    .caseId(c.getCaseId())
                    .rootCauseTableMatched(tableOk)
                    .categoryMatched(catOk)
                    .llmJudgeScore(judgeScore)
                    .latencyMs(latency)
                    .actualTable(report == null ? null : report.getRootCauseTable())
                    .actualCategory(report == null ? null : report.getRootCauseCategory())
                    .reason(report == null ? "未生成报告" : report.getExecutiveSummary())
                    .build());
        }

        int total = details.size();
        return EvalSummaryReport.builder()
                .totalCases(total)
                .passedCases(passed)
                .top1Accuracy(total == 0 ? 0.0 : (double) passed / total)
                .avgJudgeScore(total == 0 ? 0.0 : scoreSum / total)
                .avgLatencyMs(total == 0 ? 0.0 : (double) latencySum / total)
                .details(details)
                .build();
    }

    private double scoreWithLlmJudge(EvalCase evalCase, RcaReport report) {
        if (report == null) {
            return 0.0;
        }
        try {
            String prompt = """
                    你是数据质量根因评测裁判，请对 Agent 生成的根因报告打 0.0~1.0 的分数（仅输出一个数字，不要任何解释）：
                    【预期首恶表】: %s
                    【预期根因类别】: %s
                    【预期证据关键字】: %s
                    【实际输出报告】: %s
                    """.formatted(
                    evalCase.getExpectedRootCauseTable(),
                    evalCase.getExpectedRootCauseCategory(),
                    evalCase.getRequiredKeywords(),
                    JsonUtil.toJson(report));
            String scoreStr = chatClientBuilder.build().prompt().user(prompt).call().content();
            return Math.min(1.0, Math.max(0.0, Double.parseDouble(scoreStr.trim())));
        } catch (Exception e) {
            log.warn("LLM-as-a-Judge 评分失败 case={}: {}", evalCase.getCaseId(), e.getMessage());
            return 0.0;
        }
    }
}
