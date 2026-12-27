package com.qualipilot.spi.provider;

import com.qualipilot.spi.model.LineageGraph;

/**
 * SPI-2：表/字段血缘提供者
 * <p>默认由 SqlParserLineageProvider 实现；企业可对接 Atlas / DataHub / DataWorks / 自研血缘服务。</p>
 */
public interface LineageProvider {

    String providerType();

    LineageGraph getUpstreamLineage(Long datasourceId, String tableName, int maxDepth);

    LineageGraph getDownstreamLineage(Long datasourceId, String tableName, int maxDepth);
}
