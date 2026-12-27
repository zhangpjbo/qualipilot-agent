package com.qualipilot.adapter.examples.dolphinscheduler;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.spi.model.LineageGraph.JobExecutionSummary;
import com.qualipilot.spi.provider.JobLogProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 示例适配器：对接 Apache DolphinScheduler 调度平台任务日志
 * <p>通过配置 qualipilot.adapter.joblog=dolphinscheduler 一键替换内置 LocalJobLogProvider，无需修改 Agent 核心代码。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "qualipilot.adapter.joblog", havingValue = "dolphinscheduler")
public class DolphinSchedulerJobLogAdapter implements JobLogProvider {

    @Value("${qualipilot.adapter.dolphinscheduler.base-url:http://localhost:12345/dolphinscheduler}")
    private String baseUrl;

    @Value("${qualipilot.adapter.dolphinscheduler.token:}")
    private String apiToken;

    @Value("${qualipilot.adapter.dolphinscheduler.project-code:0}")
    private long projectCode;

    @Override
    public String providerType() {
        return "dolphinscheduler";
    }

    @Override
    public List<JobExecutionSummary> getRecentExecutions(String targetTable, int lookbackHours) {
        String shortTable = targetTable.contains(".")
                ? targetTable.substring(targetTable.indexOf('.') + 1)
                : targetTable;

        String url = String.format("%s/projects/%d/task-instances?pageNo=1&pageSize=10&searchVal=%s",
                baseUrl, projectCode, shortTable);

        List<JobExecutionSummary> results = new ArrayList<>();
        try (HttpResponse resp = HttpRequest.get(url)
                .header("token", apiToken)
                .timeout(5000)
                .execute()) {
            if (!resp.isOk()) {
                log.warn("查询 DolphinScheduler 任务实例失败 status={}", resp.getStatus());
                return results;
            }
            JsonNode root = JsonUtil.mapper().readTree(resp.body());
            JsonNode list = root.path("data").path("totalList");
            if (!list.isArray()) {
                return results;
            }
            for (JsonNode item : list) {
                String execId = item.path("id").asText();
                String state = item.path("state").asText("UNKNOWN");
                String errorSummary = "FAILURE".equalsIgnoreCase(state)
                        ? getErrorLogSnippet(execId, 30)
                        : "";
                results.add(JobExecutionSummary.builder()
                        .executionId(execId)
                        .jobName(item.path("name").asText())
                        .jobType(item.path("taskType").asText("SQL"))
                        .targetTable(targetTable)
                        .status(mapState(state))
                        .errorSummary(errorSummary)
                        .startedAt(OffsetDateTime.now())
                        .build());
            }
        } catch (Exception e) {
            log.error("调用 DolphinScheduler API 异常: {}", e.getMessage());
        }
        return results;
    }

    @Override
    public String getErrorLogSnippet(String executionId, int maxLines) {
        String url = String.format("%s/log/detail?taskInstanceId=%s&skipLineNum=0&limit=%d",
                baseUrl, executionId, Math.min(Math.max(maxLines, 20), 200));
        try (HttpResponse resp = HttpRequest.get(url)
                .header("token", apiToken)
                .timeout(5000)
                .execute()) {
            if (!resp.isOk()) {
                return "";
            }
            JsonNode root = JsonUtil.mapper().readTree(resp.body());
            String message = root.path("data").path("message").asText("");
            return message.length() > 3500 ? message.substring(message.length() - 3500) : message;
        } catch (Exception e) {
            log.warn("拉取 DolphinScheduler 日志明细失败 id={}: {}", executionId, e.getMessage());
            return "";
        }
    }

    private String mapState(String dsState) {
        if ("SUCCESS".equalsIgnoreCase(dsState)) {
            return "SUCCESS";
        }
        if ("FAILURE".equalsIgnoreCase(dsState) || "KILL".equalsIgnoreCase(dsState)) {
            return "FAILED";
        }
        return dsState;
    }
}
