package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.derived.MissingViewParametersException;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.form.EndpointFormGenerator;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormSchemas;
import org.reldb.datasheet.form.FormWriteTarget;
import org.reldb.datasheet.form.SubformQueryService;
import org.reldb.datasheet.form.SubformRef;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.rest.RestActionMapping;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.rest.RestDatasourceConfig;
import org.reldb.datasheet.sdk.FormEventRequest;
import org.reldb.datasheet.sdk.FormEventResponse;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.PreconditionFailedException;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;

/**
 * Route module for Form.
 */
@RequiredArgsConstructor
public class FormRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/forms").blockingHandler(s.blocking(this::handleListForms), false);
        router.post("/api/v1/forms").blockingHandler(s.blocking(this::handleCreateForm), false);
        router.post("/api/v1/forms/generate").blockingHandler(s.blocking(this::handleGenerateForm), false);
        router.post("/api/v1/forms/generate-endpoint").blockingHandler(s.blocking(this::handleGenerateForm), false);
        router.get("/api/v1/forms/related-tables").blockingHandler(s.blocking(this::handleFormRelatedTables), false);
        router.post("/api/v1/forms/subforms/query").blockingHandler(s.blocking(this::handleQuerySubform), false);
        router.get("/api/v1/forms/code-behind/plugins").blockingHandler(s.blocking(this::handleListFormCodeBehindPlugins), false);
        router.get("/api/v1/forms/view-write-targets").blockingHandler(s.blocking(this::handleSuggestFormViewWriteTargets), false);
        router.get("/api/v1/forms/tables").blockingHandler(s.blocking(this::handleListFormCatalogTables), false);
        router.get("/api/v1/forms/tables/:table/schema").blockingHandler(s.blocking(this::handleFormCatalogSchema), false);
        router.get("/api/v1/forms/tables/:table/rows").blockingHandler(s.blocking(this::handleListFormCatalogRows), false);
        router.post("/api/v1/forms/tables/:table/rows").blockingHandler(s.blocking(this::handleInsertFormCatalogRow), false);
        router.patch("/api/v1/forms/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateFormCatalogRow), false);
        router.put("/api/v1/forms/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateFormCatalogRow), false);
        router.delete("/api/v1/forms/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleDeleteFormCatalogRow), false);
        router.get("/api/v1/forms/:id").blockingHandler(s.blocking(this::handleGetForm), false);
        router.put("/api/v1/forms/:id").blockingHandler(s.blocking(this::handleUpdateForm), false);
        router.patch("/api/v1/forms/:id").blockingHandler(s.blocking(this::handleUpdateForm), false);
        router.post("/api/v1/forms/:id/rename").blockingHandler(s.blocking(this::handleRenameForm), false);
        router.post("/api/v1/forms/:id/duplicate").blockingHandler(s.blocking(this::handleDuplicateForm), false);
        router.delete("/api/v1/forms/:id").blockingHandler(s.blocking(this::handleDeleteForm), false);
        router.get("/api/v1/forms/:id/resolved-schema").blockingHandler(s.blocking(this::handleGetFormResolvedSchema), false);
        router.post("/api/v1/forms/:id/events").blockingHandler(s.blocking(this::handleDispatchFormEvent), false);
        router.post("/api/v1/forms/:id/code-behind/describe").blockingHandler(s.blocking(this::handleDescribeFormCodeBehind), false);
        router.post("/api/v1/forms/:id/code-behind/scaffold").blockingHandler(s.blocking(this::handleScaffoldFormCodeBehind), false);
        router.post("/api/v1/forms/:id/records/save").blockingHandler(s.blocking(this::handleSaveFormRecord), false);
        router.post("/api/v1/forms/:id/records/delete").blockingHandler(s.blocking(this::handleDeleteFormRecord), false);
        router.post("/api/v1/forms/:id/subforms/query").blockingHandler(s.blocking(this::handleQuerySubform), false);
        router.get("/api/v1/forms/:id/tables").blockingHandler(s.blocking(this::handleListPerFormTables), false);
        router.get("/api/v1/forms/:id/tables/:table/schema").blockingHandler(s.blocking(this::handlePerFormSchema), false);
        router.get("/api/v1/forms/:id/tables/:table/rows").blockingHandler(s.blocking(this::handleListPerFormRows), false);
        router.post("/api/v1/forms/:id/tables/:table/rows").blockingHandler(s.blocking(this::handleInsertPerFormRow), false);
        router.patch("/api/v1/forms/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdatePerFormRow), false);
        router.put("/api/v1/forms/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdatePerFormRow), false);
        router.delete("/api/v1/forms/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleDeletePerFormRow), false);
    }


    private void handleListForms(RoutingContext ctx) {
        List<FormDefinition> forms = (s.formService != null ? s.formService.listForms() : List.<FormDefinition>of()).stream()
                .filter(f -> s.canReadResource(IamResourceType.FORM, f.id()))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("forms", forms));
    }

    private void handleGetForm(RoutingContext ctx) {
        if (s.formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, IamAction.READ);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
            return;
        }
        s.formService.findForm(id).ifPresentOrElse(
                form -> JsonSupport.sendJsonWithEtag(ctx, 200, form, "no-cache"),
                () -> JsonSupport.sendError(ctx, 404, "Form not found: " + id));
    }

    private void handleCreateForm(RoutingContext ctx) {
        if (s.formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, "*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean overwrite = body.path("overwrite").asBoolean(false);
            FormDefinition incoming = JsonSupport.MAPPER.treeToValue(body, FormDefinition.class);
            if (s.formService.findForm(incoming.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Form already exists: " + incoming.id());
                return;
            }
            FormDefinition saved = s.formService.saveForm(incoming);
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "created");
            out.put("form", saved);
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(saved));
            JsonSupport.sendJson(ctx, 201, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUpdateForm(RoutingContext ctx) {
        if (s.formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, IamAction.ALTER);
            java.util.Optional<FormDefinition> existingOpt = s.formService.findForm(id);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = existingOpt.map(HttpEtagSupport::strongEtagForJson).orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "form '" + id + "'")) {
                    return;
                }
            }
            FormDefinition existing = existingOpt.orElseGet(() -> s.formService.getForm(id));
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ObjectNode obj;
            if (HttpMethod.PATCH.equals(ctx.request().method()) && body != null && body.isObject()) {
                obj = JsonSupport.MAPPER.valueToTree(existing);
                body.properties().forEach(entry -> obj.set(entry.getKey(), entry.getValue()));
            } else {
                obj = (body != null && body.isObject())
                        ? ((ObjectNode) body.deepCopy())
                        : JsonSupport.MAPPER.createObjectNode();
            }
            obj.put("id", existing.id());
            FormDefinition incoming = JsonSupport.MAPPER.treeToValue(obj, FormDefinition.class);
            FormDefinition saved = s.formService.saveForm(incoming);
            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !FormDefinition.normalizeId(newId).equals(saved.id())) {
                saved = s.formService.renameForm(saved.id(), newId);
            }
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "updated");
            out.put("form", saved);
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(saved));
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDuplicateForm(RoutingContext ctx) {
        if (s.formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String sourceId = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, sourceId, IamAction.READ);
            s.iamService.requireResourcePermission(IamResourceType.FORM, "*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = RouterSupport.firstText(body, "newId", "newName", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            String title = RouterSupport.textOrNull(body, "title");
            FormDefinition duplicated = s.formService.duplicateForm(sourceId, newId, title);
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, duplicated.id());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "created");
            out.put("form", duplicated);
            JsonSupport.sendJson(ctx, 201, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGenerateForm(RoutingContext ctx) {
        if (s.formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String endpointId = RouterSupport.textOrNull(body, "endpointId");
            String operationName = RouterSupport.firstText(body, "operationName", "operation");
            if ((endpointId != null && !endpointId.isBlank()) || (operationName != null && !operationName.isBlank())) {
                handleGenerateEndpointForm(ctx, body, endpointId, operationName);
                return;
            }
            String dsId = RouterSupport.textOrNull(body, "datasourceId");
            String tableName = RouterSupport.textOrNull(body, "tableName");
            if (dsId == null || dsId.isBlank() || tableName == null || tableName.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Provide 'datasourceId' + 'tableName', 'endpointId', or 'restId' + 'operationName'");
                return;
            }
            s.iamService.requireTablePermission(dsId, tableName, "read");
            GridDataProvider provider = s.providerRegistry.resolve(dsId);
            String canonicalDs = provider.canonicalizeDatasourceId(dsId);
            TableMetadata schema = s.enrichSchema(provider.inspectTable(canonicalDs, tableName));
            List<FormWriteTarget> writeTargets = List.of();
            boolean includeTargets = !body.has("includeWriteTargets") || body.get("includeWriteTargets").asBoolean(true);
            if (includeTargets && s.formViewWriteService != null
                    && DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(canonicalDs)) {
                Map<String, Object> suggested = s.formViewWriteService.suggestWriteTargetsForView(schema.tableName());
                Object rawTargets = suggested.get("targets");
                if (rawTargets instanceof List<?> list) {
                    writeTargets = list.stream()
                            .filter(FormWriteTarget.class::isInstance)
                            .map(FormWriteTarget.class::cast)
                            .toList();
                    schema = s.formViewWriteService.mergeWriteTargetMetadata(schema, writeTargets, false);
                }
            }
            String formId = RouterSupport.textOrNull(body, "id");
            String title = RouterSupport.textOrNull(body, "title");
            String layout = RouterSupport.textOrNull(body, "layout");
            boolean save = body.path("save").asBoolean(false);
            boolean overwrite = body.path("overwrite").asBoolean(false);

            FormDefinition generated = s.formService.generateFromTable(
                    formId, title, canonicalDs, schema.tableName(), schema, layout, writeTargets);
            if (!save) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "generated");
                out.put("form", generated);
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }

            s.iamService.requireResourcePermission(IamResourceType.FORM, generated.id(), IamAction.ALTER);
            if (s.formService.findForm(generated.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Form already exists: " + generated.id());
                return;
            }
            FormDefinition saved = s.formService.saveForm(generated);
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "created");
            out.put("form", saved);
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(saved));
            JsonSupport.sendJson(ctx, 201, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGenerateEndpointForm(
            RoutingContext ctx, JsonNode body, String endpointId, String operationName) {
        EndpointFormGenerator.EndpointFormDescriptor descriptor;
        if (endpointId != null && !endpointId.isBlank()) {
            var opt = s.endpointRegistry.findById(endpointId.trim());
            if (opt.isEmpty()) {
                JsonSupport.sendError(ctx, 404, "Endpoint not found: " + endpointId);
                return;
            }
            EndpointDefinition ep = opt.get();
            TableMetadata tableMeta = null;
            if (ep.handlerKind() == EndpointDefinition.HandlerKind.TABLE_RESOURCE
                    && ep.datasourceId() != null && !ep.datasourceId().isBlank()
                    && ep.tableName() != null && !ep.tableName().isBlank()) {
                try {
                    s.iamService.requireTablePermission(ep.datasourceId(), ep.tableName(), "read");
                    GridDataProvider provider = s.providerRegistry.resolve(ep.datasourceId());
                    String canonicalDs = provider.canonicalizeDatasourceId(ep.datasourceId());
                    tableMeta = s.enrichSchema(provider.inspectTable(canonicalDs, ep.tableName()));
                } catch (Exception ignored) {
                    // Proceed without table metadata enrichment
                }
            }
            descriptor = EndpointFormGenerator.describeHostedEndpoint(ep, tableMeta);
        } else {
            String rawRestId = RouterSupport.firstText(body, "restId", "restDatasourceId", "datasourceId");
            if (rawRestId == null || rawRestId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "'restId' is required when generating a form from an external REST operation");
                return;
            }
            String normRestId = RestDatasourceCatalog.normalizeId(rawRestId);
            RestDatasourceConfig cfg;
            RestActionMapping op;
            try {
                s.iamService.requireTablePermission("rest:" + normRestId, "Operations", "read");
                cfg = s.restCatalog.get(normRestId);
                op = s.restDataService.findOperation(normRestId, operationName)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "REST operation '" + operationName + "' not found on rest:" + normRestId));
            } catch (IllegalArgumentException e) {
                s.sendMissingOrRenamedError(ctx, "REST", normRestId, 404, e.getMessage());
                return;
            }
            descriptor = EndpointFormGenerator.describeRestOperation(
                    cfg, s.restCatalog.resolveDisplayBaseUrl(cfg.baseUrl()), op);
        }

        String formId = RouterSupport.textOrNull(body, "id");
        String title = RouterSupport.textOrNull(body, "title");
        String layout = RouterSupport.textOrNull(body, "layout");
        boolean save = body.path("save").asBoolean(false);
        boolean overwrite = body.path("overwrite").asBoolean(false);
        Map<String, Object> initialValues = body.has("initialValues") && body.get("initialValues").isObject()
                ? JsonSupport.MAPPER.convertValue(body.get("initialValues"), new TypeReference<>() {})
                : Map.of();

        FormDefinition generated = s.formService.generateFromEndpoint(descriptor, formId, title, layout, initialValues);
        if (!save) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "generated");
            out.put("form", generated);
            out.put("descriptor", descriptor);
            JsonSupport.sendJson(ctx, 200, out);
            return;
        }

        s.iamService.requireResourcePermission(IamResourceType.FORM, generated.id(), IamAction.ALTER);
        if (s.formService.findForm(generated.id()).isPresent() && !overwrite) {
            JsonSupport.sendError(ctx, 400, "Form already exists: " + generated.id());
            return;
        }
        FormDefinition saved = s.formService.saveForm(generated);
        s.datasheetManager.persistActive();
        if (s.eventBus != null) {
            s.eventBus.publish("FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, saved.id());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "created");
        out.put("form", saved);
        out.put("descriptor", descriptor);
        JsonSupport.sendJson(ctx, 201, out);
    }

    private void handleFormRelatedTables(RoutingContext ctx) {
        String dsId = ctx.queryParams().get("datasourceId");
        String tableName = ctx.queryParams().get("tableName");
        if (dsId == null || dsId.isBlank() || tableName == null || tableName.isBlank()) {
            JsonSupport.sendError(ctx, 400, "Query parameters 'datasourceId' and 'tableName' are required");
            return;
        }
        if (s.subformQueryService == null) {
            JsonSupport.sendError(ctx, 503, "SubformQueryService unavailable");
            return;
        }
        try {
            String childDsId = ctx.queryParams().get("childDatasourceId");
            String childTable = ctx.queryParams().get("childTableName");
            JsonSupport.sendJson(ctx, 200, s.subformQueryService.discoverRelationships(dsId, tableName, childDsId, childTable));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleQuerySubform(RoutingContext ctx) {
        if (s.subformQueryService == null) {
            JsonSupport.sendError(ctx, 503, "SubformQueryService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String parentFormId = ctx.pathParam("id");
            if (parentFormId == null || parentFormId.isBlank()) {
                parentFormId = RouterSupport.textOrNull(body, "parentFormId");
            }
            String parentDsId = RouterSupport.textOrNull(body, "parentDatasourceId");
            String parentTable = RouterSupport.textOrNull(body, "parentTableName");
            SubformRef subform = (body.has("subform") && body.get("subform").isObject())
                    ? JsonSupport.MAPPER.treeToValue(body.get("subform"), SubformRef.class)
                    : null;
            String subformFormId = RouterSupport.firstText(body, "subformFormId", "subformId");
            Integer rowIndex = body.has("rowIndex") && body.get("rowIndex").isNumber()
                    ? body.get("rowIndex").asInt()
                    : null;
            Integer colIndex = body.has("columnIndex") && body.get("columnIndex").isNumber()
                    ? body.get("columnIndex").asInt()
                    : null;
            Map<String, Object> parentValues = (body.has("parentValues") && body.get("parentValues").isObject())
                    ? JsonSupport.MAPPER.convertValue(body.get("parentValues"), new TypeReference<>() {})
                    : Map.of();
            boolean isNewParent = body.path("isNewParent").asBoolean(false);
            int limit = body.has("limit") && body.get("limit").isNumber() ? body.get("limit").asInt(200) : 200;
            int offset = body.has("offset") && body.get("offset").isNumber() ? body.get("offset").asInt(0) : 0;

            SubformQueryService.QuerySubformRequest req = new SubformQueryService.QuerySubformRequest(
                    parentFormId, parentDsId, parentTable, subform, subformFormId,
                    rowIndex, colIndex, parentValues, isNewParent, limit, offset);
            JsonSupport.sendJson(ctx, 200, s.subformQueryService.querySubformRows(req));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            Throwable root = e.getCause() != null ? e.getCause() : e;
            JsonSupport.sendError(ctx, 400, root.getMessage());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRenameForm(RoutingContext ctx) {
        if (s.formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String oldId = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, oldId, IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = RouterSupport.firstText(body, "newId", "newName", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            FormDefinition renamed = s.formService.renameForm(oldId, newId);
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("FORM_RENAMED", FormSchemas.FORMS_DATASOURCE_ID, renamed.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "renamed",
                    "oldId", FormDefinition.normalizeId(oldId),
                    "newId", renamed.id(),
                    "form", renamed));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteForm(RoutingContext ctx) {
        if (s.formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        boolean force = "true".equalsIgnoreCase(ctx.queryParams().get("force"));
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, IamAction.DELETE);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = s.formService.findForm(id)
                        .map(HttpEtagSupport::strongEtagForJson)
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "form '" + id + "'")) {
                    return;
                }
            }
            if (!s.formService.deleteForm(id, force)) {
                JsonSupport.sendError(ctx, 404, "Form not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(s.datasheetManager.getActiveId(), IamResourceType.FORM, FormDefinition.normalizeId(id));
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("FORM_DELETED", FormSchemas.FORMS_DATASOURCE_ID, FormDefinition.normalizeId(id));
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", FormDefinition.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleListFormCatalogTables(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("tables", FormSchemas.catalogTables()));
    }

    private void handleFormCatalogSchema(RoutingContext ctx) {
        handleFormDatasourceSchema(ctx, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleListFormCatalogRows(RoutingContext ctx) {
        handleListFormDatasourceRows(ctx, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleInsertFormCatalogRow(RoutingContext ctx) {
        s.executeGuardedInsert(ctx, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleUpdateFormCatalogRow(RoutingContext ctx) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteFormCatalogRow(RoutingContext ctx) {
        s.executeGuardedDelete(ctx, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleListPerFormTables(RoutingContext ctx) {
        if (s.formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, ctx.pathParam("id"), IamAction.READ);
            JsonSupport.sendJson(ctx, 200, Map.of("tables", s.formService.listTables(dsId)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handlePerFormSchema(RoutingContext ctx) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        handleFormDatasourceSchema(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleListPerFormRows(RoutingContext ctx) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        handleListFormDatasourceRows(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleInsertPerFormRow(RoutingContext ctx) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdatePerFormRow(RoutingContext ctx) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeletePerFormRow(RoutingContext ctx) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleFormDatasourceSchema(RoutingContext ctx, String dsId, String table) {
        if (s.formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        try {
            s.iamService.requireControlPlanePermission(dsId, table, "read");
            TableMetadata meta = s.enrichSchema(s.formService.inspectTable(dsId, table));
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleListFormDatasourceRows(RoutingContext ctx, String dsId, String table) {
        if (s.formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            s.iamService.requireControlPlanePermission(dsId, table, "read");
            QueryResult result = s.formService.listRows(
                    dsId, table, RouterSupport.collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleListFormCodeBehindPlugins(RoutingContext ctx) {
        if (s.formCodeBehindService == null) {
            JsonSupport.sendError(ctx, 503, "FormCodeBehindService unavailable");
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("plugins", s.formCodeBehindService.listAvailableFormPlugins()));
    }

    private void handleSuggestFormViewWriteTargets(RoutingContext ctx) {
        if (s.formViewWriteService == null) {
            JsonSupport.sendError(ctx, 503, "FormViewWriteService unavailable");
            return;
        }
        String viewId = ctx.queryParams().get("viewId");
        if (viewId == null || viewId.isBlank()) {
            viewId = ctx.queryParams().get("tableName");
        }
        if (viewId == null || viewId.isBlank()) {
            JsonSupport.sendError(ctx, 400, "Query parameter 'viewId' or 'tableName' is required");
            return;
        }
        try {
            s.iamService.requireTablePermission(DerivedDatasourceConfig.DATASOURCE_ID, viewId, "read");
            JsonSupport.sendJson(ctx, 200, s.formViewWriteService.suggestWriteTargetsForView(viewId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown view") ? 404 : 400;
            s.sendMissingOrRenamedError(ctx, "VIEW", viewId, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGetFormResolvedSchema(RoutingContext ctx) {
        if (s.formViewWriteService == null) {
            JsonSupport.sendError(ctx, 503, "FormViewWriteService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            FormDefinition form = s.formService.getForm(id);
            if (form.datasourceId() != null && form.tableName() != null) {
                s.iamService.requireTablePermission(form.datasourceId(), form.tableName(), "read");
            }
            TableMetadata schema = s.formViewWriteService.resolveEffectiveFormSchema(id, RouterSupport.extractViewParamValues(ctx));
            if (schema == null) {
                JsonSupport.sendJsonWithEtag(ctx, 200, Map.of("unbound", true, "columns", List.of(), "lookups", List.of()), "no-cache");
                return;
            }
            JsonSupport.sendJsonWithEtag(ctx, 200, s.enrichSchema(schema), "no-cache");
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDispatchFormEvent(RoutingContext ctx) {
        if (s.formCodeBehindService == null) {
            JsonSupport.sendError(ctx, 503, "FormCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            FormEventRequest req = ctx.body() != null && !ctx.body().isEmpty()
                    ? JsonSupport.MAPPER.treeToValue(JsonSupport.readBodyTree(ctx), FormEventRequest.class)
                    : FormEventRequest.builder().build();
            boolean isReadOnlyEvt = java.util.EnumSet.of(
                    FormEventRequest.EventType.FORM_OPEN,
                    FormEventRequest.EventType.FORM_LOAD,
                    FormEventRequest.EventType.RECORD_CURRENT,
                    FormEventRequest.EventType.PARAMS_CHANGED,
                    FormEventRequest.EventType.DESCRIBE).contains(req.getEventType());
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, isReadOnlyEvt ? IamAction.READ : IamAction.WRITE);
            if (s.config.standaloneAppId() != null && s.applicationCatalog != null
                    && s.applicationCatalog.find(s.config.standaloneAppId())
                            .map(ApplicationDefinition::readOnly)
                            .orElse(false)) {
                if (!java.util.EnumSet.of(
                        FormEventRequest.EventType.FORM_OPEN,
                        FormEventRequest.EventType.FORM_LOAD,
                        FormEventRequest.EventType.RECORD_CURRENT,
                        FormEventRequest.EventType.PARAMS_CHANGED,
                        FormEventRequest.EventType.DESCRIBE).contains(req.getEventType())) {
                    JsonSupport.sendJson(ctx, 403, Map.of(
                            "error", "Mutating form events are not permitted in read-only standalone application mode",
                            "code", "STANDALONE_APP_MODE",
                            "standaloneAppId", s.config.standaloneAppId()));
                    return;
                }
            }
            FormEventResponse resp = s.formCodeBehindService.dispatchEvent(id, req);
            JsonSupport.sendJson(ctx, resp.isSuccess() ? 200 : resp.getStatusCode(), resp);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDescribeFormCodeBehind(RoutingContext ctx) {
        if (s.formCodeBehindService == null) {
            JsonSupport.sendError(ctx, 503, "FormCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, IamAction.READ);
            FormDefinition form = s.formService.getForm(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            var cb = form.codeBehind();
            String pluginName = RouterSupport.firstText(body, "pluginName");
            if (pluginName == null && cb != null) pluginName = cb.pluginName();
            String runtime = RouterSupport.firstText(body, "runtime");
            if (runtime == null && cb != null) runtime = cb.runtime();
            String gitRepo = RouterSupport.firstText(body, "gitRepo");
            if (gitRepo == null && cb != null) gitRepo = cb.gitRepo();
            String gitCommit = RouterSupport.firstText(body, "gitCommitHash");
            if (gitCommit == null && cb != null) gitCommit = cb.gitCommitHash();
            FormEventResponse resp = s.formCodeBehindService.describePlugin(pluginName, runtime, gitRepo, gitCommit);
            JsonSupport.sendJson(ctx, resp.isSuccess() ? 200 : resp.getStatusCode(), resp);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleScaffoldFormCodeBehind(RoutingContext ctx) {
        if (s.formCodeBehindService == null) {
            JsonSupport.sendError(ctx, 503, "FormCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, IamAction.ALTER);
            FormDefinition form = s.formService.getForm(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String language = RouterSupport.textOrNull(body, "language");
            String pluginName = RouterSupport.textOrNull(body, "pluginName");
            String gitRepo = RouterSupport.textOrNull(body, "gitRepo");
            String filePath = RouterSupport.textOrNull(body, "filePath");
            boolean commitToGit = body.path("commitToGit").asBoolean(false);
            boolean buildArtifact = body.path("buildArtifact").asBoolean(false);
            Map<String, Object> result = s.formCodeBehindService.scaffoldCodeBehind(
                    form, language, pluginName, gitRepo, filePath, commitToGit, buildArtifact);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSaveFormRecord(RoutingContext ctx) {
        if (s.formViewWriteService == null) {
            JsonSupport.sendError(ctx, 503, "FormViewWriteService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, IamAction.WRITE);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean isNew = body.path("isNewRecord").asBoolean(false);
            Map<String, Object> values = body.has("values") && body.get("values").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("values"), new TypeReference<>() {})
                    : Map.of();
            Map<String, Object> originalValues = body.has("originalValues") && body.get("originalValues").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("originalValues"), new TypeReference<>() {})
                    : Map.of();
            Map<String, Object> viewParams = RouterSupport.extractParamValuesFromJson(body);
            if (viewParams.isEmpty() && body.has("viewParams") && body.get("viewParams").isObject()) {
                viewParams = JsonSupport.MAPPER.convertValue(body.get("viewParams"), new TypeReference<>() {});
            }
            Map<String, List<Map<String, Object>>> subforms = body.has("subforms") && body.get("subforms").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("subforms"), new TypeReference<>() {})
                    : Map.of();
            String pk = RouterSupport.textOrNull(body, "primaryKey");
            String txId = RouterSupport.firstText(body, "transactionId", "txId");
            if (txId == null) txId = ctx.request().getHeader("X-Datasheet-Tx");
            String ifMatch = ctx.request().getHeader("If-Match");
            if (ifMatch == null || ifMatch.isBlank()) {
                ifMatch = RouterSupport.firstText(body, "ifMatch", "expectedEtag");
            }
            Map<String, Object> expectedValues = body.has("expectedValues") && body.get("expectedValues").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("expectedValues"), new TypeReference<>() {})
                    : Map.of();
            boolean optimisticLock = body.path("optimisticLock").asBoolean(false);
            Map<String, Object> result = s.formViewWriteService.saveRecord(
                    id, isNew, values, originalValues, pk, viewParams, subforms, txId,
                    ifMatch, expectedValues, optimisticLock);
            int status = result.get("httpStatus") instanceof Number n ? n.intValue() : 200;
            if (status == 200 && s.formService.findForm(id)
                    .map(f -> DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(f.datasourceId())).orElse(false)) {
                s.datasheetManager.persistActive();
            }
            if (result.get("etag") instanceof String etag && !etag.isBlank()) {
                ctx.response().putHeader("ETag", etag);
            }
            JsonSupport.sendJson(ctx, status, result);
        } catch (PreconditionFailedException pfe) {
            HttpEtagSupport.sendPreconditionFailed(
                    ctx, pfe.getStatusCode(), pfe.getCurrentEtag(), pfe.getMessage(), pfe.getDetails());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeleteFormRecord(RoutingContext ctx) {
        if (s.formViewWriteService == null) {
            JsonSupport.sendError(ctx, 503, "FormViewWriteService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, IamAction.WRITE);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            Map<String, Object> values = body.has("values") && body.get("values").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("values"), new TypeReference<>() {})
                    : Map.of();
            Map<String, Object> originalValues = body.has("originalValues") && body.get("originalValues").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("originalValues"), new TypeReference<>() {})
                    : Map.of();
            Map<String, Object> viewParams = RouterSupport.extractParamValuesFromJson(body);
            if (viewParams.isEmpty() && body.has("viewParams") && body.get("viewParams").isObject()) {
                viewParams = JsonSupport.MAPPER.convertValue(body.get("viewParams"), new TypeReference<>() {});
            }
            Map<String, List<Map<String, Object>>> subforms = body.has("subforms") && body.get("subforms").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("subforms"), new TypeReference<>() {})
                    : Map.of();
            String pk = RouterSupport.textOrNull(body, "primaryKey");
            String txId = RouterSupport.firstText(body, "transactionId", "txId");
            if (txId == null) txId = ctx.request().getHeader("X-Datasheet-Tx");
            String ifMatch = ctx.request().getHeader("If-Match");
            if (ifMatch == null || ifMatch.isBlank()) {
                ifMatch = RouterSupport.firstText(body, "ifMatch", "expectedEtag");
            }
            Map<String, Object> expectedValues = body.has("expectedValues") && body.get("expectedValues").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("expectedValues"), new TypeReference<>() {})
                    : Map.of();
            boolean optimisticLock = body.path("optimisticLock").asBoolean(false);
            Map<String, Object> result = s.formViewWriteService.deleteRecord(
                    id, values, originalValues, pk, viewParams, subforms, txId,
                    ifMatch, expectedValues, optimisticLock);
            int status = result.get("httpStatus") instanceof Number n ? n.intValue() : 200;
            if (status == 200 && s.formService.findForm(id)
                    .map(f -> DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(f.datasourceId())).orElse(false)) {
                s.datasheetManager.persistActive();
            }
            JsonSupport.sendJson(ctx, status, result);
        } catch (PreconditionFailedException pfe) {
            HttpEtagSupport.sendPreconditionFailed(
                    ctx, pfe.getStatusCode(), pfe.getCurrentEtag(), pfe.getMessage(), pfe.getDetails());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }
}
