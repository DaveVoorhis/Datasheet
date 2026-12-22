package org.reldb.datasheet.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.form.EndpointFormGenerator;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormWriteTarget;
import org.reldb.datasheet.form.SubformQueryService;
import org.reldb.datasheet.form.SubformRef;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.mcp.McpArgs;
import org.reldb.datasheet.mcp.McpServerContext;
import org.reldb.datasheet.mcp.McpToolModule;
import org.reldb.datasheet.mcp.McpToolRegistry.ToolSpec;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.rest.RestActionMapping;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.rest.RestDatasourceConfig;
import org.reldb.datasheet.sdk.FormEventRequest;
import org.reldb.datasheet.sdk.FormEventResponse;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.reldb.datasheet.mcp.JsonSchemaBuilder.enumProp;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.prop;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.schema;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.writeHints;
import static org.reldb.datasheet.mcp.McpArgs.optText;
import static org.reldb.datasheet.mcp.McpArgs.readObjectMap;
import static org.reldb.datasheet.mcp.McpArgs.requireText;

/**
 * MCP tool for managing Datasheet forms, subforms, code-behind events/scaffolding, and form record writes.
 */
@RequiredArgsConstructor
public class FormTools implements McpToolModule {

    private static final Set<String> UPDATE_IGNORED_KEYS = Set.of("action", "newId", "definition", "overwrite");

    private final McpServerContext ctx;

    @Override
    public void register(Consumer<ToolSpec> registrar) {
        registrar.accept(new ToolSpec(
                "manage_form",
                "Manage Forms",
                "List, get, create, update, duplicate, rename, delete, generate forms, inspect related FK tables, query subforms, suggest View write targets, list/invoke/scaffold code-behind plugins, or save/delete form records.",
                schema(Map.ofEntries(
                        Map.entry("action", enumProp("Form operation to perform", List.of(
                                "list", "get", "create", "update", "duplicate", "rename", "delete",
                                "generate_from_table", "generate_from_endpoint", "related_tables", "query_subform",
                                "suggest_write_targets", "list_code_behind_plugins",
                                "invoke_event", "scaffold_code_behind", "save_record", "delete_record"))),
                        Map.entry("id", prop("string", "Form ID (or View name for suggest_write_targets)")),
                        Map.entry("newId", prop("string", "Target form ID for duplicate or rename")),
                        Map.entry("title", prop("string", "Form title (optional for create/duplicate/generate_from_table/generate_from_endpoint)")),
                        Map.entry("group", prop("string", "Optional hierarchical group path (e.g. 'Sales' or 'Sales/Invoicing')")),
                        Map.entry("definition", prop("object", "Full or partial FormDefinition JSON object (for create/update)")),
                        Map.entry("datasourceId", prop("string", "Source datasource ID for generate_from_table or related_tables")),
                        Map.entry("tableName", prop("string", "Source table or View name for generate_from_table / related_tables / suggest_write_targets")),
                        Map.entry("endpointId", prop("string", "Hosted endpoint ID for generate_from_endpoint")),
                        Map.entry("restId", prop("string", "External REST datasource ID for generate_from_endpoint")),
                        Map.entry("operationName", prop("string", "External REST operation name for generate_from_endpoint")),
                        Map.entry("initialValues", prop("object", "Optional initial field values for generate_from_endpoint")),
                        Map.entry("parentFormId", prop("string", "Parent form ID (for query_subform)")),
                        Map.entry("parentDatasourceId", prop("string", "Parent datasource ID (for query_subform)")),
                        Map.entry("parentTableName", prop("string", "Parent table or View name (for query_subform)")),
                        Map.entry("childDatasourceId", prop("string", "Optional child datasource filter for related_tables")),
                        Map.entry("childTableName", prop("string", "Optional child table filter for related_tables")),
                        Map.entry("subform", prop("object", "Inline SubformRef definition (for query_subform)")),
                        Map.entry("subformFormId", prop("string", "Subform formId inside parent form (for query_subform)")),
                        Map.entry("rowIndex", prop("integer", "Subform cell rowIndex inside parent form (for query_subform)")),
                        Map.entry("columnIndex", prop("integer", "Subform cell columnIndex inside parent form (for query_subform)")),
                        Map.entry("parentValues", prop("object", "Parent record values (for query_subform)")),
                        Map.entry("limit", prop("integer", "Max rows to return (for query_subform)")),
                        Map.entry("offset", prop("integer", "Row offset (for query_subform)")),
                        Map.entry("layout", enumProp("Generated form layout (default: TABLE_2COL)",
                                List.of("TABLE_2COL", "COMPACT_2COL", "STACKED_1COL"))),
                        Map.entry("includeWriteTargets", prop("boolean", "Auto-detect writeTargets when generating from a View (default: true)")),
                        Map.entry("save", prop("boolean", "Whether generate_from_table saves the generated form (default: true)")),
                        Map.entry("overwrite", prop("boolean", "Overwrite existing form on create or generate_from_table")),
                        Map.entry("force", prop("boolean", "Force delete even if referenced as a subform")),
                        Map.entry("eventType", prop("string", "Code-behind eventType (FORM_OPEN, RECORD_CURRENT, FIELD_CHANGE, WIDGET_CLICK, BEFORE_SAVE, etc.)")),
                        Map.entry("widgetId", prop("string", "Target widgetId for code-behind event")),
                        Map.entry("fieldName", prop("string", "Target fieldName for code-behind event")),
                        Map.entry("handlerName", prop("string", "Explicit VBA-style handler method name")),
                        Map.entry("values", prop("object", "Current form record values (for invoke_event/save_record/delete_record)")),
                        Map.entry("originalValues", prop("object", "Baseline record values before edits")),
                        Map.entry("viewParams", prop("object", "Bound View parameter values")),
                        Map.entry("primaryKey", prop("string", "Primary key value for record save/delete/event")),
                        Map.entry("isNewRecord", prop("boolean", "Whether the form record is new (for save_record/invoke_event/query_subform)")),
                        Map.entry("txId", prop("string", "Optional 2PC transaction ID for save_record/delete_record")),
                        Map.entry("language", enumProp("Code-behind language for scaffold_code_behind", List.of("java", "python", "js"))),
                        Map.entry("pluginName", prop("string", "Code-behind plugin name")),
                        Map.entry("gitRepo", prop("string", "Git repository name for scaffold_code_behind")),
                        Map.entry("filePath", prop("string", "Target file path in Git repo for scaffold_code_behind")),
                        Map.entry("commitToGit", prop("boolean", "Commit scaffolded code-behind to Git repo")),
                        Map.entry("buildArtifact", prop("boolean", "Compile/load scaffolded artifact after committing"))
                ), List.of("action")),
                writeHints(true),
                this::handleManageForm));
    }

    private Map<String, Object> handleManageForm(JsonNode args) throws Exception {
        var formService = ctx.getFormService();
        if (formService == null) {
            throw new IllegalStateException("FormService is not initialized");
        }
        String action = requireText(args, "action").trim().toLowerCase(Locale.ROOT);
        return switch (action) {
            case "list" -> Map.of("forms", formService.listForms().stream()
                    .filter(f -> ctx.canReadResource(IamResourceType.FORM, f.id()))
                    .toList());
            case "get" -> {
                String id = requireText(args, "id");
                ctx.requireResourcePermission(IamResourceType.FORM, FormDefinition.normalizeId(id), IamAction.READ);
                yield Map.of("form", formService.getForm(id));
            }
            case "create" -> {
                ctx.requireResourcePermission(IamResourceType.FORM, "*", IamAction.ALTER);
                JsonNode defNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                FormDefinition incoming = JsonSupport.MAPPER.treeToValue(defNode, FormDefinition.class);
                boolean overwrite = args.path("overwrite").asBoolean(false);
                if (formService.findForm(incoming.id()).isPresent() && !overwrite) {
                    throw new IllegalArgumentException("Form already exists: " + incoming.id());
                }
                FormDefinition saved = formService.saveForm(incoming);
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "created", "form", saved);
            }
            case "update" -> {
                String id = requireText(args, "id");
                FormDefinition existing = formService.getForm(id);
                ctx.requireResourcePermission(IamResourceType.FORM, existing.id(), IamAction.ALTER);
                JsonNode defNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                ObjectNode merged = McpArgs.mergePatch(
                        JsonSupport.MAPPER.valueToTree(existing), defNode, UPDATE_IGNORED_KEYS);
                merged.put("id", existing.id());
                FormDefinition incoming = JsonSupport.MAPPER.treeToValue(merged, FormDefinition.class);
                FormDefinition saved = formService.saveForm(incoming);
                String newId = optText(args, "newId");
                if (newId != null && !FormDefinition.normalizeId(newId).equals(saved.id())) {
                    String oldId = saved.id();
                    saved = formService.renameForm(oldId, newId);
                    if (ctx.getIamService() != null) {
                        ctx.getIamService().renameResourcePermissions(
                                ctx.getDatasheetManager().getActiveId(), IamResourceType.FORM, oldId, saved.id());
                    }
                }
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "updated", "form", saved);
            }
            case "duplicate" -> {
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                ctx.requireResourcePermission(IamResourceType.FORM, FormDefinition.normalizeId(id), IamAction.READ);
                ctx.requireResourcePermission(IamResourceType.FORM, "*", IamAction.ALTER);
                String title = optText(args, "title");
                FormDefinition duplicated = formService.duplicateForm(id, newId, title);
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "created", "form", duplicated);
            }
            case "rename" -> {
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                String normOld = FormDefinition.normalizeId(id);
                ctx.requireResourcePermission(IamResourceType.FORM, normOld, IamAction.ALTER);
                FormDefinition renamed = formService.renameForm(id, newId);
                if (ctx.getIamService() != null) {
                    ctx.getIamService().renameResourcePermissions(
                            ctx.getDatasheetManager().getActiveId(), IamResourceType.FORM, normOld, renamed.id());
                }
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "renamed", "form", renamed);
            }
            case "delete" -> {
                String id = requireText(args, "id");
                String normId = FormDefinition.normalizeId(id);
                ctx.requireResourcePermission(IamResourceType.FORM, normId, IamAction.DELETE);
                boolean force = args.path("force").asBoolean(false);
                boolean deleted = formService.deleteForm(id, force);
                if (!deleted) {
                    throw new IllegalArgumentException("Unknown form: " + id);
                }
                if (ctx.getIamService() != null) {
                    ctx.getIamService().cleanupDeletedResourcePermissions(
                            ctx.getDatasheetManager().getActiveId(), IamResourceType.FORM, normId);
                }
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "deleted", "id", normId);
            }
            case "generate_from_table" -> {
                String dsId = requireText(args, "datasourceId");
                String tableName = requireText(args, "tableName");
                GridDataProvider provider = ctx.getProviderRegistry().resolve(dsId);
                String canonicalDs = provider.canonicalizeDatasourceId(dsId);
                ctx.requireTablePermission(canonicalDs, tableName, "read");
                TableMetadata schema = ctx.enrichSchema(provider.inspectTable(canonicalDs, tableName));
                List<FormWriteTarget> writeTargets = List.of();
                boolean includeTargets = !args.has("includeWriteTargets") || args.get("includeWriteTargets").asBoolean(true);
                var formViewWriteService = ctx.getFormViewWriteService();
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
                String reqGroup = optText(args, "group");
                if (reqGroup != null) {
                    generated = generated.withGroup(reqGroup);
                }
                if (!save) {
                    yield Map.of("status", "generated", "form", generated);
                }
                ctx.requireResourcePermission(IamResourceType.FORM, "*", IamAction.ALTER);
                if (formService.findForm(generated.id()).isPresent() && !overwrite) {
                    throw new IllegalArgumentException("Form already exists: " + generated.id());
                }
                FormDefinition saved = formService.saveForm(generated);
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "created", "form", saved);
            }
            case "generate_from_endpoint" -> {
                String endpointId = optText(args, "endpointId");
                String operationName = optText(args, "operationName");
                EndpointFormGenerator.EndpointFormDescriptor descriptor;
                if (endpointId != null && !endpointId.isBlank()) {
                    EndpointDefinition ep = ctx.getEndpointRegistry().findById(endpointId.trim())
                            .orElseThrow(() -> new IllegalArgumentException("Endpoint not found: " + endpointId));
                    TableMetadata tableMeta = null;
                    if (ep.handlerKind() == EndpointDefinition.HandlerKind.TABLE_RESOURCE
                            && ep.datasourceId() != null && !ep.datasourceId().isBlank()
                            && ep.tableName() != null && !ep.tableName().isBlank()) {
                        try {
                            ctx.requireTablePermission(ep.datasourceId(), ep.tableName(), "read");
                            GridDataProvider provider = ctx.getProviderRegistry().resolve(ep.datasourceId());
                            String canonicalDs = provider.canonicalizeDatasourceId(ep.datasourceId());
                            tableMeta = ctx.enrichSchema(provider.inspectTable(canonicalDs, ep.tableName()));
                        } catch (Exception ignored) {
                            // Proceed without table metadata enrichment
                        }
                    }
                    descriptor = EndpointFormGenerator.describeHostedEndpoint(ep, tableMeta);
                } else if (operationName != null && !operationName.isBlank()) {
                    String rawRestId = optText(args, "restId");
                    if (rawRestId == null || rawRestId.isBlank()) {
                        rawRestId = requireText(args, "datasourceId");
                    }
                    String normRestId = RestDatasourceCatalog.normalizeId(rawRestId);
                    ctx.requireTablePermission("rest:" + normRestId, "Operations", "read");
                    RestDatasourceConfig cfg = ctx.getRestCatalog().get(normRestId);
                    RestActionMapping op = ctx.getRestDataService().findOperation(normRestId, operationName)
                            .orElseThrow(() -> new IllegalArgumentException(
                                    "REST operation '" + operationName + "' not found on rest:" + normRestId));
                    descriptor = EndpointFormGenerator.describeRestOperation(
                            cfg, ctx.getRestCatalog().resolveDisplayBaseUrl(cfg.baseUrl()), op);
                } else {
                    throw new IllegalArgumentException("Provide either 'endpointId' or 'restId' + 'operationName'");
                }
                String id = optText(args, "id");
                String title = optText(args, "title");
                String layout = optText(args, "layout");
                boolean save = !args.has("save") || args.get("save").asBoolean(true);
                boolean overwrite = args.path("overwrite").asBoolean(false);
                Map<String, Object> initialValues = readObjectMap(args, "initialValues");
                FormDefinition generated = formService.generateFromEndpoint(descriptor, id, title, layout, initialValues);
                String reqGroup = optText(args, "group");
                if (reqGroup != null) {
                    generated = generated.withGroup(reqGroup);
                }
                if (!save) {
                    yield Map.of("status", "generated", "form", generated, "descriptor", descriptor);
                }
                ctx.requireResourcePermission(IamResourceType.FORM, "*", IamAction.ALTER);
                if (formService.findForm(generated.id()).isPresent() && !overwrite) {
                    throw new IllegalArgumentException("Form already exists: " + generated.id());
                }
                FormDefinition saved = formService.saveForm(generated);
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "created", "form", saved, "descriptor", descriptor);
            }
            case "related_tables" -> {
                var subformQueryService = ctx.getSubformQueryService();
                if (subformQueryService == null) {
                    throw new IllegalStateException("SubformQueryService is not initialized");
                }
                String dsId = requireText(args, "datasourceId");
                String tableName = requireText(args, "tableName");
                ctx.requireTablePermission(dsId, tableName, "read");
                yield subformQueryService.discoverRelationships(
                        dsId, tableName, optText(args, "childDatasourceId"), optText(args, "childTableName"));
            }
            case "query_subform" -> {
                var subformQueryService = ctx.getSubformQueryService();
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
                if (pDsId != null && pTable != null) {
                    ctx.requireTablePermission(pDsId, pTable, "read");
                } else if (pFormId != null) {
                    FormDefinition parent = formService.getForm(pFormId);
                    if (parent.datasourceId() != null && parent.tableName() != null) {
                        ctx.requireTablePermission(parent.datasourceId(), parent.tableName(), "read");
                    }
                }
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
                var formViewWriteService = ctx.getFormViewWriteService();
                if (formViewWriteService == null) {
                    throw new IllegalStateException("FormViewWriteService is not initialized");
                }
                String viewId = optText(args, "tableName");
                if (viewId == null) {
                    viewId = requireText(args, "id");
                }
                ctx.requireTablePermission(DerivedDatasourceConfig.DATASOURCE_ID, viewId, "read");
                yield formViewWriteService.suggestWriteTargetsForView(viewId);
            }
            case "list_code_behind_plugins" -> {
                var formCodeBehindService = ctx.getFormCodeBehindService();
                if (formCodeBehindService == null) {
                    throw new IllegalStateException("FormCodeBehindService is not initialized");
                }
                yield Map.of("plugins", formCodeBehindService.listAvailableFormPlugins());
            }
            case "invoke_event" -> {
                var formCodeBehindService = ctx.getFormCodeBehindService();
                if (formCodeBehindService == null) {
                    throw new IllegalStateException("FormCodeBehindService is not initialized");
                }
                String id = requireText(args, "id");
                FormDefinition form = formService.getForm(id);
                ctx.requireResourcePermission(IamResourceType.FORM, form.id(), IamAction.READ);
                if (form.datasourceId() != null && form.tableName() != null) {
                    ctx.requireTablePermission(form.datasourceId(), form.tableName(), "read");
                }
                String rawEv = optText(args, "eventType");
                FormEventRequest.EventType evType = rawEv == null
                        ? FormEventRequest.EventType.CUSTOM
                        : FormEventRequest.EventType.valueOf(rawEv.trim().toUpperCase(Locale.ROOT));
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
                ctx.requireAdmin();
                var formCodeBehindService = ctx.getFormCodeBehindService();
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
                var formViewWriteService = ctx.getFormViewWriteService();
                if (formViewWriteService == null) {
                    throw new IllegalStateException("FormViewWriteService is not initialized");
                }
                String id = requireText(args, "id");
                boolean isNew = args.path("isNewRecord").asBoolean(false);
                FormDefinition form = formService.getForm(id);
                ctx.requireResourcePermission(IamResourceType.FORM, form.id(), IamAction.WRITE);
                if (form.datasourceId() != null && form.tableName() != null
                        && !DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(form.datasourceId())) {
                    ctx.requireTablePermission(form.datasourceId(), form.tableName(), isNew ? "insert" : "update");
                }
                yield formViewWriteService.saveRecord(
                        id,
                        isNew,
                        readObjectMap(args, "values"),
                        readObjectMap(args, "originalValues"),
                        optText(args, "primaryKey"),
                        readObjectMap(args, "viewParams"),
                        Map.of(),
                        optText(args, "txId"));
            }
            case "delete_record" -> {
                var formViewWriteService = ctx.getFormViewWriteService();
                if (formViewWriteService == null) {
                    throw new IllegalStateException("FormViewWriteService is not initialized");
                }
                String id = requireText(args, "id");
                FormDefinition form = formService.getForm(id);
                ctx.requireResourcePermission(IamResourceType.FORM, form.id(), IamAction.WRITE);
                if (form.datasourceId() != null && form.tableName() != null
                        && !DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(form.datasourceId())) {
                    ctx.requireTablePermission(form.datasourceId(), form.tableName(), "delete");
                }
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
}
