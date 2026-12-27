package com.qualipilot.web.service;

import com.qualipilot.spi.model.DatasourceConfig;
import com.qualipilot.spi.provider.DatasourceConfigResolver;
import com.qualipilot.web.dto.WebRequests.DatasourceCreateReq;
import com.qualipilot.web.entity.DqDatasourceEntity;

import java.util.List;

/**
 * 数据源管理服务（同时实现 SPI 的 DatasourceConfigResolver）
 */
public interface DatasourceService extends DatasourceConfigResolver {

    Long create(DatasourceCreateReq req);

    List<DqDatasourceEntity> listAllMasked();

    boolean testConnection(Long id);

    @Override
    DatasourceConfig resolveById(Long datasourceId);
}
