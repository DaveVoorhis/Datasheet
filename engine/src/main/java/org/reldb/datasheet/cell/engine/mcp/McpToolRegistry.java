package org.reldb.datasheet.cell.engine.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Setter;
import org.reldb.datasheet.cell.engine.EngineVersion;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.app.ApplicationBundleManifest;
import org.reldb.datasheet.cell.engine.app.ApplicationDefinition;
import org.reldb.datasheet.cell.engine.app.ApplicationIconSupport;
import org.reldb.datasheet.cell.engine.app.ApplicationPackageService;
import org.reldb.datasheet.cell.engine.app.ApplicationSchemas;
import org.reldb.datasheet.cell.engine.app.ApplicationService;
import org.reldb.datasheet.cell.engine.app.ApplicationVersionSupport;
import org.reldb.datasheet.cell.engine.catalog.AddColumnRequest;
import org.reldb.datasheet.cell.engine.catalog.CreateTableRequest;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.ForeignKeySpec;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.datasheet.DatasourceRenameRecord;
import org.reldb.datasheet.cell.engine.datasheet.DatasourceRenamedException;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManager;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManifest;
import org.reldb.datasheet.cell.engine.derived.DerivedDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.cell.engine.derived.DerivedDefinitionMode;
import org.reldb.datasheet.cell.engine.derived.DerivedDefinitionTranslator;
import org.reldb.datasheet.cell.engine.derived.DerivedGraphSpec;
import org.reldb.datasheet.cell.engine.derived.DerivedQbeSpec;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDispatcher;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.endpoint.OpenApiGenerator;
import org.reldb.datasheet.cell.engine.execution.CompositeLogicExecutor;
import org.reldb.datasheet.cell.engine.execution.GitArtifactService;
import org.reldb.datasheet.cell.engine.execution.GuardedMutationService;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.execution.WorkerPoolRegistry;
import org.reldb.datasheet.cell.engine.file.FileDataService;
import org.reldb.datasheet.cell.engine.file.FileDatasourceCatalog;
import org.reldb.datasheet.cell.engine.file.FileDatasourceConfig;
import org.reldb.datasheet.cell.engine.file.FileDatasourceFormat;
import org.reldb.datasheet.cell.engine.form.FormCodeBehindService;
import org.reldb.datasheet.cell.engine.form.FormDefinition;
import org.reldb.datasheet.cell.engine.form.FormSchemas;
import org.reldb.datasheet.cell.engine.form.FormService;
import org.reldb.datasheet.cell.engine.form.FormViewWriteService;
import org.reldb.datasheet.cell.engine.form.FormWriteTarget;
import org.reldb.datasheet.cell.engine.form.SubformQueryService;
import org.reldb.datasheet.cell.engine.form.SubformRef;
import org.reldb.datasheet.cell.engine.git.GitGridSchemas;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.iam.IamService;
import org.reldb.datasheet.cell.engine.lookup.ColumnLookupConfig;
import org.reldb.datasheet.cell.engine.lookup.LookupRegistry;
import org.reldb.datasheet.cell.engine.lookup.LookupService;
import org.reldb.datasheet.cell.engine.migration.LiquibaseMigrationService;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.engine.report.EvaluatedReport;
import org.reldb.datasheet.cell.engine.report.ReportDefinition;
import org.reldb.datasheet.cell.engine.report.ReportExportService;
import org.reldb.datasheet.cell.engine.report.ReportOutputFormat;
import org.reldb.datasheet.cell.engine.report.ReportSchemas;
import org.reldb.datasheet.cell.engine.report.ReportService;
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
import org.reldb.datasheet.cell.engine.tx.DistributedTransaction;
import org.reldb.datasheet.cell.engine.tx.TransactionCoordinator;
import org.reldb.datasheet.cell.engine.type.CustomDatasheetTypeConfig;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
import org.reldb.datasheet.cell.sdk.SdkVersion;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.CellUri;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.LookupOption;
import org.reldb.datasheet.cell.sdk.FormEventRequest;
import org.reldb.datasheet.cell.sdk.FormEventResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Defines and executes all MCP tools for creating, deriving, editing, managing, sharing, and querying Datasheets.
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
    private final DerivedDatasourceCatalog derivedCatalog;
    private final SchemaIntrospector introspector;
    private final JdbcDataService dataService;
    private final RestDataService restDataService;
    private final ExternalDsDataService externalDsDataService;
    private final DerivedDataService derivedDataService;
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
    private final DatasheetManager datasheetManager;
    @Setter
    private volatile IamService iamService;
    @Setter
    private volatile GitArtifactService artifactService;
    @Setter
    private volatile WorkerPoolRegistry workerPool;
    @Setter
    private volatile TransactionCoordinator txCoordinator;
    @Setter
    private volatile LiquibaseMigrationService migrationService;
    @Setter
    private volatile LookupRegistry lookupRegistry;
    @Setter
    private volatile LookupService lookupService;
    @Setter
    private volatile ProgrammaticDatasourceCatalog programmaticCatalog;
    @Setter
    private volatile ProgrammaticDataService programmaticDataService;
    @Setter
    private volatile FileDatasourceCatalog fileCatalog;
    @Setter
    private volatile FileDataService fileDataService;
    @Setter
    private volatile DatasheetTypeService typeService;
    @Setter
    private volatile FormService formService;
    @Setter
    private volatile FormCodeBehindService formCodeBehindService;
    @Setter
    private volatile FormViewWriteService formViewWriteService;
    @Setter
    private volatile SubformQueryService subformQueryService;
    @Setter
    private volatile ApplicationService applicationService;
    @Setter
    private volatile ApplicationPackageService applicationPackageService;
    @Setter
    private volatile ReportService reportService;
    @Setter
    private volatile ReportExportService reportExportService;

    private final Map<String, ToolSpec> tools = new LinkedHashMap<>();

    public McpToolRegistry(
            CellConfig config,
            DatasourceCatalog catalog,
            RestDatasourceCatalog restCatalog,
            ExternalDsCatalog externalDsCatalog,
            DerivedDatasourceCatalog derivedCatalog,
            SchemaIntrospector introspector,
            JdbcDataService dataService,
            RestDataService restDataService,
            ExternalDsDataService externalDsDataService,
            DerivedDataService derivedDataService,
            ExposedResourceService exposedResourceService,
            DataProviderRegistry providerRegistry,
            GitRepositoryManager gitManager,
            HookRegistry hookRegistry,
            LogicExecutor logicExecutor,
            GuardedMutationService mutationService,
            EndpointRegistry endpointRegistry,
            EndpointDispatcher endpointDispatcher,
            GitEndpointManifestLoader manifestLoader,
            CellRegistry cellRegistry,
            DatasheetManager datasheetManager) {
        this.config = config;
        this.catalog = catalog;
        this.restCatalog = restCatalog;
        this.externalDsCatalog = externalDsCatalog;
        this.derivedCatalog = derivedCatalog;
        this.introspector = introspector;
        this.dataService = dataService;
        this.restDataService = restDataService;
        this.externalDsDataService = externalDsDataService;
        this.derivedDataService = derivedDataService;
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
        this.datasheetManager = datasheetManager;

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
        } catch (SecurityException e) {
            throw e;
        } catch (DatasourceRenamedException e) {
            DatasourceRenameRecord rec = e.getRenameRecord();
            return errorResult(e.getMessage(), Map.of(
                    "code", "DATASOURCE_RENAMED",
                    "kind", rec.kind(),
                    "oldId", rec.oldId(),
                    "newId", rec.newId(),
                    "renamedAt", rec.renamedAt(),
                    "advice", "Update your reference from '" + rec.oldId() + "' to '" + rec.newId() + "'."));
        } catch (ToolExecutionException e) {
            return errorResult(e.getMessage(), e.details());
        } catch (Exception e) {
            Optional<DatasourceRenameRecord> renameOpt = detectRenamedArg(safeArgs);
            if (renameOpt.isPresent()) {
                DatasourceRenameRecord rec = renameOpt.get();
                return errorResult(rec.adviceMessage(), Map.of(
                        "code", "DATASOURCE_RENAMED",
                        "kind", rec.kind(),
                        "oldId", rec.oldId(),
                        "newId", rec.newId(),
                        "renamedAt", rec.renamedAt(),
                        "advice", "Update your reference from '" + rec.oldId() + "' to '" + rec.newId() + "'."));
            }
            String msg = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName()
                    : e.getMessage();
            return errorResult(msg, null);
        }
    }

    private Optional<DatasourceRenameRecord> detectRenamedArg(JsonNode args) {
        if (args == null || !args.isObject()) {
            return Optional.empty();
        }
        String dsId = optText(args, "datasourceId");
        if ("views".equalsIgnoreCase(dsId)) {
            String tbl = optText(args, "tableName");
            if (tbl != null) {
                Optional<DatasourceRenameRecord> viewRen = datasheetManager.findDatasourceRename("VIEW", tbl);
                if (viewRen.isPresent()) {
                    return viewRen;
                }
            }
        }
        if (dsId != null) {
            Optional<DatasourceRenameRecord> found = datasheetManager.findDatasourceRenameAnyKind(dsId);
            if (found.isPresent()) {
                return found;
            }
        }
        String id = optText(args, "id");
        if (id != null) {
            Optional<DatasourceRenameRecord> found = datasheetManager.findDatasourceRenameAnyKind(id);
            if (found.isPresent()) {
                return found;
            }
        }
        String repo = optText(args, "repo");
        if (repo != null) {
            return datasheetManager.findDatasourceRename("GIT", repo);
        }
        return Optional.empty();
    }

    private void register(ToolSpec spec) {
        tools.put(spec.name(), spec);
    }

    private void registerAllTools() {
        // ---- 0. Datasheet Workspace Management ----
        register(new ToolSpec(
                "list_datasheets",
                "List Datasheets",
                "List all persisted Datasheet workspaces in this Cell and see which Datasheet is currently active.",
                schema(Map.of(), List.of()),
                readOnlyHints(),
                this::handleListDatasheets));

        register(new ToolSpec(
                "create_datasheet",
                "Create Datasheet Workspace",
                "Create a new persisted Datasheet workspace (blank or cloned from the active Datasheet) with its own data directory, and optionally activate it immediately.",
                schema(Map.of(
                        "id", prop("string", "Unique Datasheet ID (e.g. 'finance-q1', 'sales-ops')"),
                        "name", prop("string", "Human-readable Datasheet name"),
                        "description", prop("string", "Optional description"),
                        "dataDir", prop("string", "Optional custom directory path for this Datasheet's files (defaults to '<cellDataDir>/datasheets/<id>')"),
                        "cloneActive", prop("boolean", "Clone the currently active Datasheet's datasources, local SQLite DBs, Git repos, derived definitions, hooks, and endpoints (default: false)"),
                        "activate", prop("boolean", "Switch to the new Datasheet immediately (default: true)")
                ), List.of("id")),
                writeHints(false),
                this::handleCreateDatasheet));

        register(new ToolSpec(
                "mount_datasheet",
                "Mount Existing Datasheet Directory",
                "Mount an existing Datasheet directory (containing manifest.json) into this Cell and optionally activate it.",
                schema(Map.of(
                        "dataDir", prop("string", "Path to an existing Datasheet directory containing manifest.json"),
                        "id", prop("string", "Optional ID override for this Cell (defaults to the manifest ID)"),
                        "activate", prop("boolean", "Switch to the mounted Datasheet immediately (default: true)")
                ), List.of("dataDir")),
                writeHints(false),
                this::handleMountDatasheet));

        register(new ToolSpec(
                "switch_datasheet",
                "Switch Active Datasheet",
                "Persist the current Datasheet and switch the Cell workspace to another persisted Datasheet ID.",
                schema(Map.of(
                        "id", prop("string", "Target Datasheet ID to activate")
                ), List.of("id")),
                writeHints(false),
                this::handleSwitchDatasheet));

        // ---- 1. Discovery & Inspection ----
        register(new ToolSpec(
                "get_cell_info",
                "Get Cell Info",
                "Inspect this Datasheet Cell's identity, active Datasheet, connected SQL/REST/ds:// datasources, Views, Git repositories, hosted REST endpoints, plugins, hooks, and peer Cells.",
                schema(Map.of(), List.of()),
                readOnlyHints(),
                this::handleGetCellInfo));

        register(new ToolSpec(
                "list_datasources",
                "List Datasources",
                "List all unified datasources in the active Datasheet across SQL (JDBC), Views ('views'), external REST (rest:<id>), programmatic (prog:<id>), files (file:<id>), Git (git:<repo>), linked ds:// resources (ds:<id>), and system datasources ('cell:system', 'forms', 'form:<id>', 'applications', 'app:<id>').",
                schema(Map.of(
                        "includeTables", prop("boolean", "Whether to include table/resource names for each datasource (default: true)")
                ), List.of()),
                readOnlyHints(),
                this::handleListDatasources));

        // ---- 2. Creating, Deriving & Editing Datasources ----
        register(new ToolSpec(
                "create_sqlite_datasource",
                "Create SQLite Datasource",
                "Create (or open) a local persistent SQLite database in the active Datasheet's data directory and register it as a SQL datasource ready for creating datasheet tables.",
                schema(Map.of(
                        "id", prop("string", "Unique datasource ID (e.g. 'crm', 'analytics')"),
                        "fileName", prop("string", "Optional relative SQLite file name inside the active Datasheet data directory (defaults to 'db/<id>.db')"),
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
                        "autoIncludeTables", prop("boolean", "Automatically include all existing tables in this database (default: true)"),
                        "includedTables", prop("array", "Explicit list of tables to include when autoIncludeTables is false"),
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
                "register_programmatic_datasource",
                "Register Programmatic Datasource",
                "Mount a programmatic DatasourcePlugin (in-process JVM, containerized JVM, Python, JavaScript, or Git commit-pinned) as a virtual Datasheet ('prog:<id>'), either update-able or read-only.",
                schema(Map.ofEntries(
                        Map.entry("id", prop("string", "Short ID (mounted as 'prog:<id>')")),
                        Map.entry("pluginName", prop("string", "Name of the DatasourcePlugin implementation")),
                        Map.entry("runtime", prop("string", "Execution runtime: jvm-inprocess, jvm-container, python, or js (default: jvm-inprocess)")),
                        Map.entry("gitRepo", prop("string", "Optional Git repository name containing the plugin source/JAR")),
                        Map.entry("gitCommitHash", prop("string", "Optional Git commit hash or ref (e.g. HEAD)")),
                        Map.entry("readOnly", prop("boolean", "Force read-only mode (default: false; plugin may still enforce read-only)")),
                        Map.entry("supportsQuery", prop("boolean", "Optional override for query support")),
                        Map.entry("description", prop("string", "Optional description")),
                        Map.entry("config", prop("object", "Optional configuration map passed to the plugin on every call"))
                ), List.of("id", "pluginName")),
                writeHints(false),
                this::handleRegisterProgrammaticDatasource));

        register(new ToolSpec(
                "register_file_datasource",
                "Register File Datasource",
                "Mount a .csv, .txt, .xls, or .xlsx file as a virtual Datasheet ('file:<id>') in either read-only or update-able mode.",
                schema(Map.ofEntries(
                        Map.entry("id", prop("string", "Short ID (mounted as 'file:<id>')")),
                        Map.entry("filePath", prop("string", "Path to .csv, .txt, .xls, or .xlsx file (absolute or relative to Datasheet directory)")),
                        Map.entry("format", Map.of("type", "string", "enum", List.of("AUTO", "CSV", "TXT", "XLS", "XLSX"), "description", "File format (default: AUTO from extension)")),
                        Map.entry("readOnly", prop("boolean", "Mount as read-only (default: false)")),
                        Map.entry("hasHeader", prop("boolean", "Whether row 1 is a header row (default: true; ignored for .txt)")),
                        Map.entry("delimiter", prop("string", "CSV delimiter character (default: ',')")),
                        Map.entry("charset", prop("string", "File charset (default: 'UTF-8')")),
                        Map.entry("primaryKeyColumn", prop("string", "Optional primary key column name (none by default)")),
                        Map.entry("tableName", prop("string", "Optional table name override (defaults to filename stem for CSV/TXT or sheet name)")),
                        Map.entry("description", prop("string", "Optional description")),
                        Map.entry("createIfMissing", prop("boolean", "Create a new empty file if it does not exist yet (default: false)")),
                        Map.entry("columns", prop("array", "Optional column headers when createIfMissing=true")),
                        Map.entry("sheetName", prop("string", "Optional single Excel tab/sheet name to mount (or initial sheet name when createIfMissing=true)")),
                        Map.entry("startRow", prop("integer", "Optional 1-based starting row for Excel .xls/.xlsx sheets to skip leading headings (default: 1)")),
                        Map.entry("startColumn", prop("string", "Optional 1-based starting column number or Excel column letter (e.g. 2 or 'B') for Excel .xls/.xlsx sheets to skip left legends (default: 1)")),
                        Map.entry("sheetOffsets", prop("object", "Optional per-tab offset and header map for multi-tab Excel workbooks: {\"TabName\": {\"startRow\": 4, \"startColumn\": 2, \"hasHeader\": true}}")),
                        Map.entry("txtMode", Map.of("type", "string", "enum", List.of("ROWS", "TEXT"), "description", "For .txt files: 'ROWS' (default grid) or 'TEXT' (plain text editor)")),
                        Map.entry("splitSheets", prop("boolean", "When true on an Excel workbook with multiple tabs, mount each tab as a distinct file:<id>-<sheet> datasource"))
                ), List.of("id", "filePath")),
                writeHints(false),
                this::handleRegisterFileDatasource));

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
                "create_derived_datasource",
                "Create Derived View",
                "Create or preview a derived View ('views/<id>', URI 'ds://<cellId>/views/<id>') from existing datasources via SQL (SQL_QUERY / CROSS_SOURCE_SQL), relational Graph (GRAPH), or Query-by-Example (QBE). Supports live virtual or materialized (and optionally editable) SQLite snapshots.",
                schema(Map.ofEntries(
                        Map.entry("id", prop("string", "View name / ID (addressed under datasourceId='views', tableName='<id>', URI 'ds://<cellId>/views/<id>')")),
                        Map.entry("definitionMode", Map.of("type", "string", "enum", List.of("SQL", "GRAPH", "QBE"), "description", "Authoring mode (default: SQL)")),
                        Map.entry("kind", Map.of("type", "string", "enum", List.of("SQL_QUERY", "CROSS_SOURCE_SQL"), "description", "Derivation execution kind")),
                        Map.entry("sourceDatasourceId", prop("string", "Query-capable datasource ID for SQL_QUERY")),
                        Map.entry("inputs", prop("array", "Array of { alias, datasourceId, tableName, queryParams } inputs for CROSS_SOURCE_SQL")),
                        Map.entry("sql", prop("string", "Read-only SELECT / WITH / VALUES SQL query (optional if graph or qbe is supplied)")),
                        Map.entry("graph", prop("object", "Relational algebra graph spec { nodes, edges, outputNodeId } when definitionMode='GRAPH'")),
                        Map.entry("qbe", prop("object", "Query-by-Example spec { tables, computedColumns, conditionBox, distinct, limit } when definitionMode='QBE'")),
                        Map.entry("primaryKeyColumn", prop("string", "Optional primary key column name in result")),
                        Map.entry("materialized", prop("boolean", "Persist result as refreshable SQLite snapshot (default: false)")),
                        Map.entry("editable", prop("boolean", "Allow hook-guarded row edits when materialized (default: false)")),
                        Map.entry("readOnly", prop("boolean", "Force read-only (default: false)")),
                        Map.entry("description", prop("string", "Optional description")),
                        Map.entry("parameters", prop("array", "Optional array of view parameters { name, type, label, description, required, defaultValue } referenced as :name in SQL/Graph/QBE")),
                        Map.entry("paramValues", prop("object", "Optional map of parameter values when previewing or materializing a parameterized view")),
                        Map.entry("previewOnly", prop("boolean", "If true, evaluate and return schema/sample rows without saving (default: false)"))
                ), List.of("id")),
                writeHints(false),
                this::handleCreateDerivedDatasource));

        register(new ToolSpec(
                "update_derived_datasource",
                "Update Derived View",
                "Edit an existing View's query, relational graph, QBE definition, inputs, materialization, or editability flags.",
                schema(Map.ofEntries(
                        Map.entry("id", prop("string", "View name / ID")),
                        Map.entry("definitionMode", Map.of("type", "string", "enum", List.of("SQL", "GRAPH", "QBE"), "description", "Updated authoring mode")),
                        Map.entry("kind", Map.of("type", "string", "enum", List.of("SQL_QUERY", "CROSS_SOURCE_SQL"), "description", "Updated derivation kind")),
                        Map.entry("sourceDatasourceId", prop("string", "Updated sourceDatasourceId")),
                        Map.entry("inputs", prop("array", "Updated CROSS_SOURCE_SQL inputs")),
                        Map.entry("sql", prop("string", "Updated SELECT / WITH / VALUES SQL")),
                        Map.entry("graph", prop("object", "Updated relational algebra graph spec")),
                        Map.entry("qbe", prop("object", "Updated Query-by-Example spec")),
                        Map.entry("primaryKeyColumn", prop("string", "Updated primary key column")),
                        Map.entry("materialized", prop("boolean", "Toggle materialized SQLite persistence")),
                        Map.entry("editable", prop("boolean", "Toggle row editing when materialized")),
                        Map.entry("readOnly", prop("boolean", "Toggle readOnly")),
                        Map.entry("description", prop("string", "Updated description")),
                        Map.entry("parameters", prop("array", "Updated array of view parameters { name, type, label, description, required, defaultValue }")),
                        Map.entry("paramValues", prop("object", "Optional map of parameter values for materialized refresh")),
                        Map.entry("newId", prop("string", "Optional new View name to rename this View and update references")),
                        Map.entry("refresh", prop("boolean", "Re-materialize immediately if materialized (default: true)"))
                ), List.of("id")),
                writeHints(false),
                this::handleUpdateDerivedDatasource));

        register(new ToolSpec(
                "translate_derived_definition",
                "Translate Derived Definition Mode",
                "Convert a derived datasource definition interchangeably between SQL, relational Graph (GRAPH), and Query-by-Example (QBE).",
                schema(Map.ofEntries(
                        Map.entry("sourceMode", Map.of("type", "string", "enum", List.of("SQL", "GRAPH", "QBE"), "description", "Source definition mode")),
                        Map.entry("targetMode", Map.of("type", "string", "enum", List.of("SQL", "GRAPH", "QBE"), "description", "Target definition mode")),
                        Map.entry("kind", Map.of("type", "string", "enum", List.of("SQL_QUERY", "CROSS_SOURCE_SQL"), "description", "Derivation kind")),
                        Map.entry("sourceDatasourceId", prop("string", "Source datasource ID for SQL_QUERY")),
                        Map.entry("inputs", prop("array", "CROSS_SOURCE_SQL inputs")),
                        Map.entry("sql", prop("string", "SQL query when sourceMode is SQL")),
                        Map.entry("graph", prop("object", "Relational graph spec when sourceMode is GRAPH")),
                        Map.entry("qbe", prop("object", "QBE spec when sourceMode is QBE"))
                ), List.of("sourceMode", "targetMode")),
                readOnlyHints(),
                this::handleTranslateDerivedDefinition));

        register(new ToolSpec(
                "refresh_derived_datasource",
                "Refresh Derived Datasource",
                "Re-evaluate a derived datasource against its upstream sources and refresh its materialized SQLite table.",
                schema(Map.of(
                        "id", prop("string", "Derived datasource ID"),
                        "paramValues", prop("object", "Optional map of parameter values when refreshing a parameterized view")
                ), List.of("id")),
                writeHints(false),
                this::handleRefreshDerivedDatasource));

        register(new ToolSpec(
                "delete_derived_datasource",
                "Delete Derived Datasource",
                "Delete a derived datasource definition and any materialized storage.",
                schema(Map.of(
                        "id", prop("string", "Derived datasource ID"),
                        "paramValues", prop("object", "Optional map of parameter values when refreshing a parameterized view")
                ), List.of("id")),
                writeHints(true),
                this::handleDeleteDerivedDatasource));

        register(new ToolSpec(
                "edit_datasource",
                "Edit Datasource Definition",
                "Edit connection/configuration properties of an existing SQL datasource, external REST datasource ('rest:<id>'), linked ds:// datasource ('ds:<id>'), programmatic datasource ('prog:<id>'), or file datasource ('file:<id>').",
                schema(Map.ofEntries(
                        Map.entry("datasourceId", prop("string", "Target datasource ID (e.g. 'inventory', 'rest:partner', 'ds:feed', 'prog:fx-rates', 'file:sales')")),
                        Map.entry("readOnly", prop("boolean", "Toggle read-only mode")),
                        Map.entry("jdbcUrl", prop("string", "SQL: updated JDBC URL")),
                        Map.entry("username", prop("string", "SQL: updated username")),
                        Map.entry("password", prop("string", "SQL: updated password")),
                        Map.entry("driverClassName", prop("string", "SQL: updated driver class name")),
                        Map.entry("maxPoolSize", prop("integer", "SQL: updated pool size")),
                        Map.entry("baseUrl", prop("string", "REST: updated API base URL")),
                        Map.entry("authType", prop("string", "REST: authType (NONE, BEARER, API_KEY, BASIC)")),
                        Map.entry("authToken", prop("string", "REST: updated auth token")),
                        Map.entry("authHeader", prop("string", "REST: API key header name")),
                        Map.entry("defaultHeaders", prop("object", "REST: updated default headers map")),
                        Map.entry("resources", prop("array", "REST: updated resource mappings")),
                        Map.entry("operations", prop("array", "REST: updated custom action mappings")),
                        Map.entry("peerBaseUrl", prop("string", "ds://: updated peer HTTP base URL")),
                        Map.entry("defaultQueryParams", prop("object", "ds://: updated default query params")),
                        Map.entry("pluginName", prop("string", "Programmatic: updated pluginName")),
                        Map.entry("runtime", prop("string", "Programmatic: updated runtime")),
                        Map.entry("gitRepo", prop("string", "Programmatic: updated gitRepo")),
                        Map.entry("gitCommitHash", prop("string", "Programmatic: updated gitCommitHash")),
                        Map.entry("supportsQuery", prop("boolean", "Programmatic: updated supportsQuery override")),
                        Map.entry("config", prop("object", "Programmatic: updated plugin config map")),
                        Map.entry("filePath", prop("string", "File: updated file path")),
                        Map.entry("format", prop("string", "File: updated format (AUTO, CSV, TXT, XLS, XLSX)")),
                        Map.entry("hasHeader", prop("boolean", "File: whether row 1 is a header row")),
                        Map.entry("delimiter", prop("string", "File: CSV delimiter character")),
                        Map.entry("charset", prop("string", "File: file charset")),
                        Map.entry("primaryKeyColumn", prop("string", "File: optional primary key column")),
                        Map.entry("tableName", prop("string", "File: optional table name")),
                        Map.entry("sheetName", prop("string", "File: optional Excel sheet name")),
                        Map.entry("startRow", prop("integer", "File: optional 1-based starting row for Excel .xls/.xlsx sheets")),
                        Map.entry("startColumn", prop("string", "File: optional 1-based starting column number or Excel column letter for Excel .xls/.xlsx sheets")),
                        Map.entry("sheetOffsets", prop("object", "File: optional per-tab offset and header map {\"TabName\": {\"startRow\": 4, \"startColumn\": 2, \"hasHeader\": true}}")),
                        Map.entry("txtMode", prop("string", "File: for .txt files, editing mode ('ROWS' or 'TEXT')")),
                        Map.entry("description", prop("string", "ds://, Programmatic, or File: updated description")),
                        Map.entry("refresh", prop("boolean", "ds://: refresh remote schema after updating (default: false)")),
                        Map.entry("newId", prop("string", "Optional new datasource ID to rename this datasource and update references"))
                ), List.of("datasourceId")),
                writeHints(false),
                this::handleEditDatasource));

        register(new ToolSpec(
                "rename_datasource",
                "Rename Datasource",
                "Rename any datasource (SQL, REST 'rest:<id>', linked 'ds:<id>', Programmatic 'prog:<id>', File 'file:<id>', View 'views/<name>', or Git 'git:<repo>'), update internal references, and record the rename in the Datasheet so external references to the old name can be advised.",
                schema(Map.of(
                        "oldId", prop("string", "Current datasource or View ID (e.g. 'inventory', 'rest:partner', 'ds:feed', 'prog:rates', 'file:sales', 'views/low-stock', 'git:cell-logic')"),
                        "newId", prop("string", "New datasource or View ID"),
                        "kind", Map.of("type", "string", "enum", List.of("SQL", "REST", "DS", "PROGRAMMATIC", "FILE", "VIEW", "GIT"), "description", "Optional datasource kind (auto-detected if omitted)")
                ), List.of("oldId", "newId")),
                writeHints(false),
                this::handleRenameDatasource));

        register(new ToolSpec(
                "unregister_datasource",
                "Unregister Datasource",
                "Detach/unregister a SQL datasource, external REST datasource ('rest:<id>'), linked ds:// datasource ('ds:<id>'), programmatic datasource ('prog:<id>'), or file datasource ('file:<id>') from the active Datasheet. (Use delete_derived_datasource to remove individual Views.)",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID to unregister (e.g. 'crm', 'rest:partner', 'ds:remote-inv', 'prog:fx-rates', 'file:sales')")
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
                "Inspect full table metadata: columns, logical DatasheetTypes, native types, primary keys, foreignKeys, lookups (automatic FK & manual), nullability, editability, attached CellPlugin hooks, and whether ALTER TABLE ADD COLUMN is supported.",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID"),
                        "tableName", prop("string", "Table or virtual resource name")
                ), List.of("datasourceId", "tableName")),
                readOnlyHints(),
                this::handleGetTableSchema));

        register(new ToolSpec(
                "create_table",
                "Create Datasheet Table",
                "Create a new SQL table (datasheet) with typed columns and single or composite foreign keys in a writable SQL datasource.",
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
                                                "datasheetType", prop("string", "Datasheet column type (built-in like STRING/INTEGER/DECIMAL/UUID/JSON or custom/programmatic type name like EMAIL/CURRENCY)"),
                                                "customType", prop("string", "Optional custom/extensible Datasheet type name (e.g. EMAIL, CURRENCY)"),
                                                "primaryKey", prop("boolean", "True if part of primary key (default: false)"),
                                                "autoIncrement", prop("boolean", "True to auto-generate primary key values (auto-increment for INTEGER, UUID v4 for UUID; default: false)"),
                                                "nullable", prop("boolean", "Allow NULLs (default: true unless primaryKey)"),
                                                "defaultValue", prop("string", "Optional SQL default value literal"),
                                                "references", prop("object", "Optional inline single-column FK: { table, column, onDelete, onUpdate, name }")
                                        ),
                                        "required", List.of("name")
                                )
                        ),
                        "foreignKeys", prop("array", "Optional table-level foreign keys (supports composite FKs): [{ name, columns, referencedTable, referencedColumns, onDelete, onUpdate }]")
                ), List.of("datasourceId", "tableName", "columns")),
                writeHints(false),
                this::handleCreateTable));

        register(new ToolSpec(
                "add_column",
                "Add Column to Datasheet",
                "Add a new column to an existing modifiable SQL table (with optional type/foreign key reference via Liquibase) or update-able file datasource (file:<id>, no type required).",
                schema(Map.of(
                        "datasourceId", prop("string", "SQL or update-able file datasource ID (e.g. sql:sales or file:notes)"),
                        "tableName", prop("string", "Existing table or sheet name"),
                        "name", prop("string", "New column name"),
                        "datasheetType", prop("string", "Datasheet column type for SQL datasources (built-in like STRING/INTEGER/DECIMAL/UUID/JSON or custom/programmatic type name like EMAIL/CURRENCY). Ignored for file: datasources."),
                        "customType", prop("string", "Optional custom/extensible Datasheet type name for SQL datasources (e.g. EMAIL, CURRENCY)"),
                        "nullable", prop("boolean", "For SQL datasources: whether NULL is allowed (default: true). If false, defaultValue is required."),
                        "defaultValue", prop("string", "Optional default value literal"),
                        "foreignKey", prop("object", "For SQL datasources: optional FK constraint spec: { name, referencedTable, referencedColumns, onDelete, onUpdate }")
                ), List.of("datasourceId", "tableName", "name")),
                writeHints(false),
                this::handleAddColumn));

        register(new ToolSpec(
                "manage_table_schema",
                "Manage SQL Table Schema",
                "Rename or drop a table, rename or drop a column, toggle UUID primary key auto-generation, or add/drop single or composite foreign key constraints on an existing modifiable SQL table.",
                schema(Map.ofEntries(
                        Map.entry("action", Map.of("type", "string",
                                "enum", List.of("rename_table", "drop_table", "rename_column", "drop_column", "set_auto_generated", "add_foreign_key", "drop_foreign_key"),
                                "description", "Schema modification action")),
                        Map.entry("datasourceId", prop("string", "Target writable SQL datasource ID")),
                        Map.entry("tableName", prop("string", "Target table name")),
                        Map.entry("newTableName", prop("string", "New table name (for rename_table)")),
                        Map.entry("columnName", prop("string", "Existing column name (for rename_column/drop_column/set_auto_generated)")),
                        Map.entry("autoGenerated", prop("boolean", "Enable or disable automatic UUID primary key generation (for set_auto_generated)")),
                        Map.entry("newColumnName", prop("string", "New column name (for rename_column)")),
                        Map.entry("foreignKeyName", prop("string", "Foreign key constraint name (for drop_foreign_key or optional for add_foreign_key)")),
                        Map.entry("foreignKey", prop("object", "ForeignKeySpec object for add_foreign_key: { name, columns, referencedTable, referencedColumns, onDelete, onUpdate }")),
                        Map.entry("columns", prop("array", "Local FK columns for add_foreign_key (if foreignKey object omitted)")),
                        Map.entry("referencedTable", prop("string", "Referenced table for add_foreign_key (if foreignKey object omitted)")),
                        Map.entry("referencedColumns", prop("array", "Referenced columns for add_foreign_key (if foreignKey object omitted)")),
                        Map.entry("onDelete", prop("string", "ON DELETE action: CASCADE, SET NULL, RESTRICT, NO ACTION, SET DEFAULT")),
                        Map.entry("onUpdate", prop("string", "ON UPDATE action: CASCADE, SET NULL, RESTRICT, NO ACTION, SET DEFAULT"))
                ), List.of("action", "datasourceId", "tableName")),
                writeHints(true),
                this::handleManageTableSchema));

        register(new ToolSpec(
                "manage_schema_migrations",
                "Manage Liquibase Schema Migrations & Audit",
                "Inspect implicit Liquibase changelogs (DATABASECHANGELOG), revert changes safely with archived data restoration, audit for destructive reversion data-loss risks, prune/squash cancelled reversion pairs, export clean Liquibase XML, or deploy changelogs to a target SQL datasource.",
                schema(Map.of(
                        "action", Map.of("type", "string",
                                "enum", List.of("list", "audit", "revert", "prune_reversions", "export", "deploy"),
                                "description", "Migration action"),
                        "datasourceId", prop("string", "Source SQL datasource ID"),
                        "changeSetId", prop("string", "Liquibase changeSet ID to revert locally (for action=revert)"),
                        "targetDbms", prop("string", "Optional target SQL dialect for export (auto, sqlite, h2, postgresql, mysql)"),
                        "pruneReversions", prop("boolean", "Exclude cancelled reversion pairs during export or deploy (default: true for export, false for deploy)"),
                        "targetDatasourceId", prop("string", "Target SQL datasource ID for deploy"),
                        "force", prop("boolean", "Force deploy even if audit detects risks (default: false)")
                ), List.of("action", "datasourceId")),
                writeHints(false),
                this::handleManageSchemaMigrations));

        register(new ToolSpec(
                "manage_column_lookup",
                "Manage Column Lookups",
                "List, configure (STATIC, TABLE, CODE plugin/Git-compiled), delete, or resolve lookup dropdown options (including automatic composite FK lookups) for a column.",
                schema(Map.ofEntries(
                        Map.entry("action", Map.of("type", "string",
                                "enum", List.of("list", "set", "delete", "resolve_options"),
                                "description", "Lookup action")),
                        Map.entry("datasourceId", prop("string", "Datasource ID")),
                        Map.entry("tableName", prop("string", "Table or virtual resource name")),
                        Map.entry("columnName", prop("string", "Column name")),
                        Map.entry("sourceType", Map.of("type", "string", "enum", List.of("STATIC", "TABLE", "CODE"), "description", "Lookup source type (for action=set)")),
                        Map.entry("allowCustomValue", prop("boolean", "Allow values outside lookup options (default: false)")),
                        Map.entry("targetDatasourceId", prop("string", "TABLE: target datasource ID (defaults to source)")),
                        Map.entry("targetTable", prop("string", "TABLE: target table/resource name")),
                        Map.entry("valueColumn", prop("string", "TABLE: column whose value populates the cell")),
                        Map.entry("displayColumns", prop("array", "TABLE: columns shown as descriptive label")),
                        Map.entry("pluginName", prop("string", "CODE: CellPlugin name providing lookup options")),
                        Map.entry("runtime", prop("string", "CODE: execution runtime (in-process, jvm-container, python, etc.)")),
                        Map.entry("gitRepo", prop("string", "CODE: optional Git repository containing plugin artifact")),
                        Map.entry("gitCommitHash", prop("string", "CODE: optional Git commit hash")),
                        Map.entry("staticOptions", prop("array", "STATIC: array of { value, label } options")),
                        Map.entry("query", prop("string", "resolve_options: optional substring filter")),
                        Map.entry("limit", prop("integer", "resolve_options: max options to return (default: 100)")),
                        Map.entry("rowContext", prop("object", "resolve_options: optional current row values passed to CODE lookup"))
                ), List.of("action")),
                writeHints(false),
                this::handleManageColumnLookup));

        register(new ToolSpec(
                "manage_datasheet_types",
                "Manage Extensible & Shareable Datasheet Types",
                "List fundamental and programmatic/shared Datasheet column types, register or delete custom DatasheetTypePlugin/declarative types, toggle ds:// sharing, discover/link peer ds:// types, assign a type to a column, or validate values.",
                schema(Map.ofEntries(
                        Map.entry("action", Map.of("type", "string",
                                "enum", List.of("list", "list_shared", "register", "share", "unshare", "delete", "discover_peer", "link", "assign_column", "validate"),
                                "description", "Datasheet type action")),
                        Map.entry("name", prop("string", "Type name (e.g. EMAIL, CURRENCY, SEMVER)")),
                        Map.entry("baseType", prop("string", "Underlying built-in DatasheetType (STRING, TEXT, INTEGER, DECIMAL, BOOLEAN, DATE, TIMESTAMP, UUID, JSON, BINARY)")),
                        Map.entry("description", prop("string", "Type description")),
                        Map.entry("defaultSqlType", prop("string", "Optional SQL DDL column type hint")),
                        Map.entry("maxLength", prop("integer", "Optional max length")),
                        Map.entry("pattern", prop("string", "Optional validation regex pattern")),
                        Map.entry("placeholder", prop("string", "Optional UI input placeholder")),
                        Map.entry("inputHint", prop("string", "Optional UI input hint")),
                        Map.entry("align", prop("string", "Optional UI alignment (left, right, center)")),
                        Map.entry("pluginName", prop("string", "Optional DatasheetTypePlugin name")),
                        Map.entry("runtime", prop("string", "Optional plugin runtime (jvm-inprocess, jvm-container, python, js)")),
                        Map.entry("gitRepo", prop("string", "Optional Git repository for plugin")),
                        Map.entry("gitCommitHash", prop("string", "Optional Git commit hash for plugin")),
                        Map.entry("config", prop("object", "Optional plugin config JSON")),
                        Map.entry("shareable", prop("boolean", "Expose as ds://<cellId>/types/<name>")),
                        Map.entry("typeUri", prop("string", "link: ds://<peerCellId>/types/<typeName> URI")),
                        Map.entry("peerBaseUrl", prop("string", "discover_peer/link: peer Cell HTTP base URL or cellId")),
                        Map.entry("localName", prop("string", "link: optional local alias for linked type")),
                        Map.entry("datasourceId", prop("string", "assign_column/validate: datasource ID")),
                        Map.entry("tableName", prop("string", "assign_column/validate: table name")),
                        Map.entry("columnName", prop("string", "assign_column/validate: column name")),
                        Map.entry("value", prop("string", "validate: sample value to validate"))
                ), List.of("action")),
                writeHints(false),
                this::handleManageDatasheetTypes));

        // ---- 4. Using Datasheets (Query, Read, Hook-Guarded Write) ----
        register(new ToolSpec(
                "list_rows",
                "List Datasheet Rows",
                "Query rows from any datasheet (SQL, 'views', 'rest:<id>', 'git:<repo>', 'ds:<id>', or 'cell:system') with pagination, sorting, and case-insensitive substring filtering.",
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

        // ---- 6. Git Artifacts, Polyglot Workers & 2PC Transactions ----
        register(new ToolSpec(
                "build_git_artifact",
                "Build Git Plugin Artifact",
                "Compile .java sources or extract .jar/.py/.js plugin artifacts from an exact Git commit hash and optionally load them into the target runtime/workers.",
                schema(Map.of(
                        "repo", prop("string", "Git repository name (default: 'cell-logic')"),
                        "commitHash", prop("string", "Git commit hash or ref (default: 'HEAD')"),
                        "runtime", prop("string", "Target runtime: jvm-inprocess, jvm-container, python, or js"),
                        "load", prop("boolean", "Immediately load/push the built artifact into the target runtime (default: true)")
                ), List.of()),
                writeHints(false),
                this::handleBuildGitArtifact));

        register(new ToolSpec(
                "manage_workers",
                "Manage Polyglot Runtime Workers",
                "List, register, or remove polyglot worker nodes (jvm-container, python, js) in this Cell's worker pool.",
                schema(Map.of(
                        "action", Map.of("type", "string", "enum", List.of("list", "register", "remove"), "description", "Operation to perform (default: list)"),
                        "id", prop("string", "Worker ID (required for remove; optional for register)"),
                        "runtime", prop("string", "Worker runtime: jvm-container, python, or js"),
                        "baseUrl", prop("string", "Worker HTTP base URL (required for register)")
                ), List.of("action")),
                writeHints(false),
                this::handleManageWorkers));

        register(new ToolSpec(
                "manage_transactions",
                "Manage 2PC Distributed Transactions",
                "Begin, enlist participants, prepare, commit, rollback, inspect, or list Two-Phase Commit (2PC) distributed transactions.",
                schema(Map.of(
                        "action", Map.of("type", "string", "enum", List.of("begin", "enlist", "prepare", "commit", "rollback", "get", "list"), "description", "2PC coordinator operation"),
                        "txId", prop("string", "Transaction ID (required for enlist/prepare/commit/rollback/get)"),
                        "participantUri", prop("string", "Participant Cell base URL or local:<dsId> branch (required for enlist)")
                ), List.of("action")),
                writeHints(false),
                this::handleManageTransactions));

        register(new ToolSpec(
                "manage_form",
                "Manage Forms",
                "List, get, create, update, duplicate, rename, delete, generate forms, inspect related FK tables, query subforms, suggest View write targets, list/invoke/scaffold code-behind plugins, or save/delete form records.",
                schema(Map.ofEntries(
                        Map.entry("action", Map.of("type", "string", "enum", List.of(
                                "list", "get", "create", "update", "duplicate", "rename", "delete",
                                "generate_from_table", "related_tables", "query_subform",
                                "suggest_write_targets", "list_code_behind_plugins",
                                "invoke_event", "scaffold_code_behind", "save_record", "delete_record"),
                                "description", "Form operation to perform")),
                        Map.entry("id", prop("string", "Form ID (or View name for suggest_write_targets)")),
                        Map.entry("newId", prop("string", "Target form ID for duplicate or rename")),
                        Map.entry("title", prop("string", "Form title (optional for create/duplicate/generate_from_table)")),
                        Map.entry("definition", Map.of("type", "object", "description", "Full FormDefinition JSON object (for create/update)")),
                        Map.entry("datasourceId", prop("string", "Source datasource ID for generate_from_table or related_tables")),
                        Map.entry("tableName", prop("string", "Source table or View name for generate_from_table / related_tables / suggest_write_targets")),
                        Map.entry("parentFormId", prop("string", "Parent form ID (for query_subform)")),
                        Map.entry("parentDatasourceId", prop("string", "Parent datasource ID (for query_subform)")),
                        Map.entry("parentTableName", prop("string", "Parent table or View name (for query_subform)")),
                        Map.entry("childDatasourceId", prop("string", "Optional child datasource filter for related_tables")),
                        Map.entry("childTableName", prop("string", "Optional child table filter for related_tables")),
                        Map.entry("subform", Map.of("type", "object", "description", "Inline SubformRef definition (for query_subform)")),
                        Map.entry("subformFormId", prop("string", "Subform formId inside parent form (for query_subform)")),
                        Map.entry("rowIndex", Map.of("type", "integer", "description", "Subform cell rowIndex inside parent form (for query_subform)")),
                        Map.entry("columnIndex", Map.of("type", "integer", "description", "Subform cell columnIndex inside parent form (for query_subform)")),
                        Map.entry("parentValues", Map.of("type", "object", "description", "Parent record values (for query_subform)")),
                        Map.entry("limit", Map.of("type", "integer", "description", "Max rows to return (for query_subform)")),
                        Map.entry("offset", Map.of("type", "integer", "description", "Row offset (for query_subform)")),
                        Map.entry("layout", Map.of("type", "string", "enum", List.of("TABLE_2COL", "COMPACT_2COL", "STACKED_1COL"), "description", "Generated form layout (default: TABLE_2COL)")),
                        Map.entry("includeWriteTargets", Map.of("type", "boolean", "description", "Auto-detect writeTargets when generating from a View (default: true)")),
                        Map.entry("save", Map.of("type", "boolean", "description", "Whether generate_from_table saves the generated form (default: true)")),
                        Map.entry("overwrite", Map.of("type", "boolean", "description", "Overwrite existing form on create or generate_from_table")),
                        Map.entry("force", Map.of("type", "boolean", "description", "Force delete even if referenced as a subform")),
                        Map.entry("eventType", prop("string", "Code-behind eventType (FORM_OPEN, RECORD_CURRENT, FIELD_CHANGE, WIDGET_CLICK, BEFORE_SAVE, etc.)")),
                        Map.entry("widgetId", prop("string", "Target widgetId for code-behind event")),
                        Map.entry("fieldName", prop("string", "Target fieldName for code-behind event")),
                        Map.entry("handlerName", prop("string", "Explicit VBA-style handler method name")),
                        Map.entry("values", Map.of("type", "object", "description", "Current form record values (for invoke_event/save_record/delete_record)")),
                        Map.entry("originalValues", Map.of("type", "object", "description", "Baseline record values before edits")),
                        Map.entry("viewParams", Map.of("type", "object", "description", "Bound View parameter values")),
                        Map.entry("primaryKey", prop("string", "Primary key value for record save/delete/event")),
                        Map.entry("isNewRecord", Map.of("type", "boolean", "description", "Whether the form record is new (for save_record/invoke_event/query_subform)")),
                        Map.entry("language", Map.of("type", "string", "enum", List.of("java", "python", "js"), "description", "Code-behind language for scaffold_code_behind")),
                        Map.entry("pluginName", prop("string", "Code-behind plugin name")),
                        Map.entry("gitRepo", prop("string", "Git repository name for scaffold_code_behind")),
                        Map.entry("filePath", prop("string", "Target file path in Git repo for scaffold_code_behind")),
                        Map.entry("commitToGit", Map.of("type", "boolean", "description", "Commit scaffolded code-behind to Git repo")),
                        Map.entry("buildArtifact", Map.of("type", "boolean", "description", "Compile/load scaffolded artifact after committing"))
                ), List.of("action")),
                writeHints(false),
                this::handleManageForm));

        register(new ToolSpec(
                "manage_application",
                "Manage Applications",
                "List, get, create, update, duplicate, rename, delete, release (with smart SemVer auto-increment & release history), manage application icons (upload or auto-generate), package (.dsapp.zip or standalone ZIP with bundled Cell Engine), or deploy standalone/form-and-report applications.",
                schema(Map.ofEntries(
                        Map.entry("action", Map.of("type", "string", "enum", List.of(
                                "list", "get", "create", "update", "rename", "duplicate", "delete",
                                "release", "list_releases",
                                "set_icon", "generate_icon", "clear_icon",
                                "export_bundle", "export_standalone", "deploy", "deploy_remote"),
                                "description", "Application operation to perform")),
                        Map.entry("id", prop("string", "Application ID")),
                        Map.entry("newId", prop("string", "New application ID (for rename or duplicate)")),
                        Map.entry("name", prop("string", "Application display name")),
                        Map.entry("description", prop("string", "Application description")),
                        Map.entry("version", prop("string", "Application version (default 1.0.0; also used as explicit override for release)")),
                        Map.entry("versionBumpMode", Map.of("type", "string", "enum", List.of("manual", "patch", "minor", "major"), "description", "Automatic version bump policy on export/deploy (default manual)")),
                        Map.entry("bump", Map.of("type", "string", "enum", List.of("auto", "none", "patch", "minor", "major"), "description", "Per-operation version bump override for release, export_bundle, export_standalone, or deploy_remote")),
                        Map.entry("forceBump", Map.of("type", "boolean", "description", "Force version increment even when current version differs from lastReleasedVersion")),
                        Map.entry("notes", prop("string", "Release notes recorded on release/export")),
                        Map.entry("channel", prop("string", "Optional release channel label (default release)")),
                        Map.entry("target", prop("string", "Optional release target identifier")),
                        Map.entry("homeFormId", prop("string", "Required initial home form ID")),
                        Map.entry("formIds", Map.of("type", "array", "items", prop("string", "Form ID"), "description", "Ordered list of navigable form IDs")),
                        Map.entry("reportIds", Map.of("type", "array", "items", prop("string", "Report ID"), "description", "Ordered list of navigable summary report IDs")),
                        Map.entry("showNavigation", Map.of("type", "boolean", "description", "Show form/report navigation bar in player (default true)")),
                        Map.entry("readOnly", Map.of("type", "boolean", "description", "Disable data mutations across the application (default false)")),
                        Map.entry("properties", Map.of("type", "object", "description", "Custom application metadata properties")),
                        Map.entry("icon", prop("string", "Application icon as a base64 data:<mime>;base64,... URI (SVG, PNG, JPEG, WebP, GIF, ICO)")),
                        Map.entry("dataBase64", prop("string", "Base64-encoded icon image payload for set_icon")),
                        Map.entry("mimeType", prop("string", "Optional MIME type for set_icon (image/png, image/svg+xml, image/jpeg, image/webp, image/gif, image/x-icon)")),
                        Map.entry("filePath", prop("string", "Optional local image file path for set_icon")),
                        Map.entry("style", Map.of("type", "string", "enum", List.of("auto", "monogram", "glyph", "geometric", "badge"), "description", "Icon generator style for generate_icon")),
                        Map.entry("shape", Map.of("type", "string", "enum", List.of("rounded", "circle", "square"), "description", "Icon generator shape for generate_icon")),
                        Map.entry("symbol", Map.of("type", "string", "enum", List.of("auto", "grid", "boxes", "chart", "clipboard", "calculator", "users", "gauge", "calendar", "shield", "rocket", "database", "layers"), "description", "Icon generator vector motif for generate_icon")),
                        Map.entry("initials", prop("string", "Optional 1-3 character monogram override for generate_icon")),
                        Map.entry("primaryColor", prop("string", "Optional #RRGGBB gradient start color for generate_icon")),
                        Map.entry("secondaryColor", prop("string", "Optional #RRGGBB gradient end color for generate_icon")),
                        Map.entry("seed", prop("string", "Optional seed string to vary generated palette/motif")),
                        Map.entry("apply", Map.of("type", "boolean", "description", "Persist generated icon on the application (default true for generate_icon)")),
                        Map.entry("definition", Map.of("type", "object", "description", "Full ApplicationDefinition JSON object (for create/update)")),
                        Map.entry("overwrite", Map.of("type", "boolean", "description", "Overwrite existing application/datasheet items")),
                        Map.entry("redactSecrets", Map.of("type", "boolean", "description", "Redact datasource secrets in exported archives (default true)")),
                        Map.entry("outputPath", prop("string", "Optional file path to write exported ZIP archive to disk")),
                        Map.entry("includeBase64", Map.of("type", "boolean", "description", "Include base64-encoded ZIP payload in export response (default false)")),
                        Map.entry("bundlePath", prop("string", "Path to a .dsapp.zip bundle or extracted directory to deploy")),
                        Map.entry("bundleBase64", prop("string", "Base64-encoded .dsapp.zip archive to deploy")),
                        Map.entry("application", Map.of("type", "object", "description", "Inline ApplicationDefinition object for deploy")),
                        Map.entry("forms", Map.of("type", "array", "description", "Optional inline FormDefinition objects to install with inline application")),
                        Map.entry("reports", Map.of("type", "array", "description", "Optional inline ReportDefinition objects to install with inline application")),
                        Map.entry("mode", Map.of("type", "string", "enum", List.of("MERGE_ACTIVE", "DATASHEET"), "description", "Deployment mode (MERGE_ACTIVE or DATASHEET)")),
                        Map.entry("appId", prop("string", "Optional target application ID override when deploying")),
                        Map.entry("targetDatasheetId", prop("string", "Target Datasheet ID when deploying in DATASHEET mode")),
                        Map.entry("activate", Map.of("type", "boolean", "description", "Activate newly created Datasheet when deploying in DATASHEET mode")),
                        Map.entry("targetCellUrl", prop("string", "Target peer Cell HTTP base URL for deploy_remote")),
                        Map.entry("peerCellId", prop("string", "Registered peer Cell ID for deploy_remote")),
                        Map.entry("bearerToken", prop("string", "Optional IAM Bearer token for remote Cell authentication"))
                ), List.of("action")),
                writeHints(false),
                this::handleManageApplication));

        register(new ToolSpec(
                "manage_report",
                "Manage Summary Reports",
                "Manage and execute summary reports (headers, footers, breakpoints, sections, KPI summary bars, 2D & 3D charts) and export HTML, PDF, DOCX, DOC, or JSON.",
                schema(Map.ofEntries(
                        Map.entry("action", Map.of("type", "string", "enum", List.of(
                                "list", "get", "create", "update", "rename", "duplicate", "delete",
                                "generate_from_table", "preview", "render"),
                                "description", "Report operation to perform")),
                        Map.entry("id", prop("string", "Report ID")),
                        Map.entry("newId", prop("string", "Target report ID for rename or duplicate")),
                        Map.entry("title", prop("string", "Report title (for duplicate/generate_from_table)")),
                        Map.entry("definition", Map.of("type", "object", "description", "Full or partial ReportDefinition JSON object")),
                        Map.entry("datasourceId", prop("string", "Source datasource/view ID for generate_from_table")),
                        Map.entry("tableName", prop("string", "Source table/view name for generate_from_table")),
                        Map.entry("groupByField", prop("string", "Optional field/expression to group rows by for generate_from_table")),
                        Map.entry("includeCharts", Map.of("type", "boolean", "description", "Generate default 2D/3D charts for generate_from_table (default: true)")),
                        Map.entry("save", Map.of("type", "boolean", "description", "Save generated report to the catalog (default: true)")),
                        Map.entry("overwrite", Map.of("type", "boolean", "description", "Overwrite existing report if ID already exists")),
                        Map.entry("format", Map.of("type", "string", "enum", List.of("html", "pdf", "docx", "doc", "json"), "description", "Output format for render (default: html)")),
                        Map.entry("filter", prop("string", "Optional runtime filter expression for preview/render")),
                        Map.entry("viewParams", Map.of("type", "object", "description", "Runtime View parameters map for preview/render")),
                        Map.entry("darkThemeCharts", Map.of("type", "boolean", "description", "Render charts using dark palette (default: false)")),
                        Map.entry("interactive", Map.of("type", "boolean", "description", "Include interactive Plotly charts in HTML output (default: true)")),
                        Map.entry("embedPlotlyScript", Map.of("type", "boolean", "description", "Embed Plotly bundle inline into standalone HTML (default: false)")),
                        Map.entry("outputPath", prop("string", "Optional file path to write rendered output bytes to disk")),
                        Map.entry("includeBase64", Map.of("type", "boolean", "description", "Include base64 payload for binary formats when outputPath is set"))
                ), List.of("action")),
                writeHints(false),
                this::handleManageReport));
    }

    // ==================== Handlers ====================

    private Map<String, Object> handleListDatasheets(JsonNode args) {
        return Map.of(
                "activeDatasheetId", datasheetManager.getActiveId(),
                "activeDatasheet", datasheetManager.getActiveSummary(),
                "datasheets", datasheetManager.listSummaries());
    }

    private Map<String, Object> handleCreateDatasheet(JsonNode args) {
        requireAdmin();
        String id = requireText(args, "id");
        String name = optText(args, "name");
        String description = optText(args, "description");
        String customDir = optText(args, "dataDir");
        boolean cloneActive = args.path("cloneActive").asBoolean(false);
        boolean activate = !args.has("activate") || args.path("activate").asBoolean(true);
        DatasheetManifest created = datasheetManager.createDatasheet(
                id,
                name,
                description,
                cloneActive,
                activate,
                customDir == null ? null : Path.of(customDir));
        return Map.of(
                "status", "created",
                "activeDatasheetId", datasheetManager.getActiveId(),
                "dataDir", datasheetManager.getDataDir(created.id()).toString(),
                "datasheet", created.redactedCopy());
    }

    private Map<String, Object> handleMountDatasheet(JsonNode args) {
        requireAdmin();
        String rawDir = requireText(args, "dataDir");
        String idOverride = optText(args, "id");
        boolean activate = !args.has("activate") || args.path("activate").asBoolean(true);
        DatasheetManifest mounted = datasheetManager.mountDatasheet(Path.of(rawDir), idOverride, activate);
        return Map.of(
                "status", "mounted",
                "activeDatasheetId", datasheetManager.getActiveId(),
                "dataDir", datasheetManager.getDataDir(mounted.id()).toString(),
                "datasheet", mounted.redactedCopy());
    }

    private Map<String, Object> handleSwitchDatasheet(JsonNode args) {
        requireAdmin();
        String id = requireText(args, "id");
        DatasheetManifest active = datasheetManager.switchDatasheet(id);
        return Map.of(
                "status", "activated",
                "activeDatasheetId", active.id(),
                "dataDir", datasheetManager.getDataDir(active.id()).toString(),
                "datasheet", active.redactedCopy());
    }

    private Map<String, Object> handleGetCellInfo(JsonNode args) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("cellId", config.cellId());
        info.put("engineVersion", EngineVersion.versionString());
        info.put("sdkVersion", SdkVersion.versionString());
        info.put("versions", EngineVersion.toMetadataMap());
        info.put("cellDataDir", config.dataDir().toAbsolutePath().normalize().toString());
        info.put("baseUrl", config.selfBaseUrl());
        info.put("runtimeMode", config.workerBaseUrl() == null ? "jvm-inprocess" : "jvm-container");
        info.put("activeDatasheet", datasheetManager.getActiveSummary());
        info.put("datasheets", datasheetManager.listSummaries());
        info.put("datasources", catalog.listSummaries());
        info.put("restDatasources", restCatalog.listSummaries());
        info.put("derivedDatasources", derivedCatalog.listSummaries());
        info.put("exposedResources", exposedResourceService.listSummaries(config.cellId()));
        info.put("dsDatasources", externalDsCatalog.listSummaries());
        info.put("programmaticDatasources", programmaticCatalog != null ? programmaticCatalog.listSummaries() : List.of());
        info.put("fileDatasources", fileCatalog != null ? fileCatalog.listSummaries() : List.of());
        if (formService != null) {
            info.put("forms", formService.listForms());
        }
        if (applicationService != null) {
            info.put("applications", applicationService.listApplications());
        }
        if (reportService != null) {
            info.put("reports", reportService.listReports());
        }
        if (config.standaloneAppId() != null) {
            info.put("standaloneAppId", config.standaloneAppId());
        }
        info.put("endpoints", endpointRegistry.listAll());
        info.put("gitRepos", gitManager.listRepositories());
        info.put("plugins", logicExecutor.listAvailablePlugins());
        info.put("hooks", hookRegistry.listAll());
        info.put("peers", cellRegistry.listPeers());
        if (workerPool != null) {
            info.put("workers", workerPool.listAll());
        }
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
                    item.put("tables", filterReadableTables(s.id(), introspector.listTables(s.id())));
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
                item.put("tables", filterReadableTables(fullId, restDataService.listResources(shortId)));
            }
            items.add(item);
        }

        List<Map<String, Object>> viewSummaries = derivedCatalog.listSummaries();
        if (!viewSummaries.isEmpty()) {
            Map<String, Object> viewsItem = new LinkedHashMap<>();
            viewsItem.put("id", DerivedDatasourceConfig.DATASOURCE_ID);
            viewsItem.put("kind", "VIEW");
            viewsItem.put("uri", "ds://" + config.cellId() + "/views");
            viewsItem.put("readOnly", false);
            viewsItem.put("supportsQuery", true);
            viewsItem.put("views", viewSummaries);
            if (includeTables) {
                viewsItem.put("tables", filterReadableTables(
                        DerivedDatasourceConfig.DATASOURCE_ID,
                        derivedDataService.listTables()));
            }
            items.add(viewsItem);
        }

        for (String repo : gitManager.listRepositories()) {
            String fullId = "git:" + repo;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", fullId);
            item.put("repo", repo);
            item.put("kind", "GIT");
            item.put("readOnly", false);
            item.put("supportsQuery", false);
            if (includeTables) {
                item.put("tables", filterReadableTables(fullId, GitGridSchemas.virtualTables()));
            }
            items.add(item);
        }

        for (Map<String, Object> ds : externalDsCatalog.listSummaries()) {
            String shortId = String.valueOf(ds.get("id"));
            String fullId = "ds:" + shortId;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", fullId);
            item.put("shortId", shortId);
            item.put("kind", "DS");
            item.put("resourceUri", ds.get("resourceUri"));
            item.put("readOnly", ds.get("readOnly"));
            item.put("supportsQuery", ds.get("allowQuery"));
            if (includeTables) {
                Object rawTables = ds.get("tables");
                if (rawTables instanceof List<?> list) {
                    item.put("tables", filterReadableTables(fullId, list.stream().map(String::valueOf).toList()));
                } else {
                    item.put("tables", rawTables);
                }
            }
            items.add(item);
        }

        if (programmaticCatalog != null) {
            for (ProgrammaticDatasourceConfig cfg : programmaticCatalog.listConfigs()) {
                String fullId = cfg.fullDatasourceId();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", fullId);
                item.put("shortId", cfg.id());
                item.put("kind", "PROGRAMMATIC");
                item.put("pluginName", cfg.pluginName());
                item.put("runtime", cfg.runtime());
                boolean ro = cfg.readOnly();
                boolean sq = Boolean.TRUE.equals(cfg.supportsQuery());
                if (programmaticDataService != null) {
                    try {
                        ro = programmaticDataService.isReadOnly(cfg.id());
                        sq = programmaticDataService.supportsQuery(cfg.id());
                    } catch (Exception ignored) {
                    }
                }
                item.put("readOnly", ro);
                item.put("supportsQuery", sq);
                if (includeTables && programmaticDataService != null) {
                    try {
                        item.put("tables", filterReadableTables(fullId, programmaticDataService.listTables(cfg.id())));
                    } catch (Exception e) {
                        item.put("tablesError", e.getMessage());
                    }
                }
                items.add(item);
            }
        }

        if (fileCatalog != null) {
            for (FileDatasourceConfig cfg : fileCatalog.listConfigs()) {
                String fullId = cfg.fullDatasourceId();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", fullId);
                item.put("shortId", cfg.id());
                item.put("kind", "FILE");
                item.put("filePath", cfg.filePath());
                try {
                    item.put("format", fileCatalog.resolveFormat(cfg).name());
                } catch (Exception e) {
                    item.put("format", cfg.effectiveFormat().name());
                }
                boolean ro = cfg.readOnly();
                if (fileDataService != null) {
                    ro = fileDataService.isReadOnly(cfg.id());
                }
                item.put("readOnly", ro);
                item.put("supportsQuery", false);
                if (includeTables && fileDataService != null) {
                    try {
                        item.put("tables", filterReadableTables(fullId, fileDataService.listTables(cfg.id())));
                    } catch (Exception e) {
                        item.put("tablesError", e.getMessage());
                    }
                }
                items.add(item);
            }
        }

        if (formService != null) {
            List<FormDefinition> forms = formService.listForms();
            Map<String, Object> formsItem = new LinkedHashMap<>();
            formsItem.put("id", FormSchemas.FORMS_DATASOURCE_ID);
            formsItem.put("kind", "FORM");
            formsItem.put("system", true);
            formsItem.put("uri", "ds://" + config.cellId() + "/forms");
            formsItem.put("readOnly", false);
            formsItem.put("supportsQuery", false);
            formsItem.put("formCount", forms.size());
            if (includeTables) {
                formsItem.put("tables", filterReadableTables(
                        FormSchemas.FORMS_DATASOURCE_ID,
                        FormSchemas.catalogTables()));
            }
            items.add(formsItem);

            for (FormDefinition form : forms) {
                String fullId = form.fullDatasourceId();
                Map<String, Object> formItem = new LinkedHashMap<>();
                formItem.put("id", fullId);
                formItem.put("shortId", form.id());
                formItem.put("kind", "FORM");
                formItem.put("system", true);
                formItem.put("title", form.title());
                formItem.put("readOnly", false);
                formItem.put("supportsQuery", false);
                if (includeTables) {
                    formItem.put("tables", filterReadableTables(fullId, formService.listTables(fullId)));
                }
                items.add(formItem);
            }
        }

        if (applicationService != null) {
            List<ApplicationDefinition> apps = applicationService.listApplications();
            Map<String, Object> appsItem = new LinkedHashMap<>();
            appsItem.put("id", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID);
            appsItem.put("kind", "APPLICATION");
            appsItem.put("system", true);
            appsItem.put("uri", "ds://" + config.cellId() + "/applications");
            appsItem.put("readOnly", false);
            appsItem.put("supportsQuery", false);
            appsItem.put("applications", apps);
            if (includeTables) {
                appsItem.put("tables", filterReadableTables(
                        ApplicationSchemas.APPLICATIONS_DATASOURCE_ID,
                        ApplicationSchemas.catalogTables()));
            }
            items.add(appsItem);

            for (ApplicationDefinition app : apps) {
                String fullId = app.fullDatasourceId();
                Map<String, Object> appItem = new LinkedHashMap<>();
                appItem.put("id", fullId);
                appItem.put("shortId", app.id());
                appItem.put("kind", "APPLICATION");
                appItem.put("system", true);
                appItem.put("homeFormId", app.homeFormId());
                appItem.put("readOnly", false);
                appItem.put("supportsQuery", false);
                if (includeTables) {
                    appItem.put("tables", filterReadableTables(fullId, applicationService.listTables(fullId)));
                }
                items.add(appItem);
            }
        }

        if (reportService != null) {
            List<ReportDefinition> reports = reportService.listReports();
            Map<String, Object> reportsItem = new LinkedHashMap<>();
            reportsItem.put("id", ReportSchemas.REPORTS_DATASOURCE_ID);
            reportsItem.put("kind", "REPORT");
            reportsItem.put("system", true);
            reportsItem.put("readOnly", false);
            reportsItem.put("supportsQuery", false);
            reportsItem.put("reportCount", reports.size());
            reportsItem.put("uri", CellUri.forReports(config.cellId()).toString());
            if (includeTables) {
                reportsItem.put("tables", filterReadableTables(
                        ReportSchemas.REPORTS_DATASOURCE_ID, ReportSchemas.catalogTables()));
            }
            items.add(reportsItem);

            for (ReportDefinition r : reports) {
                String fullId = r.fullDatasourceId();
                Map<String, Object> rItem = new LinkedHashMap<>();
                rItem.put("id", fullId);
                rItem.put("shortId", r.id());
                rItem.put("title", r.title());
                rItem.put("kind", "REPORT");
                rItem.put("system", true);
                rItem.put("readOnly", false);
                rItem.put("supportsQuery", false);
                rItem.put("uri", CellUri.forReport(config.cellId(), r.id()).toString());
                if (includeTables) {
                    rItem.put("tables", filterReadableTables(fullId, reportService.listTables(fullId)));
                }
                items.add(rItem);
            }
        }

        GridDataProvider sysProvider = providerRegistry.resolve(EndpointRegistry.SYSTEM_DATASOURCE_ID);
        Map<String, Object> sys = new LinkedHashMap<>();
        sys.put("id", EndpointRegistry.SYSTEM_DATASOURCE_ID);
        sys.put("kind", sysProvider.sourceKind());
        sys.put("system", true);
        sys.put("readOnly", sysProvider.isReadOnly(EndpointRegistry.SYSTEM_DATASOURCE_ID));
        sys.put("supportsQuery", sysProvider.supportsQuery(EndpointRegistry.SYSTEM_DATASOURCE_ID));
        if (includeTables) {
            try {
                sys.put("tables", filterReadableTables(
                        EndpointRegistry.SYSTEM_DATASOURCE_ID,
                        sysProvider.listTables(EndpointRegistry.SYSTEM_DATASOURCE_ID)));
            } catch (Exception e) {
                sys.put("tablesError", e.getMessage());
            }
        }
        items.add(sys);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cellId", config.cellId());
        out.put("activeDatasheetId", datasheetManager.getActiveId());
        out.put("datasources", items);
        if (formService != null) {
            List<Map<String, Object>> formSummaries = formService.listForms().stream().map(f -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", f.id());
                m.put("title", f.title());
                if (f.datasourceId() != null) m.put("datasourceId", f.datasourceId());
                if (f.tableName() != null) m.put("tableName", f.tableName());
                m.put("rowCount", f.rowCount());
                m.put("columnCount", f.columnCount());
                return m;
            }).toList();
            out.put("forms", formSummaries);
        }
        return out;
    }

    private Map<String, Object> handleCreateSqliteDatasource(JsonNode args) throws Exception {
        requireAdmin();
        String id = requireText(args, "id");
        if (!SAFE_DS_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid datasource id: " + id);
        }
        String fileName = optText(args, "fileName");
        boolean readOnly = args.path("readOnly").asBoolean(false);

        Path dataDir = datasheetManager.getActiveDataDir().toAbsolutePath().normalize();
        Files.createDirectories(dataDir);
        Path dbPath = (fileName == null || fileName.isBlank())
                ? dataDir.resolve("db").resolve(id + ".db")
                : dataDir.resolve(fileName.trim()).normalize();
        if (!dbPath.startsWith(dataDir)) {
            throw new IllegalArgumentException("fileName must stay within Datasheet data directory");
        }
        if (dbPath.getParent() != null) {
            Files.createDirectories(dbPath.getParent());
        }
        String relPath = dataDir.relativize(dbPath).toString().replace('\\', '/');

        DatasourceConfig cfg = new DatasourceConfig(
                id, "jdbc:sqlite:" + relPath, null, null, "org.sqlite.JDBC", readOnly, 5);
        catalog.register(cfg);
        datasheetManager.persistActive();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "created");
        out.put("id", id);
        out.put("datasheetId", datasheetManager.getActiveId());
        out.put("dataDir", dataDir.toString());
        out.put("filePath", dbPath.toString());
        out.put("readOnly", readOnly);
        out.put("tables", introspector.listTables(id));
        return out;
    }

    private Map<String, Object> handleRegisterSqlDatasource(JsonNode args) throws Exception {
        requireAdmin();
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
        Boolean autoIncludeTables = args.has("autoIncludeTables") && !args.get("autoIncludeTables").isNull()
                ? args.get("autoIncludeTables").asBoolean()
                : Boolean.TRUE;
        List<String> includedTables = readStringList(args, "includedTables");

        DatasourceConfig cfg = new DatasourceConfig(
                id, jdbcUrl, username, password, driver, readOnly, maxPoolSize,
                null, null, autoIncludeTables, includedTables);
        if (testOnly) {
            return catalog.testConnection(cfg);
        }
        catalog.register(cfg);
        datasheetManager.persistActive();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "registered");
        out.put("id", cfg.id());
        out.put("readOnly", cfg.readOnly());
        out.put("tables", introspector.listTables(cfg.id()));
        return out;
    }

    private Map<String, Object> handleRegisterRestDatasource(JsonNode args) {
        requireAdmin();
        RestDatasourceConfig cfg = JsonSupport.MAPPER.convertValue(args, RestDatasourceConfig.class);
        restCatalog.register(cfg);
        datasheetManager.persistActive();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "registered");
        out.put("id", cfg.id());
        out.put("datasourceId", "rest:" + cfg.id());
        out.put("baseUrl", cfg.baseUrl());
        out.put("resources", cfg.resources().stream().map(RestResourceMapping::name).toList());
        out.put("operations", cfg.operations().stream().map(RestActionMapping::name).toList());
        return out;
    }

    private Map<String, Object> handleRegisterProgrammaticDatasource(JsonNode args) {
        requireAdmin();
        if (programmaticCatalog == null || programmaticDataService == null) {
            throw new IllegalStateException("Programmatic datasources are unavailable");
        }
        ProgrammaticDatasourceConfig cfg = JsonSupport.MAPPER.convertValue(args, ProgrammaticDatasourceConfig.class);
        programmaticCatalog.register(cfg);
        programmaticDataService.invalidateCache(cfg.id());
        datasheetManager.persistActive();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "registered");
        out.put("id", cfg.id());
        out.put("datasourceId", cfg.fullDatasourceId());
        out.put("pluginName", cfg.pluginName());
        out.put("runtime", cfg.runtime());
        try {
            out.put("tables", programmaticDataService.listTables(cfg.id()));
            out.put("readOnly", programmaticDataService.isReadOnly(cfg.id()));
            out.put("supportsQuery", programmaticDataService.supportsQuery(cfg.id()));
        } catch (Exception e) {
            out.put("tables", List.of());
            out.put("probeError", e.getMessage());
            out.put("readOnly", cfg.readOnly());
        }
        return out;
    }

    private Map<String, Object> handleRegisterFileDatasource(JsonNode args) throws Exception {
        requireAdmin();
        if (fileCatalog == null || fileDataService == null) {
            throw new IllegalStateException("File datasources are unavailable");
        }
        String id = requireText(args, "id");
        String filePath = requireText(args, "filePath");
        String rawFmt = optText(args, "format");
        FileDatasourceFormat format = rawFmt == null
                ? FileDatasourceFormat.AUTO
                : FileDatasourceFormat.valueOf(rawFmt.trim().toUpperCase());
        boolean readOnly = args.path("readOnly").asBoolean(false);
        Boolean hasHeader = args.has("hasHeader") && !args.get("hasHeader").isNull()
                ? args.get("hasHeader").asBoolean()
                : Boolean.TRUE;
        String delimiter = args.has("delimiter") && !args.get("delimiter").isNull()
                ? args.get("delimiter").asText()
                : null;
        String charset = optText(args, "charset");
        String primaryKeyColumn = optText(args, "primaryKeyColumn");
        String tableName = optText(args, "tableName");
        String description = optText(args, "description");
        boolean createIfMissing = args.path("createIfMissing").asBoolean(false);
        List<String> columns = readStringList(args, "columns");
        String sheetName = optText(args, "sheetName");
        Integer startRow = FileDatasourceConfig.parseRowNumber(args.get("startRow"));
        Integer startColumn = FileDatasourceConfig.parseColumnNumber(
                args.has("startColumn") ? args.get("startColumn") : args.get("startCol"));
        Map<String, FileDatasourceConfig.SheetOffset> sheetOffsets =
                FileDatasourceConfig.parseSheetOffsets(args.get("sheetOffsets"));
        String txtMode = optText(args, "txtMode");
        boolean splitSheets = args.path("splitSheets").asBoolean(false);

        if (!splitSheets && sheetName != null && sheetOffsets != null) {
            FileDatasourceConfig.SheetOffset resolvedOffset = new FileDatasourceConfig(
                    id, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn,
                    tableName, sheetName, startRow, startColumn, sheetOffsets, txtMode, description)
                    .effectiveOffsetForSheet(sheetName);
            startRow = resolvedOffset.startRow();
            startColumn = resolvedOffset.startColumn();
            if (!args.has("hasHeader") && resolvedOffset.hasHeader() != null) {
                hasHeader = resolvedOffset.hasHeader();
            }
            sheetOffsets = null;
        }

        FileDatasourceConfig cfg = new FileDatasourceConfig(
                id, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn,
                tableName, sheetName, startRow, startColumn, sheetOffsets, txtMode, description);
        if (createIfMissing) {
            fileDataService.createFileIfMissing(cfg, columns, sheetName);
        }

        FileDatasourceFormat resolvedFmt = fileCatalog.resolveFormat(cfg);
        if (splitSheets && resolvedFmt.isExcel()) {
            List<String> sheets = fileDataService.listWorkbookSheets(fileCatalog.resolveFilePath(cfg));
            if (sheets.size() > 1) {
                List<Map<String, Object>> created = new ArrayList<>(sheets.size());
                List<FileDatasourceConfig> configsToRegister = fileCatalog.buildSplitSheetConfigs(cfg, sheets);
                for (FileDatasourceConfig tabCfg : configsToRegister) {
                    fileCatalog.register(tabCfg);
                    datasheetManager.clearRenameRecord("FILE", tabCfg.id());
                    List<String> tabTables = fileDataService.listTables(tabCfg.id());
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", tabCfg.id());
                    item.put("datasourceId", tabCfg.fullDatasourceId());
                    item.put("filePath", tabCfg.filePath());
                    item.put("sheetName", tabCfg.sheetName());
                    if (tabCfg.startRow() != null) item.put("startRow", tabCfg.startRow());
                    if (tabCfg.startColumn() != null) item.put("startColumn", tabCfg.startColumn());
                    item.put("format", resolvedFmt.name());
                    item.put("readOnly", fileDataService.isReadOnly(tabCfg.id()));
                    item.put("tables", tabTables);
                    created.add(item);
                }
                datasheetManager.persistActive();
                return Map.of("status", "registered", "splitSheets", true, "fileDatasources", created);
            }
        }

        fileCatalog.register(cfg);
        List<String> tables;
        try {
            tables = fileDataService.listTables(cfg.id());
        } catch (Exception e) {
            fileCatalog.unregister(cfg.id());
            throw e;
        }
        datasheetManager.clearRenameRecord("FILE", cfg.id());
        datasheetManager.persistActive();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "registered");
        out.put("id", cfg.id());
        out.put("datasourceId", cfg.fullDatasourceId());
        out.put("filePath", cfg.filePath());
        out.put("sheetName", cfg.sheetName());
        if (cfg.startRow() != null) out.put("startRow", cfg.startRow());
        if (cfg.startColumn() != null) out.put("startColumn", cfg.startColumn());
        if (cfg.sheetOffsets() != null) out.put("sheetOffsets", cfg.sheetOffsets());
        out.put("format", resolvedFmt.name());
        out.put("readOnly", fileDataService.isReadOnly(cfg.id()));
        out.put("tables", tables);
        return out;
    }

    private Map<String, Object> handleImportOpenApiDatasource(JsonNode args) {
        boolean previewOnly = args.path("previewOnly").asBoolean(false);
        if (!previewOnly) {
            requireAdmin();
        }
        String baseUrl = optText(args, "baseUrl");
        JsonNode spec = resolveOpenApiSpec(args);
        OpenApiImporter.ImportOptions options = new OpenApiImporter.ImportOptions(
                readStringList(args, "includePaths"),
                readStringList(args, "includeTags"));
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
        datasheetManager.persistActive();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "imported");
        out.put("id", cfg.id());
        out.put("datasourceId", "rest:" + cfg.id());
        out.put("baseUrl", cfg.baseUrl());
        out.put("resources", cfg.resources().stream().map(RestResourceMapping::name).toList());
        out.put("operations", cfg.operations().stream().map(RestActionMapping::name).toList());
        return out;
    }

    private Map<String, Object> handleCreateDerivedDatasource(JsonNode args) throws Exception {
        boolean previewOnly = args.path("previewOnly").asBoolean(false);
        if (!previewOnly) {
            requireAdmin();
        }
        DerivedDatasourceConfig cfg = JsonSupport.MAPPER.convertValue(args, DerivedDatasourceConfig.class);
        Map<String, Object> paramValues = readObjectMap(args, "paramValues");
        if (previewOnly) {
            return derivedDataService.preview(cfg, paramValues);
        }
        derivedDataService.createOrUpdate(cfg, true, paramValues);
        datasheetManager.persistActive();
        Map<String, Object> out = new LinkedHashMap<>(
                DerivedDatasourceCatalog.summaryMap(derivedCatalog.findEntry(cfg.id()).orElseThrow()));
        out.put("status", "created");
        return out;
    }

    private Map<String, Object> handleUpdateDerivedDatasource(JsonNode args) throws Exception {
        requireAdmin();
        String id = requireText(args, "id");
        DerivedDatasourceConfig existing = derivedCatalog.get(id);

        DerivedDatasourceConfig.DerivationKind kind = optText(args, "kind") != null
                ? DerivedDatasourceConfig.DerivationKind.valueOf(optText(args, "kind").toUpperCase())
                : existing.kind();
        String sourceDatasourceId = args.has("sourceDatasourceId")
                ? optText(args, "sourceDatasourceId")
                : existing.sourceDatasourceId();
        List<DerivedDatasourceConfig.DerivedInput> inputs = args.has("inputs") && args.get("inputs").isArray()
                ? JsonSupport.MAPPER.convertValue(args.get("inputs"), new TypeReference<>() {})
                : existing.inputs();
        String sql = optText(args, "sql") != null ? optText(args, "sql") : existing.sql();
        String primaryKeyColumn = args.has("primaryKeyColumn")
                ? optText(args, "primaryKeyColumn")
                : existing.primaryKeyColumn();
        boolean materialized = args.has("materialized") ? args.get("materialized").asBoolean() : existing.materialized();
        boolean editable = args.has("editable") ? args.get("editable").asBoolean() : existing.editable();
        boolean readOnly = args.has("readOnly") ? args.get("readOnly").asBoolean() : existing.readOnly();
        String description = args.has("description") ? optText(args, "description") : existing.description();
        DerivedDefinitionMode defMode = optText(args, "definitionMode") != null
                ? DerivedDefinitionMode.valueOf(optText(args, "definitionMode").toUpperCase())
                : (args.has("graph") && !args.get("graph").isNull()
                        ? DerivedDefinitionMode.GRAPH
                        : (args.has("qbe") && !args.get("qbe").isNull()
                                ? DerivedDefinitionMode.QBE
                                : (args.has("sql") ? DerivedDefinitionMode.SQL : existing.definitionMode())));
        DerivedGraphSpec graph = args.has("graph")
                ? (args.get("graph").isNull() ? null : JsonSupport.MAPPER.convertValue(args.get("graph"), DerivedGraphSpec.class))
                : (defMode == DerivedDefinitionMode.GRAPH ? existing.graph() : null);
        DerivedQbeSpec qbe = args.has("qbe")
                ? (args.get("qbe").isNull() ? null : JsonSupport.MAPPER.convertValue(args.get("qbe"), DerivedQbeSpec.class))
                : (defMode == DerivedDefinitionMode.QBE ? existing.qbe() : null);
        List<DerivedDatasourceConfig.ViewParameter> parameters = args.has("parameters")
                ? (args.get("parameters").isNull()
                        ? List.of()
                        : JsonSupport.MAPPER.convertValue(args.get("parameters"), new TypeReference<>() {}))
                : existing.parameters();
        boolean refresh = !args.has("refresh") || args.path("refresh").asBoolean(true);
        Map<String, Object> paramValues = readObjectMap(args, "paramValues");

        DerivedDatasourceConfig updated = new DerivedDatasourceConfig(
                existing.id(), kind, sourceDatasourceId, inputs,
                sql, primaryKeyColumn, materialized, editable, readOnly, description,
                defMode, graph, qbe, parameters);
        derivedDataService.createOrUpdate(updated, refresh, paramValues);
        String newId = optText(args, "newId");
        if (newId != null && !DerivedDatasourceConfig.normalizeId(newId).equals(updated.id())) {
            Map<String, Object> renameRes = datasheetManager.renameDatasource("VIEW", updated.id(), newId);
            String finalViewId = String.valueOf(renameRes.get("bareNewId"));
            Map<String, Object> out = new LinkedHashMap<>(
                    DerivedDatasourceCatalog.summaryMap(derivedCatalog.findEntry(finalViewId).orElseThrow()));
            out.put("status", "renamed");
            out.put("oldId", renameRes.get("oldId"));
            out.put("newId", renameRes.get("newId"));
            out.put("updatedReferences", renameRes.get("updatedReferences"));
            return out;
        }
        datasheetManager.persistActive();

        Map<String, Object> out = new LinkedHashMap<>(
                DerivedDatasourceCatalog.summaryMap(derivedCatalog.findEntry(updated.id()).orElseThrow()));
        out.put("status", "updated");
        return out;
    }

    private Map<String, Object> handleTranslateDerivedDefinition(JsonNode args) {
        DerivedDefinitionMode sourceMode = optText(args, "sourceMode") != null
                ? DerivedDefinitionMode.valueOf(optText(args, "sourceMode").toUpperCase())
                : DerivedDefinitionMode.SQL;
        DerivedDefinitionMode targetMode = optText(args, "targetMode") != null
                ? DerivedDefinitionMode.valueOf(optText(args, "targetMode").toUpperCase())
                : sourceMode;
        DerivedDatasourceConfig.DerivationKind kind = optText(args, "kind") != null
                ? DerivedDatasourceConfig.DerivationKind.valueOf(optText(args, "kind").toUpperCase())
                : DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL;
        String sourceDatasourceId = optText(args, "sourceDatasourceId");
        List<DerivedDatasourceConfig.DerivedInput> inputs = args.has("inputs") && args.get("inputs").isArray()
                ? JsonSupport.MAPPER.convertValue(args.get("inputs"), new TypeReference<>() {})
                : List.of();
        String sql = optText(args, "sql");
        DerivedGraphSpec graph = args.has("graph") && !args.get("graph").isNull()
                ? JsonSupport.MAPPER.convertValue(args.get("graph"), DerivedGraphSpec.class)
                : null;
        DerivedQbeSpec qbe = args.has("qbe") && !args.get("qbe").isNull()
                ? JsonSupport.MAPPER.convertValue(args.get("qbe"), DerivedQbeSpec.class)
                : null;

        DerivedDefinitionTranslator.TranslationResult res = derivedDataService.translateDefinition(
                sourceMode, targetMode, kind, sourceDatasourceId, inputs, sql, graph, qbe);
        return JsonSupport.MAPPER.convertValue(res, new TypeReference<>() {});
    }

    private Map<String, Object> handleRefreshDerivedDatasource(JsonNode args) throws Exception {
        requireAdmin();
        String id = requireText(args, "id");
        Map<String, Object> paramValues = readObjectMap(args, "paramValues");
        DerivedDatasourceCatalog.Entry entry = derivedDataService.refresh(id, paramValues);
        datasheetManager.persistActive();
        Map<String, Object> out = new LinkedHashMap<>(DerivedDatasourceCatalog.summaryMap(entry));
        out.put("status", "refreshed");
        return out;
    }

    private Map<String, Object> handleDeleteDerivedDatasource(JsonNode args) {
        requireAdmin();
        String id = requireText(args, "id");
        if (!derivedDataService.delete(id)) {
            throw new IllegalArgumentException("Derived datasource not found: " + id);
        }
        datasheetManager.persistActive();
        return Map.of("status", "deleted", "id", DerivedDatasourceConfig.normalizeId(id));
    }

    private Map<String, Object> handleEditDatasource(JsonNode args) throws Exception {
        requireAdmin();
        String dsId = requireText(args, "datasourceId");
        String lower = dsId.toLowerCase();
        if (lower.startsWith("rest:")) {
            RestDatasourceConfig existing = restCatalog.get(dsId);
            String baseUrl = optText(args, "baseUrl") != null ? optText(args, "baseUrl") : existing.baseUrl();
            String authType = optText(args, "authType") != null ? optText(args, "authType") : existing.authType();
            String authToken = args.has("authToken")
                    ? (args.get("authToken").isNull() ? null : args.get("authToken").asText())
                    : existing.authToken();
            String authHeader = args.has("authHeader") ? optText(args, "authHeader") : existing.authHeader();
            Map<String, String> defaultHeaders = args.has("defaultHeaders") && args.get("defaultHeaders").isObject()
                    ? readStringMap(args, "defaultHeaders")
                    : existing.defaultHeaders();
            List<RestResourceMapping> resources = args.has("resources") && args.get("resources").isArray()
                    ? JsonSupport.MAPPER.convertValue(args.get("resources"), new TypeReference<>() {})
                    : existing.resources();
            List<RestActionMapping> operations = args.has("operations") && args.get("operations").isArray()
                    ? JsonSupport.MAPPER.convertValue(args.get("operations"), new TypeReference<>() {})
                    : existing.operations();
            boolean readOnly = args.has("readOnly") ? args.get("readOnly").asBoolean() : existing.readOnly();

            RestDatasourceConfig updated = new RestDatasourceConfig(
                    existing.id(), baseUrl, authType, authToken, authHeader,
                    defaultHeaders, resources, operations, readOnly);
            restCatalog.register(updated);
            String newId = optText(args, "newId");
            if (newId != null && !RestDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                return datasheetManager.renameDatasource("REST", updated.id(), newId);
            }
            datasheetManager.persistActive();
            return Map.of("status", "updated", "datasourceId", "rest:" + updated.id(), "readOnly", updated.readOnly());
        }

        if (lower.startsWith("ds:")) {
            Boolean readOnly = args.has("readOnly") && !args.get("readOnly").isNull()
                    ? args.get("readOnly").asBoolean()
                    : null;
            Map<String, String> defaultQueryParams = args.has("defaultQueryParams") && args.get("defaultQueryParams").isObject()
                    ? readStringMap(args, "defaultQueryParams")
                    : null;
            ExternalDsConfig updated = externalDsDataService.updateConfig(
                    dsId,
                    optText(args, "peerBaseUrl"),
                    readOnly,
                    args.has("description") ? (args.get("description").isNull() ? "" : args.get("description").asText()) : null,
                    defaultQueryParams);
            if (args.path("refresh").asBoolean(false)) {
                updated = externalDsDataService.refresh(dsId);
            }
            String newId = optText(args, "newId");
            if (newId != null && !ExternalDsCatalog.normalizeId(newId).equals(updated.id())) {
                return datasheetManager.renameDatasource("DS", updated.id(), newId);
            }
            datasheetManager.persistActive();
            return Map.of("status", "updated", "datasourceId", updated.fullDatasourceId(), "readOnly", updated.effectiveReadOnly());
        }

        if (lower.startsWith("prog:") && programmaticCatalog != null) {
            ProgrammaticDatasourceConfig existing = programmaticCatalog.get(dsId);
            String pluginName = optText(args, "pluginName") != null ? optText(args, "pluginName") : existing.pluginName();
            String runtime = optText(args, "runtime") != null ? optText(args, "runtime") : existing.runtime();
            String gitRepo = args.has("gitRepo") ? optText(args, "gitRepo") : existing.gitRepo();
            String gitCommitHash = args.has("gitCommitHash") ? optText(args, "gitCommitHash") : existing.gitCommitHash();
            boolean readOnly = args.has("readOnly") ? args.get("readOnly").asBoolean() : existing.readOnly();
            Boolean supportsQuery = args.has("supportsQuery")
                    ? (args.get("supportsQuery").isNull() ? null : args.get("supportsQuery").asBoolean())
                    : existing.supportsQuery();
            String description = args.has("description") ? optText(args, "description") : existing.description();
            Map<String, Object> cfgMap = args.has("config") && args.get("config").isObject()
                    ? JsonSupport.MAPPER.convertValue(args.get("config"), new TypeReference<>() {})
                    : existing.config();

            ProgrammaticDatasourceConfig updated = new ProgrammaticDatasourceConfig(
                    existing.id(), pluginName, runtime, gitRepo, gitCommitHash,
                    readOnly, supportsQuery, description, cfgMap);
            programmaticCatalog.register(updated);
            if (programmaticDataService != null) {
                programmaticDataService.invalidateCache(updated.id());
            }
            String newId = optText(args, "newId");
            if (newId != null && !ProgrammaticDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                return datasheetManager.renameDatasource("PROGRAMMATIC", updated.id(), newId);
            }
            datasheetManager.persistActive();
            boolean effectiveRo = programmaticDataService != null ? programmaticDataService.isReadOnly(updated.id()) : updated.readOnly();
            return Map.of("status", "updated", "datasourceId", updated.fullDatasourceId(), "readOnly", effectiveRo);
        }

        if (lower.startsWith("file:") && fileCatalog != null) {
            FileDatasourceConfig existing = fileCatalog.get(dsId);
            String filePath = optText(args, "filePath") != null ? optText(args, "filePath") : existing.filePath();
            FileDatasourceFormat format = optText(args, "format") != null
                    ? FileDatasourceFormat.valueOf(optText(args, "format").trim().toUpperCase())
                    : existing.format();
            boolean readOnly = args.has("readOnly") ? args.get("readOnly").asBoolean() : existing.readOnly();
            Boolean hasHeader = args.has("hasHeader") && !args.get("hasHeader").isNull()
                    ? args.get("hasHeader").asBoolean()
                    : existing.hasHeader();
            String delimiter = args.has("delimiter")
                    ? (args.get("delimiter").isNull() || args.get("delimiter").asText().isEmpty() ? null : args.get("delimiter").asText())
                    : existing.delimiter();
            String charset = args.has("charset") ? optText(args, "charset") : existing.charset();
            String primaryKeyColumn = args.has("primaryKeyColumn") ? optText(args, "primaryKeyColumn") : existing.primaryKeyColumn();
            String tableName = args.has("tableName") ? optText(args, "tableName") : existing.tableName();
            String sheetName = args.has("sheetName") ? optText(args, "sheetName") : existing.sheetName();
            Integer startRow = args.has("startRow")
                    ? FileDatasourceConfig.parseRowNumber(args.get("startRow"))
                    : existing.startRow();
            Integer startColumn = args.has("startColumn")
                    ? FileDatasourceConfig.parseColumnNumber(args.get("startColumn"))
                    : (args.has("startCol")
                        ? FileDatasourceConfig.parseColumnNumber(args.get("startCol"))
                        : existing.startColumn());
            Map<String, FileDatasourceConfig.SheetOffset> sheetOffsets = args.has("sheetOffsets")
                    ? FileDatasourceConfig.parseSheetOffsets(args.get("sheetOffsets"))
                    : existing.sheetOffsets();
            String txtMode = args.has("txtMode") ? optText(args, "txtMode") : existing.txtMode();
            String description = args.has("description") ? optText(args, "description") : existing.description();

            FileDatasourceConfig updated = new FileDatasourceConfig(
                    existing.id(), filePath, format, readOnly, hasHeader, delimiter,
                    charset, primaryKeyColumn, tableName, sheetName, startRow, startColumn, sheetOffsets,
                    txtMode, description);
            fileCatalog.register(updated);
            String newId = optText(args, "newId");
            if (newId != null && !FileDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                return datasheetManager.renameDatasource("FILE", updated.id(), newId);
            }
            datasheetManager.persistActive();
            boolean effectiveRo = fileDataService != null ? fileDataService.isReadOnly(updated.id()) : updated.readOnly();
            return Map.of("status", "updated", "datasourceId", updated.fullDatasourceId(), "readOnly", effectiveRo);
        }

        DatasourceConfig existing = catalog.getConfig(dsId);
        String jdbcUrl = optText(args, "jdbcUrl") != null ? optText(args, "jdbcUrl") : existing.jdbcUrl();
        String username = args.has("username") ? optText(args, "username") : existing.username();
        String password = args.has("password")
                ? (args.get("password").isNull() ? null : args.get("password").asText())
                : existing.password();
        String driver = args.has("driverClassName") ? optText(args, "driverClassName") : existing.driverClassName();
        boolean readOnly = args.has("readOnly") ? args.get("readOnly").asBoolean() : existing.readOnly();
        Integer maxPoolSize = args.has("maxPoolSize") && args.get("maxPoolSize").isNumber()
                ? Integer.valueOf(args.get("maxPoolSize").asInt())
                : existing.maxPoolSize();

        DatasourceConfig updated = new DatasourceConfig(existing.id(), jdbcUrl, username, password, driver, readOnly, maxPoolSize);
        catalog.register(updated);
        String newId = optText(args, "newId");
        if (newId != null && !newId.equals(updated.id())) {
            return datasheetManager.renameDatasource("SQL", updated.id(), newId);
        }
        datasheetManager.persistActive();
        return Map.of("status", "updated", "datasourceId", updated.id(), "readOnly", updated.readOnly());
    }

    private Map<String, Object> handleRenameDatasource(JsonNode args) throws Exception {
        requireAdmin();
        String oldId = requireText(args, "oldId");
        String newId = requireText(args, "newId");
        String kind = optText(args, "kind");
        return datasheetManager.renameDatasource(kind, oldId, newId);
    }

    private Map<String, Object> handleUnregisterDatasource(JsonNode args) {
        requireAdmin();
        String dsId = requireText(args, "datasourceId");
        boolean removed;
        if (dsId.toLowerCase().startsWith("ds:")) {
            removed = externalDsCatalog.unregister(dsId);
        } else if (dsId.toLowerCase().startsWith("rest:")) {
            removed = restCatalog.unregister(dsId);
        } else if (dsId.toLowerCase().startsWith("prog:") && programmaticCatalog != null) {
            removed = programmaticCatalog.unregister(dsId);
            if (removed && programmaticDataService != null) {
                programmaticDataService.invalidateCache(dsId);
            }
        } else if (dsId.toLowerCase().startsWith("file:") && fileCatalog != null) {
            removed = fileCatalog.unregister(dsId);
        } else {
            removed = catalog.unregister(dsId);
        }
        if (!removed) {
            throw new IllegalArgumentException("Datasource not found: " + dsId);
        }
        datasheetManager.persistActive();
        return Map.of("status", "unregistered", "datasourceId", dsId);
    }

    private Map<String, Object> handleListTables(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        GridDataProvider provider = providerRegistry.resolve(dsId);
        String canonical = provider.canonicalizeDatasourceId(dsId);
        List<String> tables = filterReadableTables(canonical, provider.listTables(canonical));
        return Map.of("datasourceId", canonical, "sourceKind", provider.sourceKind(), "tables", tables);
    }

    private TableMetadata enrichSchema(TableMetadata meta) {
        TableMetadata enriched = lookupService != null ? lookupService.enrichSchema(meta) : meta;
        return typeService != null ? typeService.enrichSchema(enriched) : enriched;
    }

    private Map<String, Object> handleGetTableSchema(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String table = requireText(args, "tableName");
        GridDataProvider provider = providerRegistry.resolve(dsId);
        String canonical = provider.canonicalizeDatasourceId(dsId);
        requireTablePermission(canonical, table, "read");
        TableMetadata meta = enrichSchema(provider.inspectTable(canonical, table));
        return JsonSupport.MAPPER.convertValue(meta, new TypeReference<>() {});
    }

    private Map<String, Object> handleCreateTable(JsonNode args) throws Exception {
        requireAdmin();
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        JsonNode colsNode = args.get("columns");
        if (colsNode == null || !colsNode.isArray() || colsNode.isEmpty()) {
            throw new IllegalArgumentException("'columns' must be a non-empty array");
        }
        List<CreateTableRequest.ColumnSpec> cols = new ArrayList<>();
        for (JsonNode c : colsNode) {
            String name = requireText(c, "name");
            String rawType = optText(c, "datasheetType");
            String customType = optText(c, "customType");
            DatasheetType type = parseDatasheetType(rawType, customType);
            if (customType == null && rawType != null && !DatasheetTypeService.isBuiltInName(rawType)) {
                customType = rawType.trim().toUpperCase();
            }
            boolean pk = c.path("primaryKey").asBoolean(false);
            boolean autoInc = c.path("autoIncrement").asBoolean(false) || c.path("autoGenerate").asBoolean(false);
            Boolean nullable = c.has("nullable") && !c.get("nullable").isNull()
                    ? c.get("nullable").asBoolean()
                    : null;
            String defaultVal = optText(c, "defaultValue");
            CreateTableRequest.ColumnReferenceSpec refSpec = null;
            if (c.has("references") && c.get("references").isObject()) {
                refSpec = JsonSupport.MAPPER.treeToValue(c.get("references"), CreateTableRequest.ColumnReferenceSpec.class);
            }
            cols.add(new CreateTableRequest.ColumnSpec(name, type, pk, autoInc, nullable, defaultVal, refSpec, customType));
        }
        List<ForeignKeySpec> fks = new ArrayList<>();
        if (args.has("foreignKeys") && args.get("foreignKeys").isArray()) {
            for (JsonNode fkNode : args.get("foreignKeys")) {
                fks.add(JsonSupport.MAPPER.treeToValue(fkNode, ForeignKeySpec.class));
            }
        }
        TableMetadata created = enrichSchema(dataService.createTable(dsId, new CreateTableRequest(tableName, cols, fks)));
        datasheetManager.persistActive();
        return JsonSupport.MAPPER.convertValue(created, new TypeReference<>() {});
    }

    private Map<String, Object> handleAddColumn(JsonNode args) throws Exception {
        requireAdmin();
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        String name = requireText(args, "name");
        String defaultValue = optText(args, "defaultValue");
        if (dsId.regionMatches(true, 0, CellUri.FILE_PREFIX, 0, CellUri.FILE_PREFIX.length())) {
            if (fileDataService == null) {
                throw new IllegalStateException("File datasource support is not available");
            }
            TableMetadata updated = enrichSchema(fileDataService.addColumn(dsId, tableName, name, defaultValue));
            datasheetManager.persistActive();
            return JsonSupport.MAPPER.convertValue(updated, new TypeReference<>() {});
        }
        String rawType = optText(args, "datasheetType");
        String customType = optText(args, "customType");
        DatasheetType type = parseDatasheetType(rawType, customType);
        if (customType == null && rawType != null && !DatasheetTypeService.isBuiltInName(rawType)) {
            customType = rawType.trim().toUpperCase();
        }
        Boolean nullable = args.has("nullable") && !args.get("nullable").isNull()
                ? args.get("nullable").asBoolean()
                : Boolean.TRUE;
        ForeignKeySpec fkSpec = null;
        if (args.has("foreignKey") && args.get("foreignKey").isObject()) {
            fkSpec = JsonSupport.MAPPER.treeToValue(args.get("foreignKey"), ForeignKeySpec.class);
        }

        TableMetadata updated = enrichSchema(dataService.addColumn(
                dsId, tableName, new AddColumnRequest(name, type, nullable, defaultValue, fkSpec, customType)));
        datasheetManager.persistActive();
        return JsonSupport.MAPPER.convertValue(updated, new TypeReference<>() {});
    }

    private Map<String, Object> handleManageTableSchema(JsonNode args) throws Exception {
        requireAdmin();
        String action = requireText(args, "action").toLowerCase();
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        return switch (action) {
            case "rename_table" -> {
                TableMetadata updated = dataService.renameTable(dsId, tableName, requireText(args, "newTableName"));
                if (lookupRegistry != null) {
                    lookupRegistry.renameTable(dsId, tableName, updated.tableName());
                    datasheetManager.persistActive();
                }
                yield JsonSupport.MAPPER.convertValue(enrichSchema(updated), new TypeReference<>() {});
            }
            case "drop_table" -> {
                dataService.dropTable(dsId, tableName);
                if (lookupRegistry != null) {
                    lookupRegistry.dropTable(dsId, tableName);
                    datasheetManager.persistActive();
                }
                yield Map.of("status", "dropped", "datasourceId", dsId, "tableName", tableName);
            }
            case "rename_column" -> {
                String oldCol = requireText(args, "columnName");
                String newCol = requireText(args, "newColumnName");
                TableMetadata updated = dataService.renameColumn(dsId, tableName, oldCol, newCol);
                if (lookupRegistry != null) {
                    lookupRegistry.renameColumn(dsId, tableName, oldCol, newCol);
                    datasheetManager.persistActive();
                }
                yield JsonSupport.MAPPER.convertValue(enrichSchema(updated), new TypeReference<>() {});
            }
            case "drop_column" -> {
                String col = requireText(args, "columnName");
                TableMetadata updated = dataService.dropColumn(dsId, tableName, col);
                if (lookupRegistry != null && lookupRegistry.remove(dsId, tableName, col)) {
                    datasheetManager.persistActive();
                }
                yield JsonSupport.MAPPER.convertValue(enrichSchema(updated), new TypeReference<>() {});
            }
            case "set_auto_generated" -> {
                String col = requireText(args, "columnName");
                TableMetadata schema = enrichSchema(introspector.inspectTable(dsId, tableName));
                if (!schema.canAddColumns()) {
                    throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
                }
                ColumnMetadata existing = schema.findColumn(col)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + col));
                if (!existing.primaryKey() || existing.datasheetType() != DatasheetType.UUID) {
                    throw new IllegalArgumentException(
                            "Auto-generation toggle is only supported on UUID primary key columns");
                }
                boolean enabled = args.has("autoGenerated")
                        ? args.get("autoGenerated").asBoolean()
                        : !existing.autoGenerated();
                if (typeService != null) {
                    typeService.setColumnAutoGenerated(dsId, schema.tableName(), existing.name(), enabled);
                }
                datasheetManager.persistActive();
                yield JsonSupport.MAPPER.convertValue(
                        enrichSchema(introspector.inspectTable(dsId, schema.tableName())),
                        new TypeReference<>() {});
            }
            case "add_foreign_key" -> {
                ForeignKeySpec fkSpec;
                if (args.has("foreignKey") && args.get("foreignKey").isObject()) {
                    fkSpec = JsonSupport.MAPPER.treeToValue(args.get("foreignKey"), ForeignKeySpec.class);
                } else {
                    List<String> localCols = readStringList(args, "columns");
                    if (localCols.isEmpty()) {
                        String singleCol = optText(args, "columnName");
                        if (singleCol != null) {
                            localCols = List.of(singleCol);
                        }
                    }
                    String refTable = requireText(args, "referencedTable");
                    List<String> refCols = readStringList(args, "referencedColumns");
                    fkSpec = new ForeignKeySpec(
                            optText(args, "foreignKeyName"),
                            localCols,
                            refTable,
                            refCols,
                            optText(args, "onDelete"),
                            optText(args, "onUpdate"));
                }
                TableMetadata updated = enrichSchema(dataService.addForeignKey(dsId, tableName, fkSpec));
                yield JsonSupport.MAPPER.convertValue(updated, new TypeReference<>() {});
            }
            case "drop_foreign_key" -> {
                String fkName = requireText(args, "foreignKeyName");
                TableMetadata updated = enrichSchema(dataService.dropForeignKey(dsId, tableName, fkName));
                yield JsonSupport.MAPPER.convertValue(updated, new TypeReference<>() {});
            }
            default -> throw new IllegalArgumentException("Unknown manage_table_schema action: " + action);
        };
    }

    private Map<String, Object> handleManageSchemaMigrations(JsonNode args) throws Exception {
        if (migrationService == null) {
            throw new IllegalStateException("Migration service is not initialized");
        }
        String action = requireText(args, "action").toLowerCase();
        String dsId = requireText(args, "datasourceId");
        return switch (action) {
            case "list" -> {
                requireTablePermission(dsId, "*", "read");
                yield migrationService.listMigrations(dsId);
            }
            case "audit" -> {
                requireTablePermission(dsId, "*", "read");
                yield JsonSupport.MAPPER.convertValue(migrationService.auditChangelog(dsId), new TypeReference<>() {});
            }
            case "revert" -> {
                requireAdmin();
                Map<String, Object> reverted = migrationService.revertChangeSet(dsId, requireText(args, "changeSetId"));
                datasheetManager.persistActive();
                yield reverted;
            }
            case "prune_reversions" -> {
                requireAdmin();
                yield migrationService.pruneReversions(dsId);
            }
            case "export" -> {
                requireTablePermission(dsId, "*", "read");
                String targetDbms = optText(args, "targetDbms");
                boolean pruneReversions = !args.has("pruneReversions") || args.get("pruneReversions").asBoolean(true);
                yield migrationService.exportDeploymentChangelog(dsId, targetDbms, pruneReversions);
            }
            case "deploy" -> {
                requireAdmin();
                String targetDs = requireText(args, "targetDatasourceId");
                boolean pruneReversions = args.has("pruneReversions") && args.get("pruneReversions").asBoolean(false);
                boolean force = args.has("force") && args.get("force").asBoolean(false);
                yield migrationService.deployChangelogToDatasource(dsId, targetDs, pruneReversions, force);
            }
            default -> throw new IllegalArgumentException("Unknown manage_schema_migrations action: " + action);
        };
    }

    private Map<String, Object> handleManageColumnLookup(JsonNode args) throws Exception {
        if (lookupRegistry == null || lookupService == null) {
            throw new IllegalStateException("Lookup service is not initialized");
        }
        String action = requireText(args, "action").toLowerCase();
        return switch (action) {
            case "list" -> {
                String dsFilter = optText(args, "datasourceId");
                String tableFilter = optText(args, "tableName");
                List<ColumnLookupConfig> list;
                if (dsFilter != null && tableFilter != null) {
                    list = lookupRegistry.findForTable(dsFilter, tableFilter);
                } else if (dsFilter != null) {
                    list = lookupRegistry.listAll().stream()
                            .filter(c -> c.datasourceId().equalsIgnoreCase(dsFilter))
                            .toList();
                } else {
                    list = lookupRegistry.listAll();
                }
                yield Map.of("lookups", list);
            }
            case "set" -> {
                requireAdmin();
                String dsId = requireText(args, "datasourceId");
                String tableName = requireText(args, "tableName");
                String columnName = requireText(args, "columnName");
                String sourceType = optText(args, "sourceType");
                boolean allowCustom = args.path("allowCustomValue").asBoolean(false);
                String targetDs = optText(args, "targetDatasourceId");
                String targetTable = optText(args, "targetTable");
                String valueColumn = optText(args, "valueColumn");
                List<String> displayCols = readStringList(args, "displayColumns");
                String pluginName = optText(args, "pluginName");
                String runtime = optText(args, "runtime");
                String gitRepo = optText(args, "gitRepo");
                String gitCommitHash = optText(args, "gitCommitHash");
                List<LookupOption> staticOptions = List.of();
                if (args.has("staticOptions") && args.get("staticOptions").isArray()) {
                    staticOptions = JsonSupport.MAPPER.convertValue(args.get("staticOptions"), new TypeReference<>() {});
                }
                ColumnLookupConfig cfg = new ColumnLookupConfig(
                        null, dsId, tableName, columnName, sourceType, allowCustom,
                        targetDs, targetTable, valueColumn, displayCols,
                        pluginName, runtime, gitRepo, gitCommitHash, staticOptions);
                ColumnLookupConfig saved = lookupRegistry.register(cfg);
                datasheetManager.persistActive();
                yield Map.of("status", "saved", "lookup", saved, "metadata", saved.toMetadata());
            }
            case "delete" -> {
                requireAdmin();
                String dsId = requireText(args, "datasourceId");
                String tableName = requireText(args, "tableName");
                String columnName = requireText(args, "columnName");
                boolean removed = lookupRegistry.remove(dsId, tableName, columnName);
                if (!removed) {
                    throw new IllegalArgumentException("Lookup not found for " + dsId + "." + tableName + "." + columnName);
                }
                datasheetManager.persistActive();
                yield Map.of("status", "deleted", "datasourceId", dsId, "tableName", tableName, "columnName", columnName);
            }
            case "resolve_options" -> {
                String dsId = requireText(args, "datasourceId");
                String tableName = requireText(args, "tableName");
                String columnName = requireText(args, "columnName");
                requireTablePermission(dsId, tableName, "read");
                String query = optText(args, "query");
                int limit = args.has("limit") && args.get("limit").isNumber() ? args.get("limit").asInt() : 100;
                Map<String, Object> rowContext = readObjectMap(args, "rowContext");
                List<LookupOption> options = lookupService.resolveOptions(
                        dsId, tableName, columnName, query, limit, rowContext);
                yield Map.of("options", options);
            }
            default -> throw new IllegalArgumentException("Unknown manage_column_lookup action: " + action);
        };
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

        GridDataProvider provider = providerRegistry.resolve(dsId);
        String canonical = provider.canonicalizeDatasourceId(dsId);
        requireTablePermission(canonical, tableName, "read");
        QueryResult result = provider.listRows(
                canonical, tableName, queryParams, limit, offset,
                cursor, sortBy, sortDir, filter, filterColumn, includeTotal);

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

        GridDataProvider provider = providerRegistry.resolve(dsId);
        String canonical = provider.canonicalizeDatasourceId(dsId);
        requireTablePermission(canonical, tableName, "read");
        Optional<Map<String, Object>> rowOpt = provider.findByPrimaryKey(canonical, tableName, pk);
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
        requireTablePermission(dsId, tableName, "insert");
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
        if (shouldPersistCatalogMutation(dsId)) {
            datasheetManager.persistActive();
        }
        return Map.of("status", "APPROVED", "row", res.row());
    }

    private Map<String, Object> handleUpdateRow(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        requireTablePermission(dsId, tableName, "update");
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
        if (shouldPersistCatalogMutation(dsId)) {
            datasheetManager.persistActive();
        }
        return Map.of("status", "APPROVED", "updated", res.affected(), "row", res.row());
    }

    private Map<String, Object> handleDeleteRow(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String tableName = requireText(args, "tableName");
        requireTablePermission(dsId, tableName, "delete");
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
        if (shouldPersistCatalogMutation(dsId)) {
            datasheetManager.persistActive();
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
        requireTablePermission(canonical, "*", "read");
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
        requireTablePermission(dsId, resourceName != null ? resourceName : actionName, "write");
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
                requireAdmin();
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
                datasheetManager.persistActive();
                return exposedResourceService.toSummary(config.cellId(), saved, false);
            }
            case "update" -> {
                requireAdmin();
                String resourceName = requireText(args, "resourceName");
                Map<String, Object> updates = JsonSupport.MAPPER.convertValue(args, new TypeReference<>() {});
                updates.remove("action");
                updates.remove("resourceName");
                ExposedDatasourceResource updated = exposedResourceService.patch(resourceName, updates);
                datasheetManager.persistActive();
                return exposedResourceService.toSummary(config.cellId(), updated, false);
            }
            case "unexpose" -> {
                requireAdmin();
                String resourceName = requireText(args, "resourceName");
                boolean removed = exposedResourceService.unexpose(resourceName);
                if (!removed) {
                    throw new IllegalArgumentException("Exposed resource not found: " + resourceName);
                }
                datasheetManager.persistActive();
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
        requireAdmin();
        String resourceUri = requireText(args, "resourceUri");
        String id = optText(args, "id");
        String peerBaseUrl = optText(args, "peerBaseUrl");
        boolean readOnly = args.path("readOnly").asBoolean(false);
        String description = optText(args, "description");

        ExternalDsConfig cfg = externalDsDataService.link(id, resourceUri, peerBaseUrl, readOnly, description);
        datasheetManager.persistActive();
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
        requireAdmin();
        String action = requireText(args, "action").toLowerCase();
        switch (action) {
            case "register" -> {
                Map<String, Object> map = JsonSupport.MAPPER.convertValue(args, new TypeReference<>() {});
                map.remove("action");
                EndpointDefinition def = JsonSupport.MAPPER.convertValue(map, EndpointDefinition.class);
                EndpointDefinition saved = endpointRegistry.register(def);
                datasheetManager.persistActive();
                return Map.of("status", "registered", "endpoint", saved);
            }
            case "update" -> {
                String endpointId = requireText(args, "endpointId");
                Map<String, Object> updates = JsonSupport.MAPPER.convertValue(args, new TypeReference<>() {});
                updates.remove("action");
                updates.remove("endpointId");
                EndpointDefinition updated = endpointRegistry.patch(endpointId, updates);
                datasheetManager.persistActive();
                return Map.of("status", "updated", "endpoint", updated);
            }
            case "delete" -> {
                String endpointId = requireText(args, "endpointId");
                if (!endpointRegistry.remove(endpointId)) {
                    throw new IllegalArgumentException("Endpoint not found: " + endpointId);
                }
                datasheetManager.persistActive();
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
                requireAdmin();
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
                datasheetManager.persistActive();
                return Map.of("status", "registered", "hook", saved);
            }
            case "delete" -> {
                requireAdmin();
                String hookId = requireText(args, "hookId");
                if (!hookRegistry.remove(hookId)) {
                    throw new IllegalArgumentException("Hook not found: " + hookId);
                }
                datasheetManager.persistActive();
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
                requireTablePermission("git:" + repo, "commits", "read");
                QueryResult files = gitManager.listFiles(repo, optText(args, "ref"));
                return Map.of("repo", repo, "files", files.getRows());
            }
            case "read" -> {
                requireTablePermission("git:" + repo, "commits", "read");
                String path = requireText(args, "path");
                String content = gitManager.readFile(repo, path)
                        .orElseThrow(() -> new IllegalArgumentException("File not found in repo '" + repo + "': " + path));
                return Map.of("repo", repo, "path", path, "content", content);
            }
            case "commit" -> {
                requireAdmin();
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
                    datasheetManager.persistActive();
                }
                return out;
            }
            default -> throw new IllegalArgumentException("Unknown git_file action: " + action);
        }
    }

    private Map<String, Object> handleBuildGitArtifact(JsonNode args) throws Exception {
        requireAdmin();
        if (artifactService == null) {
            throw new IllegalStateException("GitArtifactService is not configured on this Cell");
        }
        String rawRepo = optText(args, "repo");
        String repo = rawRepo == null ? "cell-logic" : rawRepo;
        String commitHash = optText(args, "commitHash");
        String runtime = optText(args, "runtime");
        boolean load = !args.has("load") || args.path("load").asBoolean(true);

        GitArtifactService.BuiltArtifact artifact = artifactService.buildArtifact(repo, commitHash, runtime);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "BUILT");
        out.put("artifact", artifact);
        if (load && logicExecutor instanceof CompositeLogicExecutor composite) {
            out.put("loaded", composite.loadBuiltArtifact(artifact, runtime));
        }
        return out;
    }

    private Map<String, Object> handleManageWorkers(JsonNode args) {
        if (workerPool == null) {
            throw new IllegalStateException("WorkerPoolRegistry is not configured on this Cell");
        }
        String action = requireText(args, "action").toLowerCase();
        return switch (action) {
            case "list" -> Map.of("workers", workerPool.listAll());
            case "register" -> {
                requireAdmin();
                String runtime = optText(args, "runtime");
                String baseUrl = requireText(args, "baseUrl");
                String id = optText(args, "id");
                yield Map.of("status", "registered", "worker", workerPool.register(id, runtime, baseUrl));
            }
            case "remove" -> {
                requireAdmin();
                String id = optText(args, "id");
                String baseUrl = optText(args, "baseUrl");
                String target = id != null ? id : baseUrl;
                if (target == null) {
                    throw new IllegalArgumentException("Provide 'id' or 'baseUrl' to remove worker");
                }
                boolean removed = workerPool.remove(target);
                yield Map.of("status", removed ? "removed" : "not_found", "target", target);
            }
            default -> throw new IllegalArgumentException("Unknown manage_workers action: " + action);
        };
    }

    private Map<String, Object> handleManageTransactions(JsonNode args) {
        if (txCoordinator == null) {
            throw new IllegalStateException("TransactionCoordinator is not configured on this Cell");
        }
        String action = requireText(args, "action").toLowerCase();
        return switch (action) {
            case "begin" -> Map.of("status", "ACTIVE", "transaction", txCoordinator.begin());
            case "list" -> Map.of("transactions", txCoordinator.listAll());
            case "get" -> Map.of("transaction", txCoordinator.get(requireText(args, "txId")));
            case "enlist" -> {
                DistributedTransaction tx = txCoordinator.enlist(
                        requireText(args, "txId"), requireText(args, "participantUri"));
                yield Map.of("status", "ENLISTED", "transaction", tx);
            }
            case "prepare" -> {
                DistributedTransaction tx = txCoordinator.prepare(requireText(args, "txId"));
                yield Map.of("status", tx.getState().name(), "transaction", tx);
            }
            case "commit" -> {
                DistributedTransaction tx = txCoordinator.commit(requireText(args, "txId"));
                yield Map.of("status", tx.getState().name(), "transaction", tx);
            }
            case "rollback" -> {
                DistributedTransaction tx = txCoordinator.rollback(requireText(args, "txId"));
                yield Map.of("status", tx.getState().name(), "transaction", tx);
            }
            default -> throw new IllegalArgumentException("Unknown manage_transactions action: " + action);
        };
    }

    // ==================== Helpers ====================

    private void requireAdmin() {
        if (iamService != null) {
            iamService.requireAdmin();
        }
    }

    private void requireTablePermission(String dsId, String tableName, String action) {
        if (iamService != null) {
            iamService.requireTablePermission(dsId, tableName, action);
        }
    }

    private List<String> filterReadableTables(String dsId, List<String> tables) {
        if (iamService == null || !iamService.isAuthEnabled() || tables == null) {
            return tables;
        }
        var principal = iamService.currentPrincipalOrDefault();
        return tables.stream()
                .filter(t -> iamService.hasTablePermission(principal, dsId, t, "read"))
                .toList();
    }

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

    private DatasheetType parseDatasheetType(String raw, String customType) {
        if (raw == null || raw.isBlank()) {
            if (customType != null && !customType.isBlank() && typeService != null) {
                return typeService.resolveBaseType(customType);
            }
            return DatasheetType.STRING;
        }
        String norm = raw.trim().toUpperCase();
        for (DatasheetType t : DatasheetType.values()) {
            if (t.name().equals(norm)) {
                return t;
            }
        }
        if (typeService != null) {
            return typeService.resolveBaseType(norm);
        }
        return DatasheetType.STRING;
    }

    private Map<String, Object> handleManageDatasheetTypes(JsonNode args) {
        if (typeService == null) {
            throw new IllegalStateException("DatasheetTypeService is unavailable");
        }
        String action = requireText(args, "action").toLowerCase();
        return switch (action) {
            case "list" -> Map.of("types", typeService.listAllTypes());
            case "list_shared" -> Map.of("types", typeService.listSharedTypes());
            case "register" -> {
                requireAdmin();
                String name = requireText(args, "name");
                DatasheetType base = parseDatasheetType(optText(args, "baseType"), null);
                Integer maxLen = args.has("maxLength") && args.get("maxLength").isNumber()
                        ? args.get("maxLength").asInt() : null;
                boolean shareable = args.path("shareable").asBoolean(false);
                CustomDatasheetTypeConfig cfg = new CustomDatasheetTypeConfig(
                        name, base, optText(args, "description"), optText(args, "defaultSqlType"),
                        maxLen, optText(args, "defaultValue"), optText(args, "pattern"),
                        optText(args, "placeholder"), optText(args, "inputHint"), optText(args, "align"),
                        optText(args, "pluginName"), optText(args, "runtime"), optText(args, "gitRepo"),
                        optText(args, "gitCommitHash"), readObjectMap(args, "config"), shareable, null, null);
                CustomDatasheetTypeConfig saved = typeService.registerCustomType(cfg);
                datasheetManager.persistActive();
                yield Map.of("status", "registered", "type", saved.toDefinition(config.cellId()));
            }
            case "share", "unshare" -> {
                requireAdmin();
                String name = requireText(args, "name");
                CustomDatasheetTypeConfig updated = typeService.setShareable(name, "share".equals(action));
                datasheetManager.persistActive();
                yield Map.of("status", "updated", "type", updated.toDefinition(config.cellId()));
            }
            case "delete" -> {
                requireAdmin();
                String name = requireText(args, "name");
                boolean removed = typeService.unregisterCustomType(name);
                if (!removed) {
                    throw new IllegalArgumentException("Custom datasheet type not found: " + name);
                }
                datasheetManager.persistActive();
                yield Map.of("status", "deleted", "name", name.trim().toUpperCase());
            }
            case "discover_peer" -> {
                requireAdmin();
                String target = optText(args, "peerBaseUrl");
                if (target == null) target = optText(args, "typeUri");
                if (target == null) {
                    throw new IllegalArgumentException("Provide 'peerBaseUrl' or 'typeUri'");
                }
                yield Map.of("types", typeService.discoverPeerSharedTypes(target));
            }
            case "link" -> {
                requireAdmin();
                String uri = optText(args, "typeUri");
                if (uri == null) uri = requireText(args, "name");
                CustomDatasheetTypeConfig linked = typeService.linkRemoteType(
                        uri, optText(args, "peerBaseUrl"), optText(args, "localName"));
                datasheetManager.persistActive();
                yield Map.of("status", "linked", "type", linked.toDefinition(config.cellId()));
            }
            case "assign_column" -> {
                requireAdmin();
                String dsId = requireText(args, "datasourceId");
                String table = requireText(args, "tableName");
                String col = requireText(args, "columnName");
                String typeName = optText(args, "name");
                var binding = typeService.assignColumnType(dsId, table, col, typeName);
                datasheetManager.persistActive();
                yield Map.of("status", "updated", "binding", binding == null ? Map.of() : binding);
            }
            case "validate" -> {
                String name = requireText(args, "name");
                Object val = args.has("value") && !args.get("value").isNull() ? args.get("value").asText() : null;
                DatasheetTypeResponse resp = typeService.validateValue(
                        name, val, optText(args, "datasourceId"), optText(args, "tableName"), optText(args, "columnName"), Map.of());
                yield JsonSupport.MAPPER.convertValue(resp, new TypeReference<>() {});
            }
            default -> throw new IllegalArgumentException("Unknown manage_datasheet_types action: " + action);
        };
    }

    private Map<String, Object> handleManageForm(JsonNode args) throws Exception {
        if (formService == null) {
            throw new IllegalStateException("FormService is not initialized");
        }
        String action = requireText(args, "action").trim().toLowerCase();
        return switch (action) {
            case "list" -> Map.of("forms", formService.listForms());
            case "get" -> {
                String id = requireText(args, "id");
                yield Map.of("form", formService.getForm(id));
            }
            case "create" -> {
                requireAdmin();
                JsonNode defNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                FormDefinition incoming = JsonSupport.MAPPER.treeToValue(defNode, FormDefinition.class);
                boolean overwrite = args.path("overwrite").asBoolean(false);
                if (formService.findForm(incoming.id()).isPresent() && !overwrite) {
                    throw new IllegalArgumentException("Form already exists: " + incoming.id());
                }
                FormDefinition saved = formService.saveForm(incoming);
                datasheetManager.persistActive();
                yield Map.of("status", "created", "form", saved);
            }
            case "update" -> {
                requireAdmin();
                String id = requireText(args, "id");
                FormDefinition existing = formService.getForm(id);
                JsonNode defNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                var obj = defNode.isObject()
                        ? ((com.fasterxml.jackson.databind.node.ObjectNode) defNode.deepCopy())
                        : JsonSupport.MAPPER.createObjectNode();
                obj.put("id", existing.id());
                FormDefinition incoming = JsonSupport.MAPPER.treeToValue(obj, FormDefinition.class);
                FormDefinition saved = formService.saveForm(incoming);
                datasheetManager.persistActive();
                yield Map.of("status", "updated", "form", saved);
            }
            case "duplicate" -> {
                requireAdmin();
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                String title = optText(args, "title");
                FormDefinition duplicated = formService.duplicateForm(id, newId, title);
                datasheetManager.persistActive();
                yield Map.of("status", "created", "form", duplicated);
            }
            case "rename" -> {
                requireAdmin();
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                FormDefinition renamed = formService.renameForm(id, newId);
                datasheetManager.persistActive();
                yield Map.of("status", "renamed", "form", renamed);
            }
            case "delete" -> {
                requireAdmin();
                String id = requireText(args, "id");
                boolean force = args.path("force").asBoolean(false);
                boolean deleted = formService.deleteForm(id, force);
                if (!deleted) {
                    throw new IllegalArgumentException("Unknown form: " + id);
                }
                datasheetManager.persistActive();
                yield Map.of("status", "deleted", "id", FormDefinition.normalizeId(id));
            }
            case "generate_from_table" -> {
                String dsId = requireText(args, "datasourceId");
                String tableName = requireText(args, "tableName");
                iamService.requireTablePermission(dsId, tableName, "read");
                GridDataProvider provider = providerRegistry.resolve(dsId);
                String canonicalDs = provider.canonicalizeDatasourceId(dsId);
                TableMetadata schema = enrichSchema(provider.inspectTable(canonicalDs, tableName));
                List<FormWriteTarget> writeTargets = List.of();
                boolean includeTargets = !args.has("includeWriteTargets") || args.get("includeWriteTargets").asBoolean(true);
                if (includeTargets && formViewWriteService != null
                        && DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(canonicalDs)) {
                    Map<String, Object> suggested = formViewWriteService.suggestWriteTargetsForView(schema.tableName());
                    Object rawTargets = suggested.get("targets");
                    if (rawTargets instanceof List<?> list) {
                        writeTargets = list.stream()
                                .filter(FormWriteTarget.class::isInstance)
                                .map(FormWriteTarget.class::cast)
                                .toList();
                        schema = formViewWriteService.mergeWriteTargetMetadata(schema, writeTargets, false);
                    }
                }
                String id = optText(args, "id");
                String title = optText(args, "title");
                String layout = optText(args, "layout");
                boolean save = !args.has("save") || args.get("save").asBoolean(true);
                boolean overwrite = args.path("overwrite").asBoolean(false);
                FormDefinition generated = formService.generateFromTable(
                        id, title, canonicalDs, schema.tableName(), schema, layout, writeTargets);
                if (!save) {
                    yield Map.of("status", "generated", "form", generated);
                }
                requireAdmin();
                if (formService.findForm(generated.id()).isPresent() && !overwrite) {
                    throw new IllegalArgumentException("Form already exists: " + generated.id());
                }
                FormDefinition saved = formService.saveForm(generated);
                datasheetManager.persistActive();
                yield Map.of("status", "created", "form", saved);
            }
            case "related_tables" -> {
                if (subformQueryService == null) {
                    throw new IllegalStateException("SubformQueryService is not initialized");
                }
                String dsId = requireText(args, "datasourceId");
                String tableName = requireText(args, "tableName");
                yield subformQueryService.discoverRelationships(
                        dsId, tableName, optText(args, "childDatasourceId"), optText(args, "childTableName"));
            }
            case "query_subform" -> {
                if (subformQueryService == null) {
                    throw new IllegalStateException("SubformQueryService is not initialized");
                }
                SubformRef subform = (args.has("subform") && args.get("subform").isObject())
                        ? JsonSupport.MAPPER.treeToValue(args.get("subform"), SubformRef.class)
                        : null;
                Integer rowIndex = args.has("rowIndex") && args.get("rowIndex").isNumber()
                        ? args.get("rowIndex").asInt()
                        : null;
                Integer columnIndex = args.has("columnIndex") && args.get("columnIndex").isNumber()
                        ? args.get("columnIndex").asInt()
                        : null;
                int limit = args.has("limit") && args.get("limit").isNumber() ? args.get("limit").asInt(200) : 200;
                int offset = args.has("offset") && args.get("offset").isNumber() ? args.get("offset").asInt(0) : 0;
                Map<String, Object> parentValues = readObjectMap(args, "parentValues");
                if (parentValues.isEmpty()) {
                    parentValues = readObjectMap(args, "values");
                }
                String pFormId = optText(args, "parentFormId");
                if (pFormId == null) pFormId = optText(args, "id");
                String pDsId = optText(args, "parentDatasourceId");
                if (pDsId == null) pDsId = optText(args, "datasourceId");
                String pTable = optText(args, "parentTableName");
                if (pTable == null) pTable = optText(args, "tableName");
                yield subformQueryService.querySubformRows(new SubformQueryService.QuerySubformRequest(
                        pFormId,
                        pDsId,
                        pTable,
                        subform,
                        optText(args, "subformFormId"),
                        rowIndex,
                        columnIndex,
                        parentValues,
                        args.path("isNewRecord").asBoolean(false),
                        limit,
                        offset));
            }
            case "suggest_write_targets" -> {
                if (formViewWriteService == null) {
                    throw new IllegalStateException("FormViewWriteService is not initialized");
                }
                String viewId = optText(args, "tableName");
                if (viewId == null) {
                    viewId = requireText(args, "id");
                }
                iamService.requireTablePermission(DerivedDatasourceConfig.DATASOURCE_ID, viewId, "read");
                yield formViewWriteService.suggestWriteTargetsForView(viewId);
            }
            case "list_code_behind_plugins" -> {
                if (formCodeBehindService == null) {
                    throw new IllegalStateException("FormCodeBehindService is not initialized");
                }
                yield Map.of("plugins", formCodeBehindService.listAvailableFormPlugins());
            }
            case "invoke_event" -> {
                if (formCodeBehindService == null) {
                    throw new IllegalStateException("FormCodeBehindService is not initialized");
                }
                String id = requireText(args, "id");
                String rawEv = optText(args, "eventType");
                FormEventRequest.EventType evType = rawEv == null
                        ? FormEventRequest.EventType.CUSTOM
                        : FormEventRequest.EventType.valueOf(rawEv.trim().toUpperCase());
                FormEventRequest req = FormEventRequest.builder()
                        .eventType(evType)
                        .widgetId(optText(args, "widgetId"))
                        .fieldName(optText(args, "fieldName"))
                        .handlerName(optText(args, "handlerName"))
                        .values(readObjectMap(args, "values"))
                        .originalValues(readObjectMap(args, "originalValues"))
                        .viewParams(readObjectMap(args, "viewParams"))
                        .newRecord(args.path("isNewRecord").asBoolean(false))
                        .primaryKey(optText(args, "primaryKey"))
                        .build();
                FormEventResponse resp = formCodeBehindService.dispatchEvent(id, req);
                yield Map.of("response", resp);
            }
            case "scaffold_code_behind" -> {
                if (formCodeBehindService == null) {
                    throw new IllegalStateException("FormCodeBehindService is not initialized");
                }
                String id = requireText(args, "id");
                FormDefinition form = formService.getForm(id);
                yield formCodeBehindService.scaffoldCodeBehind(
                        form,
                        optText(args, "language"),
                        optText(args, "pluginName"),
                        optText(args, "gitRepo"),
                        optText(args, "filePath"),
                        args.path("commitToGit").asBoolean(false),
                        args.path("buildArtifact").asBoolean(false));
            }
            case "save_record" -> {
                if (formViewWriteService == null) {
                    throw new IllegalStateException("FormViewWriteService is not initialized");
                }
                String id = requireText(args, "id");
                yield formViewWriteService.saveRecord(
                        id,
                        args.path("isNewRecord").asBoolean(false),
                        readObjectMap(args, "values"),
                        readObjectMap(args, "originalValues"),
                        optText(args, "primaryKey"),
                        readObjectMap(args, "viewParams"),
                        Map.of(),
                        optText(args, "txId"));
            }
            case "delete_record" -> {
                if (formViewWriteService == null) {
                    throw new IllegalStateException("FormViewWriteService is not initialized");
                }
                String id = requireText(args, "id");
                yield formViewWriteService.deleteRecord(
                        id,
                        readObjectMap(args, "values"),
                        readObjectMap(args, "originalValues"),
                        optText(args, "primaryKey"),
                        readObjectMap(args, "viewParams"),
                        Map.of(),
                        optText(args, "txId"));
            }
            default -> throw new IllegalArgumentException("Unknown manage_form action: " + action);
        };
    }

    private static boolean shouldPersistCatalogMutation(String dsId) {
        if (dsId == null) {
            return false;
        }
        String trimmed = dsId.trim();
        String lower = trimmed.toLowerCase();
        return EndpointRegistry.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || FormSchemas.FORMS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(FormSchemas.FORM_PREFIX)
                || ApplicationSchemas.APPLICATIONS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(ApplicationSchemas.APP_PREFIX)
                || ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(ReportSchemas.REPORT_PREFIX);
    }

    private Map<String, Object> handleManageApplication(JsonNode args) throws Exception {
        if (applicationService == null) {
            throw new IllegalStateException("ApplicationService is not initialized");
        }
        String action = requireText(args, "action").trim().toLowerCase();
        return switch (action) {
            case "list" -> Map.of("applications", applicationService.listApplications());
            case "get" -> {
                String id = requireText(args, "id");
                ApplicationDefinition app = applicationService.getApplication(id);
                ApplicationService.ResolvedApplicationForms resolved = applicationService.resolveApplicationForms(app);
                yield Map.of("application", app, "resolvedForms", resolved);
            }
            case "create" -> {
                requireAdmin();
                JsonNode defNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                ApplicationDefinition incoming = JsonSupport.MAPPER.treeToValue(defNode, ApplicationDefinition.class);
                boolean overwrite = args.path("overwrite").asBoolean(false);
                if (applicationService.findApplication(incoming.id()).isPresent() && !overwrite) {
                    throw new IllegalArgumentException("Application already exists: " + incoming.id());
                }
                ApplicationDefinition saved = applicationService.saveApplication(incoming);
                datasheetManager.persistActive();
                yield Map.of("status", "created", "application", saved);
            }
            case "update" -> {
                requireAdmin();
                String id = requireText(args, "id");
                ApplicationDefinition existing = applicationService.getApplication(id);
                JsonNode patchNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                var merged = (com.fasterxml.jackson.databind.node.ObjectNode) JsonSupport.MAPPER.valueToTree(existing);
                if (patchNode.isObject()) {
                    for (Map.Entry<String, JsonNode> entry : patchNode.properties()) {
                        String key = entry.getKey();
                        if (!"action".equals(key) && !"newId".equals(key)
                                && !"definition".equals(key) && !"overwrite".equals(key)) {
                            merged.set(key, entry.getValue());
                        }
                    }
                }
                merged.put("id", existing.id());
                ApplicationDefinition incoming = JsonSupport.MAPPER.treeToValue(merged, ApplicationDefinition.class);
                ApplicationDefinition saved = applicationService.saveApplication(incoming);
                String newId = optText(args, "newId");
                if (newId != null && !ApplicationDefinition.normalizeId(newId).equals(saved.id())) {
                    saved = applicationService.renameApplication(saved.id(), newId);
                }
                datasheetManager.persistActive();
                yield Map.of("status", "updated", "application", saved);
            }
            case "rename" -> {
                requireAdmin();
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                ApplicationDefinition renamed = applicationService.renameApplication(id, newId);
                datasheetManager.persistActive();
                yield Map.of("status", "renamed", "application", renamed);
            }
            case "duplicate" -> {
                requireAdmin();
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                ApplicationDefinition duplicated = applicationService.duplicateApplication(id, newId, optText(args, "name"));
                datasheetManager.persistActive();
                yield Map.of("status", "created", "application", duplicated);
            }
            case "delete" -> {
                requireAdmin();
                String id = requireText(args, "id");
                boolean deleted = applicationService.deleteApplication(id);
                if (!deleted) {
                    throw new IllegalArgumentException("Unknown application: " + id);
                }
                datasheetManager.persistActive();
                yield Map.of("status", "deleted", "id", ApplicationDefinition.normalizeId(id));
            }
            case "set_icon" -> {
                requireAdmin();
                String id = requireText(args, "id");
                String rawIcon = optText(args, "icon");
                String dataBase64 = optText(args, "dataBase64");
                String filePath = optText(args, "filePath");
                String mimeType = optText(args, "mimeType");
                String iconDataUri;
                if (rawIcon != null) {
                    iconDataUri = ApplicationIconSupport.normalizeAndValidateIconDataUri(rawIcon);
                } else if (dataBase64 != null) {
                    byte[] bytes = Base64.getMimeDecoder().decode(dataBase64.trim());
                    iconDataUri = ApplicationIconSupport.fromRawBytes(bytes, mimeType).dataUri();
                } else if (filePath != null) {
                    Path p = Path.of(filePath.trim()).toAbsolutePath().normalize();
                    byte[] bytes = Files.readAllBytes(p);
                    iconDataUri = ApplicationIconSupport.fromRawBytes(bytes, mimeType).dataUri();
                } else {
                    throw new IllegalArgumentException("Provide 'icon', 'dataBase64', or 'filePath'");
                }
                ApplicationDefinition updated = applicationService.setApplicationIcon(id, iconDataUri);
                datasheetManager.persistActive();
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "icon_updated");
                out.put("application", updated);
                out.put("icon", updated.icon());
                yield out;
            }
            case "generate_icon" -> {
                requireAdmin();
                String id = requireText(args, "id");
                boolean apply = !args.has("apply") || args.path("apply").asBoolean(true);
                ApplicationIconSupport.IconSpec spec = new ApplicationIconSupport.IconSpec(
                        optText(args, "style"),
                        optText(args, "shape"),
                        optText(args, "symbol"),
                        optText(args, "initials"),
                        optText(args, "primaryColor"),
                        optText(args, "secondaryColor"),
                        optText(args, "seed"));
                ApplicationIconSupport.GeneratedIcon gen = applicationService.generateApplicationIcon(id, spec, apply);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", apply ? "icon_generated" : "preview");
                out.put("icon", gen.dataUri());
                out.put("mimeType", gen.mimeType());
                out.put("sizeBytes", gen.bytes().length);
                out.put("spec", gen.resolvedSpec());
                if (apply) {
                    datasheetManager.persistActive();
                    out.put("application", applicationService.getApplication(id));
                }
                yield out;
            }
            case "clear_icon" -> {
                requireAdmin();
                String id = requireText(args, "id");
                ApplicationDefinition cleared = applicationService.clearApplicationIcon(id);
                datasheetManager.persistActive();
                yield Map.of("status", "icon_cleared", "application", cleared);
            }
            case "release" -> {
                requireAdmin();
                String id = requireText(args, "id");
                ApplicationService.ReleaseResult rel = applicationService.releaseApplication(
                        id,
                        optText(args, "bump"),
                        optText(args, "version"),
                        optText(args, "notes"),
                        optText(args, "channel"),
                        optText(args, "target"),
                        args.path("forceBump").asBoolean(false));
                datasheetManager.persistActive();
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "released");
                out.put("previousVersion", rel.previousVersion());
                out.put("version", rel.version());
                out.put("versionBumped", rel.versionBumped());
                out.put("release", rel.release());
                out.put("application", rel.application());
                yield out;
            }
            case "list_releases" -> {
                String id = requireText(args, "id");
                ApplicationDefinition app = applicationService.getApplication(id);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("applicationId", app.id());
                out.put("version", app.version());
                out.put("versionBumpMode", app.effectiveVersionBumpMode());
                if (app.lastReleasedVersion() != null) {
                    out.put("lastReleasedVersion", app.lastReleasedVersion());
                }
                out.put("nextVersions", ApplicationVersionSupport.previewNextVersions(
                        app.version(), app.lastReleasedVersion(), app.effectiveVersionBumpMode()));
                out.put("releases", app.releases());
                yield out;
            }
            case "export_bundle", "export_standalone" -> {
                if (applicationPackageService == null) {
                    throw new IllegalStateException("ApplicationPackageService is not initialized");
                }
                String id = requireText(args, "id");
                boolean redactSecrets = !args.has("redactSecrets") || args.path("redactSecrets").asBoolean(true);
                String bump = optText(args, "bump");
                String notes = optText(args, "notes");
                boolean forceBump = args.path("forceBump").asBoolean(false);
                if (applicationService.willArtifactExportMutateVersion(id, bump)) {
                    requireAdmin();
                }
                boolean standalone = "export_standalone".equals(action);
                String fileName;
                byte[] zipBytes;
                ApplicationBundleManifest manifest;
                ApplicationService.ReleaseResult rel;
                if (standalone) {
                    ApplicationPackageService.StandalonePackage pkg = applicationPackageService.exportStandaloneZip(
                            id, redactSecrets, bump, notes, forceBump);
                    fileName = pkg.fileName();
                    zipBytes = pkg.zipBytes();
                    manifest = pkg.manifest();
                    rel = pkg.release();
                } else {
                    ApplicationPackageService.BundlePackage pkg = applicationPackageService.exportBundleZip(
                            id, redactSecrets, bump, notes, forceBump);
                    fileName = pkg.fileName();
                    zipBytes = pkg.zipBytes();
                    manifest = pkg.manifest();
                    rel = pkg.release();
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", standalone ? "exported_standalone" : "exported_bundle");
                out.put("fileName", fileName);
                out.put("sizeBytes", zipBytes.length);
                out.put("version", manifest.application().version());
                out.put("versionBumped", rel != null && rel.versionBumped());
                if (rel != null) {
                    out.put("release", rel.release());
                }
                out.put("manifest", manifest);
                String outputPath = optText(args, "outputPath");
                if (outputPath != null) {
                    Path outFile = Path.of(outputPath).toAbsolutePath().normalize();
                    if (outFile.getParent() != null) {
                        Files.createDirectories(outFile.getParent());
                    }
                    Files.write(outFile, zipBytes);
                    out.put("writtenTo", outFile.toString());
                }
                if (args.path("includeBase64").asBoolean(false)) {
                    out.put("bundleBase64", Base64.getEncoder().encodeToString(zipBytes));
                }
                yield out;
            }
            case "deploy" -> {
                if (applicationPackageService == null) {
                    throw new IllegalStateException("ApplicationPackageService is not initialized");
                }
                requireAdmin();
                ApplicationPackageService.DeployOptions options = new ApplicationPackageService.DeployOptions(
                        optText(args, "mode"),
                        optText(args, "appId"),
                        optText(args, "targetDatasheetId"),
                        args.path("overwrite").asBoolean(false),
                        args.path("activate").asBoolean(false));
                String bundleBase64 = optText(args, "bundleBase64");
                String bundlePath = optText(args, "bundlePath");
                if (bundleBase64 != null) {
                    byte[] zipBytes = Base64.getDecoder().decode(bundleBase64.trim());
                    yield applicationPackageService.deployBundle(zipBytes, options);
                }
                if (bundlePath != null) {
                    yield applicationPackageService.deployBundleFile(Path.of(bundlePath.trim()), options);
                }
                if (args.has("application") && args.get("application").isObject()) {
                    ApplicationDefinition app = JsonSupport.MAPPER.treeToValue(args.get("application"), ApplicationDefinition.class);
                    List<FormDefinition> forms = (args.has("forms") && args.get("forms").isArray())
                            ? JsonSupport.MAPPER.convertValue(args.get("forms"), new TypeReference<>() {})
                            : List.of();
                    List<ReportDefinition> reports = (args.has("reports") && args.get("reports").isArray())
                            ? JsonSupport.MAPPER.convertValue(args.get("reports"), new TypeReference<>() {})
                            : List.of();
                    yield applicationPackageService.deployInline(app, forms, reports, options);
                }
                throw new IllegalArgumentException("Provide 'bundleBase64', 'bundlePath', or 'application'");
            }
            case "deploy_remote" -> {
                if (applicationPackageService == null) {
                    throw new IllegalStateException("ApplicationPackageService is not initialized");
                }
                requireAdmin();
                String id = requireText(args, "id");
                String targetCellUrl = optText(args, "targetCellUrl");
                if (targetCellUrl == null) {
                    String peerCellId = optText(args, "peerCellId");
                    if (peerCellId != null) {
                        targetCellUrl = cellRegistry.resolveBaseUrl(peerCellId)
                                .orElseThrow(() -> new IllegalArgumentException("Unknown peer Cell: " + peerCellId));
                    }
                }
                if (targetCellUrl == null) {
                    throw new IllegalArgumentException("Provide 'targetCellUrl' or 'peerCellId'");
                }
                boolean redactSecrets = !args.has("redactSecrets") || args.path("redactSecrets").asBoolean(true);
                String bump = optText(args, "bump");
                String notes = optText(args, "notes");
                boolean forceBump = args.path("forceBump").asBoolean(false);
                ApplicationPackageService.DeployOptions options = new ApplicationPackageService.DeployOptions(
                        optText(args, "mode"),
                        optText(args, "appId"),
                        optText(args, "targetDatasheetId"),
                        args.path("overwrite").asBoolean(false),
                        !args.has("activate") || args.path("activate").asBoolean(true));
                yield applicationPackageService.deployToRemoteCell(
                        id, targetCellUrl, optText(args, "bearerToken"), options, redactSecrets, bump, notes, forceBump);
            }
            default -> throw new IllegalArgumentException("Unknown manage_application action: " + action);
        };
    }

    private Map<String, Object> handleManageReport(JsonNode args) throws Exception {
        if (reportService == null) {
            throw new IllegalStateException("ReportService is not initialized");
        }
        String action = requireText(args, "action").trim().toLowerCase();
        return switch (action) {
            case "list" -> Map.of("reports", reportService.listReports());
            case "get" -> {
                String id = requireText(args, "id");
                ReportDefinition report = reportService.getReport(id);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("report", report);
                out.put("uri", CellUri.forReport(config.cellId(), report.id()).toString());
                out.put("reportDatasourceId", report.fullDatasourceId());
                yield out;
            }
            case "create" -> {
                requireAdmin();
                JsonNode defNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                ReportDefinition incoming = JsonSupport.MAPPER.treeToValue(defNode, ReportDefinition.class);
                boolean overwrite = args.path("overwrite").asBoolean(false);
                if (reportService.findReport(incoming.id()).isPresent() && !overwrite) {
                    throw new IllegalArgumentException("Report already exists: " + incoming.id());
                }
                ReportDefinition saved = reportService.saveReport(incoming);
                datasheetManager.persistActive();
                yield Map.of("status", "created", "report", saved);
            }
            case "update" -> {
                requireAdmin();
                String id = requireText(args, "id");
                ReportDefinition existing = reportService.getReport(id);
                JsonNode patchNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                var merged = (com.fasterxml.jackson.databind.node.ObjectNode) JsonSupport.MAPPER.valueToTree(existing);
                if (patchNode.isObject()) {
                    for (Map.Entry<String, JsonNode> entry : patchNode.properties()) {
                        String key = entry.getKey();
                        if (!"action".equals(key) && !"newId".equals(key)
                                && !"definition".equals(key) && !"overwrite".equals(key)) {
                            merged.set(key, entry.getValue());
                        }
                    }
                }
                merged.put("id", existing.id());
                ReportDefinition incoming = JsonSupport.MAPPER.treeToValue(merged, ReportDefinition.class);
                ReportDefinition saved = reportService.saveReport(incoming);
                String newId = optText(args, "newId");
                if (newId != null && !ReportDefinition.normalizeId(newId).equals(saved.id())) {
                    saved = reportService.renameReport(saved.id(), newId);
                }
                datasheetManager.persistActive();
                yield Map.of("status", "updated", "report", saved);
            }
            case "rename" -> {
                requireAdmin();
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                ReportDefinition renamed = reportService.renameReport(id, newId);
                datasheetManager.persistActive();
                yield Map.of("status", "renamed", "report", renamed);
            }
            case "duplicate" -> {
                requireAdmin();
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                ReportDefinition duplicated = reportService.duplicateReport(id, newId, optText(args, "title"));
                datasheetManager.persistActive();
                yield Map.of("status", "created", "report", duplicated);
            }
            case "delete" -> {
                requireAdmin();
                String id = requireText(args, "id");
                boolean deleted = reportService.deleteReport(id);
                if (!deleted) {
                    throw new IllegalArgumentException("Unknown report: " + id);
                }
                datasheetManager.persistActive();
                yield Map.of("status", "deleted", "id", ReportDefinition.normalizeId(id));
            }
            case "generate_from_table" -> {
                String dsId = requireText(args, "datasourceId");
                String tableName = requireText(args, "tableName");
                requireTablePermission(dsId, tableName, "read");
                boolean save = !args.has("save") || args.path("save").asBoolean(true);
                boolean includeCharts = !args.has("includeCharts") || args.path("includeCharts").asBoolean(true);
                boolean overwrite = args.path("overwrite").asBoolean(false);
                ReportDefinition generated = reportService.generateReportFromTable(
                        optText(args, "id"),
                        optText(args, "title"),
                        dsId,
                        tableName,
                        optText(args, "groupByField"),
                        includeCharts,
                        false);
                if (!save) {
                    yield Map.of("status", "generated", "report", generated);
                }
                requireAdmin();
                if (reportService.findReport(generated.id()).isPresent() && !overwrite) {
                    throw new IllegalArgumentException("Report already exists: " + generated.id());
                }
                ReportDefinition saved = reportService.saveReport(generated);
                datasheetManager.persistActive();
                yield Map.of("status", "created", "report", saved);
            }
            case "preview" -> {
                if (reportExportService == null) {
                    throw new IllegalStateException("ReportExportService is not initialized");
                }
                ReportDefinition report = resolveMcpReport(args);
                EvaluatedReport evaluated = reportExportService.preview(
                        report,
                        readStringMap(args, "viewParams"),
                        optText(args, "filter"),
                        args.path("darkThemeCharts").asBoolean(false));
                yield Map.of("reportId", report.id(), "evaluated", evaluated);
            }
            case "render" -> {
                if (reportExportService == null) {
                    throw new IllegalStateException("ReportExportService is not initialized");
                }
                ReportDefinition report = resolveMcpReport(args);
                String rawFmt = optText(args, "format");
                ReportOutputFormat format = rawFmt == null ? ReportOutputFormat.HTML : ReportOutputFormat.parse(rawFmt);
                boolean dark = args.path("darkThemeCharts").asBoolean(false);
                boolean interactive = !args.has("interactive") || args.path("interactive").asBoolean(true);
                boolean embedPlotly = args.path("embedPlotlyScript").asBoolean(false);
                ReportExportService.ExportOptions opts = new ReportExportService.ExportOptions(
                        interactive, embedPlotly, "/vendor/plotly.min.js", dark);
                ReportExportService.RenderedReport rendered = reportExportService.executeAndRender(
                        report,
                        format,
                        readStringMap(args, "viewParams"),
                        optText(args, "filter"),
                        opts);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("reportId", report.id());
                out.put("format", format.name());
                out.put("contentType", rendered.contentType());
                out.put("filename", rendered.filename());
                out.put("sizeBytes", rendered.bytes().length);
                out.put("rowCount", rendered.evaluated().totalRowCount());
                out.put("chartCount", rendered.evaluated().charts().size());

                String outputPath = optText(args, "outputPath");
                if (outputPath != null) {
                    Path outFile = Path.of(outputPath).toAbsolutePath().normalize();
                    if (outFile.getParent() != null) {
                        Files.createDirectories(outFile.getParent());
                    }
                    Files.write(outFile, rendered.bytes());
                    out.put("writtenTo", outFile.toString());
                }
                if (format == ReportOutputFormat.HTML) {
                    out.put("html", new String(rendered.bytes(), StandardCharsets.UTF_8));
                } else if (format == ReportOutputFormat.JSON) {
                    out.put("evaluated", rendered.evaluated());
                } else if (outputPath == null || args.path("includeBase64").asBoolean(false)) {
                    out.put("base64", Base64.getEncoder().encodeToString(rendered.bytes()));
                }
                yield out;
            }
            default -> throw new IllegalArgumentException("Unknown manage_report action: " + action);
        };
    }

    private ReportDefinition resolveMcpReport(JsonNode args) throws Exception {
        if (args.has("definition") && args.get("definition").isObject()) {
            return JsonSupport.MAPPER.treeToValue(args.get("definition"), ReportDefinition.class);
        }
        if (args.has("report") && args.get("report").isObject()) {
            return JsonSupport.MAPPER.treeToValue(args.get("report"), ReportDefinition.class);
        }
        String id = requireText(args, "id");
        return reportService.getReport(id);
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
        @Serial
        private static final long serialVersionUID = 1L;
        private final transient Map<String, Object> details;

        ToolExecutionException(String message, Map<String, Object> details) {
            super(message);
            this.details = details;
        }

        Map<String, Object> details() {
            return details;
        }
    }
}
