package org.reldb.datasheet.mcp.tools;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.derived.DerivedDefinitionMode;
import org.reldb.datasheet.derived.DerivedDefinitionTranslator;
import org.reldb.datasheet.derived.DerivedGraphSpec;
import org.reldb.datasheet.derived.DerivedQbeSpec;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.mcp.McpServerContext;
import org.reldb.datasheet.mcp.McpToolModule;
import org.reldb.datasheet.mcp.McpToolRegistry.ToolSpec;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import static org.reldb.datasheet.mcp.JsonSchemaBuilder.enumProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.objectArrayProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.prop;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.readOnlyHints;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.schema;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.writeHints;
import static org.reldb.datasheet.mcp.McpArgs.optText;
import static org.reldb.datasheet.mcp.McpArgs.readObjectMap;
import static org.reldb.datasheet.mcp.McpArgs.requireText;

/**
 * MCP tools for creating, updating, translating, refreshing, and deleting derived Views.
 */
@RequiredArgsConstructor
public class DerivedViewTools implements McpToolModule {

    private final McpServerContext ctx;

    @Override
    public void register(Consumer<ToolSpec> registrar) {
        registrar.accept(new ToolSpec(
                "create_derived_datasource",
                "Create Derived View",
                "Create or preview a derived View ('views/<id>', URI 'ds://<cellId>/views/<id>') from existing datasources via SQL (SQL_QUERY / CROSS_SOURCE_SQL), relational Graph (GRAPH), or Query-by-Example (QBE). Supports live virtual or materialized (and optionally editable) SQLite snapshots.",
                schema(Map.ofEntries(
                        Map.entry("id", prop("string", "View name / ID (addressed under datasourceId='views', tableName='<id>', URI 'ds://<cellId>/views/<id>')")),
                        Map.entry("definitionMode", enumProp("Authoring mode (default: SQL)", List.of("SQL", "GRAPH", "QBE"))),
                        Map.entry("kind", enumProp("Derivation execution kind", List.of("SQL_QUERY", "CROSS_SOURCE_SQL"))),
                        Map.entry("sourceDatasourceId", prop("string", "Query-capable datasource ID for SQL_QUERY")),
                        Map.entry("inputs", objectArrayProp("Array of { alias, datasourceId, tableName, queryParams } inputs for CROSS_SOURCE_SQL")),
                        Map.entry("sql", prop("string", "Read-only SELECT / WITH / VALUES SQL query (optional if graph or qbe is supplied)")),
                        Map.entry("graph", prop("object", "Relational algebra graph spec { nodes, edges, outputNodeId } when definitionMode='GRAPH'")),
                        Map.entry("qbe", prop("object", "Query-by-Example spec { tables, computedColumns, conditionBox, distinct, limit } when definitionMode='QBE'")),
                        Map.entry("primaryKeyColumn", prop("string", "Optional primary key column name in result")),
                        Map.entry("materialized", prop("boolean", "Persist result as refreshable SQLite snapshot (default: false)")),
                        Map.entry("editable", prop("boolean", "Allow hook-guarded row edits when materialized (default: false)")),
                        Map.entry("readOnly", prop("boolean", "Force read-only (default: false)")),
                        Map.entry("description", prop("string", "Optional description")),
                        Map.entry("group", prop("string", "Optional hierarchical group path (e.g. 'Sales' or 'Sales/Invoicing')")),
                        Map.entry("parameters", objectArrayProp("Optional array of view parameters { name, type, label, description, required, defaultValue } referenced as :name in SQL/Graph/QBE")),
                        Map.entry("paramValues", prop("object", "Optional map of parameter values when previewing or materializing a parameterized view")),
                        Map.entry("previewOnly", prop("boolean", "If true, evaluate and return schema/sample rows without saving (default: false)"))
                ), List.of("id")),
                writeHints(false),
                this::handleCreateDerivedDatasource));

        registrar.accept(new ToolSpec(
                "update_derived_datasource",
                "Update Derived View",
                "Edit an existing View's query, relational graph, QBE definition, inputs, materialization, or editability flags.",
                schema(Map.ofEntries(
                        Map.entry("id", prop("string", "View name / ID")),
                        Map.entry("definitionMode", enumProp("Updated authoring mode", List.of("SQL", "GRAPH", "QBE"))),
                        Map.entry("kind", enumProp("Updated derivation kind", List.of("SQL_QUERY", "CROSS_SOURCE_SQL"))),
                        Map.entry("sourceDatasourceId", prop("string", "Updated sourceDatasourceId")),
                        Map.entry("inputs", objectArrayProp("Updated CROSS_SOURCE_SQL inputs")),
                        Map.entry("sql", prop("string", "Updated SELECT / WITH / VALUES SQL")),
                        Map.entry("graph", prop("object", "Updated relational algebra graph spec")),
                        Map.entry("qbe", prop("object", "Updated Query-by-Example spec")),
                        Map.entry("primaryKeyColumn", prop("string", "Updated primary key column")),
                        Map.entry("materialized", prop("boolean", "Toggle materialized SQLite persistence")),
                        Map.entry("editable", prop("boolean", "Toggle row editing when materialized")),
                        Map.entry("readOnly", prop("boolean", "Toggle readOnly")),
                        Map.entry("description", prop("string", "Updated description")),
                        Map.entry("group", prop("string", "Optional hierarchical group path (e.g. 'Sales' or 'Sales/Invoicing'; null/empty clears)")),
                        Map.entry("parameters", objectArrayProp("Updated array of view parameters { name, type, label, description, required, defaultValue }")),
                        Map.entry("paramValues", prop("object", "Optional map of parameter values for materialized refresh")),
                        Map.entry("newId", prop("string", "Optional new View name to rename this View and update references")),
                        Map.entry("refresh", prop("boolean", "Re-materialize immediately if materialized (default: true)"))
                ), List.of("id")),
                writeHints(false),
                this::handleUpdateDerivedDatasource));

        registrar.accept(new ToolSpec(
                "translate_derived_definition",
                "Translate Derived Definition Mode",
                "Convert a derived datasource definition interchangeably between SQL, relational Graph (GRAPH), and Query-by-Example (QBE).",
                schema(Map.ofEntries(
                        Map.entry("sourceMode", enumProp("Source definition mode", List.of("SQL", "GRAPH", "QBE"))),
                        Map.entry("targetMode", enumProp("Target definition mode", List.of("SQL", "GRAPH", "QBE"))),
                        Map.entry("kind", enumProp("Derivation kind", List.of("SQL_QUERY", "CROSS_SOURCE_SQL"))),
                        Map.entry("sourceDatasourceId", prop("string", "Source datasource ID for SQL_QUERY")),
                        Map.entry("inputs", objectArrayProp("CROSS_SOURCE_SQL inputs")),
                        Map.entry("sql", prop("string", "SQL query when sourceMode is SQL")),
                        Map.entry("graph", prop("object", "Relational graph spec when sourceMode is GRAPH")),
                        Map.entry("qbe", prop("object", "QBE spec when sourceMode is QBE"))
                ), List.of("sourceMode", "targetMode")),
                readOnlyHints(),
                this::handleTranslateDerivedDefinition));

        registrar.accept(new ToolSpec(
                "refresh_derived_datasource",
                "Refresh Derived Datasource",
                "Re-evaluate a derived datasource against its upstream sources and refresh its materialized SQLite table.",
                schema(Map.of(
                        "id", prop("string", "Derived datasource ID"),
                        "paramValues", prop("object", "Optional map of parameter values when refreshing a parameterized view")
                ), List.of("id")),
                writeHints(false),
                this::handleRefreshDerivedDatasource));

        registrar.accept(new ToolSpec(
                "delete_derived_datasource",
                "Delete Derived Datasource",
                "Delete a derived datasource definition and any materialized storage.",
                schema(Map.of(
                        "id", prop("string", "Derived datasource ID")
                ), List.of("id")),
                writeHints(true),
                this::handleDeleteDerivedDatasource));
    }

    private Map<String, Object> handleCreateDerivedDatasource(JsonNode args) throws Exception {
        boolean previewOnly = args.path("previewOnly").asBoolean(false);
        DerivedDatasourceConfig cfg = JsonSupport.MAPPER.convertValue(args, DerivedDatasourceConfig.class);
        Map<String, Object> paramValues = readObjectMap(args, "paramValues");
        if (previewOnly) {
            if (cfg.sourceDatasourceId() != null && !cfg.sourceDatasourceId().isBlank()) {
                ctx.requireTablePermission(cfg.sourceDatasourceId(), "*", "read");
            }
            if (cfg.inputs() != null) {
                for (DerivedDatasourceConfig.DerivedInput input : cfg.inputs()) {
                    if (input != null && input.datasourceId() != null) {
                        String tbl = (input.tableName() == null || input.tableName().isBlank()) ? "*" : input.tableName();
                        ctx.requireTablePermission(input.datasourceId(), tbl, "read");
                    }
                }
            }
            return ctx.getDerivedDataService().preview(cfg, paramValues);
        }
        ctx.requireResourcePermission(IamResourceType.VIEW, "*", IamAction.ALTER);
        ctx.getDerivedDataService().createOrUpdate(cfg, true, paramValues);
        ctx.getDatasheetManager().persistActive();
        Map<String, Object> out = new LinkedHashMap<>(
                DerivedDatasourceCatalog.summaryMap(ctx.getDerivedCatalog().findEntry(cfg.id()).orElseThrow()));
        out.put("status", "created");
        return out;
    }

    private Map<String, Object> handleUpdateDerivedDatasource(JsonNode args) throws Exception {
        String id = requireText(args, "id");
        ctx.requireResourcePermission(IamResourceType.VIEW, DerivedDatasourceConfig.normalizeId(id), IamAction.ALTER);
        DerivedDatasourceConfig existing = ctx.getDerivedCatalog().get(id);

        DerivedDatasourceConfig.DerivationKind kind = optText(args, "kind") != null
                ? DerivedDatasourceConfig.DerivationKind.valueOf(optText(args, "kind").toUpperCase(Locale.ROOT))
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
        String group = args.has("group") ? optText(args, "group") : existing.group();
        DerivedDefinitionMode defMode = optText(args, "definitionMode") != null
                ? DerivedDefinitionMode.valueOf(optText(args, "definitionMode").toUpperCase(Locale.ROOT))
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
                defMode, graph, qbe, parameters, group);
        ctx.getDerivedDataService().createOrUpdate(updated, refresh, paramValues);
        String newId = optText(args, "newId");
        if (newId != null && !DerivedDatasourceConfig.normalizeId(newId).equals(updated.id())) {
            Map<String, Object> renameRes = ctx.getDatasheetManager().renameDatasource("VIEW", updated.id(), newId);
            String finalViewId = String.valueOf(renameRes.get("bareNewId"));
            if (ctx.getIamService() != null) {
                ctx.getIamService().renameResourcePermissions(
                        ctx.getDatasheetManager().getActiveId(), IamResourceType.VIEW, updated.id(), finalViewId);
            }
            Map<String, Object> out = new LinkedHashMap<>(
                    DerivedDatasourceCatalog.summaryMap(ctx.getDerivedCatalog().findEntry(finalViewId).orElseThrow()));
            out.put("status", "renamed");
            out.put("oldId", renameRes.get("oldId"));
            out.put("newId", renameRes.get("newId"));
            out.put("updatedReferences", renameRes.get("updatedReferences"));
            return out;
        }
        ctx.getDatasheetManager().persistActive();

        Map<String, Object> out = new LinkedHashMap<>(
                DerivedDatasourceCatalog.summaryMap(ctx.getDerivedCatalog().findEntry(updated.id()).orElseThrow()));
        out.put("status", "updated");
        return out;
    }

    private Map<String, Object> handleTranslateDerivedDefinition(JsonNode args) {
        DerivedDefinitionMode sourceMode = optText(args, "sourceMode") != null
                ? DerivedDefinitionMode.valueOf(optText(args, "sourceMode").toUpperCase(Locale.ROOT))
                : DerivedDefinitionMode.SQL;
        DerivedDefinitionMode targetMode = optText(args, "targetMode") != null
                ? DerivedDefinitionMode.valueOf(optText(args, "targetMode").toUpperCase(Locale.ROOT))
                : sourceMode;
        DerivedDatasourceConfig.DerivationKind kind = optText(args, "kind") != null
                ? DerivedDatasourceConfig.DerivationKind.valueOf(optText(args, "kind").toUpperCase(Locale.ROOT))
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

        DerivedDefinitionTranslator.TranslationResult res = ctx.getDerivedDataService().translateDefinition(
                sourceMode, targetMode, kind, sourceDatasourceId, inputs, sql, graph, qbe);
        return JsonSupport.MAPPER.convertValue(res, new TypeReference<>() {});
    }

    private Map<String, Object> handleRefreshDerivedDatasource(JsonNode args) throws Exception {
        String id = requireText(args, "id");
        ctx.requireResourcePermission(IamResourceType.VIEW, DerivedDatasourceConfig.normalizeId(id), IamAction.WRITE);
        Map<String, Object> paramValues = readObjectMap(args, "paramValues");
        DerivedDatasourceCatalog.Entry entry = ctx.getDerivedDataService().refresh(id, paramValues);
        ctx.getDatasheetManager().persistActive();
        Map<String, Object> out = new LinkedHashMap<>(DerivedDatasourceCatalog.summaryMap(entry));
        out.put("status", "refreshed");
        return out;
    }

    private Map<String, Object> handleDeleteDerivedDatasource(JsonNode args) {
        String id = requireText(args, "id");
        String normId = DerivedDatasourceConfig.normalizeId(id);
        ctx.requireResourcePermission(IamResourceType.VIEW, normId, IamAction.DELETE);
        if (!ctx.getDerivedDataService().delete(id)) {
            throw new IllegalArgumentException("Derived datasource not found: " + id);
        }
        if (ctx.getIamService() != null) {
            ctx.getIamService().cleanupDeletedResourcePermissions(
                    ctx.getDatasheetManager().getActiveId(), IamResourceType.VIEW, normId);
        }
        ctx.getDatasheetManager().persistActive();
        return Map.of("status", "deleted", "id", normId);
    }
}
