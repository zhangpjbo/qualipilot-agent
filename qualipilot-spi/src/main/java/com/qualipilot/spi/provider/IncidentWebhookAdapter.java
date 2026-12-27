package com.qualipilot.spi.provider;

import com.qualipilot.spi.model.DqDomainModels.DqIncidentEvent;

import java.util.Map;

/**
 * SPI-4：外部质量平台告警 Webhook 适配器（Sidecar 无侵入挂载核心入口）
 */
public interface IncidentWebhookAdapter {

    /**
     * 平台标识，例如 generic / datavines / dataworks / custom
     */
    String sourcePlatform();

    DqIncidentEvent parse(String rawPayload, Map<String, String> headers);
}
