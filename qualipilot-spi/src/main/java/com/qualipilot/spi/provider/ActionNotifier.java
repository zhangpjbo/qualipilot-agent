package com.qualipilot.spi.provider;

import com.qualipilot.spi.model.DqDomainModels.ActionResult;
import com.qualipilot.spi.model.DqDomainModels.DqIncidentEvent;
import com.qualipilot.spi.model.DqDomainModels.RcaReport;

/**
 * SPI-5：根因报告通知与工单分发器（钉钉 / 飞书 / 企微 / Jira / 通用 Webhook）
 */
public interface ActionNotifier {

    String channelType();

    ActionResult dispatch(DqIncidentEvent incident, RcaReport report, String approverComment);
}
