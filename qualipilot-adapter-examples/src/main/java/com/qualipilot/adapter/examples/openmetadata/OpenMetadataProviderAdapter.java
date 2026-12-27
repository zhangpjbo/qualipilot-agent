package com.qualipilot.adapter.examples.openmetadata;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.qualipilot.common.util.JsonUtil;
import com.qualipilot.spi.model.DatasourceConfig;
import com.qualipilot.spi.model.LineageGraph.SchemaChangeEvent;
import com.qualipilot.spi.model.TableMetadata;
import com.qualipilot.spi.model.TableMetadata.ColumnMetadata;
import com.qualipilot.spi.model.TableSummary;
import com.qualipilot.spi.model.TableSummary.ColumnProfile;
import com.qualipilot.spi.provider.MetadataProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 示例适配器：对接 OpenMetadata 企业元数据中心
 * <p>通过配置 qualipilot.adapter.metadata=openmetadata 启用，展示如何读取企业业务注释与历史 Schema 变更。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "qualipilot.adapter.metadata", havingValue = "openmetadata")
public class OpenMetadataProviderAdapter implements MetadataProvider {

    @Value("${qualipilot.adapter.openmetadata.base-url:http://localhost:8585/api/v1}")
    private String baseUrl;

    @Value("${qualipilot.adapter.openmetadata.jwt-token:}")
    private String jwtToken;

    @Value("${qualipilot.adapter.openmetadata.service-prefix:postgres_prod.qualipilot}")
    private String servicePrefix;

    @Override
    public String providerType() {
        return "openmetadata";
    }

    @Override
    public List<TableSummary> listTables(DatasourceConfig ds, String keyword) {
        String url = baseUrl + "/tables?limit=50";
        List<TableSummary> result = new ArrayList<>();
        try (HttpResponse resp = HttpRequest.get(url).bearerAuth(jwtToken).timeout(5000).execute()) {
            if (!resp.isOk()) {
                return result;
            }
            JsonNode data = JsonUtil.mapper().readTree(resp.body()).path("data");
            for (JsonNode item : data) {
                String name = item.path("name").asText();
                if (keyword == null || keyword.isBlank() || name.contains(keyword)) {
                    result.add(TableSummary.builder()
                            .schemaName(item.path("databaseSchema").path("name").asText(""))
                            .tableName(name)
                            .tableComment(item.path("description").asText(""))
                            .build());
                }
            }
        } catch (Exception e) {
            log.error("查询 OpenMetadata 表列表失败: {}", e.getMessage());
        }
        return result;
    }

    @Override
    public TableMetadata getTableMetadata(DatasourceConfig ds, String tableName) {
        String fqn = servicePrefix + "." + tableName;
        String url = baseUrl + "/tables/name/" + fqn + "?fields=columns,tableConstraints";
        List<ColumnMetadata> columns = new ArrayList<>();
        String comment = "";
        try (HttpResponse resp = HttpRequest.get(url).bearerAuth(jwtToken).timeout(5000).execute()) {
            if (resp.isOk()) {
                JsonNode root = JsonUtil.mapper().readTree(resp.body());
                comment = root.path("description").asText("");
                for (JsonNode col : root.path("columns")) {
                    columns.add(ColumnMetadata.builder()
                            .columnName(col.path("name").asText())
                            .dataType(col.path("dataType").asText())
                            .comment(col.path("description").asText(""))
                            .nullable(!"NOT_NULL".equalsIgnoreCase(col.path("constraint").asText()))
                            .primaryKey("PRIMARY_KEY".equalsIgnoreCase(col.path("constraint").asText()))
                            .build());
                }
            }
        } catch (Exception e) {
            log.error("查询 OpenMetadata 表详情失败 fqn={}: {}", fqn, e.getMessage());
        }
        return TableMetadata.builder()
                .tableName(tableName)
                .tableComment(comment)
                .columns(columns)
                .primaryKeys(columns.stream().filter(ColumnMetadata::isPrimaryKey).map(ColumnMetadata::getColumnName).toList())
                .build();
    }

    @Override
    public List<ColumnProfile> profileColumnsMasked(DatasourceConfig ds, String tableName, List<String> columns) {
        // 可调用 OpenMetadata /tables/name/{fqn}/tableProfile 或委托给内置 JDBC 画像器
        return List.of();
    }

    @Override
    public List<SchemaChangeEvent> getRecentSchemaChanges(DatasourceConfig ds, String tableName, int lookbackHours) {
        String fqn = servicePrefix + "." + tableName;
        String url = baseUrl + "/tables/name/" + fqn + "/versions";
        List<SchemaChangeEvent> events = new ArrayList<>();
        try (HttpResponse resp = HttpRequest.get(url).bearerAuth(jwtToken).timeout(5000).execute()) {
            if (resp.isOk()) {
                JsonNode versions = JsonUtil.mapper().readTree(resp.body()).path("versions");
                if (versions.isArray() && versions.size() > 1) {
                    events.add(SchemaChangeEvent.builder()
                            .tableName(tableName)
                            .changeType("VERSION_UPDATED")
                            .detail("OpenMetadata 检测到近期版本演进，共 " + versions.size() + " 个历史版本")
                            .occurredAt(OffsetDateTime.now())
                            .build());
                }
            }
        } catch (Exception e) {
            log.warn("查询 OpenMetadata 版本变更失败: {}", e.getMessage());
        }
        return events;
    }
}
