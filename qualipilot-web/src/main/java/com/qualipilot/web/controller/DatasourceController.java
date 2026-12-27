package com.qualipilot.web.controller;

import com.qualipilot.common.result.Result;
import com.qualipilot.spi.model.TableSummary;
import com.qualipilot.spi.provider.MetadataProvider;
import com.qualipilot.web.dto.WebRequests.DatasourceCreateReq;
import com.qualipilot.web.entity.DqDatasourceEntity;
import com.qualipilot.web.service.DatasourceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "1. 数据源与元数据管理")
@RestController
@RequestMapping("/api/v1/datasources")
@RequiredArgsConstructor
public class DatasourceController {

    private final DatasourceService datasourceService;
    private final MetadataProvider metadataProvider;

    @Operation(summary = "新增只读数据源")
    @PostMapping
    public Result<Long> create(@Valid @RequestBody DatasourceCreateReq req) {
        return Result.ok(datasourceService.create(req));
    }

    @Operation(summary = "数据源列表（密码脱敏）")
    @GetMapping
    public Result<List<DqDatasourceEntity>> list() {
        return Result.ok(datasourceService.listAllMasked());
    }

    @Operation(summary = "测试数据源连通性")
    @PostMapping("/{id}/test")
    public Result<Boolean> test(@PathVariable Long id) {
        return Result.ok(datasourceService.testConnection(id));
    }

    @Operation(summary = "查询数据源白名单 Schema 下的表列表")
    @GetMapping("/{id}/tables")
    public Result<List<TableSummary>> listTables(@PathVariable Long id,
                                                 @RequestParam(required = false) String keyword) {
        return Result.ok(metadataProvider.listTables(datasourceService.resolveById(id), keyword));
    }
}
