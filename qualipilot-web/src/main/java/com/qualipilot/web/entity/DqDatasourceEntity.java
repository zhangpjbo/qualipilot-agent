package com.qualipilot.web.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

@Data
@TableName("dq_datasource")
public class DqDatasourceEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String dbType;
    private String jdbcUrl;
    private String username;
    private String passwordEnc;
    private String schemaWhitelist;
    private String status;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
