package com.qualipilot.spi.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 数据源运行时连接配置（SPI 通用模型）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DatasourceConfig {

    private Long id;
    private String name;
    /** POSTGRESQL / MYSQL / CLICKHOUSE / DORIS */
    private String dbType;
    private String jdbcUrl;
    private String username;
    /** 解密后的明文密码（仅内存中流转，禁止打印日志） */
    private String password;
    /** 允许访问的 Schema 白名单 */
    private List<String> schemaWhitelist;
}
