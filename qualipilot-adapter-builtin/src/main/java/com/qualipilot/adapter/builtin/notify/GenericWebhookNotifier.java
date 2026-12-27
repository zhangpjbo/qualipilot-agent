package com.qualipilot.adapter.builtin.notify;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.spi.model.DqDomainModels.ActionResult;
import com.qualipilot.spi.model.DqDomainModels.DqIncidentEvent;
import com.qualipilot.spi.model.DqDomainModels.RcaReport;
import com.qualipilot.spi.provider.ActionNotifier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 通用 Webhook / 日志通知分发器（配置 webhookUrl 后可直连钉钉/飞书/企微机器人）
 */
@Slf4j
@Component
public class GenericWebhookNotifier implements ActionNotifier {

    @Value("${qualipilot.notify.webhook-url:}")
    private String webhookUrl;

    @Override
    public String channelType() {
        return "webhook";
    }

    @Override
    public ActionResult dispatch(DqIncidentEvent incident, RcaReport report, String approverComment) {
        String ticketId = "DQ-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String markdown = buildMarkdownMessage(ticketId, incident, report, approverComment);

        if (webhookUrl == null || webhookUrl.isBlank()) {
            log.info("【QualiPilot 根因报告通知(本地日志模式)】\n{}", markdown);
            return ActionResult.builder()
                    .success(true)
                    .channelType(channelType())
                    .externalTicketId(ticketId)
                    .message("未配置外部 Webhook URL，已通过本地日志归档通知")
                    .build();
        }

        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("msgtype", "markdown");
            payload.put("markdown", Map.of(
                    "title", "数据质量根因排查报告 " + ticketId,
                    "text", markdown
            ));
            try (HttpResponse resp = HttpRequest.post(webhookUrl)
                    .body(JsonUtil.toJson(payload))
                    .timeout(5000)
                    .execute()) {
                return ActionResult.builder()
                        .success(resp.isOk())
                        .channelType(channelType())
                        .externalTicketId(ticketId)
                        .message("Webhook 推送完成, HTTP=" + resp.getStatus())
                        .build();
            }
        } catch (Exception e) {
            log.error("推送 Webhook 通知失败: {}", e.getMessage());
            return ActionResult.builder()
                    .success(false)
                    .channelType(channelType())
                    .externalTicketId(ticketId)
                    .message("推送失败: " + e.getMessage())
                    .build();
        }
    }

    private String buildMarkdownMessage(String ticketId, DqIncidentEvent incident, RcaReport report, String comment) {
        return """
                ### 🚨 数据质量异常根因报告 [%s]
                - **告警表**：`%s`
                - **异常现象**：%s
                - **根因首恶表**：`%s`
                - **根因分类**：%s (置信度: %.0f%%)
                - **结论摘要**：%s
                - **审批备注**：%s
                """.formatted(
                ticketId,
                incident.getTableName(),
                incident.getSymptomSummary(),
                report.getRootCauseTable(),
                report.getRootCauseCategory(),
                report.getConfidence() * 100,
                report.getExecutiveSummary(),
                comment == null ? "无" : comment
        );
    }
}
