package com.qualipilot.web.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qualipilot.adapter.builtin.jdbc.SafeJdbcSandboxExecutor;
import com.qualipilot.common.exception.BizException;
import com.qualipilot.common.exception.ErrorCode;
import com.qualipilot.common.util.AesCryptoUtil;
import com.qualipilot.spi.model.DatasourceConfig;
import com.qualipilot.web.dto.WebRequests.DatasourceCreateReq;
import com.qualipilot.web.entity.DqDatasourceEntity;
import com.qualipilot.web.mapper.DqDatasourceMapper;
import com.qualipilot.web.service.DatasourceService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;

/**
 * 数据源管理服务实现
 */
@Service
@RequiredArgsConstructor
public class DatasourceServiceImpl implements DatasourceService {

    private final DqDatasourceMapper datasourceMapper;
    private final SafeJdbcSandboxExecutor sandboxExecutor;

    @Value("${qualipilot.security.aes-secret}")
    private String aesSecret;

    @Override
    public Long create(DatasourceCreateReq req) {
        DqDatasourceEntity entity = new DqDatasourceEntity();
        entity.setName(req.getName());
        entity.setDbType(req.getDbType().toUpperCase());
        entity.setJdbcUrl(req.getJdbcUrl());
        entity.setUsername(req.getUsername());
        entity.setPasswordEnc(AesCryptoUtil.encrypt(req.getPassword(), aesSecret));
        if (req.getSchemaWhitelist() != null && !req.getSchemaWhitelist().isEmpty()) {
            entity.setSchemaWhitelist(String.join(",", req.getSchemaWhitelist()));
        }
        entity.setStatus("ACTIVE");
        datasourceMapper.insert(entity);
        return entity.getId();
    }

    @Override
    public List<DqDatasourceEntity> listAllMasked() {
        List<DqDatasourceEntity> list = datasourceMapper.selectList(
                new LambdaQueryWrapper<DqDatasourceEntity>().orderByDesc(DqDatasourceEntity::getId));
        list.forEach(e -> e.setPasswordEnc("******"));
        return list;
    }

    @Override
    public boolean testConnection(Long id) {
        return sandboxExecutor.testConnection(resolveById(id));
    }

    @Override
    public DatasourceConfig resolveById(Long datasourceId) {
        DqDatasourceEntity entity = datasourceMapper.selectById(datasourceId);
        if (entity == null || !"ACTIVE".equalsIgnoreCase(entity.getStatus())) {
            throw new BizException(ErrorCode.DATASOURCE_NOT_FOUND, "id=" + datasourceId);
        }
        List<String> schemas = (entity.getSchemaWhitelist() == null || entity.getSchemaWhitelist().isBlank())
                ? List.of("public", "demo_dw")
                : Arrays.stream(entity.getSchemaWhitelist().split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();

        return DatasourceConfig.builder()
                .id(entity.getId())
                .name(entity.getName())
                .dbType(entity.getDbType())
                .jdbcUrl(entity.getJdbcUrl())
                .username(entity.getUsername())
                .password(AesCryptoUtil.decrypt(entity.getPasswordEnc(), aesSecret))
                .schemaWhitelist(schemas)
                .build();
    }
}
