package org.reldb.datasheet.system;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.PluginMetadata;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.List;

/**
 * Virtual relational schemas projecting a Site's internal registries, endpoints, hooks,
 * plugins, exposed resources, peers, and transactions as {@code site:system} grids.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SystemSchemas {

    public static final String SYSTEM_DATASOURCE_ID = EndpointRegistry.SYSTEM_DATASOURCE_ID;
    public static final String LEGACY_SYSTEM_DATASOURCE_ID = EndpointRegistry.LEGACY_SYSTEM_DATASOURCE_ID;

    public static final String TABLE_ENDPOINTS = EndpointRegistry.TABLE_ENDPOINTS;
    public static final String TABLE_HOOKS = "Hooks";
    public static final String TABLE_PLUGINS = "Plugins";
    public static final String TABLE_DATASOURCES = "Datasources";
    public static final String TABLE_DATASHEETS = "Datasheets";
    public static final String TABLE_REST_OPERATIONS = "Rest_Operations";
    public static final String TABLE_EXPOSED_RESOURCES = "Exposed_Resources";
    public static final String TABLE_PEERS = "Peers";
    public static final String TABLE_TRANSACTIONS = "Transactions";
    public static final String TABLE_TYPES = "Types";
    public static final String TABLE_MCP_AUDIT = "Mcp_Audit";
    public static final String TABLE_PENDING_CHANGES = "Pending_Changes";

    public static List<String> virtualTables() {
        return List.of(
                TABLE_ENDPOINTS,
                TABLE_HOOKS,
                TABLE_PLUGINS,
                TABLE_DATASOURCES,
                TABLE_DATASHEETS,
                TABLE_REST_OPERATIONS,
                TABLE_EXPOSED_RESOURCES,
                TABLE_PEERS,
                TABLE_TRANSACTIONS,
                TABLE_TYPES,
                TABLE_MCP_AUDIT,
                TABLE_PENDING_CHANGES);
    }

    public static String canonicalizeTableName(String tableName) {
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("System table name must not be blank");
        }
        String trimmed = tableName.trim();
        for (String candidate : virtualTables()) {
            if (candidate.equalsIgnoreCase(trimmed)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("Unknown system table: " + tableName);
    }

    public static boolean isReadOnlyTable(String tableName) {
        String canonical = canonicalizeTableName(tableName);
        return TABLE_PLUGINS.equals(canonical)
                || TABLE_DATASOURCES.equals(canonical)
                || TABLE_REST_OPERATIONS.equals(canonical)
                || TABLE_TRANSACTIONS.equals(canonical)
                || TABLE_TYPES.equals(canonical)
                || TABLE_MCP_AUDIT.equals(canonical)
                || TABLE_PENDING_CHANGES.equals(canonical);
    }

    public static TableMetadata schemaFor(String tableName, List<PluginMetadata> attachedPlugins) {
        String canonical = canonicalizeTableName(tableName);
        List<PluginMetadata> plugins = attachedPlugins == null ? List.of() : attachedPlugins;

        return switch (canonical) {
            case TABLE_ENDPOINTS -> {
                TableMetadata base = EndpointRegistry.gridSchema();
                yield new TableMetadata(
                        base.datasourceId(),
                        base.tableName(),
                        base.tableType(),
                        base.primaryKeyColumns(),
                        base.columns(),
                        plugins,
                        false);
            }
            case TABLE_HOOKS -> new TableMetadata(
                    SYSTEM_DATASOURCE_ID,
                    TABLE_HOOKS,
                    "SYSTEM_VIRTUAL",
                    List.of("hookId"),
                    List.of(
                            new ColumnMetadata("hookId", "STRING", DatasheetType.STRING, false, true, false, 64, null),
                            new ColumnMetadata("datasourceId", "STRING", DatasheetType.STRING, false, false, true, 128, null),
                            new ColumnMetadata("tableName", "STRING", DatasheetType.STRING, false, false, true, 128, null),
                            new ColumnMetadata("columnName", "STRING", DatasheetType.STRING, true, false, true, 128, null),
                            new ColumnMetadata("pluginName", "STRING", DatasheetType.STRING, false, false, true, 128, null),
                            new ColumnMetadata("className", "STRING", DatasheetType.STRING, true, false, true, 255, null),
                            new ColumnMetadata("gitRepo", "STRING", DatasheetType.STRING, true, false, true, 64, null),
                            new ColumnMetadata("gitCommitHash", "GIT_OID", DatasheetType.STRING, true, false, true, 40, null),
                            new ColumnMetadata("runtime", "STRING", DatasheetType.STRING, true, false, true, 64, "jvm-inprocess")),
                    plugins,
                    false);
            case TABLE_PLUGINS -> new TableMetadata(
                    SYSTEM_DATASOURCE_ID,
                    TABLE_PLUGINS,
                    "SYSTEM_VIRTUAL",
                    List.of("pluginName"),
                    List.of(
                            new ColumnMetadata("pluginName", "STRING", DatasheetType.STRING, false, true, false, 128, null),
                            new ColumnMetadata("runtime", "STRING", DatasheetType.STRING, false, false, false, 64, null)),
                    plugins,
                    false);
            case TABLE_DATASOURCES -> new TableMetadata(
                    SYSTEM_DATASOURCE_ID,
                    TABLE_DATASOURCES,
                    "SYSTEM_VIRTUAL",
                    List.of("id"),
                    List.of(
                            new ColumnMetadata("id", "STRING", DatasheetType.STRING, false, true, false, 128, null),
                            new ColumnMetadata("kind", "ENUM", DatasheetType.STRING, false, false, false, 32, null),
                            new ColumnMetadata("system", "BOOLEAN", DatasheetType.BOOLEAN, false, false, false, null, null),
                            new ColumnMetadata("readOnly", "BOOLEAN", DatasheetType.BOOLEAN, false, false, false, null, null),
                            new ColumnMetadata("supportsQuery", "BOOLEAN", DatasheetType.BOOLEAN, false, false, false, null, null),
                            new ColumnMetadata("details", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                            new ColumnMetadata("tables", "JSON", DatasheetType.JSON, true, false, false, null, null)),
                    plugins,
                    false);
            case TABLE_DATASHEETS -> new TableMetadata(
                    SYSTEM_DATASOURCE_ID,
                    TABLE_DATASHEETS,
                    "SYSTEM_VIRTUAL",
                    List.of("id"),
                    List.of(
                            new ColumnMetadata("id", "STRING", DatasheetType.STRING, false, true, false, 128, null),
                            new ColumnMetadata("name", "STRING", DatasheetType.STRING, true, false, true, 128, null),
                            new ColumnMetadata("description", "STRING", DatasheetType.STRING, true, false, true, 255, null),
                            new ColumnMetadata("dataDir", "STRING", DatasheetType.STRING, true, false, true, 512, null),
                            new ColumnMetadata("uri", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                            new ColumnMetadata("loaded", "BOOLEAN", DatasheetType.BOOLEAN, false, false, false, null, "false"),
                            new ColumnMetadata("isDefault", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"),
                            new ColumnMetadata("sqlCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("restCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("dsCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("derivedCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("programmaticCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("fileCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("formCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("applicationCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("reportCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("gitCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("hookCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("endpointCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, null),
                            new ColumnMetadata("createdAt", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                            new ColumnMetadata("updatedAt", "STRING", DatasheetType.STRING, true, false, false, 64, null)),
                    plugins,
                    false);
            case TABLE_REST_OPERATIONS -> new TableMetadata(
                    SYSTEM_DATASOURCE_ID,
                    TABLE_REST_OPERATIONS,
                    "SYSTEM_VIRTUAL",
                    List.of("operationId"),
                    List.of(
                            new ColumnMetadata("operationId", "STRING", DatasheetType.STRING, false, true, false, 255, null),
                            new ColumnMetadata("datasourceId", "STRING", DatasheetType.STRING, false, false, false, 128, null),
                            new ColumnMetadata("name", "STRING", DatasheetType.STRING, false, false, false, 128, null),
                            new ColumnMetadata("method", "HTTP_METHOD", DatasheetType.STRING, false, false, false, 16, null),
                            new ColumnMetadata("pathTemplate", "URI_TEMPLATE", DatasheetType.STRING, false, false, false, 255, null),
                            new ColumnMetadata("description", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                            new ColumnMetadata("pathParams", "JSON", DatasheetType.JSON, true, false, false, null, null),
                            new ColumnMetadata("queryParams", "JSON", DatasheetType.JSON, true, false, false, null, null),
                            new ColumnMetadata("requestSchema", "JSON", DatasheetType.JSON, true, false, false, null, null),
                            new ColumnMetadata("sampleBody", "JSON", DatasheetType.JSON, true, false, false, null, null)),
                    plugins,
                    false);
            case TABLE_EXPOSED_RESOURCES -> new TableMetadata(
                    SYSTEM_DATASOURCE_ID,
                    TABLE_EXPOSED_RESOURCES,
                    "SYSTEM_VIRTUAL",
                    List.of("resourceName"),
                    List.of(
                            new ColumnMetadata("resourceName", "STRING", DatasheetType.STRING, false, true, false, 128, null),
                            new ColumnMetadata("datasourceId", "STRING", DatasheetType.STRING, false, false, false, 128, null),
                            new ColumnMetadata("sourceKind", "STRING", DatasheetType.STRING, true, false, false, 32, null),
                            new ColumnMetadata("resourceUri", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                            new ColumnMetadata("description", "STRING", DatasheetType.STRING, true, false, true, 255, null),
                            new ColumnMetadata("includedTables", "JSON", DatasheetType.JSON, true, false, true, null, null),
                            new ColumnMetadata("readOnly", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"),
                            new ColumnMetadata("allowQuery", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"),
                            new ColumnMetadata("enabled", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"),
                            new ColumnMetadata("createdAt", "STRING", DatasheetType.STRING, true, false, false, 64, null)),
                    plugins,
                    false);
            case TABLE_PEERS -> new TableMetadata(
                    SYSTEM_DATASOURCE_ID,
                    TABLE_PEERS,
                    "SYSTEM_VIRTUAL",
                    List.of("siteId"),
                    List.of(
                            new ColumnMetadata("siteId", "STRING", DatasheetType.STRING, false, true, false, 128, null),
                            new ColumnMetadata("baseUrl", "STRING", DatasheetType.STRING, false, false, true, 255, null)),
                    plugins,
                    false);
            case TABLE_TYPES -> new TableMetadata(
                    SYSTEM_DATASOURCE_ID,
                    TABLE_TYPES,
                    "SYSTEM_VIRTUAL",
                    List.of("name"),
                    List.of(
                            new ColumnMetadata("name", "STRING", DatasheetType.STRING, false, true, false, 64, null),
                            new ColumnMetadata("baseType", "ENUM", DatasheetType.STRING, false, false, false, 32, null),
                            new ColumnMetadata("builtIn", "BOOLEAN", DatasheetType.BOOLEAN, false, false, false, null, null),
                            new ColumnMetadata("programmatic", "BOOLEAN", DatasheetType.BOOLEAN, false, false, false, null, null),
                            new ColumnMetadata("shareable", "BOOLEAN", DatasheetType.BOOLEAN, false, false, false, null, null),
                            new ColumnMetadata("pluginName", "STRING", DatasheetType.STRING, true, false, false, 128, null),
                            new ColumnMetadata("runtime", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                            new ColumnMetadata("sourceSiteId", "STRING", DatasheetType.STRING, true, false, false, 128, null),
                            new ColumnMetadata("sourceUri", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                            new ColumnMetadata("description", "STRING", DatasheetType.STRING, true, false, false, 255, null)),
                    plugins,
                    false);
            case TABLE_MCP_AUDIT -> new TableMetadata(
                    SYSTEM_DATASOURCE_ID,
                    TABLE_MCP_AUDIT,
                    "SYSTEM_VIRTUAL",
                    List.of("event_id"),
                    List.of(
                            new ColumnMetadata("event_id", "STRING", DatasheetType.STRING, false, true, false, 64, null),
                            new ColumnMetadata("timestamp_utc", "STRING", DatasheetType.STRING, false, false, false, 64, null),
                            new ColumnMetadata("transport", "ENUM", DatasheetType.STRING, false, false, false, 16, null),
                            new ColumnMetadata("site_id", "STRING", DatasheetType.STRING, true, false, false, 128, null),
                            new ColumnMetadata("datasheet_id", "STRING", DatasheetType.STRING, true, false, false, 128, null),
                            new ColumnMetadata("principal", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                            new ColumnMetadata("client_name", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                            new ColumnMetadata("tool_name", "STRING", DatasheetType.STRING, false, false, false, 128, null),
                            new ColumnMetadata("target_uri", "STRING", DatasheetType.STRING, true, false, false, 1024, null),
                            new ColumnMetadata("arguments_redacted", "STRING", DatasheetType.STRING, true, false, false, 4096, null),
                            new ColumnMetadata("hook_status", "ENUM", DatasheetType.STRING, false, false, false, 32, null),
                            new ColumnMetadata("hook_message", "STRING", DatasheetType.STRING, true, false, false, 2048, null),
                            new ColumnMetadata("outcome", "ENUM", DatasheetType.STRING, false, false, false, 32, null),
                            new ColumnMetadata("duration_ms", "INTEGER", DatasheetType.INTEGER, false, false, false, null, null)),
                    plugins,
                    false);
            case TABLE_PENDING_CHANGES -> new TableMetadata(
                    SYSTEM_DATASOURCE_ID,
                    TABLE_PENDING_CHANGES,
                    "SYSTEM_VIRTUAL",
                    List.of("change_id"),
                    List.of(
                            new ColumnMetadata("change_id", "STRING", DatasheetType.STRING, false, true, false, 64, null),
                            new ColumnMetadata("status", "ENUM", DatasheetType.STRING, false, false, false, 32, null),
                            new ColumnMetadata("created_at", "STRING", DatasheetType.STRING, false, false, false, 64, null),
                            new ColumnMetadata("expires_at", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                            new ColumnMetadata("proposed_by", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                            new ColumnMetadata("client_name", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                            new ColumnMetadata("transport", "ENUM", DatasheetType.STRING, true, false, false, 16, null),
                            new ColumnMetadata("target_uri", "STRING", DatasheetType.STRING, true, false, false, 1024, null),
                            new ColumnMetadata("operation_count", "INTEGER", DatasheetType.INTEGER, false, false, false, null, null),
                            new ColumnMetadata("summary", "STRING", DatasheetType.STRING, true, false, false, 1024, null),
                            new ColumnMetadata("hook_status", "ENUM", DatasheetType.STRING, true, false, false, 32, null),
                            new ColumnMetadata("hook_message", "STRING", DatasheetType.STRING, true, false, false, 2048, null),
                            new ColumnMetadata("reviewed_by", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                            new ColumnMetadata("reviewed_at", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                            new ColumnMetadata("review_reason", "STRING", DatasheetType.STRING, true, false, false, 1024, null)),
                    plugins,
                    false);
            default -> new TableMetadata(
                    SYSTEM_DATASOURCE_ID,
                    TABLE_TRANSACTIONS,
                    "SYSTEM_VIRTUAL",
                    List.of("txId"),
                    List.of(
                            new ColumnMetadata("txId", "STRING", DatasheetType.STRING, false, true, false, 64, null),
                            new ColumnMetadata("coordinatorSiteId", "STRING", DatasheetType.STRING, false, false, false, 128, null),
                            new ColumnMetadata("state", "ENUM", DatasheetType.STRING, false, false, false, 32, null),
                            new ColumnMetadata("participants", "JSON", DatasheetType.JSON, true, false, false, null, null),
                            new ColumnMetadata("createdAt", "STRING", DatasheetType.STRING, false, false, false, 64, null),
                            new ColumnMetadata("role", "ENUM", DatasheetType.STRING, false, false, false, 32, null),
                            new ColumnMetadata("recoveredFromWal", "BOOLEAN", DatasheetType.BOOLEAN, false, false, false, null, null),
                            new ColumnMetadata("recoveryAttempts", "INTEGER", DatasheetType.INTEGER, false, false, false, null, null),
                            new ColumnMetadata("failureReason", "STRING", DatasheetType.STRING, true, false, false, 512, null)),
                    plugins,
                    false);
        };
    }
}
