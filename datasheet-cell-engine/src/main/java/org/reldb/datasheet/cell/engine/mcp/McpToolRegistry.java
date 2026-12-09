package org.reldb.datasheet.cell.engine.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.catalog.AddColumnRequest;
import org.reldb.datasheet.cell.engine.catalog.CreateTableRequest;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDispatcher;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.endpoint.OpenApiGenerator;
import org.reldb.datasheet.cell.engine.execution.GuardedMutationService;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.git.GitGridSchemas;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.engine.resource.ExposedDatasourceResource;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceRequest;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceService;
import org.reldb.datasheet.cell.engine.resource.ExternalDsCatalog;
import org.reldb.datasheet.cell.engine.resource.ExternalDsConfig;
import org.reldb.datasheet.cell.engine.resource.ExternalDsDataService;
import org.reldb.datasheet.cell.engine.rest.OpenApiImporter;
import org.reldb.datasheet.cell.engine.rest.RestActionMapping;
import org.reldb.datasheet.cell.engine.rest.RestDataService;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceCatalog;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceConfig;
import org.reldb.datasheet.cell.engine.rest.RestResourceMapping;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Defines and executes all MCP tools for creating, managing, sharing, and querying Datasheets.
 */
public class McpToolRegistry {

    private static final Pattern SAFE_DS_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    @FunctionalInterface
    public interface ToolHandler {
        Map<String, Object> execute(JsonNode args) throws Exception;
    }

    public record ToolSpec(
            String name,
            String title,
            String description,
            Map<String, Object> inputSchema,
            Map<String, Object> annotations,
            ToolHandler handler) {

        public Map<String, Object> toProtocolMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("title", title);
            map.put("description", description);
            map.put("inputSchema", inputSchema);
            if (annotations != null && !annotations.isEmpty()) {
                map.put("annotations", annotations);
            }
            return map;
        }
    }

    private final CellConfig config;
    private final DatasourceCatalog catalog;
    private final RestDatasourceCatalog restCatalog;
    private final ExternalDsCatalog externalDsCatalog;
    private final SchemaIntrospector introspector;
    private final JdbcDataService dataService;
    private final RestDataService restDataService;
    private final ExternalDsDataService externalDsDataService;
    private final ExposedResourceService exposedResourceService;
    private final DataProviderRegistry providerRegistry;
    private final GitRepositoryManager gitManager;
    private final HookRegistry hookRegistry;
    private final LogicExecutor logicExecutor;
    private final GuardedMutationService mutationService;
    private final EndpointRegistry endpointRegistry;
    private final EndpointDispatcher endpointDispatcher;
    private final GitEndpointManifestLoader manifestLoader;
    private final CellRegistry cellRegistry;

    private final Map<String, ToolSpec> tools = new LinkedHashMap<>();

    public McpToolRegistry(
            CellConfig config,
            DatasourceCatalog catalog,
            RestDatasourceCatalog restCatalog,
            ExternalDsCatalog externalDsCatalog,
            SchemaIntrospector introspector,
            JdbcDataService dataService,
            RestDataService restDataService,
            ExternalDsDataService externalDsDataService,
            ExposedResourceService exposedResourceService,
            DataProviderRegistry providerRegistry,
            GitRepositoryManager gitManager,
            HookRegistry hookRegistry,
            LogicExecutor logicExecutor,
            GuardedMutationService mutationService,
            EndpointRegistry endpointRegistry,
            EndpointDispatcher endpointDispatcher,
            GitEndpointManifestLoader manifestLoader,
            CellRegistry cellRegistry) {
        this.config = config;
        this.catalog = catalog;
        this.restCatalog = restCatalog;
        this.externalDsCatalog = externalDsCatalog;
        this.introspector = introspector;
        this.dataService = dataService;
        this.restDataService = restDataService;
        this.externalDsDataService = externalDsDataService;
        this.exposedResourceService = exposedResourceService;
        this.providerRegistry = providerRegistry;
        this.gitManager = gitManager;
        this.hookRegistry = hookRegistry;
        this.logicExecutor = logicExecutor;
        this.mutationService = mutationService;
        this.endpointRegistry = endpointRegistry;
        this.endpointDispatcher = endpointDispatcher;
        this.manifestLoader = manifestLoader;
        this.cellRegistry = cellRegistry;

        registerAllTools();
    }

    public List<Map<String, Object>> listToolDescriptors() {
        return tools.values().stream().map(ToolSpec::toProtocolMap).toList();
    }

    public boolean hasTool(String name) {
        return name != null && tools.containsKey(name);
    }

    public Map<String, Object> callTool(String name, JsonNode arguments) {
        ToolSpec spec = tools.get(name);
        if (spec == null) {
            throw new IllegalArgumentException("Unknown tool: " + name);
        }
        JsonNode safeArgs = (arguments == null || arguments.isNull())
                ? JsonSupport.MAPPER.createObjectNode()
                : arguments;
        try {
            Map<String, Object> data = spec.handler().execute(safeArgs);
            return successResult(data);
        } catch (ToolExecutionException e) {
            return errorResult(e.getMessage(), e.details());
        } catch (Exception e) {
            String msg = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName()
                    : e.getMessage();
            return errorResult(msg, null);
        }
    }

    private void register(ToolSpec spec) {
        tools.put(spec.name(), spec);
    }

    private void registerAllTools() {
        // ---- 1. Discovery & Inspection ----
        register(new ToolSpec(
                "get_cell_info",
                "Get Cell Info",
                "Inspect this Datasheet Cell's identity, connected SQL/REST/ds:// datasources, Git repositories, hosted REST endpoints, plugins, hooks, and peer Cells.",
                schema(Map.of(), List.of()),
                readOnlyHints(),
                this::handleGetCellInfo));

        register(new ToolSpec(
                "list_datasources",
                "List Datasources",
                "List all unified datasources in this Cell across SQL (JDBC), external REST (rest:<id>), Git (git:<repo>), linked ds:// resources (ds:<id>), and system (cell:system), optionally including their table lists.",
                schema(Map.of(
                        "includeTables", prop("boolean", "Whether to include table/resource names for each datasource (default: true)")
                ), List.of()),
                readOnlyHints(),
                this::handleListDatasources));

        // ---- 2. Creating & Managing Datasources ----
        register(new ToolSpec(
                "create_sqlite_datasource",
                "Create SQLite Datasource",
                "Create (or open) a local persistent SQLite database in the Cell's data directory and register it as a SQL datasource ready for creating datasheet tables.",
                schema(Map.of(
                        "id", prop("string", "Unique datasource ID (e.g. 'crm', 'analytics')"),
                        "fileName", prop("string", "Optional relative SQLite file name inside the Cell data directory (defaults to '<id>.db')"),
                        "readOnly", prop("boolean", "Open as read-only (default: false)")
                ), List.of("id")),
                writeHints(false),
                this::handleCreateSqliteDatasource));

        register(new ToolSpec(
                "register_sql_datasource",
                "Register SQL Datasource",
                "Connect or test a JDBC/ODBC SQL database (SQLite, PostgreSQL, MySQL, H2, etc.) as a Cell datasource.",
                schema(Map.of(
                        "id", prop("string", "Unique datasource ID"),
                        "jdbcUrl", prop("string", "JDBC connection URL (supports ${ENV_VAR} placeholders)"),
                        "username", prop("string", "Optional database username"),
                        "password", prop("string", "Optional database password"),
                        "driverClassName", prop("string", "Optional explicit JDBC driver class name"),
                        "readOnly", prop("boolean", "Mount as read-only (default: false)"),
                        "maxPoolSize", prop("integer", "Optional HikariCP max pool size"),
                        "testOnly", prop("boolean", "If true, only tests connectivity without registering (default: false)")
                ), List.of("id", "jdbcUrl")),
                writeHints(false),
                this::handleRegisterSqlDatasource));

        register(new ToolSpec(
                "register_rest_datasource",
                "Register External REST Datasource",
                "Mount an external JSON REST API as a virtual editable Datasheet ('rest:<id>') with resource endpoint mappings and optional authentication.",
                schema(Map.of(
                        "id", prop("string", "Short ID (mounted as 'rest:<id>')"),
                        "baseUrl", prop("string", "Base URL of the external REST API"),
                        "authType", prop("string", "Authentication type: NONE, BEARER, API_KEY, or BASIC"),
                        "authToken", prop("string", "Auth token / API key / user:pass (supports ${ENV_VAR})"),
                        "authHeader", prop("string", "Custom header name when authType is API_KEY"),
                        "defaultHeaders", prop("object", "Optional map of default HTTP headers"),
                        "resources", prop("array", "List of resource mappings ({ name, listPath, itemPath, itemsPointer, itemPointer, primaryKeyField, updateMethod, readOnly, queryParams, columns, actions })"),
                        "operations", prop("array", "Optional list of custom imperative action mappings"),
                        "readOnly", prop("boolean", "Mount as read-only (default: false)")
                ), List.of("id", "baseUrl", "resources")),
                writeHints(false),
                this::handleRegisterRestDatasource));

        register(new ToolSpec(
                "import_openapi_datasource",
                "Import OpenAPI as REST Datasource",
                "Import an OpenAPI 3.0/3.1 JSON or YAML specification (inline object, text, or URL) to preview or mount an external REST API as a 'rest:<id>' virtual Datasheet.",
                schema(Map.ofEntries(
                        Map.entry("id", prop("string", "Short ID for the mounted datasource (required when previewOnly is false)")),
                        Map.entry("baseUrl", prop("string", "Optional override for the OpenAPI servers[0].url")),
                        Map.entry("spec", prop("object", "Inline OpenAPI JSON object")),
                        Map.entry("specText", prop("string", "Inline OpenAPI JSON or YAML text")),
                        Map.entry("specUrl", prop("string", "HTTP(S) URL to fetch the OpenAPI spec from")),
                        Map.entry("authType", prop("string", "Runtime API auth type: NONE, BEARER, API_KEY, BASIC")),
                        Map.entry("authToken", prop("string", "Runtime API auth token")),
                        Map.entry("authHeader", prop("string", "Runtime API key header name")),
                        Map.entry("includePaths", prop("array", "Optional path prefix/pattern filters")),
                        Map.entry("includeTags", prop("array", "Optional OpenAPI tag filters")),
                        Map.entry("previewOnly", prop("boolean", "If true, preview discovered resources/operations without registering (default: false)"))
                ), List.of()),
                writeHints(false),
                this::handleImportOpenApiDatasource));

        register(new ToolSpec(
                "unregister_datasource",
                "Unregister Datasource",
                "Detach/unregister a SQL datasource, external REST datasource ('rest:<id>'), or linked ds:// datasource ('ds:<id>') from this Cell.",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID to unregister (e.g. 'crm', 'rest:partner', 'ds:remote-inv')")
                ), List.of("datasourceId")),
                writeHints(true),
                this::handleUnregisterDatasource));

        // ---- 3. Datasheet Schemas (Tables & Columns) ----
        register(new ToolSpec(
                "list_tables",
                "List Tables",
                "List all tables or virtual resources inside any datasource (SQL, 'rest:<id>', 'git:<repo>', 'ds:<id>', or 'cell:system').",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID")
                ), List.of("datasourceId")),
                readOnlyHints(),
                this::handleListTables));

        register(new ToolSpec(
                "get_table_schema",
                "Get Table Schema",
                "Inspect full table metadata: columns, logical DatasheetTypes, native types, primary keys, nullability, editability, attached CellPlugin hooks, and whether ALTER TABLE ADD COLUMN is supported.",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID"),
                        "tableName", prop("string", "Table or virtual resource name")
                ), List.of("datasourceId", "tableName")),
                readOnlyHints(),
                this::handleGetTableSchema));

        register(new ToolSpec(
                "create_table",
                "Create Datasheet Table",
                "Create a new SQL table (datasheet) with typed columns in a writable SQL datasource.",
                schema(Map.of(
                        "datasourceId", prop("string", "Target writable SQL datasource ID"),
                        "tableName", prop("string", "New table name"),
                        "columns", Map.of(
                                "type", "array",
                                "description", "Column definitions",
                                "items", Map.of(
                                        "type", "object",
                                        "properties", Map.of(
                                                "name", prop("string", "Column name"),
                                                "datasheetType", Map.of("type", "string",
                                                        "enum", List.of("STRING", "TEXT", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "TIMESTAMP", "JSON", "BINARY"),
                                                        "description", "Datasheet logical column type (default: STRING)"),
                                                "primaryKey", prop("boolean", "True if part of primary key (default: false)"),
                                                "autoIncrement", prop("boolean", "True for auto-increment integer PK (default: false)"),
                                                "nullable", prop("boolean", "Allow NULLs (default: true unless primaryKey)"),
                                                "defaultValue", prop("string", "Optional SQL default value literal")
                                        ),
                                        "required", List.of("name")
                                )
                        )
                ), List.of("datasourceId", "tableName", "columns")),
                writeHints(false),
                this::handleCreateTable));

        register(new ToolSpec(
                "add_column",
                "Add Column to Datasheet",
                "Add a new column to an existing modifiable SQL table via ALTER TABLE ... ADD COLUMN.",
                schema(Map.of(
                        "datasourceId", prop("string", "SQL datasource ID"),
                        "tableName", prop("string", "Existing table name"),
                        "name", prop("string", "New column name"),
                        "datasheetType", Map.of("type", "string",
                                "enum", List.of("STRING", "TEXT", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "TIMESTAMP", "JSON", "BINARY"),
                                "description", "Datasheet logical column type (default: STRING)"),
                        "nullable", prop("boolean", "Whether NULL is allowed (default: true). If false, defaultValue is required."),
                        "defaultValue", prop("string", "Optional SQL default value literal")
                ), List.of("datasourceId", "tableName", "name")),
                writeHints(false),
                this::handleAddColumn));

        // ---- 4. Using Datasheets (Query, Read, Hook-Guarded Write) ----
        register(new ToolSpec(
                "list_rows",
                "List Datasheet Rows",
                "Query rows from any datasheet (SQL, 'rest:<id>', 'git:<repo>', 'ds:<id>', or 'cell:system') with pagination, sorting, and case-insensitive substring filtering.",
                schema(Map.ofEntries(
                        Map.entry("datasourceId", prop("string", "Datasource ID")),
                        Map.entry("tableName", prop("string", "Table or virtual resource name")),
                        Map.entry("limit", prop("integer", "Max rows per page (1..1000, default: 50)")),
                        Map.entry("offset", prop("integer", "Zero-based row offset (default: 0)")),
                        Map.entry("cursor", prop("string", "Optional keyset/offset pagination cursor from previous pageInfo")),
                        Map.entry("sortBy", prop("string", "Column name to sort by")),
                        Map.entry("sortDir", Map.of("type", "string", "enum", List.of("ASC", "DESC"), "description", "Sort direction")),
                        Map.entry("filter", prop("string", "Case-insensitive substring filter applied across columns (or filterColumn)")),
                        Map.entry("filterColumn", prop("string", "Restrict filter to a single column name")),
                        Map.entry("queryParams", prop("object", "Optional extra query parameters (for REST or Git refs)")),
                        Map.entry("includeTotal", prop("boolean", "Compute total row count in pageInfo (default: true)"))
                ), List.of("datasourceId", "tableName")),
                readOnlyHints(),
                this::handleListRows));

        register(new ToolSpec(
                "get_row",
                "Get Row by Primary Key",
                "Fetch a single row from any datasheet by its primary key value.",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID"),
                        "tableName", prop("string", "Table or virtual resource name"),
                        "primaryKey", prop("string", "Primary key value")
                ), List.of("datasourceId", "tableName", "primaryKey")),
                readOnlyHints(),
                this::handleGetRow));

        register(new ToolSpec(
                "insert_row",
                "Insert Row (Hook-Guarded)",
                "Insert a new row into a writable datasheet through GuardedMutationService, enforcing all attached CellPlugin validation and business logic hooks.",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID"),
                        "tableName", prop("string", "Table or virtual resource name"),
                        "values", prop("object", "Map of column name to value for the new row"),
                        "txId", prop("string", "Optional 2PC transaction ID")
                ), List.of("datasourceId", "tableName", "values")),
                writeHints(false),
                this::handleInsertRow));

        register(new ToolSpec(
                "update_row",
                "Update Row (Hook-Guarded)",
                "Update one or more columns of an existing row by primary key through GuardedMutationService, enforcing all attached CellPlugin hooks (e.g. PriceGuardPlugin).",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID"),
                        "tableName", prop("string", "Table or virtual resource name"),
                        "primaryKey", prop("string", "Primary key of the row to update"),
                        "updates", prop("object", "Map of column name to new value"),
                        "methodOverride", prop("string", "Optional HTTP method override for REST datasources (e.g. 'PUT')"),
                        "txId", prop("string", "Optional 2PC transaction ID")
                ), List.of("datasourceId", "tableName", "primaryKey", "updates")),
                writeHints(false),
                this::handleUpdateRow));

        register(new ToolSpec(
                "delete_row",
                "Delete Row (Hook-Guarded)",
                "Delete a row by primary key through GuardedMutationService, enforcing all attached DELETE hooks.",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID"),
                        "tableName", prop("string", "Table or virtual resource name"),
                        "primaryKey", prop("string", "Primary key of the row to delete"),
                        "txId", prop("string", "Optional 2PC transaction ID")
                ), List.of("datasourceId", "tableName", "primaryKey")),
                writeHints(true),
                this::handleDeleteRow));

        register(new ToolSpec(
                "query_sql",
                "Execute Parameterized SQL Query",
                "Execute a parameterized SELECT SQL query against a query-capable datasource (SQL datasource or linked ds:// datasource with allowQuery=true). Use '?' placeholders with 'params'.",
                schema(Map.of(
                        "datasourceId", prop("string", "SQL or query-enabled 'ds:<id>' datasource ID"),
                        "sql", prop("string", "Parameterized SQL SELECT query"),
                        "params", prop("array", "Optional positional parameter values matching '?' placeholders")
                ), List.of("datasourceId", "sql")),
                readOnlyHints(),
                this::handleQuerySql));

        register(new ToolSpec(
                "invoke_rest_action",
                "Invoke REST Datasource Action",
                "Invoke a custom non-CRUD action defined on a mounted external REST datasource ('rest:<id>').",
                schema(Map.of(
                        "datasourceId", prop("string", "REST datasource ID (with or without 'rest:' prefix)"),
                        "resourceName", prop("string", "Optional resource name scoping the action"),
                        "actionName", prop("string", "Action name defined on the resource or datasource operations"),
                        "pathParams", prop("object", "Optional path parameters"),
                        "queryParams", prop("object", "Optional query parameters"),
                        "body", prop("object", "Optional JSON request body"),
                        "txId", prop("string", "Optional transaction ID")
                ), List.of("datasourceId", "actionName")),
                writeHints(false),
                this::handleInvokeRestAction));

        // ---- 5. Sharing (ds://), Hosted Endpoints, Logic Hooks & Git ----
        register(new ToolSpec(
                "expose_resource",
                "Manage Exposed ds:// Resources",
                "Expose a local datasource as a shareable 'ds://<cellId>/resources/<resourceName>' URI, update its policy, unexpose it, or list all exposed resources.",
                schema(Map.of(
                        "action", Map.of("type", "string", "enum", List.of("expose", "update", "unexpose", "list"), "description", "Operation to perform (default: expose)"),
                        "datasourceId", prop("string", "Local datasource ID to expose (required for 'expose')"),
                        "resourceName", prop("string", "Public resource name (required for 'update'/'unexpose', optional for 'expose')"),
                        "description", prop("string", "Optional description"),
                        "includedTables", prop("array", "Optional allow-list of table names (empty = all tables)"),
                        "readOnly", prop("boolean", "Expose as read-only"),
                        "allowQuery", prop("boolean", "Allow remote parameterized SQL queries"),
                        "enabled", prop("boolean", "Enable/disable access")
                ), List.of()),
                writeHints(false),
                this::handleExposeResource));

        register(new ToolSpec(
                "discover_peer_resources",
                "Discover Peer Cell ds:// Resources",
                "Query a peer Datasheet Cell's identity and list its exposed ds:// resources.",
                schema(Map.of(
                        "target", prop("string", "Peer base URL (e.g. 'http://localhost:8081'), registered cellId, or ds:// URI")
                ), List.of("target")),
                readOnlyHints(),
                this::handleDiscoverPeerResources));

        register(new ToolSpec(
                "link_ds_resource",
                "Link External ds:// Resource",
                "Link a local or remote ds:// resource URI into this Cell as a virtual 'ds:<id>' datasource.",
                schema(Map.of(
                        "resourceUri", prop("string", "Target ds:// URI (e.g. 'ds://cell-a/resources/inventory-feed')"),
                        "id", prop("string", "Optional local short ID (mounted as 'ds:<id>')"),
                        "peerBaseUrl", prop("string", "Peer HTTP base URL if the cellId is not already registered"),
                        "readOnly", prop("boolean", "Mount as read-only locally (default: false)"),
                        "description", prop("string", "Optional description")
                ), List.of("resourceUri")),
                writeHints(false),
                this::handleLinkDsResource));

        register(new ToolSpec(
                "list_endpoints",
                "List Hosted REST Endpoints",
                "List all hosted /endpoints/* REST routes on this Cell and optionally export the live OpenAPI 3.1.0 specification.",
                schema(Map.of(
                        "includeOpenApi", prop("boolean", "Include the full OpenAPI 3.1.0 specification JSON (default: false)")
                ), List.of()),
                readOnlyHints(),
                this::handleListEndpoints));

        register(new ToolSpec(
                "manage_endpoint",
                "Manage Hosted REST Endpoint",
                "Register, update, or delete a hosted /endpoints/* REST route (handlerKind: TABLE_RESOURCE, SQL, or PLUGIN).",
                schema(Map.ofEntries(
                        Map.entry("action", Map.of("type", "string", "enum", List.of("register", "update", "delete"), "description", "Operation to perform")),
                        Map.entry("endpointId", prop("string", "Endpoint ID (required for update/delete; optional for register)")),
                        Map.entry("method", prop("string", "HTTP method: GET, POST, PUT, PATCH, DELETE")),
                        Map.entry("pathTemplate", prop("string", "Route template relative to /endpoints (e.g. '/orders/:id')")),
                        Map.entry("handlerKind", Map.of("type", "string", "enum", List.of("TABLE_RESOURCE", "SQL", "PLUGIN"), "description", "Handler type")),
                        Map.entry("pluginName", prop("string", "RestEndpointPlugin name (for PLUGIN)")),
                        Map.entry("datasourceId", prop("string", "Target datasource ID")),
                        Map.entry("tableName", prop("string", "Target table name (for TABLE_RESOURCE)")),
                        Map.entry("sqlTemplate", prop("string", "Parameterized SQL with :param placeholders (for SQL)")),
                        Map.entry("defaultParams", prop("object", "Default parameter values")),
                        Map.entry("description", prop("string", "Endpoint description")),
                        Map.entry("requestSchema", prop("object", "Optional JSON Schema for request body")),
                        Map.entry("responseSchema", prop("object", "Optional JSON Schema for response body")),
                        Map.entry("enabled", prop("boolean", "Whether endpoint is active (default: true)"))
                ), List.of("action")),
                writeHints(false),
                this::handleManageEndpoint));

        register(new ToolSpec(
                "invoke_endpoint",
                "Invoke Hosted REST Endpoint",
                "Invoke one of this Cell's hosted /endpoints/* REST routes directly.",
                schema(Map.of(
                        "path", prop("string", "Endpoint path relative to /endpoints (e.g. '/quotes/SKU-1001' or '/inventory/items')"),
                        "method", prop("string", "HTTP method (default: GET)"),
                        "queryParams", prop("object", "Optional query parameters"),
                        "headers", prop("object", "Optional headers"),
                        "body", prop("object", "Optional JSON request body"),
                        "txId", prop("string", "Optional transaction ID")
                ), List.of("path")),
                writeHints(false),
                this::handleInvokeEndpoint));

        register(new ToolSpec(
                "manage_plugin_hook",
                "Manage CellPlugin Hooks",
                "List available CellPlugins and active table/column hooks, register a new validation/logic hook, or remove an existing hook.",
                schema(Map.of(
                        "action", Map.of("type", "string", "enum", List.of("list", "register", "delete"), "description", "Operation to perform"),
                        "hookId", prop("string", "Hook ID (required for delete, optional for register)"),
                        "datasourceId", prop("string", "Target datasource ID (required for register)"),
                        "tableName", prop("string", "Target table name (required for register)"),
                        "columnName", prop("string", "Optional column name (omit for row-level hook)"),
                        "pluginName", prop("string", "CellPlugin name (required for register)"),
                        "className", prop("string", "Optional plugin class name"),
                        "gitRepo", prop("string", "Optional Git repo name"),
                        "gitCommitHash", prop("string", "Optional Git commit hash"),
                        "runtime", prop("string", "Optional runtime mode")
                ), List.of("action")),
                writeHints(false),
                this::handleManagePluginHook));

        register(new ToolSpec(
                "git_file",
                "Git-as-a-Database File Operations",
                "List, read, or commit files in a Cell Git repository (e.g. 'cell-logic'). Committing 'endpoints.json' automatically hot-reloads hosted REST endpoints.",
                schema(Map.of(
                        "action", Map.of("type", "string", "enum", List.of("list", "read", "commit"), "description", "Operation to perform"),
                        "repo", prop("string", "Git repository name (default: 'cell-logic')"),
                        "path", prop("string", "Relative file path in the repo (required for read/commit)"),
                        "content", prop("string", "File contents to write and commit (required for commit)"),
                        "message", prop("string", "Optional commit message"),
                        "author", prop("string", "Optional commit author name"),
                        "email", prop("string", "Optional commit author email"),
                        "ref", prop("string", "Optional branch or commit hash for 'list'")
                ), List.of("action")),
                writeHints(false),
                this::handleGitFile));
    }

    // ==================== Handlers ====================

    private Map<String, Object> handleGetCellInfo(JsonNode args) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("cellId", config.cellId());
        info.put("baseUrl", config.selfBaseUrl());
        info.put("runtimeMode", config.workerBaseUrl() == null ? "jvm-inprocess" : "jvm-container");
        info.put("datasources", catalog.listSummaries());
        info.put("restDatasources", restCatalog.listSummaries());
        info.put("exposedResources", exposedResourceService.listSummaries(config.cellId()));
        info.put("dsDatasources", externalDsCatalog.listSummaries());
        info.put("endpoints", endpointRegistry.listAll());
        info.put("gitRepos", gitManager.listRepositories());
        info.put("plugins", logicExecutor.listAvailablePlugins());
        info.put("hooks", hookRegistry.listAll());
        info.put("peers", cellRegistry.listPeers());
        return info;
    }

    private Map<String, Object> handleListDatasources(JsonNode args) {
        boolean includeTables = !args.has("includeTables") || args.get("includeTables").asBoolean(true);
        List<Map<String, Object>> items = new ArrayList<>();

        for (DatasourceConfig.Summary s : catalog.listSummaries()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", s.id());
            item.put("kind", "SQL");
            item.put("readOnly", s.readOnly());
            item.put("supportsQuery", true);
            item.put("databaseProduct", s.databaseProduct());
            if (includeTables) {
                try {
                    item.put("tables", introspector.listTables(s.id()));
                } catch (Exception e) {
                    item.put("tablesError", e.getMessage());
                }
            }
            items.add(item);
        }

        for (Map<String, Object> r : restCatalog.listSummaries()) {
            String shortId = String.valueOf(r.get("id"));
            String fullId = "rest:" + shortId;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", fullId);
            item.put("shortId", shortId);
            item.put("kind", "REST");
            item.put("baseUrl", r.get("baseUrl"));
            item.put("readOnly", r.get("readOnly"));
            item.put("supportsQuery", false);
            if (includeTables) {
                item.put("tables", restDataService.listResources(shortId));
            }
            items.add(item);
        }

        for (String repo : gitManager.listRepositories()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", "git:" + repo);
            item.put("repo", repo);
            item.put("kind", "GIT");
            item.put("readOnly", false);
            item.put("supportsQuery", false);
            if (includeTables) {
                item.put("tables", GitGridSchemas.virtualTables());
            }
            items.add(item);
        }

        for (Map<String, Object> ds : externalDsCatalog.listSummaries()) {
            String shortId = String.valueOf(ds.get("id"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", "ds:" + shortId);
            item.put("shortId", shortId);
            item.put("kind", "DS");
            item.put("resourceUri", ds.get("resourceUri"));
            item.put("readOnly", ds.get("readOnly"));
            item.put("supportsQuery", ds.get("allowQuery"));
            if (includeTables) {
                item.put("tables", ds.get("tables"));
            }
            items.add(item);
        }

        Map<String, Object> sys = new LinkedHashMap<>();
        sys.put("id", EndpointRegistry.SYSTEM_DATASOURCE_ID);
        sys.put("kind", "SYSTEM");
        sys.put("readOnly", false);
        sys.put("supportsQuery", false);
        if (includeTables) {
            sys.put("tables", List.of(EndpointRegistry.TABLE_ENDPOINTS));
        }
        items.add(sys);

        return Map.of("cellId", config.cellId(), "datasources", items);
    }

    private Map<String, Object> handleCreateSqliteDatasource(JsonNode args) throws Exception {
        String id = requireText(args, "id");
        if (!SAFE_DS_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid datasource id: " + id);
        }
        String fileName = optText(args, "fileName");
        boolean readOnly = args.path("readOnly").asBoolean(false);

        Path dataDir = config.dataDir().toAbsolutePath().normalize();
        Files.createDirectories(dataDir);
        Path dbPath = (fileName == null || fileName.isBlank())
                ? dataDir.resolve(id + ".db")
                : dataDir.resolve(fileName.trim()).normalize();
        if (!dbPath.startsWith(dataDir)) {
            throw new IllegalArgumentException("fileName must stay within Cell data directory");
        }
        if (dbPath.getParent() != null) {
            Files.createDirectories(dbPath.getParent());
        }

        DatasourceConfig cfg = new DatasourceConfig(
                id, "jdbc:sqlite:" + dbPath, null, null, "org.sqlite.JDBC", readOnly, 5);
        catalog.register(cfg);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "created");
        out.put("id", id);
        out.put("filePath", dbPath.toString());
        out.put("readOnly", readOnly);
        out.put("tables", introspector.listTables(id));
        return out;
    }

    private Map<String, Object> handleRegisterSqlDatasource(JsonNode args) throws Exception {
        String id = requireText(args, "id");
        String jdbcUrl = requireText(args, "jdbcUrl");
        String username = optText(args, "username");
        String password = args.has("password") && !args.get("password").isNull() ? args.get("password").asText() : null;
        String driver = optText(args, "driverClassName");
        boolean readOnly = args.path("readOnly").asBoolean(false);
        Integer maxPoolSize = args.has("maxPoolSize") && args.get("maxPoolSize").isNumber()
                ? args.get("maxPoolSize").asInt()
                : null;
        boolean testOnly = args.path("testOnly").asBoolean(false);

        DatasourceConfig cfg = new DatasourceConfig(id, jdbcUrl, username, password, driver, readOnly, maxPoolSize);
        if (testOnly) {
            return catalog.testConnection(cfg);
        }
        catalog.register(cfg);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "registered");
        out.put("id", cfg.id());
        out.put("readOnly", cfg.readOnly());
        out.put("tables", introspector.listTables(cfg.id()));
        return out;
    }

    private Map<String, Object> handleRegisterRestDatasource(JsonNode args) {
        RestDatasourceConfig cfg = JsonSupport.MAPPER.convertValue(args, RestDatasourceConfig.class);
        restCatalog.register(cfg);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "registered");
        out.put("id", cfg.id());
        out.put("datasourceId", "rest:" + cfg.id());
        out.put("baseUrl", cfg.baseUrl());
        out.put("resources", cfg.resources().stream().map(RestResourceMapping::name).toList());
        out.put("operations", cfg.operations().stream().map(RestActionMapping::name).toList());
        return out;
    }

    private Map<String, Object> handleImportOpenApiDatasource(JsonNode args) {
        String baseUrl = optText(args, "baseUrl");
        JsonNode spec = resolveOpenApiSpec(args);
        OpenApiImporter.ImportOptions options = new OpenApiImporter.ImportOptions(
                readStringList(args, "includePaths"),
                readStringList(args, "includeTags"));
        boolean previewOnly = args.path("previewOnly").asBoolean(false);
        if (previewOnly) {
            return OpenApiImporter.preview(spec, baseUrl, options);
        }
        String id = requireText(args, "id");
        RestDatasourceConfig cfg = OpenApiImporter.fromOpenApi(
                id,
                baseUrl,
                optText(args, "authType"),
                optText(args, "authToken"),
                optText(args, "authHeader"),
                spec,
                options);
        restCatalog.register(cfg);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "imported");
        out.put("id", cfg.id());
        out.put("datasourceId", "rest:" + cfg.id());
        out.put("baseUrl", cfg.baseUrl());
        out.put("resources", cfg.resources().stream().map(RestResourceMapping::name).toList());
        out.put("operations", cfg.operations().stream().map(RestActionMapping::name).toList());
        return out;
    }

    private Map<String, Object> handleUnregisterDatasource(JsonNode args) {
        String dsId = requireText(args, "datasourceId");
        boolean removed;
        if (dsId.toLowerCase().startsWith("ds:")) {
            removed = externalDsCatalog.unregister(dsId);
        } else if (dsId.toLowerCase().startsWith("rest:")) {
            removed = restCatalog.unregister(dsId);
        } else {
            removed = catalog.unregister(dsId);
        }
        if (!removed) {
            throw new IllegalArgumentException("Datasource not found: " + dsId);
        }
        return Map.of("status", "unregistered", "datasourceId", dsId);
    }

    private Map<String, Object> handleListTables(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        if (EndpointRegistry.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(dsId)) {
            return Map.of(
                    "datasourceId", EndpointRegistry.SYSTEM_DATASOURCE_ID,
                    "sourceKind", "SYSTEM",
                    "tables", List.of(EndpointRegistry.TABLE_ENDPOINTS));
        }
        GridDataProvider provider = providerRegistry.resolve(dsId);
        String canonical = provider.canonicalizeDatasourceId(dsId);
        List<String> tables = provider.listTables(canonical);
        return Map.of("datasourceId", canonical, "sourceKind", provider.sourceKind(), "tables", tables);
    }

    private Map<String, Object> handleGetTableSchema(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String table = requireText(args, "tableName");
        TableMetadata meta;
        if (EndpointRegistry.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(dsId)) {
            if (!EndpointRegistry.TABLE_ENDPOINTS.equalsIgnoreCase(table)) {
                throw new IllegalArgumentException("Unknown system table: " + table);
            }
            meta = EndpointRegistry.gridSchema();
        } else {
            GridDataProvider provider = providerRegistry.resolve(dsId);
            String canonical = provider.canonicalizeDatasourceId(dsId);
            meta = provider.inspectTable(canonical, table);
        }
        return JsonSupport.MAPPER.convertValue(meta, new TypeReference<>() {});
    }

    private Map<String, Object> handleCreateTable(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        JsonNode colsNode = args.get("columns");
        if (colsNode == null || !colsNode.isArray() || colsNode.isEmpty()) {
            throw new IllegalArgumentException("'columns' must be a non-empty array");
        }
        List<CreateTableRequest.ColumnSpec> cols = new ArrayList<>();
        for (JsonNode c : colsNode) {
            String name = requireText(c, "name");
            DatasheetType type = parseDatasheetType(optText(c, "datasheetType"));
            boolean pk = c.path("primaryKey").asBoolean(false);
            boolean autoInc = c.path("autoIncrement").asBoolean(false);
            Boolean nullable = c.has("nullable") && !c.get("nullable").isNull()
                    ? c.get("nullable").asBoolean()
                    : null;
            String defaultVal = optText(c, "defaultValue");
            cols.add(new CreateTableRequest.ColumnSpec(name, type, pk, autoInc, nullable, defaultVal));
        }
        TableMetadata created = dataService.createTable(dsId, new CreateTableRequest(tableName, cols));
        return JsonSupport.MAPPER.convertValue(created, new TypeReference<>() {});
    }

    private Map<String, Object> handleAddColumn(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        String name = requireText(args, "name");
        DatasheetType type = parseDatasheetType(optText(args, "datasheetType"));
        Boolean nullable = args.has("nullable") && !args.get("nullable").isNull()
                ? args.get("nullable").asBoolean()
                : Boolean.TRUE;
        String defaultValue = optText(args, "defaultValue");

        TableMetadata updated = dataService.addColumn(
                dsId, tableName, new AddColumnRequest(name, type, nullable, defaultValue));
        return JsonSupport.MAPPER.convertValue(updated, new TypeReference<>() {});
    }

    private Map<String, Object> handleListRows(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        int limit = args.has("limit") && args.get("limit").isNumber() ? args.get("limit").asInt() : 50;
        int offset = args.has("offset") && args.get("offset").isNumber() ? args.get("offset").asInt() : 0;
        String cursor = optText(args, "cursor");
        String sortBy = optText(args, "sortBy");
        String sortDir = optText(args, "sortDir");
        String filter = optText(args, "filter");
        String filterColumn = optText(args, "filterColumn");
        boolean includeTotal = !args.has("includeTotal") || args.get("includeTotal").asBoolean(true);
        Map<String, String> queryParams = readStringMap(args, "queryParams");

        QueryResult result;
        String canonical;
        if (EndpointRegistry.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(dsId)) {
            if (!EndpointRegistry.TABLE_ENDPOINTS.equalsIgnoreCase(tableName)) {
                throw new IllegalArgumentException("Unknown system table: " + tableName);
            }
            canonical = EndpointRegistry.SYSTEM_DATASOURCE_ID;
            result = endpointRegistry.toGridRows();
        } else {
            GridDataProvider provider = providerRegistry.resolve(dsId);
            canonical = provider.canonicalizeDatasourceId(dsId);
            result = provider.listRows(
                    canonical, tableName, queryParams, limit, offset,
                    cursor, sortBy, sortDir, filter, filterColumn, includeTotal);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("datasourceId", canonical);
        out.put("tableName", tableName);
        out.put("columns", result.getColumns());
        out.put("rows", result.getRows());
        out.put("rowCount", result.rowCount());
        if (result.getPageInfo() != null) {
            out.put("pageInfo", result.getPageInfo());
        }
        return out;
    }

    private Map<String, Object> handleGetRow(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        String pk = requireText(args, "primaryKey");

        Optional<Map<String, Object>> rowOpt;
        String canonical;
        if (EndpointRegistry.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(dsId)) {
            if (!EndpointRegistry.TABLE_ENDPOINTS.equalsIgnoreCase(tableName)) {
                throw new IllegalArgumentException("Unknown system table: " + tableName);
            }
            canonical = EndpointRegistry.SYSTEM_DATASOURCE_ID;
            rowOpt = endpointRegistry.toGridRows().getRows().stream()
                    .filter(r -> pk.equals(String.valueOf(r.get("endpointId"))))
                    .findFirst();
        } else {
            GridDataProvider provider = providerRegistry.resolve(dsId);
            canonical = provider.canonicalizeDatasourceId(dsId);
            rowOpt = provider.findByPrimaryKey(canonical, tableName, pk);
        }
        if (rowOpt.isEmpty()) {
            throw new IllegalArgumentException("Row not found for primary key: " + pk);
        }
        return Map.of(
                "datasourceId", canonical,
                "tableName", tableName,
                "primaryKey", pk,
                "row", rowOpt.get());
    }

    private Map<String, Object> handleInsertRow(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        Map<String, Object> values = readObjectMap(args, "values");
        if (values.isEmpty()) {
            throw new IllegalArgumentException("'values' must be a non-empty object");
        }
        String txId = optText(args, "txId");

        GuardedMutationService.MutationResult res = mutationService.insertRow(dsId, tableName, values, txId);
        if (!res.approved()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("status", "REJECTED");
            if (res.rejectedColumn() != null) {
                details.put("column", res.rejectedColumn());
            }
            details.put("reason", res.rejectionReason());
            throw new ToolExecutionException("Insert rejected: " + res.rejectionReason(), details);
        }
        return Map.of("status", "APPROVED", "row", res.row());
    }

    private Map<String, Object> handleUpdateRow(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        String pk = requireText(args, "primaryKey");
        Map<String, Object> updates = readObjectMap(args, "updates");
        if (updates.isEmpty()) {
            throw new IllegalArgumentException("'updates' must be a non-empty object");
        }
        String methodOverride = optText(args, "methodOverride");
        String txId = optText(args, "txId");

        GuardedMutationService.MutationResult res =
                mutationService.updateRow(dsId, tableName, pk, updates, methodOverride, txId);
        if (res.notFound()) {
            throw new IllegalArgumentException(res.rejectionReason());
        }
        if (!res.approved()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("status", "REJECTED");
            if (res.rejectedColumn() != null) {
                details.put("column", res.rejectedColumn());
            }
            details.put("reason", res.rejectionReason());
            throw new ToolExecutionException("Update rejected: " + res.rejectionReason(), details);
        }
        return Map.of("status", "APPROVED", "updated", res.affected(), "row", res.row());
    }

    private Map<String, Object> handleDeleteRow(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        String pk = requireText(args, "primaryKey");
        String txId = optText(args, "txId");

        GuardedMutationService.MutationResult res = mutationService.deleteRow(dsId, tableName, pk, txId);
        if (res.notFound()) {
            throw new IllegalArgumentException(res.rejectionReason());
        }
        if (!res.approved()) {
            throw new ToolExecutionException("Delete rejected: " + res.rejectionReason(),
                    Map.of("status", "REJECTED", "reason", res.rejectionReason()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "APPROVED");
        out.put("deleted", res.affected());
        if (res.row() != null) {
            out.put("deletedRow", res.row());
        }
        return out;
    }

    private Map<String, Object> handleQuerySql(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String sql = requireText(args, "sql");
        List<Object> params = new ArrayList<>();
        if (args.has("params") && args.get("params").isArray()) {
            for (JsonNode p : args.get("params")) {
                params.add(JsonSupport.MAPPER.convertValue(p, Object.class));
            }
        }
        GridDataProvider provider = providerRegistry.resolve(dsId);
        String canonical = provider.canonicalizeDatasourceId(dsId);
        if (!provider.supportsQuery(canonical)) {
            throw new UnsupportedOperationException(
                    "SQL queries are not supported on datasource '" + canonical + "' (" + provider.sourceKind() + ")");
        }
        QueryResult result = provider.executeQuery(canonical, sql, params.toArray());
        return Map.of(
                "datasourceId", canonical,
                "columns", result.getColumns(),
                "rows", result.getRows(),
                "rowCount", result.rowCount());
    }

    private Map<String, Object> handleInvokeRestAction(JsonNode args) {
        String dsId = requireText(args, "datasourceId");
        String resourceName = optText(args, "resourceName");
        String actionName = requireText(args, "actionName");
        Map<String, String> pathParams = readStringMap(args, "pathParams");
        Map<String, String> queryParams = readStringMap(args, "queryParams");
        Object body = args.has("body") && !args.get("body").isNull()
                ? JsonSupport.MAPPER.convertValue(args.get("body"), Object.class)
                : null;
        String txId = optText(args, "txId");

        CellResponse response = restDataService.invokeAction(
                dsId, resourceName, actionName, pathParams, queryParams, body, txId);
        Map<String, Object> out = JsonSupport.MAPPER.convertValue(response, new TypeReference<>() {});
        if (!response.success()) {
            throw new ToolExecutionException(
                    "REST action failed with status " + response.statusCode() + ": " + response.error(), out);
        }
        return out;
    }

    private Map<String, Object> handleExposeResource(JsonNode args) throws Exception {
        String action = optText(args, "action");
        if (action == null) {
            action = "expose";
        }
        switch (action.toLowerCase()) {
            case "list" -> {
                return Map.of("cellId", config.cellId(),
                        "resources", exposedResourceService.listSummaries(config.cellId()));
            }
            case "expose" -> {
                String dsId = requireText(args, "datasourceId");
                String resourceName = optText(args, "resourceName");
                String description = optText(args, "description");
                List<String> includedTables = readStringList(args, "includedTables");
                Boolean readOnly = args.has("readOnly") && !args.get("readOnly").isNull()
                        ? args.get("readOnly").asBoolean() : null;
                Boolean allowQuery = args.has("allowQuery") && !args.get("allowQuery").isNull()
                        ? args.get("allowQuery").asBoolean() : null;
                Boolean enabled = args.has("enabled") && !args.get("enabled").isNull()
                        ? args.get("enabled").asBoolean() : null;
                ExposedDatasourceResource saved = exposedResourceService.expose(
                        config.cellId(),
                        new ExposedResourceRequest(resourceName, dsId, description, includedTables, readOnly, allowQuery, enabled));
                return exposedResourceService.toSummary(config.cellId(), saved, false);
            }
            case "update" -> {
                String resourceName = requireText(args, "resourceName");
                Map<String, Object> updates = JsonSupport.MAPPER.convertValue(args, new TypeReference<>() {});
                updates.remove("action");
                updates.remove("resourceName");
                ExposedDatasourceResource updated = exposedResourceService.patch(resourceName, updates);
                return exposedResourceService.toSummary(config.cellId(), updated, false);
            }
            case "unexpose" -> {
                String resourceName = requireText(args, "resourceName");
                boolean removed = exposedResourceService.unexpose(resourceName);
                if (!removed) {
                    throw new IllegalArgumentException("Exposed resource not found: " + resourceName);
                }
                return Map.of("status", "unexposed", "resourceName", resourceName);
            }
            default -> throw new IllegalArgumentException("Unknown expose_resource action: " + action);
        }
    }

    private Map<String, Object> handleDiscoverPeerResources(JsonNode args) {
        String target = requireText(args, "target");
        ExternalDsDataService.PeerDiscoveryResult discovered = externalDsDataService.discoverPeer(target);
        return JsonSupport.MAPPER.convertValue(discovered, new TypeReference<>() {});
    }

    private Map<String, Object> handleLinkDsResource(JsonNode args) {
        String resourceUri = requireText(args, "resourceUri");
        String id = optText(args, "id");
        String peerBaseUrl = optText(args, "peerBaseUrl");
        boolean readOnly = args.path("readOnly").asBoolean(false);
        String description = optText(args, "description");

        ExternalDsConfig cfg = externalDsDataService.link(id, resourceUri, peerBaseUrl, readOnly, description);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "linked");
        out.put("id", cfg.id());
        out.put("datasourceId", cfg.fullDatasourceId());
        out.put("resourceUri", cfg.resourceUri());
        out.put("cellId", cfg.cellId());
        out.put("peerBaseUrl", cfg.peerBaseUrl());
        out.put("targetKind", cfg.targetKind());
        out.put("tables", cfg.tables());
        out.put("readOnly", cfg.effectiveReadOnly());
        out.put("allowQuery", cfg.allowQuery());
        out.put("description", cfg.description());
        return out;
    }

    private Map<String, Object> handleListEndpoints(JsonNode args) {
        boolean includeOpenApi = args.path("includeOpenApi").asBoolean(false);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("endpoints", endpointRegistry.listAll());
        if (includeOpenApi) {
            out.put("openApi", OpenApiGenerator.generate(
                    config.cellId(), config.selfBaseUrl(), endpointRegistry.listAll()));
        }
        return out;
    }

    private Map<String, Object> handleManageEndpoint(JsonNode args) {
        String action = requireText(args, "action").toLowerCase();
        switch (action) {
            case "register" -> {
                Map<String, Object> map = JsonSupport.MAPPER.convertValue(args, new TypeReference<>() {});
                map.remove("action");
                EndpointDefinition def = JsonSupport.MAPPER.convertValue(map, EndpointDefinition.class);
                EndpointDefinition saved = endpointRegistry.register(def);
                return Map.of("status", "registered", "endpoint", saved);
            }
            case "update" -> {
                String endpointId = requireText(args, "endpointId");
                Map<String, Object> updates = JsonSupport.MAPPER.convertValue(args, new TypeReference<>() {});
                updates.remove("action");
                updates.remove("endpointId");
                EndpointDefinition updated = endpointRegistry.patch(endpointId, updates);
                return Map.of("status", "updated", "endpoint", updated);
            }
            case "delete" -> {
                String endpointId = requireText(args, "endpointId");
                if (!endpointRegistry.remove(endpointId)) {
                    throw new IllegalArgumentException("Endpoint not found: " + endpointId);
                }
                return Map.of("status", "deleted", "endpointId", endpointId);
            }
            default -> throw new IllegalArgumentException("Unknown manage_endpoint action: " + action);
        }
    }

    private Map<String, Object> handleInvokeEndpoint(JsonNode args) throws Exception {
        String path = requireText(args, "path");
        String method = optText(args, "method");
        if (method == null) {
            method = "GET";
        }
        Map<String, String> queryParams = readStringMap(args, "queryParams");
        Map<String, String> headers = readStringMap(args, "headers");
        Object body = null;
        String rawBody = null;
        if (args.has("body") && !args.get("body").isNull()) {
            body = JsonSupport.MAPPER.convertValue(args.get("body"), Object.class);
            rawBody = JsonSupport.MAPPER.writeValueAsString(body);
        }
        String txId = optText(args, "txId");

        EndpointResponse response = endpointDispatcher.dispatch(
                method, path, queryParams, headers, body, rawBody, txId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("statusCode", response.getStatusCode());
        out.put("headers", response.getHeaders());
        out.put("body", response.getBody());
        if (response.getStatusCode() >= 400) {
            throw new ToolExecutionException("Endpoint returned HTTP " + response.getStatusCode(), out);
        }
        return out;
    }

    private Map<String, Object> handleManagePluginHook(JsonNode args) {
        String action = requireText(args, "action").toLowerCase();
        switch (action) {
            case "list" -> {
                return Map.of(
                        "plugins", logicExecutor.listAvailablePlugins(),
                        "hooks", hookRegistry.listAll());
            }
            case "register" -> {
                String dsId = requireText(args, "datasourceId");
                String tableName = requireText(args, "tableName");
                String pluginName = requireText(args, "pluginName");
                PluginHook hook = new PluginHook(
                        optText(args, "hookId"),
                        dsId,
                        tableName,
                        optText(args, "columnName"),
                        pluginName,
                        optText(args, "className"),
                        optText(args, "gitRepo"),
                        optText(args, "gitCommitHash"),
                        optText(args, "runtime"));
                PluginHook saved = hookRegistry.register(hook);
                return Map.of("status", "registered", "hook", saved);
            }
            case "delete" -> {
                String hookId = requireText(args, "hookId");
                if (!hookRegistry.remove(hookId)) {
                    throw new IllegalArgumentException("Hook not found: " + hookId);
                }
                return Map.of("status", "deleted", "hookId", hookId);
            }
            default -> throw new IllegalArgumentException("Unknown manage_plugin_hook action: " + action);
        }
    }

    private Map<String, Object> handleGitFile(JsonNode args) throws Exception {
        String action = requireText(args, "action").toLowerCase();
        String rawRepo = optText(args, "repo");
        String repo = (rawRepo == null) ? "cell-logic" : rawRepo;
        switch (action) {
            case "list" -> {
                QueryResult files = gitManager.listFiles(repo, optText(args, "ref"));
                return Map.of("repo", repo, "files", files.getRows());
            }
            case "read" -> {
                String path = requireText(args, "path");
                String content = gitManager.readFile(repo, path)
                        .orElseThrow(() -> new IllegalArgumentException("File not found in repo '" + repo + "': " + path));
                return Map.of("repo", repo, "path", path, "content", content);
            }
            case "commit" -> {
                String path = requireText(args, "path");
                String content = args.has("content") && !args.get("content").isNull()
                        ? args.get("content").asText()
                        : "";
                String commitHash = gitManager.upsertFileAndCommit(
                        repo, path, content, optText(args, "message"), optText(args, "author"), optText(args, "email"));
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "COMMITTED");
                out.put("repo", repo);
                out.put("path", path);
                out.put("commitHash", commitHash);
                if (GitEndpointManifestLoader.isManifestPath(path)) {
                    out.put("endpointsReloaded", manifestLoader.reloadRepo(repo));
                }
                return out;
            }
            default -> throw new IllegalArgumentException("Unknown git_file action: " + action);
        }
    }

    // ==================== Helpers ====================

    private static Map<String, Object> successResult(Map<String, Object> data) {
        Map<String, Object> result = new LinkedHashMap<>();
        String jsonText;
        try {
            jsonText = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(data);
        } catch (Exception e) {
            jsonText = String.valueOf(data);
        }
        result.put("content", List.of(Map.of("type", "text", "text", jsonText)));
        result.put("structuredContent", data);
        result.put("isError", false);
        return result;
    }

    private static Map<String, Object> errorResult(String message, Map<String, Object> details) {
        Map<String, Object> result = new LinkedHashMap<>();
        String text = message;
        if (details != null && !details.isEmpty()) {
            try {
                text = message + "\n" + JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(details);
            } catch (Exception ignored) {
            }
        }
        result.put("content", List.of(Map.of("type", "text", "text", text)));
        result.put("isError", true);
        return result;
    }

    private static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        s.put("properties", properties);
        if (!required.isEmpty()) {
            s.put("required", required);
        }
        return s;
    }

    private static Map<String, Object> prop(String type, String description) {
        return Map.of("type", type, "description", description);
    }

    private static Map<String, Object> readOnlyHints() {
        return Map.of("readOnlyHint", true, "idempotentHint", true);
    }

    private static Map<String, Object> writeHints(boolean destructive) {
        return Map.of("readOnlyHint", false, "destructiveHint", destructive);
    }

    private static String requireText(JsonNode node, String field) {
        String val = optText(node, field);
        if (val == null || val.isBlank()) {
            throw new IllegalArgumentException("Missing required argument: '" + field + "'");
        }
        return val;
    }

    private static String optText(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        String text = node.get(field).asText();
        return text.isBlank() ? null : text.trim();
    }

    private static DatasheetType parseDatasheetType(String raw) {
        if (raw == null || raw.isBlank()) {
            return DatasheetType.STRING;
        }
        return DatasheetType.valueOf(raw.trim().toUpperCase());
    }

    private static Map<String, Object> readObjectMap(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull() || !node.get(field).isObject()) {
            return Map.of();
        }
        return JsonSupport.MAPPER.convertValue(node.get(field), new TypeReference<>() {});
    }

    private static Map<String, String> readStringMap(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull() || !node.get(field).isObject()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : node.get(field).properties()) {
            out.put(e.getKey(), e.getValue().isNull() ? "" : e.getValue().asText());
        }
        return out;
    }

    private static List<String> readStringList(JsonNode node, String field) {
        if (node == null || !node.has(field) || !node.get(field).isArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode n : node.get(field)) {
            String s = n.asText("");
            if (!s.isBlank()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    private static JsonNode resolveOpenApiSpec(JsonNode args) {
        if (args.has("spec") && !args.get("spec").isNull()) {
            JsonNode specNode = args.get("spec");
            return specNode.isTextual() ? OpenApiImporter.parseSpec(specNode.asText()) : specNode;
        }
        String specText = optText(args, "specText");
        if (specText != null) {
            return OpenApiImporter.parseSpec(specText);
        }
        String specUrl = optText(args, "specUrl");
        if (specUrl != null) {
            return OpenApiImporter.fetchSpec(
                    specUrl,
                    optText(args, "specAuthType"),
                    optText(args, "specAuthToken"),
                    optText(args, "specAuthHeader"));
        }
        throw new IllegalArgumentException("Provide 'spec', 'specText' (JSON/YAML), or 'specUrl'");
    }

    private static final class ToolExecutionException extends RuntimeException {
        private final Map<String, Object> details;

        ToolExecutionException(String message, Map<String, Object> details) {
            super(message);
            this.details = details;
        }

        Map<String, Object> details() {
            return details;
        }
    }
}
