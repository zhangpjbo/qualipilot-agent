package com.qualipilot.spi.provider;

import com.qualipilot.spi.model.DatasourceConfig;
import com.qualipilot.spi.model.LineageGraph.SchemaChangeEvent;
import com.qualipilot.spi.model.TableMetadata;
import com.qualipilot.spi.model.TableSummary;
import com.qualipilot.spi.model.TableSummary.ColumnProfile;

import java.util.List;

/**
 * SPI-1：元数据与字段画像提供者
 * <p>默认由 StandardJdbcMetadataProvider 实现；企业可替换为 OpenMetadata / DataHub / 自研元数据中心适配器。</p>
 */
public interface MetadataProvider {

    String providerType();

    List<TableSummary> listTables(DatasourceConfig ds, String keyword);

    TableMetadata getTableMetadata(DatasourceConfig ds, String tableName);

    List<ColumnProfile> profileColumnsMasked(DatasourceConfig ds, String tableName, List<String> columns);

    List<SchemaChangeEvent> getRecentSchemaChanges(DatasourceConfig ds, String tableName, int lookbackHours);
}
