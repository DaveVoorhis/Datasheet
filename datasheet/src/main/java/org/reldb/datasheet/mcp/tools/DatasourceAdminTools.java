package org.reldb.datasheet.mcp.tools;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.file.FileDatasourceFormat;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.mcp.McpServerContext;
import org.reldb.datasheet.mcp.McpToolModule;
import org.reldb.datasheet.mcp.McpToolRegistry.ToolSpec;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.resource.ExternalDsCatalog;
import org.reldb.datasheet.resource.ExternalDsConfig;
import org.reldb.datasheet.rest.OpenApiImporter;
import org.reldb.datasheet.rest.RestActionMapping;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.rest.RestDatasourceConfig;
import org.reldb.datasheet.rest.RestResourceMapping;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static org.reldb.datasheet.mcp.JsonSchemaBuilder.enumProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.objectArrayProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.prop;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.schema;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.stringArrayProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.writeHints;
import static org.reldb.datasheet.mcp.McpArgs.optText;
import static org.reldb.datasheet.mcp.McpArgs.readStringList;
import static org.reldb.datasheet.mcp.McpArgs.readStringMap;
import static org.reldb.datasheet.mcp.McpArgs.requireText;

/**
 * MCP tools for creating, registering, importing, editing, renaming, and unregistering datasources.
 */
@RequiredArgsConstructor
public class DatasourceAdminTools implements McpToolModule {

    private static final Pattern SAFE_DS_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private final McpServerContext ctx;

    @Override
    public void register(Consumer<ToolSpec> registrar) {
        registrar.accept(new ToolSpec(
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

        registrar.accept(new ToolSpec(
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
                        "includedTables", stringArrayProp("Explicit list of tables to include when autoIncludeTables is false"),
                        "testOnly", prop("boolean", "If true, only tests connectivity without registering (default: false)")
                ), List.of("id", "jdbcUrl")),
                writeHints(false),
                this::handleRegisterSqlDatasource));

        registrar.accept(new ToolSpec(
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
                        "resources", objectArrayProp("List of resource mappings ({ name, listPath, itemPath, itemsPointer, itemPointer, primaryKeyField, updateMethod, readOnly, queryParams, columns, actions })"),
                        "operations", objectArrayProp("Optional list of custom imperative action mappings"),
                        "readOnly", prop("boolean", "Mount as read-only (default: false)")
                ), List.of("id", "baseUrl", "resources")),
                writeHints(false),
                this::handleRegisterRestDatasource));

        registrar.accept(new ToolSpec(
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

        registrar.accept(new ToolSpec(
                "register_file_datasource",
                "Register File Datasource",
                "Mount a .csv, .txt, .xls, or .xlsx file as a virtual Datasheet ('file:<id>') in either read-only or update-able mode.",
                schema(Map.ofEntries(
                        Map.entry("id", prop("string", "Short ID (mounted as 'file:<id>')")),
                        Map.entry("filePath", prop("string", "Path to .csv, .txt, .xls, or .xlsx file (absolute or relative to Datasheet directory)")),
                        Map.entry("format", enumProp("File format (default: AUTO from extension)", List.of("AUTO", "CSV", "TXT", "XLS", "XLSX"))),
                        Map.entry("readOnly", prop("boolean", "Mount as read-only (default: false)")),
                        Map.entry("hasHeader", prop("boolean", "Whether row 1 is a header row (default: true; ignored for .txt)")),
                        Map.entry("delimiter", prop("string", "CSV delimiter character (default: ',')")),
                        Map.entry("charset", prop("string", "File charset (default: 'UTF-8')")),
                        Map.entry("primaryKeyColumn", prop("string", "Optional primary key column name (none by default)")),
                        Map.entry("tableName", prop("string", "Optional table name override (defaults to filename stem for CSV/TXT or sheet name)")),
                        Map.entry("description", prop("string", "Optional description")),
                        Map.entry("createIfMissing", prop("boolean", "Create a new empty file if it does not exist yet (default: false)")),
                        Map.entry("columns", stringArrayProp("Optional column headers when createIfMissing=true")),
                        Map.entry("sheetName", prop("string", "Optional single Excel tab/sheet name to mount (or initial sheet name when createIfMissing=true)")),
                        Map.entry("startRow", prop("integer", "Optional 1-based starting row for Excel .xls/.xlsx sheets to skip leading headings (default: 1)")),
                        Map.entry("startColumn", prop("string", "Optional 1-based starting column number or Excel column letter (e.g. 2 or 'B') for Excel .xls/.xlsx sheets to skip left legends (default: 1)")),
                        Map.entry("sheetOffsets", prop("object", "Optional per-tab offset and header map for multi-tab Excel workbooks: {\"TabName\": {\"startRow\": 4, \"startColumn\": 2, \"hasHeader\": true}}")),
                        Map.entry("txtMode", enumProp("For .txt files: 'ROWS' (default grid) or 'TEXT' (plain text editor)", List.of("ROWS", "TEXT"))),
                        Map.entry("splitSheets", prop("boolean", "When true on an Excel workbook with multiple tabs, mount each tab as a distinct file:<id>-<sheet> datasource"))
                ), List.of("id", "filePath")),
                writeHints(false),
                this::handleRegisterFileDatasource));

        registrar.accept(new ToolSpec(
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
                        Map.entry("includePaths", stringArrayProp("Optional path prefix/pattern filters")),
                        Map.entry("includeTags", stringArrayProp("Optional OpenAPI tag filters")),
                        Map.entry("previewOnly", prop("boolean", "If true, preview discovered resources/operations without registering (default: false)"))
                ), List.of()),
                writeHints(false),
                this::handleImportOpenApiDatasource));

        registrar.accept(new ToolSpec(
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
                        Map.entry("autoIncludeTables", prop("boolean", "SQL: auto-include all existing tables")),
                        Map.entry("includedTables", stringArrayProp("SQL: explicit included table list when autoIncludeTables is false")),
                        Map.entry("baseUrl", prop("string", "REST: updated API base URL")),
                        Map.entry("authType", prop("string", "REST: authType (NONE, BEARER, API_KEY, BASIC)")),
                        Map.entry("authToken", prop("string", "REST: updated auth token")),
                        Map.entry("authHeader", prop("string", "REST: API key header name")),
                        Map.entry("defaultHeaders", prop("object", "REST: updated default headers map")),
                        Map.entry("resources", objectArrayProp("REST: updated resource mappings")),
                        Map.entry("operations", objectArrayProp("REST: updated custom action mappings")),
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

        registrar.accept(new ToolSpec(
                "rename_datasource",
                "Rename Datasource",
                "Rename any datasource (SQL, REST 'rest:<id>', linked 'ds:<id>', Programmatic 'prog:<id>', File 'file:<id>', View 'views/<name>', or Git 'git:<repo>'), update internal references, and record the rename in the Datasheet so external references to the old name can be advised.",
                schema(Map.of(
                        "oldId", prop("string", "Current datasource or View ID (e.g. 'inventory', 'rest:partner', 'ds:feed', 'prog:rates', 'file:sales', 'views/low-stock', 'git:ops-policies')"),
                        "newId", prop("string", "New datasource or View ID"),
                        "kind", enumProp("Optional datasource kind (auto-detected if omitted)",
                                List.of("SQL", "REST", "DS", "PROGRAMMATIC", "FILE", "VIEW", "GIT"))
                ), List.of("oldId", "newId")),
                writeHints(false),
                this::handleRenameDatasource));

        registrar.accept(new ToolSpec(
                "unregister_datasource",
                "Unregister Datasource",
                "Detach/unregister a SQL datasource, external REST datasource ('rest:<id>'), linked ds:// datasource ('ds:<id>'), programmatic datasource ('prog:<id>'), or file datasource ('file:<id>') from the active Datasheet. (Use delete_derived_datasource to remove individual Views.)",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID to unregister (e.g. 'crm', 'rest:partner', 'ds:remote-inv', 'prog:fx-rates', 'file:sales')")
                ), List.of("datasourceId")),
                writeHints(true),
                this::handleUnregisterDatasource));
    }

    private Map<String, Object> handleCreateSqliteDatasource(JsonNode args) throws Exception {
        ctx.requireAdmin();
        String id = requireText(args, "id");
        if (!SAFE_DS_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid datasource id: " + id);
        }
        String fileName = optText(args, "fileName");
        boolean readOnly = args.path("readOnly").asBoolean(false);

        Path dataDir = ctx.getDatasheetManager().getActiveDataDir().toAbsolutePath().normalize();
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
        ctx.getCatalog().register(cfg);
        ctx.getDatasheetManager().persistActive();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "created");
        out.put("id", id);
        out.put("datasheetId", ctx.getDatasheetManager().getActiveId());
        out.put("dataDir", dataDir.toString());
        out.put("filePath", dbPath.toString());
        out.put("readOnly", readOnly);
        out.put("tables", ctx.getIntrospector().listTables(id));
        return out;
    }

    private Map<String, Object> handleRegisterSqlDatasource(JsonNode args) throws Exception {
        ctx.requireAdmin();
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
            return ctx.getCatalog().testConnection(cfg);
        }
        ctx.getCatalog().register(cfg);
        ctx.getDatasheetManager().persistActive();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "registered");
        out.put("id", cfg.id());
        out.put("readOnly", cfg.readOnly());
        out.put("tables", ctx.getIntrospector().listTables(cfg.id()));
        return out;
    }

    private Map<String, Object> handleRegisterRestDatasource(JsonNode args) {
        ctx.requireAdmin();
        RestDatasourceConfig cfg = JsonSupport.MAPPER.convertValue(args, RestDatasourceConfig.class);
        ctx.getRestCatalog().register(cfg);
        ctx.getDatasheetManager().persistActive();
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
        ctx.requireAdmin();
        if (ctx.getProgrammaticCatalog() == null || ctx.getProgrammaticDataService() == null) {
            throw new IllegalStateException("Programmatic datasources are unavailable");
        }
        ProgrammaticDatasourceConfig cfg = JsonSupport.MAPPER.convertValue(args, ProgrammaticDatasourceConfig.class);
        ctx.getProgrammaticCatalog().register(cfg);
        ctx.getProgrammaticDataService().invalidateCache(cfg.id());
        ctx.getDatasheetManager().persistActive();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "registered");
        out.put("id", cfg.id());
        out.put("datasourceId", cfg.fullDatasourceId());
        out.put("pluginName", cfg.pluginName());
        out.put("runtime", cfg.runtime());
        try {
            out.put("tables", ctx.getProgrammaticDataService().listTables(cfg.id()));
            out.put("readOnly", ctx.getProgrammaticDataService().isReadOnly(cfg.id()));
            out.put("supportsQuery", ctx.getProgrammaticDataService().supportsQuery(cfg.id()));
        } catch (Exception e) {
            out.put("tables", List.of());
            out.put("probeError", e.getMessage());
            out.put("readOnly", cfg.readOnly());
        }
        return out;
    }

    private Map<String, Object> handleRegisterFileDatasource(JsonNode args) throws Exception {
        ctx.requireAdmin();
        var fileCatalog = ctx.getFileCatalog();
        var fileDataService = ctx.getFileDataService();
        if (fileCatalog == null || fileDataService == null) {
            throw new IllegalStateException("File datasources are unavailable");
        }
        String id = requireText(args, "id");
        String filePath = requireText(args, "filePath");
        String rawFmt = optText(args, "format");
        FileDatasourceFormat format = rawFmt == null
                ? FileDatasourceFormat.AUTO
                : FileDatasourceFormat.valueOf(rawFmt.trim().toUpperCase(Locale.ROOT));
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
                    ctx.getDatasheetManager().clearRenameRecord("FILE", tabCfg.id());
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
                ctx.getDatasheetManager().persistActive();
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
        ctx.getDatasheetManager().clearRenameRecord("FILE", cfg.id());
        ctx.getDatasheetManager().persistActive();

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
        String specUrl = optText(args, "specUrl");
        if (!previewOnly || specUrl != null) {
            ctx.requireAdmin();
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
        ctx.getRestCatalog().register(cfg);
        ctx.getDatasheetManager().persistActive();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "imported");
        out.put("id", cfg.id());
        out.put("datasourceId", "rest:" + cfg.id());
        out.put("baseUrl", cfg.baseUrl());
        out.put("resources", cfg.resources().stream().map(RestResourceMapping::name).toList());
        out.put("operations", cfg.operations().stream().map(RestActionMapping::name).toList());
        return out;
    }

    private Map<String, Object> handleEditDatasource(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        ctx.requireDatasourcePermission(dsId, IamAction.ALTER);
        String lower = dsId.toLowerCase(Locale.ROOT);
        if (lower.startsWith("rest:")) {
            RestDatasourceConfig existing = ctx.getRestCatalog().get(dsId);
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
            ctx.getRestCatalog().register(updated);
            String newId = optText(args, "newId");
            if (newId != null && !RestDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                return ctx.getDatasheetManager().renameDatasource("REST", updated.id(), newId);
            }
            ctx.getDatasheetManager().persistActive();
            return Map.of("status", "updated", "datasourceId", "rest:" + updated.id(), "readOnly", updated.readOnly());
        }

        if (lower.startsWith("ds:")) {
            Boolean readOnly = args.has("readOnly") && !args.get("readOnly").isNull()
                    ? args.get("readOnly").asBoolean()
                    : null;
            Map<String, String> defaultQueryParams = args.has("defaultQueryParams") && args.get("defaultQueryParams").isObject()
                    ? readStringMap(args, "defaultQueryParams")
                    : null;
            ExternalDsConfig updated = ctx.getExternalDsDataService().updateConfig(
                    dsId,
                    optText(args, "peerBaseUrl"),
                    readOnly,
                    args.has("description") ? (args.get("description").isNull() ? "" : args.get("description").asText()) : null,
                    defaultQueryParams);
            if (args.path("refresh").asBoolean(false)) {
                updated = ctx.getExternalDsDataService().refresh(dsId);
            }
            String newId = optText(args, "newId");
            if (newId != null && !ExternalDsCatalog.normalizeId(newId).equals(updated.id())) {
                return ctx.getDatasheetManager().renameDatasource("DS", updated.id(), newId);
            }
            ctx.getDatasheetManager().persistActive();
            return Map.of("status", "updated", "datasourceId", updated.fullDatasourceId(), "readOnly", updated.effectiveReadOnly());
        }

        if (lower.startsWith("prog:") && ctx.getProgrammaticCatalog() != null) {
            ProgrammaticDatasourceConfig existing = ctx.getProgrammaticCatalog().get(dsId);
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
            ctx.getProgrammaticCatalog().register(updated);
            if (ctx.getProgrammaticDataService() != null) {
                ctx.getProgrammaticDataService().invalidateCache(updated.id());
            }
            String newId = optText(args, "newId");
            if (newId != null && !ProgrammaticDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                return ctx.getDatasheetManager().renameDatasource("PROGRAMMATIC", updated.id(), newId);
            }
            ctx.getDatasheetManager().persistActive();
            boolean effectiveRo = ctx.getProgrammaticDataService() != null
                    ? ctx.getProgrammaticDataService().isReadOnly(updated.id())
                    : updated.readOnly();
            return Map.of("status", "updated", "datasourceId", updated.fullDatasourceId(), "readOnly", effectiveRo);
        }

        if (lower.startsWith("file:") && ctx.getFileCatalog() != null) {
            FileDatasourceConfig existing = ctx.getFileCatalog().get(dsId);
            String filePath = optText(args, "filePath") != null ? optText(args, "filePath") : existing.filePath();
            FileDatasourceFormat format = optText(args, "format") != null
                    ? FileDatasourceFormat.valueOf(optText(args, "format").trim().toUpperCase(Locale.ROOT))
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
            ctx.getFileCatalog().register(updated);
            String newId = optText(args, "newId");
            if (newId != null && !org.reldb.datasheet.file.FileDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                return ctx.getDatasheetManager().renameDatasource("FILE", updated.id(), newId);
            }
            ctx.getDatasheetManager().persistActive();
            boolean effectiveRo = ctx.getFileDataService() != null
                    ? ctx.getFileDataService().isReadOnly(updated.id())
                    : updated.readOnly();
            return Map.of("status", "updated", "datasourceId", updated.fullDatasourceId(), "readOnly", effectiveRo);
        }

        // Preserve ALL existing SQL DatasourceConfig fields (including XA and table inclusion settings).
        DatasourceConfig existing = ctx.getCatalog().getConfig(dsId);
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
        Boolean autoIncludeTables = args.has("autoIncludeTables") && !args.get("autoIncludeTables").isNull()
                ? args.get("autoIncludeTables").asBoolean()
                : existing.autoIncludeTables();
        List<String> includedTables = args.has("includedTables")
                ? readStringList(args, "includedTables")
                : existing.includedTables();

        DatasourceConfig updated = new DatasourceConfig(
                existing.id(), jdbcUrl, username, password, driver, readOnly, maxPoolSize,
                existing.xaDataSourceClassName(), existing.xaProperties(), autoIncludeTables, includedTables);
        ctx.getCatalog().register(updated);
        String newId = optText(args, "newId");
        if (newId != null && !newId.equals(updated.id())) {
            return ctx.getDatasheetManager().renameDatasource("SQL", updated.id(), newId);
        }
        ctx.getDatasheetManager().persistActive();
        return Map.of("status", "updated", "datasourceId", updated.id(), "readOnly", updated.readOnly());
    }

    private Map<String, Object> handleRenameDatasource(JsonNode args) throws Exception {
        String oldId = requireText(args, "oldId");
        String newId = requireText(args, "newId");
        String kind = optText(args, "kind");
        String lowerOld = oldId.toLowerCase(Locale.ROOT);
        if ("VIEW".equalsIgnoreCase(kind) || lowerOld.startsWith("views/")) {
            String bare = lowerOld.startsWith("views/") ? oldId.substring("views/".length()) : oldId;
            ctx.requireResourcePermission(IamResourceType.VIEW, bare, IamAction.ALTER);
        } else if ("GIT".equalsIgnoreCase(kind) || lowerOld.startsWith("git:")) {
            ctx.requireAdmin();
        } else {
            ctx.requireDatasourcePermission(oldId, IamAction.ALTER);
        }
        Map<String, Object> res = ctx.getDatasheetManager().renameDatasource(kind, oldId, newId);
        if (ctx.getIamService() != null && res != null) {
            String resolvedKind = String.valueOf(res.getOrDefault("kind", kind == null ? "" : kind)).toUpperCase(Locale.ROOT);
            String ds = ctx.getDatasheetManager().getActiveId();
            if ("VIEW".equals(resolvedKind)) {
                ctx.getIamService().renameResourcePermissions(
                        ds, IamResourceType.VIEW, String.valueOf(res.getOrDefault("oldId", oldId)),
                        String.valueOf(res.getOrDefault("bareNewId", newId)));
            } else if (!"GIT".equals(resolvedKind)) {
                ctx.getIamService().renameResourcePermissions(
                        ds, IamResourceType.DATASOURCE, String.valueOf(res.getOrDefault("oldId", oldId)),
                        String.valueOf(res.getOrDefault("newId", newId)));
            }
        }
        return res;
    }

    private Map<String, Object> handleUnregisterDatasource(JsonNode args) {
        String dsId = requireText(args, "datasourceId");
        ctx.requireDatasourcePermission(dsId, IamAction.DELETE);
        String lower = dsId.toLowerCase(Locale.ROOT);
        boolean removed;
        if (lower.startsWith("ds:")) {
            removed = ctx.getExternalDsCatalog().unregister(dsId);
        } else if (lower.startsWith("rest:")) {
            removed = ctx.getRestCatalog().unregister(dsId);
        } else if (lower.startsWith("prog:") && ctx.getProgrammaticCatalog() != null) {
            removed = ctx.getProgrammaticCatalog().unregister(dsId);
            if (removed && ctx.getProgrammaticDataService() != null) {
                ctx.getProgrammaticDataService().invalidateCache(dsId);
            }
        } else if (lower.startsWith("file:") && ctx.getFileCatalog() != null) {
            removed = ctx.getFileCatalog().unregister(dsId);
        } else {
            removed = ctx.getCatalog().unregister(dsId);
        }
        if (!removed) {
            throw new IllegalArgumentException("Datasource not found: " + dsId);
        }
        if (ctx.getIamService() != null) {
            ctx.getIamService().cleanupDeletedResourcePermissions(
                    ctx.getDatasheetManager().getActiveId(), IamResourceType.DATASOURCE, dsId);
        }
        ctx.getDatasheetManager().persistActive();
        return Map.of("status", "unregistered", "datasourceId", dsId);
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
}
