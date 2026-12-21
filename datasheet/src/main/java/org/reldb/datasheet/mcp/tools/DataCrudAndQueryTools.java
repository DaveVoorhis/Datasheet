package org.reldb.datasheet.mcp.tools;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.PreconditionFailedException;
import org.reldb.datasheet.execution.GuardedMutationService;
import org.reldb.datasheet.execution.RowPrecondition;
import org.reldb.datasheet.mcp.McpServerContext;
import org.reldb.datasheet.mcp.McpServerContext.ToolExecutionException;
import org.reldb.datasheet.mcp.McpToolModule;
import org.reldb.datasheet.mcp.McpToolRegistry.ToolSpec;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.sdk.CellResponse;
import org.reldb.datasheet.sdk.QueryResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import static org.reldb.datasheet.mcp.JsonSchemaBuilder.arrayProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.enumProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.prop;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.readOnlyHints;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.schema;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.writeHints;
import static org.reldb.datasheet.mcp.McpArgs.optText;
import static org.reldb.datasheet.mcp.McpArgs.readObjectMap;
import static org.reldb.datasheet.mcp.McpArgs.readStringMap;
import static org.reldb.datasheet.mcp.McpArgs.requireText;

/**
 * MCP tools for querying, reading, hook-guarded CRUD mutations, SQL execution, and REST actions.
 */
@RequiredArgsConstructor
public class DataCrudAndQueryTools implements McpToolModule {

    private final McpServerContext ctx;

    @Override
    public void register(Consumer<ToolSpec> registrar) {
        registrar.accept(new ToolSpec(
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
                        Map.entry("sortDir", enumProp("Sort direction", List.of("ASC", "DESC"))),
                        Map.entry("filter", prop("string", "Case-insensitive substring filter applied across columns (or filterColumn)")),
                        Map.entry("filterColumn", prop("string", "Restrict filter to a single column name")),
                        Map.entry("queryParams", prop("object", "Optional extra query parameters (for REST or Git refs)")),
                        Map.entry("includeTotal", prop("boolean", "Compute total row count in pageInfo (default: true)"))
                ), List.of("datasourceId", "tableName")),
                readOnlyHints(),
                this::handleListRows));

        registrar.accept(new ToolSpec(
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

        registrar.accept(new ToolSpec(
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

        registrar.accept(new ToolSpec(
                "update_row",
                "Update Row (Hook-Guarded)",
                "Update one or more columns of an existing row by primary key through GuardedMutationService, enforcing all attached CellPlugin hooks (e.g. PriceGuardPlugin).",
                schema(Map.ofEntries(
                        Map.entry("datasourceId", prop("string", "Datasource ID")),
                        Map.entry("tableName", prop("string", "Table or virtual resource name")),
                        Map.entry("primaryKey", prop("string", "Primary key of the row to update")),
                        Map.entry("updates", prop("object", "Map of column name to new value")),
                        Map.entry("ifMatch", prop("string", "Optional strong row ETag from get_row/list_rows for optimistic concurrency control")),
                        Map.entry("expectedValues", prop("object", "Optional map of column names to expected current values for optimistic concurrency control")),
                        Map.entry("methodOverride", prop("string", "Optional HTTP method override for REST datasources (e.g. 'PUT')")),
                        Map.entry("txId", prop("string", "Optional 2PC transaction ID"))
                ), List.of("datasourceId", "tableName", "primaryKey", "updates")),
                writeHints(false),
                this::handleUpdateRow));

        registrar.accept(new ToolSpec(
                "delete_row",
                "Delete Row (Hook-Guarded)",
                "Delete a row by primary key through GuardedMutationService, enforcing all attached DELETE hooks.",
                schema(Map.of(
                        "datasourceId", prop("string", "Datasource ID"),
                        "tableName", prop("string", "Table or virtual resource name"),
                        "primaryKey", prop("string", "Primary key of the row to delete"),
                        "ifMatch", prop("string", "Optional strong row ETag from get_row/list_rows for optimistic concurrency control"),
                        "expectedValues", prop("object", "Optional map of column names to expected current values for optimistic concurrency control"),
                        "txId", prop("string", "Optional 2PC transaction ID")
                ), List.of("datasourceId", "tableName", "primaryKey")),
                writeHints(true),
                this::handleDeleteRow));

        registrar.accept(new ToolSpec(
                "query_sql",
                "Execute Parameterized SQL Query",
                "Execute a parameterized SELECT SQL query against a query-capable datasource (SQL datasource or linked ds:// datasource with allowQuery=true). Use '?' placeholders with 'params'.",
                schema(Map.of(
                        "datasourceId", prop("string", "SQL or query-enabled 'ds:<id>' datasource ID"),
                        "sql", prop("string", "Parameterized SQL SELECT query"),
                        "params", arrayProp("Optional positional parameter values matching '?' placeholders", Map.of())
                ), List.of("datasourceId", "sql")),
                readOnlyHints(),
                this::handleQuerySql));

        registrar.accept(new ToolSpec(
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

        GridDataProvider provider = ctx.getProviderRegistry().resolve(dsId);
        String canonical = provider.canonicalizeDatasourceId(dsId);
        ctx.requireTablePermission(canonical, tableName, "read");
        QueryResult result = provider.listRows(
                canonical, tableName, queryParams, limit, offset,
                cursor, sortBy, sortDir, filter, filterColumn, includeTotal);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("datasourceId", canonical);
        out.put("tableName", tableName);
        out.put("columns", result.getColumns());
        out.put("rows", result.getRows());
        out.put("rowEtags", HttpEtagSupport.strongRowEtags(result.getRows()));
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

        GridDataProvider provider = ctx.getProviderRegistry().resolve(dsId);
        String canonical = provider.canonicalizeDatasourceId(dsId);
        ctx.requireTablePermission(canonical, tableName, "read");
        Optional<Map<String, Object>> rowOpt = provider.findByPrimaryKey(canonical, tableName, pk);
        if (rowOpt.isEmpty()) {
            throw new IllegalArgumentException("Row not found for primary key: " + pk);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("datasourceId", canonical);
        out.put("tableName", tableName);
        out.put("primaryKey", pk);
        out.put("row", rowOpt.get());
        out.put("etag", HttpEtagSupport.strongEtagForRow(rowOpt.get()));
        return out;
    }

    private Map<String, Object> handleInsertRow(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String canonical = ctx.canonicalizeDatasourceId(dsId);
        String tableName = requireText(args, "tableName");
        ctx.requireTablePermission(canonical, tableName, "insert");
        Map<String, Object> values = readObjectMap(args, "values");
        if (values.isEmpty()) {
            throw new IllegalArgumentException("'values' must be a non-empty object");
        }
        String txId = optText(args, "txId");

        GuardedMutationService.MutationResult res = ctx.getMutationService().insertRow(canonical, tableName, values, txId);
        if (!res.approved()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("status", "REJECTED");
            if (res.rejectedColumn() != null) {
                details.put("column", res.rejectedColumn());
            }
            details.put("reason", res.rejectionReason());
            throw new ToolExecutionException("Insert rejected: " + res.rejectionReason(), details);
        }
        if (McpServerContext.shouldPersistCatalogMutation(canonical)) {
            ctx.getDatasheetManager().persistActive();
        }
        return Map.of("status", "APPROVED", "row", res.row());
    }

    private Map<String, Object> handleUpdateRow(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String canonical = ctx.canonicalizeDatasourceId(dsId);
        String tableName = requireText(args, "tableName");
        ctx.requireTablePermission(canonical, tableName, "update");
        String pk = requireText(args, "primaryKey");
        Map<String, Object> updates = readObjectMap(args, "updates");
        if (updates.isEmpty()) {
            throw new IllegalArgumentException("'updates' must be a non-empty object");
        }
        String methodOverride = optText(args, "methodOverride");
        String txId = optText(args, "txId");
        RowPrecondition precondition = buildPrecondition(args);

        GuardedMutationService.MutationResult res;
        try {
            res = ctx.getMutationService().updateRow(canonical, tableName, pk, updates, methodOverride, txId, precondition);
        } catch (PreconditionFailedException pfe) {
            throw buildPreconditionToolException(pfe);
        }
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
        if (McpServerContext.shouldPersistCatalogMutation(canonical)) {
            ctx.getDatasheetManager().persistActive();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "APPROVED");
        out.put("updated", res.affected());
        out.put("row", res.row());
        String etag = HttpEtagSupport.strongEtagForRow(res.row());
        if (etag != null) {
            out.put("etag", etag);
        }
        return out;
    }

    private Map<String, Object> handleDeleteRow(JsonNode args) throws Exception {
        String dsId = requireText(args, "datasourceId");
        String canonical = ctx.canonicalizeDatasourceId(dsId);
        String tableName = requireText(args, "tableName");
        ctx.requireTablePermission(canonical, tableName, "delete");
        String pk = requireText(args, "primaryKey");
        String txId = optText(args, "txId");
        RowPrecondition precondition = buildPrecondition(args);

        GuardedMutationService.MutationResult res;
        try {
            res = ctx.getMutationService().deleteRow(canonical, tableName, pk, txId, precondition);
        } catch (PreconditionFailedException pfe) {
            throw buildPreconditionToolException(pfe);
        }
        if (res.notFound()) {
            throw new IllegalArgumentException(res.rejectionReason());
        }
        if (!res.approved()) {
            throw new ToolExecutionException("Delete rejected: " + res.rejectionReason(),
                    Map.of("status", "REJECTED", "reason", res.rejectionReason()));
        }
        if (McpServerContext.shouldPersistCatalogMutation(canonical)) {
            ctx.getDatasheetManager().persistActive();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "APPROVED");
        out.put("deleted", res.affected());
        if (res.row() != null) {
            out.put("deletedRow", res.row());
        }
        return out;
    }

    private static RowPrecondition buildPrecondition(JsonNode args) {
        String ifMatch = optText(args, "ifMatch");
        Map<String, Object> expectedValues = readObjectMap(args, "expectedValues");
        return RowPrecondition.of(ifMatch, expectedValues);
    }

    private static ToolExecutionException buildPreconditionToolException(PreconditionFailedException pfe) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("code", "PRECONDITION_FAILED");
        details.put("status", pfe.getStatusCode());
        if (pfe.getCurrentEtag() != null) {
            details.put("currentEtag", pfe.getCurrentEtag());
        }
        if (pfe.getDetails() != null && !pfe.getDetails().isEmpty()) {
            details.putAll(pfe.getDetails());
        }
        return new ToolExecutionException("Precondition failed: " + pfe.getMessage(), details);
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
        GridDataProvider provider = ctx.getProviderRegistry().resolve(dsId);
        String canonical = provider.canonicalizeDatasourceId(dsId);
        ctx.requireTablePermission(canonical, "*", "read");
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
        String dsId = ctx.canonicalizeDatasourceId(requireText(args, "datasourceId"));
        String resourceName = optText(args, "resourceName");
        String actionName = requireText(args, "actionName");
        ctx.requireTablePermission(dsId, resourceName != null ? resourceName : actionName, "write");
        Map<String, String> pathParams = readStringMap(args, "pathParams");
        Map<String, String> queryParams = readStringMap(args, "queryParams");
        Object body = args.has("body") && !args.get("body").isNull()
                ? JsonSupport.MAPPER.convertValue(args.get("body"), Object.class)
                : null;
        String txId = optText(args, "txId");

        CellResponse response = ctx.getRestDataService().invokeAction(
                dsId, resourceName, actionName, pathParams, queryParams, body, txId);
        Map<String, Object> out = JsonSupport.MAPPER.convertValue(response, new TypeReference<>() {});
        if (!response.success()) {
            throw new ToolExecutionException(
                    "REST action failed with status " + response.statusCode() + ": " + response.error(), out);
        }
        return out;
    }
}
