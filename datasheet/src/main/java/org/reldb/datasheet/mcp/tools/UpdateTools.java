package org.reldb.datasheet.mcp.tools;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.mcp.McpServerContext;
import org.reldb.datasheet.mcp.McpToolModule;
import org.reldb.datasheet.mcp.McpToolRegistry.ToolSpec;
import org.reldb.datasheet.update.MissingUpdateParametersException;
import org.reldb.datasheet.update.UpdateConfig;
import org.reldb.datasheet.update.UpdateExecutionResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import static org.reldb.datasheet.mcp.JsonSchemaBuilder.enumProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.prop;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.readOnlyHints;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.schema;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.writeHints;
import static org.reldb.datasheet.mcp.McpArgs.optText;
import static org.reldb.datasheet.mcp.McpArgs.readObjectMap;
import static org.reldb.datasheet.mcp.McpArgs.requireText;

/**
 * MCP tools for listing, creating, updating, executing (with dry-run preview), and deleting declarative Updates.
 */
@RequiredArgsConstructor
public class UpdateTools implements McpToolModule {

    private final McpServerContext ctx;

    @Override
    public void register(Consumer<ToolSpec> registrar) {
        registrar.accept(new ToolSpec(
                "list_updates",
                "List Updates",
                "List all Updates ('updates/<id>', URI 'ds://<cellId>/updates/<id>') in the active Datasheet.",
                schema(Map.of(), List.of()),
                readOnlyHints(),
                this::handleListUpdates));

        registrar.accept(new ToolSpec(
                "create_update",
                "Create Update",
                "Create or dry-run preview a declarative Update that reads rows from any source datasource (SQL, REST, linked ds://, Programmatic, File, Git, View, or System) and performs INSERT, MERGE, or DELETE against a writeable target datasource. Use a View to filter, transform, join, or parameterize input rows.",
                schema(Map.ofEntries(
                        Map.entry("id", prop("string", "Update name / ID (URI 'ds://<cellId>/updates/<id>')")),
                        Map.entry("operation", enumProp("Mutation operation", List.of("INSERT", "MERGE", "DELETE"))),
                        Map.entry("sourceDatasourceId", prop("string", "Source datasource ID (e.g. 'views', 'inventory', 'file:staging', 'prog:work-notes')")),
                        Map.entry("sourceTableName", prop("string", "Source table or View name")),
                        Map.entry("sourceParams", prop("object", "Optional map of default/bound parameter values for a parameterized source View")),
                        Map.entry("targetDatasourceId", prop("string", "Writeable target datasource ID")),
                        Map.entry("targetTableName", prop("string", "Target table name")),
                        Map.entry("columnMappings", prop("object", "Optional map of inputColumn -> targetColumn")),
                        Map.entry("keyColumns", prop("object", "Optional array of input key column names for MERGE/DELETE")),
                        Map.entry("continueOnError", prop("boolean", "Continue applying remaining rows after a row error instead of rolling back (default: false)")),
                        Map.entry("group", prop("string", "Optional hierarchical group path (e.g. 'Sales' or 'Sales/Invoicing')")),
                        Map.entry("description", prop("string", "Optional description")),
                        Map.entry("paramValues", prop("object", "Optional map of runtime parameter values when previewOnly=true")),
                        Map.entry("previewOnly", prop("boolean", "If true, dry-run preview without saving or mutating target (default: false)"))
                ), List.of("id", "operation", "sourceDatasourceId", "sourceTableName", "targetDatasourceId", "targetTableName")),
                writeHints(false),
                this::handleCreateUpdate));

        registrar.accept(new ToolSpec(
                "update_update",
                "Update Update Definition",
                "Edit an existing Update's operation, source, sourceParams, target, mappings, keyColumns, error policy, group, description, or rename it via newId.",
                schema(Map.ofEntries(
                        Map.entry("id", prop("string", "Update name / ID")),
                        Map.entry("operation", enumProp("Updated operation", List.of("INSERT", "MERGE", "DELETE"))),
                        Map.entry("sourceDatasourceId", prop("string", "Updated source datasource ID")),
                        Map.entry("sourceTableName", prop("string", "Updated source table or View name")),
                        Map.entry("sourceParams", prop("object", "Updated default/bound parameter values for the source View")),
                        Map.entry("targetDatasourceId", prop("string", "Updated target datasource ID")),
                        Map.entry("targetTableName", prop("string", "Updated target table name")),
                        Map.entry("columnMappings", prop("object", "Updated map of inputColumn -> targetColumn")),
                        Map.entry("keyColumns", prop("object", "Updated array of key column names")),
                        Map.entry("continueOnError", prop("boolean", "Updated continueOnError flag")),
                        Map.entry("group", prop("string", "Optional hierarchical group path (e.g. 'Sales' or 'Sales/Invoicing')")),
                        Map.entry("description", prop("string", "Updated description")),
                        Map.entry("newId", prop("string", "Optional new Update name to rename this Update"))
                ), List.of("id")),
                writeHints(false),
                this::handleUpdateUpdate));

        registrar.accept(new ToolSpec(
                "execute_update",
                "Execute Update",
                "Dry-run preview or execute a saved Update against its writeable target datasource.",
                schema(Map.of(
                        "id", prop("string", "Update name / ID"),
                        "paramValues", prop("object", "Optional map of runtime parameter values for a parameterized source View"),
                        "dryRun", prop("boolean", "If true, simulate without mutating the target (default: false)"),
                        "continueOnError", prop("boolean", "Override continueOnError policy for this execution"),
                        "transactionId", prop("string", "Optional ambient transaction branch ID")
                ), List.of("id")),
                writeHints(false),
                this::handleExecuteUpdate));

        registrar.accept(new ToolSpec(
                "delete_update",
                "Delete Update",
                "Delete an Update definition from the active Datasheet.",
                schema(Map.of(
                        "id", prop("string", "Update name / ID")
                ), List.of("id")),
                writeHints(true),
                this::handleDeleteUpdate));
    }

    private Map<String, Object> handleListUpdates(JsonNode args) {
        List<Map<String, Object>> updates = (ctx.getUpdateService() != null
                ? ctx.getUpdateService().listSummaries()
                : ctx.getUpdateCatalog().listSummaries()).stream()
                .filter(u -> ctx.canReadResource(IamResourceType.UPDATE, String.valueOf(u.get("id"))))
                .toList();
        return Map.of(
                "datasourceId", UpdateConfig.DATASOURCE_ID,
                "updates", updates);
    }

    private Map<String, Object> handleCreateUpdate(JsonNode args) throws Exception {
        boolean previewOnly = args.path("previewOnly").asBoolean(false);
        UpdateConfig cfg = JsonSupport.MAPPER.convertValue(args, UpdateConfig.class);
        Map<String, Object> paramValues = readObjectMap(args, "paramValues");
        if (previewOnly) {
            ctx.requireNotExplicitlyDenied(IamResourceType.UPDATE, "*", IamAction.READ);
            try {
                UpdateExecutionResult res = ctx.getUpdateService().preview(cfg, paramValues);
                return JsonSupport.MAPPER.convertValue(res, new TypeReference<>() {});
            } catch (MissingUpdateParametersException e) {
                throw missingParamsError(e);
            }
        }
        ctx.requireResourcePermission(IamResourceType.UPDATE, "*", IamAction.ALTER);
        UpdateConfig saved = ctx.getUpdateService().createOrUpdate(cfg);
        ctx.getDatasheetManager().clearRenameRecord("UPDATE", saved.id());
        ctx.getDatasheetManager().persistActive();
        Map<String, Object> out = new LinkedHashMap<>(
                ctx.getUpdateService().summaryMap(ctx.getUpdateCatalog().findEntry(saved.id()).orElseThrow()));
        out.put("status", "created");
        return out;
    }

    private Map<String, Object> handleUpdateUpdate(JsonNode args) throws Exception {
        String id = requireText(args, "id");
        ctx.requireResourcePermission(IamResourceType.UPDATE, UpdateConfig.normalizeId(id), IamAction.ALTER);
        UpdateConfig existing = ctx.getUpdateCatalog().get(id);

        UpdateConfig.UpdateOperation operation = optText(args, "operation") != null
                ? UpdateConfig.UpdateOperation.valueOf(optText(args, "operation").toUpperCase(Locale.ROOT))
                : existing.operation();
        String sourceDatasourceId = optText(args, "sourceDatasourceId") != null
                ? optText(args, "sourceDatasourceId")
                : existing.sourceDatasourceId();
        String sourceTableName = optText(args, "sourceTableName") != null
                ? optText(args, "sourceTableName")
                : existing.sourceTableName();
        Map<String, String> sourceParams = args.has("sourceParams")
                ? (args.get("sourceParams").isNull()
                        ? Map.of()
                        : JsonSupport.MAPPER.convertValue(args.get("sourceParams"), new TypeReference<>() {}))
                : existing.sourceParams();
        String targetDatasourceId = optText(args, "targetDatasourceId") != null
                ? optText(args, "targetDatasourceId")
                : existing.targetDatasourceId();
        String targetTableName = optText(args, "targetTableName") != null
                ? optText(args, "targetTableName")
                : existing.targetTableName();
        Map<String, String> columnMappings = args.has("columnMappings")
                ? (args.get("columnMappings").isNull()
                        ? Map.of()
                        : JsonSupport.MAPPER.convertValue(args.get("columnMappings"), new TypeReference<>() {}))
                : existing.columnMappings();
        List<String> keyColumns = args.has("keyColumns")
                ? (args.get("keyColumns").isNull()
                        ? List.of()
                        : JsonSupport.MAPPER.convertValue(args.get("keyColumns"), new TypeReference<>() {}))
                : existing.keyColumns();
        boolean continueOnError = args.has("continueOnError")
                ? args.get("continueOnError").asBoolean()
                : existing.continueOnError();
        String description = args.has("description") ? optText(args, "description") : existing.description();
        String group = args.has("group") ? optText(args, "group") : existing.group();

        UpdateConfig updated = new UpdateConfig(
                existing.id(), operation, sourceDatasourceId, sourceTableName, sourceParams,
                targetDatasourceId, targetTableName, columnMappings, keyColumns, continueOnError, description, group);
        ctx.getUpdateService().createOrUpdate(updated);

        String newId = optText(args, "newId");
        if (newId != null && !UpdateConfig.normalizeId(newId).equals(updated.id())) {
            Map<String, Object> renameRes = ctx.getDatasheetManager().renameDatasource("UPDATE", updated.id(), newId);
            String finalId = String.valueOf(renameRes.get("bareNewId"));
            if (ctx.getIamService() != null) {
                ctx.getIamService().renameResourcePermissions(
                        ctx.getDatasheetManager().getActiveId(), IamResourceType.UPDATE, updated.id(), finalId);
            }
            Map<String, Object> out = new LinkedHashMap<>(
                    ctx.getUpdateService().summaryMap(ctx.getUpdateCatalog().findEntry(finalId).orElseThrow()));
            out.put("status", "renamed");
            out.put("oldId", renameRes.get("oldId"));
            out.put("newId", renameRes.get("newId"));
            out.put("updatedReferences", renameRes.get("updatedReferences"));
            return out;
        }
        ctx.getDatasheetManager().persistActive();

        Map<String, Object> out = new LinkedHashMap<>(
                ctx.getUpdateService().summaryMap(ctx.getUpdateCatalog().findEntry(updated.id()).orElseThrow()));
        out.put("status", "updated");
        return out;
    }

    private Map<String, Object> handleExecuteUpdate(JsonNode args) throws Exception {
        String id = requireText(args, "id");
        Map<String, Object> paramValues = readObjectMap(args, "paramValues");
        boolean dryRun = args.path("dryRun").asBoolean(false);
        ctx.requireNotExplicitlyDenied(IamResourceType.UPDATE, UpdateConfig.normalizeId(id), dryRun ? IamAction.READ : IamAction.WRITE);
        Boolean continueOnError = args.has("continueOnError") && args.get("continueOnError").isBoolean()
                ? args.get("continueOnError").asBoolean()
                : null;
        String txId = optText(args, "transactionId");
        try {
            UpdateExecutionResult result = ctx.getUpdateService().execute(id, paramValues, dryRun, continueOnError, txId);
            return JsonSupport.MAPPER.convertValue(result, new TypeReference<>() {});
        } catch (MissingUpdateParametersException e) {
            throw missingParamsError(e);
        }
    }

    private Map<String, Object> handleDeleteUpdate(JsonNode args) {
        String id = requireText(args, "id");
        String normId = UpdateConfig.normalizeId(id);
        ctx.requireResourcePermission(IamResourceType.UPDATE, normId, IamAction.DELETE);
        if (!ctx.getUpdateService().delete(id)) {
            throw new IllegalArgumentException("Update not found: " + id);
        }
        if (ctx.getIamService() != null) {
            ctx.getIamService().cleanupDeletedResourcePermissions(
                    ctx.getDatasheetManager().getActiveId(), IamResourceType.UPDATE, normId);
        }
        ctx.getDatasheetManager().persistActive();
        return Map.of("status", "deleted", "id", normId);
    }

    private static McpServerContext.ToolExecutionException missingParamsError(MissingUpdateParametersException e) {
        return new McpServerContext.ToolExecutionException(e.getMessage(), Map.of(
                "code", "MISSING_UPDATE_PARAMETERS",
                "updateId", e.getUpdateId(),
                "missingParameters", e.getMissingParameters(),
                "parameters", e.getParameters()));
    }
}
