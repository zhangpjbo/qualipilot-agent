package com.qualipilot.spi.provider;

import com.qualipilot.spi.model.DatasourceConfig;

/**
 * 数据源配置解析器（由 web/persistence 层实现，供 MCP 工具与 Agent 模块按 ID 获取解密后的只读连接配置）
 */
public interface DatasourceConfigResolver {

    DatasourceConfig resolveById(Long datasourceId);
}
