package org.reldb.datasheet.mcp.tools;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.catalog.AddColumnRequest;
import org.reldb.datasheet.catalog.CreateTableRequest;
import org.reldb.datasheet.catalog.ForeignKeySpec;
import org.reldb.datasheet.catalog.ProcedureExecutionResult;
import org.reldb.datasheet.catalog.SqlViewMetadata;
import org.reldb.datasheet.catalog.StoredProcedureMetadata;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.lookup.ColumnLookupConfig;
import org.reldb.datasheet.mcp.McpServerContext;
import org.reldb.datasheet.mcp.McpToolModule;
import org.reldb.datasheet.mcp.McpToolRegistry.ToolSpec;
import org.reldb.datasheet.migrator.MigrationPlan;
import org.reldb.datasheet.migrator.MigrationRequest;
import org.reldb.datasheet.migrator.MigrationResult;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.type.CustomDatasheetTypeConfig;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.sdk.CellUri;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.sdk.LookupOption;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import static org.reldb.datasheet.mcp.JsonSchemaBuilder.arrayProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.enumProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.objectArrayProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.prop;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.readOnlyHints;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.schema;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.stringArrayProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.writeHints;
import static org.reldb.datasheet.mcp.McpArgs.optText;
import static org.reldb.datasheet.mcp.McpArgs.readObjectMap;
import static org.reldb.datasheet.mcp.McpArgs.readStringList;
import static org.reldb.datasheet.mcp.McpArgs.readStringMap;
import static org.reldb.datasheet.mcp.McpArgs.requireText;

/**
 * MCP tools for schema inspection, table/column DDL, Liquibase migrations, lookups, and custom types.
 */
@RequiredArgsConstructor
public class SchemaAndMigrationTools implements McpToolModule {

    private final McpServerContext ctx;

    @Override
    public void register(Consumer<ToolSpec> registrar) {
        registrar.accept(new ToolSpec(
                "list_tables",
                "List Tables",
                "List all tables or virtual resources inside any datasource (SQL, 'rest:<id>', 'git:<repo>', 'ds:<id>', or 'cell:system').",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID")
                ), List.of("datasourceId")),
                readOnlyHints(),
                this::handleListTables));

        registrar.accept(new ToolSpec(
                "get_table_schema",
                "Get Table Schema",
                "Inspect full table metadata: columns, logical DatasheetTypes, native types, primary keys, foreignKeys, lookups (automatic FK & manual), nullability, editability, attached CellPlugin hooks, and whether ALTER TABLE ADD COLUMN is supported.",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID"),
                        "tableName", prop("string", "Table or virtual resource name")
                ), List.of("datasourceId", "tableName")),
                readOnlyHints(),
                this::handleGetTableSchema));

        registrar.accept(new ToolSpec(
                "create_table",
                "Create Datasheet Table",
                "Create a new SQL table (datasheet) with typed columns and single or composite foreign keys in a writable SQL datasource.",
                schema(Map.of(
                        "datasourceId", prop("string", "Target writable SQL datasource ID"),
                        "tableName", prop("string", "New table name"),
                        "columns", arrayProp("Column definitions", Map.of(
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
                                "required", List.of("name"))),
                        "foreignKeys", objectArrayProp("Optional table-level foreign keys (supports composite FKs): [{ name, columns, referencedTable, referencedColumns, onDelete, onUpdate }]")
                ), List.of("datasourceId", "tableName", "columns")),
                writeHints(false),
                this::handleCreateTable));

        registrar.accept(new ToolSpec(
                "add_column",
                "Add Column to Datasheet",
                "Add a new column to an existing modifiable SQL table (with optional type/foreign key reference via Liquibase) or update-able file datasource (file:<id>, no type required).",
                schema(Map.of(
                        "datasourceId", prop("string", "SQL or update-able file datasource ID (e.g. 'sales' or 'file:notes')"),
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

        registrar.accept(new ToolSpec(
                "manage_table_schema",
                "Manage SQL Table Schema",
                "Rename or drop a table, rename or drop a column, toggle UUID primary key auto-generation, or add/drop single or composite foreign key constraints on an existing modifiable SQL table.",
                schema(Map.ofEntries(
                        Map.entry("action", enumProp("Schema modification action",
                                List.of("rename_table", "drop_table", "rename_column", "drop_column", "set_auto_generated", "add_foreign_key", "drop_foreign_key"))),
                        Map.entry("datasourceId", prop("string", "Target writable SQL datasource ID")),
                        Map.entry("tableName", prop("string", "Target table name")),
                        Map.entry("newTableName", prop("string", "New table name (for rename_table)")),
                        Map.entry("columnName", prop("string", "Existing column name (for rename_column/drop_column/set_auto_generated)")),
                        Map.entry("autoGenerated", prop("boolean", "Enable or disable automatic UUID primary key generation (for set_auto_generated)")),
                        Map.entry("newColumnName", prop("string", "New column name (for rename_column)")),
                        Map.entry("foreignKeyName", prop("string", "Foreign key constraint name (for drop_foreign_key or optional for add_foreign_key)")),
                        Map.entry("foreignKey", prop("object", "ForeignKeySpec object for add_foreign_key: { name, columns, referencedTable, referencedColumns, onDelete, onUpdate }")),
                        Map.entry("columns", stringArrayProp("Local FK columns for add_foreign_key (if foreignKey object omitted)")),
                        Map.entry("referencedTable", prop("string", "Referenced table for add_foreign_key (if foreignKey object omitted)")),
                        Map.entry("referencedColumns", stringArrayProp("Referenced columns for add_foreign_key (if foreignKey object omitted)")),
                        Map.entry("onDelete", prop("string", "ON DELETE action: CASCADE, SET NULL, RESTRICT, NO ACTION, SET DEFAULT")),
                        Map.entry("onUpdate", prop("string", "ON UPDATE action: CASCADE, SET NULL, RESTRICT, NO ACTION, SET DEFAULT"))
                ), List.of("action", "datasourceId", "tableName")),
                writeHints(true),
                this::handleManageTableSchema));

        registrar.accept(new ToolSpec(
                "manage_schema_migrations",
                "Manage Liquibase Schema Migrations & Audit",
                "Inspect implicit Liquibase changelogs (DATABASECHANGELOG), revert changes safely with archived data restoration, audit for destructive reversion data-loss risks, prune/squash cancelled reversion pairs, export clean Liquibase XML, or deploy changelogs to a target SQL datasource.",
                schema(Map.of(
                        "action", enumProp("Migration action",
                                List.of("list", "audit", "revert", "prune_reversions", "export", "deploy")),
                        "datasourceId", prop("string", "Source SQL datasource ID"),
                        "changeSetId", prop("string", "Liquibase changeSet ID to revert locally (for action=revert)"),
                        "targetDbms", prop("string", "Optional target SQL dialect for export (auto, sqlite, h2, postgresql, mysql)"),
                        "pruneReversions", prop("boolean", "Exclude cancelled reversion pairs during export or deploy (default: true for export, false for deploy)"),
                        "targetDatasourceId", prop("string", "Target SQL datasource ID for deploy"),
                        "force", prop("boolean", "Force deploy even if audit detects risks (default: false)")
                ), List.of("action", "datasourceId")),
                writeHints(true),
                this::handleManageSchemaMigrations));

        registrar.accept(new ToolSpec(
                "manage_column_lookup",
                "Manage Column Lookups",
                "List, configure (STATIC, TABLE, CODE plugin/Git-compiled), delete, or resolve lookup dropdown options (including automatic composite FK lookups) for a column.",
                schema(Map.ofEntries(
                        Map.entry("action", enumProp("Lookup action", List.of("list", "set", "delete", "resolve_options"))),
                        Map.entry("datasourceId", prop("string", "Datasource ID")),
                        Map.entry("tableName", prop("string", "Table or virtual resource name")),
                        Map.entry("columnName", prop("string", "Column name")),
                        Map.entry("sourceType", enumProp("Lookup source type (for action=set)", List.of("STATIC", "TABLE", "CODE"))),
                        Map.entry("allowCustomValue", prop("boolean", "Allow values outside lookup options (default: false)")),
                        Map.entry("targetDatasourceId", prop("string", "TABLE: target datasource ID (defaults to source)")),
                        Map.entry("targetTable", prop("string", "TABLE: target table/resource name")),
                        Map.entry("valueColumn", prop("string", "TABLE: column whose value populates the cell")),
                        Map.entry("displayColumns", stringArrayProp("TABLE: columns shown as descriptive label")),
                        Map.entry("pluginName", prop("string", "CODE: CellPlugin name providing lookup options")),
                        Map.entry("runtime", prop("string", "CODE: execution runtime (in-process, jvm-container, python, etc.)")),
                        Map.entry("gitRepo", prop("string", "CODE: optional Git repository containing plugin artifact")),
                        Map.entry("gitCommitHash", prop("string", "CODE: optional Git commit hash")),
                        Map.entry("staticOptions", objectArrayProp("STATIC: array of { value, label } options")),
                        Map.entry("query", prop("string", "resolve_options: optional substring filter")),
                        Map.entry("limit", prop("integer", "resolve_options: max options to return (default: 100)")),
                        Map.entry("rowContext", prop("object", "resolve_options: optional current row values passed to CODE lookup"))
                ), List.of("action")),
                writeHints(true),
                this::handleManageColumnLookup));

        registrar.accept(new ToolSpec(
                "manage_datasheet_types",
                "Manage Extensible & Shareable Datasheet Types",
                "List fundamental and programmatic/shared Datasheet column types, register or delete custom DatasheetTypePlugin/declarative types, toggle ds:// sharing, discover/link peer ds:// types, assign a type to a column, or validate values.",
                schema(Map.ofEntries(
                        Map.entry("action", enumProp("Datasheet type action",
                                List.of("list", "list_shared", "register", "share", "unshare", "delete", "discover_peer", "link", "assign_column", "validate"))),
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
                writeHints(true),
                this::handleManageDatasheetTypes));

        registrar.accept(new ToolSpec(
                "migrate_database_or_table",
                "Migrate or Copy Datastore / Table / View",
                "Plan or execute a copy or migration from any datastore (SQL table/view, Datasheet View, file, REST, ds://, programmatic, Git, system) to a SQL table (via Liquibase), brand-new SQL database, file datasource (CSV/XLSX/XLS/TXT), Datasheet View, or SQL database view.",
                schema(Map.ofEntries(
                        Map.entry("action", enumProp("Operation to run", List.of("plan", "execute"))),
                        Map.entry("scope", enumProp("Copy/migrate scope", List.of("TABLE", "DATABASE"))),
                        Map.entry("mode", enumProp("COPY preserves source; MIGRATE updates references and can clean up source", List.of("COPY", "MIGRATE"))),
                        Map.entry("targetKind", enumProp("Target object kind (default: SQL_TABLE)",
                                List.of("SQL_TABLE", "NEW_SQL_DATABASE", "SQL_VIEW", "DATASHEET_VIEW", "FILE_DATASOURCE"))),
                        Map.entry("sourceDatasourceId", prop("string", "Source datasource ID (SQL, 'views', 'views/<id>', 'file:<id>', 'rest:<id>', 'prog:<id>', 'ds:<id>', 'git:<repo>', 'cell:system')")),
                        Map.entry("targetDatasourceId", prop("string", "Target writable SQL datasource ID (for SQL_TABLE / SQL_VIEW)")),
                        Map.entry("sourceTable", prop("string", "Source table/view/resource name (for scope=TABLE)")),
                        Map.entry("targetTable", prop("string", "Optional target table or SQL view name (for scope=TABLE)")),
                        Map.entry("tables", stringArrayProp("Optional subset of source table names (for scope=DATABASE)")),
                        Map.entry("ifTableExists", enumProp("Target conflict policy", List.of("FAIL", "SKIP", "REPLACE", "APPEND", "TRUNCATE_AND_LOAD"))),
                        Map.entry("copyData", prop("boolean", "Copy table rows (default: true)")),
                        Map.entry("includeForeignKeys", prop("boolean", "Recreate foreign keys (default: true)")),
                        Map.entry("includeIndexes", prop("boolean", "Recreate secondary indexes (default: true)")),
                        Map.entry("includeSqlViews", prop("boolean", "In whole-database SQL migrations, also migrate SQL views (default: false)")),
                        Map.entry("copyMetadata", prop("boolean", "Copy custom types, UUID auto-gen, and column lookups (default: true)")),
                        Map.entry("updateReferences", prop("boolean", "In MIGRATE mode, update references (default: true)")),
                        Map.entry("sourceAction", enumProp("Source cleanup in MIGRATE mode", List.of("KEEP", "DROP_TABLES", "DISCONNECT_SOURCE", "DROP_TABLES_AND_DISCONNECT"))),
                        Map.entry("batchSize", prop("integer", "JDBC insert batch size (1..5000, default: 500)")),
                        Map.entry("sourceParams", prop("object", "Optional key-value parameters for parameterized Datasheet Views")),
                        Map.entry("columnOverrides", objectArrayProp("Optional column overrides: [{ sourceColumn, targetName, datasheetType, nullable, primaryKey, maxLength, defaultValue }]")),
                        Map.entry("additionalForeignKeys", objectArrayProp("Optional extra ForeignKeySpec objects to create on single-table SQL target")),
                        Map.entry("newSqlDatabase", prop("object", "For targetKind=NEW_SQL_DATABASE: { id, jdbcUrl, username, password, driverClassName }")),
                        Map.entry("newFileTarget", prop("object", "For targetKind=FILE_DATASOURCE: { id, filePath, format, hasHeader, delimiter, charset, primaryKeyColumn, tableName, description }")),
                        Map.entry("newDatasheetView", prop("object", "For targetKind=DATASHEET_VIEW: { id, materialized, editable, primaryKeyColumn, description, group }"))
                ), List.of("action", "sourceDatasourceId")),
                writeHints(true),
                this::handleMigrateDatabaseOrTable));

        registrar.accept(new ToolSpec(
                "manage_sql_views",
                "Manage SQL Database Views",
                "List, inspect, preview, create, update, or drop native SQL database views (via Liquibase), or migrate bidirectionally between SQL views and Datasheet Views.",
                schema(Map.ofEntries(
                        Map.entry("action", enumProp("SQL view action",
                                List.of("list", "get", "preview", "create", "update", "drop",
                                        "migrate_to_datasheet_view", "migrate_from_datasheet_view"))),
                        Map.entry("datasourceId", prop("string", "SQL datasource ID")),
                        Map.entry("viewName", prop("string", "SQL view name (or target SQL view name for migrate_from_datasheet_view)")),
                        Map.entry("datasheetViewId", prop("string", "Datasheet View ID (for migrate_to_datasheet_view / migrate_from_datasheet_view)")),
                        Map.entry("selectSql", prop("string", "Read-only SELECT/WITH query defining the SQL view")),
                        Map.entry("replaceIfExists", prop("boolean", "Replace existing view if present (default: false)")),
                        Map.entry("maxRows", prop("integer", "Max preview rows (default: 100)")),
                        Map.entry("mode", enumProp("COPY or MIGRATE (default: COPY)", List.of("COPY", "MIGRATE"))),
                        Map.entry("dropSource", prop("boolean", "In MIGRATE mode, drop/delete the source view (default: false)")),
                        Map.entry("materialized", prop("boolean", "For migrate_to_datasheet_view: materialize view (default: false)")),
                        Map.entry("editable", prop("boolean", "For migrate_to_datasheet_view: allow editing materialized view (default: false)")),
                        Map.entry("sourceParams", prop("object", "Optional parameters when migrating a parameterized Datasheet View to a SQL view")),
                        Map.entry("dryRun", prop("boolean", "Plan migration without executing (default: false)"))
                ), List.of("action", "datasourceId")),
                writeHints(true),
                this::handleManageSqlViews));

        registrar.accept(new ToolSpec(
                "manage_stored_procedures",
                "Manage SQL Stored Procedures & Functions",
                "List, inspect, generate starter templates, create, update, drop (via Liquibase), or execute SQL stored procedures and user-defined functions (non-SQLite engines).",
                schema(Map.ofEntries(
                        Map.entry("action", enumProp("Stored procedure/function action",
                                List.of("list", "get", "template", "create", "update", "drop", "execute"))),
                        Map.entry("datasourceId", prop("string", "SQL datasource ID")),
                        Map.entry("name", prop("string", "Procedure or function name")),
                        Map.entry("routineType", enumProp("Routine kind", List.of("PROCEDURE", "FUNCTION"))),
                        Map.entry("definitionSql", prop("string", "Full dialect DDL (e.g. CREATE ALIAS / CREATE OR REPLACE FUNCTION / CREATE PROCEDURE)")),
                        Map.entry("replaceIfExists", prop("boolean", "Replace existing routine if present (default: false)")),
                        Map.entry("namedParams", prop("object", "Named parameters for action=execute")),
                        Map.entry("positionalParams", arrayProp("Positional parameters for action=execute", Map.of())),
                        Map.entry("maxRows", prop("integer", "Max rows per result set (default: 500)"))
                ), List.of("action", "datasourceId")),
                writeHints(true),
                this::handleManageStoredProcedures));
    }

    private Map<String, Object> handleListTables(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        GridDataProvider provider = ctx.getProviderRegistry().resolve(dsId);
        String canonical = provider.canonicalizeDatasourceId(dsId);
        List<String> tables = ctx.filterReadableTables(canonical, provider.listTables(canonical));
        return Map.of("datasourceId", canonical, "sourceKind", provider.sourceKind(), "tables", tables);
    }

    private Map<String, Object> handleGetTableSchema(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String table = requireText(args, "tableName");
        GridDataProvider provider = ctx.getProviderRegistry().resolve(dsId);
        String canonical = provider.canonicalizeDatasourceId(dsId);
        ctx.requireTablePermission(canonical, table, "read");
        TableMetadata meta = ctx.enrichSchema(provider.inspectTable(canonical, table));
        return JsonSupport.MAPPER.convertValue(meta, new TypeReference<>() {});
    }

    private Map<String, Object> handleCreateTable(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        ctx.requireDatasourcePermission(dsId, IamAction.ALTER);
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
            DatasheetType type = ctx.parseDatasheetType(rawType, customType);
            if (customType == null && rawType != null && !DatasheetTypeService.isBuiltInName(rawType)) {
                customType = rawType.trim().toUpperCase(Locale.ROOT);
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
        TableMetadata created = ctx.enrichSchema(ctx.getDataService().createTable(dsId, new CreateTableRequest(tableName, cols, fks)));
        ctx.getRuntime().persist();
        return JsonSupport.MAPPER.convertValue(created, new TypeReference<>() {});
    }

    private Map<String, Object> handleAddColumn(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        ctx.requireDatasourcePermission(dsId, IamAction.ALTER);
        String tableName = requireText(args, "tableName");
        String name = requireText(args, "name");
        String defaultValue = optText(args, "defaultValue");
        if (dsId.regionMatches(true, 0, CellUri.FILE_PREFIX, 0, CellUri.FILE_PREFIX.length())) {
            if (ctx.getFileDataService() == null) {
                throw new IllegalStateException("File datasource support is not available");
            }
            TableMetadata updated = ctx.enrichSchema(ctx.getFileDataService().addColumn(dsId, tableName, name, defaultValue));
            ctx.getRuntime().persist();
            return JsonSupport.MAPPER.convertValue(updated, new TypeReference<>() {});
        }
        String rawType = optText(args, "datasheetType");
        String customType = optText(args, "customType");
        DatasheetType type = ctx.parseDatasheetType(rawType, customType);
        if (customType == null && rawType != null && !DatasheetTypeService.isBuiltInName(rawType)) {
            customType = rawType.trim().toUpperCase(Locale.ROOT);
        }
        Boolean nullable = args.has("nullable") && !args.get("nullable").isNull()
                ? args.get("nullable").asBoolean()
                : Boolean.TRUE;
        ForeignKeySpec fkSpec = null;
        if (args.has("foreignKey") && args.get("foreignKey").isObject()) {
            fkSpec = JsonSupport.MAPPER.treeToValue(args.get("foreignKey"), ForeignKeySpec.class);
        }

        TableMetadata updated = ctx.enrichSchema(ctx.getDataService().addColumn(
                dsId, tableName, new AddColumnRequest(name, type, nullable, defaultValue, fkSpec, customType)));
        ctx.getRuntime().persist();
        return JsonSupport.MAPPER.convertValue(updated, new TypeReference<>() {});
    }

    private Map<String, Object> handleManageTableSchema(JsonNode args) throws Exception {
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        String dsId = ctx.canonicalizeDatasourceId(requireText(args, "datasourceId"));
        if ("drop_table".equals(action)) {
            ctx.requireDatasourcePermission(dsId, IamAction.DELETE);
        } else {
            ctx.requireDatasourcePermission(dsId, IamAction.ALTER);
        }
        String tableName = requireText(args, "tableName");
        return switch (action) {
            case "rename_table" -> {
                TableMetadata updated = ctx.getDataService().renameTable(dsId, tableName, requireText(args, "newTableName"));
                if (ctx.getLookupRegistry() != null) {
                    ctx.getLookupRegistry().renameTable(dsId, tableName, updated.tableName());
                    ctx.getRuntime().persist();
                }
                yield JsonSupport.MAPPER.convertValue(ctx.enrichSchema(updated), new TypeReference<>() {});
            }
            case "drop_table" -> {
                ctx.getDataService().dropTable(dsId, tableName);
                if (ctx.getLookupRegistry() != null) {
                    ctx.getLookupRegistry().dropTable(dsId, tableName);
                    ctx.getRuntime().persist();
                }
                yield Map.of("status", "dropped", "datasourceId", dsId, "tableName", tableName);
            }
            case "rename_column" -> {
                String oldCol = requireText(args, "columnName");
                String newCol = requireText(args, "newColumnName");
                TableMetadata updated = ctx.getDataService().renameColumn(dsId, tableName, oldCol, newCol);
                if (ctx.getLookupRegistry() != null) {
                    ctx.getLookupRegistry().renameColumn(dsId, tableName, oldCol, newCol);
                    ctx.getRuntime().persist();
                }
                yield JsonSupport.MAPPER.convertValue(ctx.enrichSchema(updated), new TypeReference<>() {});
            }
            case "drop_column" -> {
                String col = requireText(args, "columnName");
                TableMetadata updated = ctx.getDataService().dropColumn(dsId, tableName, col);
                if (ctx.getLookupRegistry() != null && ctx.getLookupRegistry().remove(dsId, tableName, col)) {
                    ctx.getRuntime().persist();
                }
                yield JsonSupport.MAPPER.convertValue(ctx.enrichSchema(updated), new TypeReference<>() {});
            }
            case "set_auto_generated" -> {
                String col = requireText(args, "columnName");
                TableMetadata schema = ctx.enrichSchema(ctx.getIntrospector().inspectTable(dsId, tableName));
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
                if (ctx.getTypeService() != null) {
                    ctx.getTypeService().setColumnAutoGenerated(dsId, schema.tableName(), existing.name(), enabled);
                }
                ctx.getRuntime().persist();
                yield JsonSupport.MAPPER.convertValue(
                        ctx.enrichSchema(ctx.getIntrospector().inspectTable(dsId, schema.tableName())),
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
                TableMetadata updated = ctx.enrichSchema(ctx.getDataService().addForeignKey(dsId, tableName, fkSpec));
                yield JsonSupport.MAPPER.convertValue(updated, new TypeReference<>() {});
            }
            case "drop_foreign_key" -> {
                String fkName = requireText(args, "foreignKeyName");
                TableMetadata updated = ctx.enrichSchema(ctx.getDataService().dropForeignKey(dsId, tableName, fkName));
                yield JsonSupport.MAPPER.convertValue(updated, new TypeReference<>() {});
            }
            default -> throw new IllegalArgumentException("Unknown manage_table_schema action: " + action);
        };
    }

    private Map<String, Object> handleManageSchemaMigrations(JsonNode args) throws Exception {
        var migrationService = ctx.getMigrationService();
        if (migrationService == null) {
            throw new IllegalStateException("Migration service is not initialized");
        }
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        String dsId = ctx.canonicalizeDatasourceId(requireText(args, "datasourceId"));
        return switch (action) {
            case "list" -> {
                ctx.requireTablePermission(dsId, "*", "read");
                yield migrationService.listMigrations(dsId);
            }
            case "audit" -> {
                ctx.requireTablePermission(dsId, "*", "read");
                yield JsonSupport.MAPPER.convertValue(migrationService.auditChangelog(dsId), new TypeReference<>() {});
            }
            case "revert" -> {
                ctx.requireAdmin();
                Map<String, Object> reverted = migrationService.revertChangeSet(dsId, requireText(args, "changeSetId"));
                ctx.getRuntime().persist();
                yield reverted;
            }
            case "prune_reversions" -> {
                ctx.requireAdmin();
                yield migrationService.pruneReversions(dsId);
            }
            case "export" -> {
                ctx.requireTablePermission(dsId, "*", "read");
                String targetDbms = optText(args, "targetDbms");
                boolean pruneReversions = !args.has("pruneReversions") || args.get("pruneReversions").asBoolean(true);
                yield migrationService.exportDeploymentChangelog(dsId, targetDbms, pruneReversions);
            }
            case "deploy" -> {
                ctx.requireAdmin();
                String targetDs = requireText(args, "targetDatasourceId");
                boolean pruneReversions = args.has("pruneReversions") && args.get("pruneReversions").asBoolean(false);
                boolean force = args.has("force") && args.get("force").asBoolean(false);
                yield migrationService.deployChangelogToDatasource(dsId, targetDs, pruneReversions, force);
            }
            default -> throw new IllegalArgumentException("Unknown manage_schema_migrations action: " + action);
        };
    }

    private Map<String, Object> handleManageColumnLookup(JsonNode args) throws Exception {
        var lookupRegistry = ctx.getLookupRegistry();
        var lookupService = ctx.getLookupService();
        if (lookupRegistry == null || lookupService == null) {
            throw new IllegalStateException("Lookup service is not initialized");
        }
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        return switch (action) {
            case "list" -> {
                String dsFilter = optText(args, "datasourceId");
                String tableFilter = optText(args, "tableName");
                if (dsFilter != null) {
                    dsFilter = ctx.canonicalizeDatasourceId(dsFilter);
                    ctx.requireTablePermission(dsFilter, tableFilter != null ? tableFilter : "*", "read");
                }
                final String finalDs = dsFilter;
                List<ColumnLookupConfig> list;
                if (finalDs != null && tableFilter != null) {
                    list = lookupRegistry.findForTable(finalDs, tableFilter);
                } else if (finalDs != null) {
                    list = lookupRegistry.listAll().stream()
                            .filter(c -> c.datasourceId().equalsIgnoreCase(finalDs))
                            .toList();
                } else {
                    list = lookupRegistry.listAll();
                }
                yield Map.of("lookups", list);
            }
            case "set" -> {
                ctx.requireAdmin();
                String dsId = ctx.canonicalizeDatasourceId(requireText(args, "datasourceId"));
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
                ctx.getRuntime().persist();
                yield Map.of("status", "saved", "lookup", saved, "metadata", saved.toMetadata());
            }
            case "delete" -> {
                ctx.requireAdmin();
                String dsId = ctx.canonicalizeDatasourceId(requireText(args, "datasourceId"));
                String tableName = requireText(args, "tableName");
                String columnName = requireText(args, "columnName");
                boolean removed = lookupRegistry.remove(dsId, tableName, columnName);
                if (!removed) {
                    throw new IllegalArgumentException("Lookup not found for " + dsId + "." + tableName + "." + columnName);
                }
                ctx.getRuntime().persist();
                yield Map.of("status", "deleted", "datasourceId", dsId, "tableName", tableName, "columnName", columnName);
            }
            case "resolve_options" -> {
                String dsId = ctx.canonicalizeDatasourceId(requireText(args, "datasourceId"));
                String tableName = requireText(args, "tableName");
                String columnName = requireText(args, "columnName");
                ctx.requireTablePermission(dsId, tableName, "read");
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

    private Map<String, Object> handleManageDatasheetTypes(JsonNode args) {
        var typeService = ctx.getTypeService();
        if (typeService == null) {
            throw new IllegalStateException("DatasheetTypeService is unavailable");
        }
        String cellId = ctx.getConfig().cellId();
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        return switch (action) {
            case "list" -> Map.of("types", typeService.listAllTypes());
            case "list_shared" -> Map.of("types", typeService.listSharedTypes());
            case "register" -> {
                ctx.requireAdmin();
                String name = requireText(args, "name");
                DatasheetType base = ctx.parseDatasheetType(optText(args, "baseType"), null);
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
                ctx.getRuntime().persist();
                yield Map.of("status", "registered", "type", saved.toDefinition(cellId, ctx.getCurrentDatasheetId()));
            }
            case "share", "unshare" -> {
                ctx.requireAdmin();
                String name = requireText(args, "name");
                CustomDatasheetTypeConfig updated = typeService.setShareable(name, "share".equals(action));
                ctx.getRuntime().persist();
                yield Map.of("status", "updated", "type", updated.toDefinition(cellId, ctx.getCurrentDatasheetId()));
            }
            case "delete" -> {
                ctx.requireAdmin();
                String name = requireText(args, "name");
                boolean removed = typeService.unregisterCustomType(name);
                if (!removed) {
                    throw new IllegalArgumentException("Custom datasheet type not found: " + name);
                }
                ctx.getRuntime().persist();
                yield Map.of("status", "deleted", "name", name.trim().toUpperCase(Locale.ROOT));
            }
            case "discover_peer" -> {
                ctx.requireAdmin();
                String target = optText(args, "peerBaseUrl");
                if (target == null) target = optText(args, "typeUri");
                if (target == null) {
                    throw new IllegalArgumentException("Provide 'peerBaseUrl' or 'typeUri'");
                }
                yield Map.of("types", typeService.discoverPeerSharedTypes(target));
            }
            case "link" -> {
                ctx.requireAdmin();
                String uri = optText(args, "typeUri");
                if (uri == null) uri = requireText(args, "name");
                CustomDatasheetTypeConfig linked = typeService.linkRemoteType(
                        uri, optText(args, "peerBaseUrl"), optText(args, "localName"));
                ctx.getRuntime().persist();
                yield Map.of("status", "linked", "type", linked.toDefinition(cellId, ctx.getCurrentDatasheetId()));
            }
            case "assign_column" -> {
                ctx.requireAdmin();
                String dsId = ctx.canonicalizeDatasourceId(requireText(args, "datasourceId"));
                String table = requireText(args, "tableName");
                String col = requireText(args, "columnName");
                String typeName = optText(args, "name");
                var binding = typeService.assignColumnType(dsId, table, col, typeName);
                ctx.getRuntime().persist();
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

    private Map<String, Object> handleMigrateDatabaseOrTable(JsonNode args) throws Exception {
        var migrator = ctx.getDatabaseMigratorService();
        if (migrator == null) {
            throw new IllegalStateException("DatabaseMigratorService is unavailable");
        }
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        List<String> tables = args.has("tables") && args.get("tables").isArray() ? readStringList(args, "tables") : null;
        Map<String, String> sourceParams = args.has("sourceParams") && args.get("sourceParams").isObject()
                ? readStringMap(args, "sourceParams") : null;
        List<MigrationRequest.ColumnOverride> columnOverrides = null;
        if (args.has("columnOverrides") && args.get("columnOverrides").isArray()) {
            columnOverrides = JsonSupport.MAPPER.convertValue(args.get("columnOverrides"), new TypeReference<>() {});
        }
        List<ForeignKeySpec> additionalFks = null;
        if (args.has("additionalForeignKeys") && args.get("additionalForeignKeys").isArray()) {
            additionalFks = JsonSupport.MAPPER.convertValue(args.get("additionalForeignKeys"), new TypeReference<>() {});
        }
        MigrationRequest.NewSqlDatabaseSpec newSqlDb = args.has("newSqlDatabase") && args.get("newSqlDatabase").isObject()
                ? JsonSupport.MAPPER.treeToValue(args.get("newSqlDatabase"), MigrationRequest.NewSqlDatabaseSpec.class) : null;
        MigrationRequest.NewFileTargetSpec newFile = args.has("newFileTarget") && args.get("newFileTarget").isObject()
                ? JsonSupport.MAPPER.treeToValue(args.get("newFileTarget"), MigrationRequest.NewFileTargetSpec.class) : null;
        MigrationRequest.NewDatasheetViewSpec newView = args.has("newDatasheetView") && args.get("newDatasheetView").isObject()
                ? JsonSupport.MAPPER.treeToValue(args.get("newDatasheetView"), MigrationRequest.NewDatasheetViewSpec.class) : null;

        MigrationRequest req = new MigrationRequest(
                optText(args, "scope"),
                optText(args, "mode"),
                requireText(args, "sourceDatasourceId"),
                optText(args, "targetDatasourceId"),
                optText(args, "sourceTable"),
                optText(args, "targetTable"),
                tables,
                optText(args, "ifTableExists"),
                args.has("copyData") && !args.get("copyData").isNull() ? args.get("copyData").asBoolean() : null,
                args.has("includeForeignKeys") && !args.get("includeForeignKeys").isNull() ? args.get("includeForeignKeys").asBoolean() : null,
                args.has("includeIndexes") && !args.get("includeIndexes").isNull() ? args.get("includeIndexes").asBoolean() : null,
                args.has("copyMetadata") && !args.get("copyMetadata").isNull() ? args.get("copyMetadata").asBoolean() : null,
                args.has("updateReferences") && !args.get("updateReferences").isNull() ? args.get("updateReferences").asBoolean() : null,
                optText(args, "sourceAction"),
                args.has("batchSize") && args.get("batchSize").isNumber() ? args.get("batchSize").asInt() : null,
                optText(args, "targetKind"),
                args.has("includeSqlViews") && !args.get("includeSqlViews").isNull() ? args.get("includeSqlViews").asBoolean() : null,
                sourceParams,
                columnOverrides,
                additionalFks,
                newSqlDb,
                newFile,
                newView);

        if ("plan".equals(action)) {
            MigrationPlan plan = migrator.plan(req);
            return JsonSupport.MAPPER.convertValue(plan, new TypeReference<>() {});
        }
        if ("execute".equals(action)) {
            ctx.requireAdmin();
            MigrationResult result = migrator.execute(req);
            return JsonSupport.MAPPER.convertValue(result, new TypeReference<>() {});
        }
        throw new IllegalArgumentException("Unknown migrate_database_or_table action: " + action);
    }

    private Map<String, Object> handleManageSqlViews(JsonNode args) throws Exception {
        var sqlObj = ctx.getSqlObjectService();
        if (sqlObj == null) {
            throw new IllegalStateException("SqlObjectService is unavailable");
        }
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        String dsId = ctx.canonicalizeDatasourceId(requireText(args, "datasourceId"));
        return switch (action) {
            case "list" -> {
                ctx.requireTablePermission(dsId, "*", "read");
                List<SqlViewMetadata> views = sqlObj.listViews(dsId);
                yield Map.of("datasourceId", dsId, "views", views);
            }
            case "get" -> {
                String viewName = requireText(args, "viewName");
                ctx.requireTablePermission(dsId, viewName, "read");
                yield JsonSupport.MAPPER.convertValue(sqlObj.getView(dsId, viewName), new TypeReference<>() {});
            }
            case "preview" -> {
                ctx.requireTablePermission(dsId, "*", "read");
                String selectSql = requireText(args, "selectSql");
                int maxRows = args.has("maxRows") && args.get("maxRows").isNumber() ? args.get("maxRows").asInt(100) : 100;
                yield JsonSupport.MAPPER.convertValue(sqlObj.previewView(dsId, selectSql, maxRows), new TypeReference<>() {});
            }
            case "create" -> {
                ctx.requireDatasourcePermission(dsId, IamAction.ALTER);
                String viewName = requireText(args, "viewName");
                String selectSql = requireText(args, "selectSql");
                boolean replace = args.path("replaceIfExists").asBoolean(false);
                SqlViewMetadata created = sqlObj.createView(dsId, viewName, selectSql, replace);
                ctx.getRuntime().persist();
                yield JsonSupport.MAPPER.convertValue(created, new TypeReference<>() {});
            }
            case "update" -> {
                ctx.requireDatasourcePermission(dsId, IamAction.ALTER);
                String viewName = requireText(args, "viewName");
                String selectSql = requireText(args, "selectSql");
                SqlViewMetadata updated = sqlObj.updateView(dsId, viewName, selectSql);
                ctx.getRuntime().persist();
                yield JsonSupport.MAPPER.convertValue(updated, new TypeReference<>() {});
            }
            case "drop" -> {
                ctx.requireDatasourcePermission(dsId, IamAction.DELETE);
                String viewName = requireText(args, "viewName");
                sqlObj.dropView(dsId, viewName);
                ctx.getRuntime().persist();
                yield Map.of("status", "dropped", "datasourceId", dsId, "viewName", viewName);
            }
            case "migrate_to_datasheet_view" -> {
                var migrator = ctx.getDatabaseMigratorService();
                if (migrator == null) throw new IllegalStateException("DatabaseMigratorService is unavailable");
                String viewName = requireText(args, "viewName");
                String targetId = optText(args, "datasheetViewId");
                boolean dryRun = args.path("dryRun").asBoolean(false);
                if (!dryRun) ctx.requireAdmin();
                boolean dropSource = args.path("dropSource").asBoolean(false);
                var spec = new MigrationRequest.NewDatasheetViewSpec(
                        targetId,
                        args.path("materialized").asBoolean(false),
                        args.path("editable").asBoolean(false),
                        null, null, null);
                MigrationRequest req = new MigrationRequest(
                        MigrationRequest.SCOPE_TABLE, optText(args, "mode"),
                        dsId, DerivedDatasourceConfig.DATASOURCE_ID,
                        viewName, targetId, null, args.path("replaceIfExists").asBoolean(false) ? "REPLACE" : "FAIL",
                        false, false, false, false, null,
                        dropSource ? MigrationRequest.SOURCE_DROP_TABLES : MigrationRequest.SOURCE_KEEP,
                        500, MigrationRequest.TARGET_DATASHEET_VIEW, false, null,
                        null, null, null, null, spec);
                yield JsonSupport.MAPPER.convertValue(
                        dryRun ? migrator.plan(req) : migrator.execute(req),
                        new TypeReference<>() {});
            }
            case "migrate_from_datasheet_view" -> {
                var migrator = ctx.getDatabaseMigratorService();
                if (migrator == null) throw new IllegalStateException("DatabaseMigratorService is unavailable");
                String dsViewId = requireText(args, "datasheetViewId");
                String targetViewName = optText(args, "viewName");
                boolean dryRun = args.path("dryRun").asBoolean(false);
                if (!dryRun) ctx.requireAdmin();
                boolean dropSource = args.path("dropSource").asBoolean(false);
                Map<String, String> sourceParams = args.has("sourceParams") && args.get("sourceParams").isObject()
                        ? readStringMap(args, "sourceParams") : null;
                MigrationRequest req = new MigrationRequest(
                        MigrationRequest.SCOPE_TABLE, optText(args, "mode"),
                        DerivedDatasourceConfig.DATASOURCE_ID, dsId,
                        dsViewId, targetViewName, null, args.path("replaceIfExists").asBoolean(false) ? "REPLACE" : "FAIL",
                        false, false, false, false, null,
                        dropSource ? MigrationRequest.SOURCE_DROP_TABLES : MigrationRequest.SOURCE_KEEP,
                        500, MigrationRequest.TARGET_SQL_VIEW, false, sourceParams,
                        null, null, null, null, null);
                yield JsonSupport.MAPPER.convertValue(
                        dryRun ? migrator.plan(req) : migrator.execute(req),
                        new TypeReference<>() {});
            }
            default -> throw new IllegalArgumentException("Unknown manage_sql_views action: " + action);
        };
    }

    private Map<String, Object> handleManageStoredProcedures(JsonNode args) throws Exception {
        var sqlObj = ctx.getSqlObjectService();
        if (sqlObj == null) {
            throw new IllegalStateException("SqlObjectService is unavailable");
        }
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        String dsId = ctx.canonicalizeDatasourceId(requireText(args, "datasourceId"));
        return switch (action) {
            case "list" -> {
                ctx.requireTablePermission(dsId, "*", "read");
                boolean supported = sqlObj.supportsStoredProcedures(dsId);
                List<StoredProcedureMetadata> procs = supported ? sqlObj.listProcedures(dsId) : List.of();
                yield Map.of("datasourceId", dsId, "supportsStoredProcedures", supported, "procedures", procs);
            }
            case "get" -> {
                ctx.requireTablePermission(dsId, "*", "read");
                yield JsonSupport.MAPPER.convertValue(sqlObj.getProcedure(dsId, requireText(args, "name")), new TypeReference<>() {});
            }
            case "template" -> {
                ctx.requireTablePermission(dsId, "*", "read");
                String sql = sqlObj.starterTemplate(dsId, optText(args, "name"), optText(args, "routineType"));
                yield Map.of("datasourceId", dsId, "templateSql", sql);
            }
            case "create" -> {
                ctx.requireDatasourcePermission(dsId, IamAction.ALTER);
                StoredProcedureMetadata created = sqlObj.createProcedure(
                        dsId, requireText(args, "name"), optText(args, "routineType"),
                        requireText(args, "definitionSql"), args.path("replaceIfExists").asBoolean(false));
                ctx.getRuntime().persist();
                yield JsonSupport.MAPPER.convertValue(created, new TypeReference<>() {});
            }
            case "update" -> {
                ctx.requireDatasourcePermission(dsId, IamAction.ALTER);
                StoredProcedureMetadata updated = sqlObj.updateProcedure(
                        dsId, requireText(args, "name"), optText(args, "routineType"),
                        requireText(args, "definitionSql"));
                ctx.getRuntime().persist();
                yield JsonSupport.MAPPER.convertValue(updated, new TypeReference<>() {});
            }
            case "drop" -> {
                ctx.requireDatasourcePermission(dsId, IamAction.DELETE);
                String name = requireText(args, "name");
                sqlObj.dropProcedure(dsId, name);
                ctx.getRuntime().persist();
                yield Map.of("status", "dropped", "datasourceId", dsId, "name", name);
            }
            case "execute" -> {
                ctx.requireTablePermission(dsId, "*", "read");
                Map<String, Object> namedParams = readObjectMap(args, "namedParams");
                List<Object> positionalParams = new ArrayList<>();
                if (args.has("positionalParams") && args.get("positionalParams").isArray()) {
                    for (JsonNode n : args.get("positionalParams")) {
                        positionalParams.add(JsonSupport.MAPPER.convertValue(n, Object.class));
                    }
                }
                int maxRows = args.has("maxRows") && args.get("maxRows").isNumber() ? args.get("maxRows").asInt(500) : 500;
                ProcedureExecutionResult res = sqlObj.executeProcedure(
                        dsId, requireText(args, "name"), namedParams, positionalParams, maxRows);
                yield JsonSupport.MAPPER.convertValue(res, new TypeReference<>() {});
            }
            default -> throw new IllegalArgumentException("Unknown manage_stored_procedures action: " + action);
        };
    }
}
