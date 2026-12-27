package com.qualipilot.spi.provider;

import com.qualipilot.spi.model.LineageGraph.JobExecutionSummary;

import java.util.List;

/**
 * SPI-3：调度任务与同步日志提供者
 * <p>默认由 LocalJobLogProvider 实现；企业可对接 DolphinScheduler / Airflow / SeaTunnel / XXL-JOB。</p>
 */
public interface JobLogProvider {

    String providerType();

    List<JobExecutionSummary> getRecentExecutions(String targetTable, int lookbackHours);

    String getErrorLogSnippet(String executionId, int maxLines);
}
