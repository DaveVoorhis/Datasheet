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
import org.reldb.datasheet.store.DatasheetRuntime;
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
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms").blockingHandler(s.blockingDs(this::handleListForms), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms").blockingHandler(s.blockingDs(this::handleCreateForm), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/generate").blockingHandler(s.blockingDs(this::handleGenerateForm), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/generate-endpoint").blockingHandler(s.blockingDs(this::handleGenerateForm), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms/related-tables").blockingHandler(s.blockingDs(this::handleFormRelatedTables), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/subforms/query").blockingHandler(s.blockingDs(this::handleQuerySubform), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms/code-behind/plugins").blockingHandler(s.blockingDs(this::handleListFormCodeBehindPlugins), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms/view-write-targets").blockingHandler(s.blockingDs(this::handleSuggestFormViewWriteTargets), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms/tables").blockingHandler(s.blockingDs(this::handleListFormCatalogTables), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms/tables/:table/schema").blockingHandler(s.blockingDs(this::handleFormCatalogSchema), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListFormCatalogRows), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertFormCatalogRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/forms/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateFormCatalogRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/forms/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateFormCatalogRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/forms/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeleteFormCatalogRow), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms/:id").blockingHandler(s.blockingDs(this::handleGetForm), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/forms/:id").blockingHandler(s.blockingDs(this::handleUpdateForm), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/forms/:id").blockingHandler(s.blockingDs(this::handleUpdateForm), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/rename").blockingHandler(s.blockingDs(this::handleRenameForm), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/duplicate").blockingHandler(s.blockingDs(this::handleDuplicateForm), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/forms/:id").blockingHandler(s.blockingDs(this::handleDeleteForm), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/resolved-schema").blockingHandler(s.blockingDs(this::handleGetFormResolvedSchema), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/events").blockingHandler(s.blockingDs(this::handleDispatchFormEvent), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/code-behind/describe").blockingHandler(s.blockingDs(this::handleDescribeFormCodeBehind), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/code-behind/scaffold").blockingHandler(s.blockingDs(this::handleScaffoldFormCodeBehind), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/records/save").blockingHandler(s.blockingDs(this::handleSaveFormRecord), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/records/delete").blockingHandler(s.blockingDs(this::handleDeleteFormRecord), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/subforms/query").blockingHandler(s.blockingDs(this::handleQuerySubform), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/tables").blockingHandler(s.blockingDs(this::handleListPerFormTables), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/tables/:table/schema").blockingHandler(s.blockingDs(this::handlePerFormSchema), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListPerFormRows), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertPerFormRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdatePerFormRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdatePerFormRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/forms/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeletePerFormRow), false);
    }


    private void handleListForms(RoutingContext ctx, DatasheetRuntime rt) {
        List<FormDefinition> forms = (rt.getFormService() != null ? rt.getFormService().listForms() : List.<FormDefinition>of()).stream()
                .filter(f -> s.canReadResource(IamResourceType.FORM, f.id()))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("forms", forms));
    }

    private void handleGetForm(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormService() == null) {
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
        rt.getFormService().findForm(id).ifPresentOrElse(
                form -> JsonSupport.sendJsonWithEtag(ctx, 200, form, "no-cache"),
                () -> JsonSupport.sendError(ctx, 404, "Form not found: " + id));
    }

    private void handleCreateForm(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormService() == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, "*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean overwrite = body.path("overwrite").asBoolean(false);
            FormDefinition incoming = JsonSupport.MAPPER.treeToValue(body, FormDefinition.class);
            if (rt.getFormService().findForm(incoming.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Form already exists: " + incoming.id());
                return;
            }
            FormDefinition saved = rt.getFormService().saveForm(incoming);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, saved.id());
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

    private void handleUpdateForm(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormService() == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, IamAction.ALTER);
            java.util.Optional<FormDefinition> existingOpt = rt.getFormService().findForm(id);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = existingOpt.map(HttpEtagSupport::strongEtagForJson).orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "form '" + id + "'")) {
                    return;
                }
            }
            FormDefinition existing = existingOpt.orElseGet(() -> rt.getFormService().getForm(id));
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
            FormDefinition saved = rt.getFormService().saveForm(incoming);
            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !FormDefinition.normalizeId(newId).equals(saved.id())) {
                saved = rt.getFormService().renameForm(saved.id(), newId);
            }
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, saved.id());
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

    private void handleDuplicateForm(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormService() == null) {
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
            FormDefinition duplicated = rt.getFormService().duplicateForm(sourceId, newId, title);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, duplicated.id());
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

    private void handleGenerateForm(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormService() == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String endpointId = RouterSupport.textOrNull(body, "endpointId");
            String operationName = RouterSupport.firstText(body, "operationName", "operation");
            if ((endpointId != null && !endpointId.isBlank()) || (operationName != null && !operationName.isBlank())) {
                handleGenerateEndpointForm(ctx, rt, body, endpointId, operationName);
                return;
            }
            String dsId = RouterSupport.textOrNull(body, "datasourceId");
            String tableName = RouterSupport.textOrNull(body, "tableName");
            if (dsId == null || dsId.isBlank() || tableName == null || tableName.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Provide 'datasourceId' + 'tableName', 'endpointId', or 'restId' + 'operationName'");
                return;
            }
            s.iamService.requireTablePermission(dsId, tableName, "read");
            GridDataProvider provider = rt.getProviderRegistry().resolve(dsId);
            String canonicalDs = provider.canonicalizeDatasourceId(dsId);
            TableMetadata schema = s.enrichSchema(rt, provider.inspectTable(canonicalDs, tableName));
            List<FormWriteTarget> writeTargets = List.of();
            boolean includeTargets = !body.has("includeWriteTargets") || body.get("includeWriteTargets").asBoolean(true);
            if (includeTargets && rt.getFormViewWriteService() != null
                    && DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(canonicalDs)) {
                Map<String, Object> suggested = rt.getFormViewWriteService().suggestWriteTargetsForView(schema.tableName());
                Object rawTargets = suggested.get("targets");
                if (rawTargets instanceof List<?> list) {
                    writeTargets = list.stream()
                            .filter(FormWriteTarget.class::isInstance)
                            .map(FormWriteTarget.class::cast)
                            .toList();
                    schema = rt.getFormViewWriteService().mergeWriteTargetMetadata(schema, writeTargets, false);
                }
            }
            String formId = RouterSupport.textOrNull(body, "id");
            String title = RouterSupport.textOrNull(body, "title");
            String layout = RouterSupport.textOrNull(body, "layout");
            boolean save = body.path("save").asBoolean(false);
            boolean overwrite = body.path("overwrite").asBoolean(false);

            FormDefinition generated = rt.getFormService().generateFromTable(
                    formId, title, canonicalDs, schema.tableName(), schema, layout, writeTargets);
            if (!save) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "generated");
                out.put("form", generated);
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }

            s.iamService.requireResourcePermission(IamResourceType.FORM, generated.id(), IamAction.ALTER);
            if (rt.getFormService().findForm(generated.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Form already exists: " + generated.id());
                return;
            }
            FormDefinition saved = rt.getFormService().saveForm(generated);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, saved.id());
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
            RoutingContext ctx, DatasheetRuntime rt, JsonNode body, String endpointId, String operationName) {
        EndpointFormGenerator.EndpointFormDescriptor descriptor;
        if (endpointId != null && !endpointId.isBlank()) {
            var opt = rt.getEndpointRegistry().findById(endpointId.trim());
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
                    GridDataProvider provider = rt.getProviderRegistry().resolve(ep.datasourceId());
                    String canonicalDs = provider.canonicalizeDatasourceId(ep.datasourceId());
                    tableMeta = s.enrichSchema(rt, provider.inspectTable(canonicalDs, ep.tableName()));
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
                cfg = rt.getRestCatalog().get(normRestId);
                op = rt.getRestDataService().findOperation(normRestId, operationName)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "REST operation '" + operationName + "' not found on rest:" + normRestId));
            } catch (IllegalArgumentException e) {
                s.sendMissingOrRenamedError(ctx, rt, "REST", normRestId, 404, e.getMessage());
                return;
            }
            descriptor = EndpointFormGenerator.describeRestOperation(
                    cfg, rt.getRestCatalog().resolveDisplayBaseUrl(cfg.baseUrl()), op);
        }

        String formId = RouterSupport.textOrNull(body, "id");
        String title = RouterSupport.textOrNull(body, "title");
        String layout = RouterSupport.textOrNull(body, "layout");
        boolean save = body.path("save").asBoolean(false);
        boolean overwrite = body.path("overwrite").asBoolean(false);
        Map<String, Object> initialValues = body.has("initialValues") && body.get("initialValues").isObject()
                ? JsonSupport.MAPPER.convertValue(body.get("initialValues"), new TypeReference<>() {})
                : Map.of();

        FormDefinition generated = rt.getFormService().generateFromEndpoint(descriptor, formId, title, layout, initialValues);
        if (!save) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "generated");
            out.put("form", generated);
            out.put("descriptor", descriptor);
            JsonSupport.sendJson(ctx, 200, out);
            return;
        }

        s.iamService.requireResourcePermission(IamResourceType.FORM, generated.id(), IamAction.ALTER);
        if (rt.getFormService().findForm(generated.id()).isPresent() && !overwrite) {
            JsonSupport.sendError(ctx, 400, "Form already exists: " + generated.id());
            return;
        }
        FormDefinition saved = rt.getFormService().saveForm(generated);
        rt.persist();
        if (s.eventBus != null) {
            s.eventBus.publishForDatasheet(rt.getId(), "FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, saved.id());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "created");
        out.put("form", saved);
        out.put("descriptor", descriptor);
        JsonSupport.sendJson(ctx, 201, out);
    }

    private void handleFormRelatedTables(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ctx.queryParams().get("datasourceId");
        String tableName = ctx.queryParams().get("tableName");
        if (dsId == null || dsId.isBlank() || tableName == null || tableName.isBlank()) {
            JsonSupport.sendError(ctx, 400, "Query parameters 'datasourceId' and 'tableName' are required");
            return;
        }
        if (rt.getSubformQueryService() == null) {
            JsonSupport.sendError(ctx, 503, "SubformQueryService unavailable");
            return;
        }
        try {
            String childDsId = ctx.queryParams().get("childDatasourceId");
            String childTable = ctx.queryParams().get("childTableName");
            JsonSupport.sendJson(ctx, 200, rt.getSubformQueryService().discoverRelationships(dsId, tableName, childDsId, childTable));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleQuerySubform(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getSubformQueryService() == null) {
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
            JsonSupport.sendJson(ctx, 200, rt.getSubformQueryService().querySubformRows(req));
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

    private void handleRenameForm(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormService() == null) {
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
            FormDefinition renamed = rt.getFormService().renameForm(oldId, newId);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "FORM_RENAMED", FormSchemas.FORMS_DATASOURCE_ID, renamed.id());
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

    private void handleDeleteForm(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormService() == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        boolean force = "true".equalsIgnoreCase(ctx.queryParams().get("force"));
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, IamAction.DELETE);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = rt.getFormService().findForm(id)
                        .map(HttpEtagSupport::strongEtagForJson)
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "form '" + id + "'")) {
                    return;
                }
            }
            if (!rt.getFormService().deleteForm(id, force)) {
                JsonSupport.sendError(ctx, 404, "Form not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(rt.getId(), IamResourceType.FORM, FormDefinition.normalizeId(id));
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "FORM_DELETED", FormSchemas.FORMS_DATASOURCE_ID, FormDefinition.normalizeId(id));
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", FormDefinition.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleListFormCatalogTables(RoutingContext ctx, DatasheetRuntime rt) {
        JsonSupport.sendJson(ctx, 200, Map.of("tables", FormSchemas.catalogTables()));
    }

    private void handleFormCatalogSchema(RoutingContext ctx, DatasheetRuntime rt) {
        handleFormDatasourceSchema(ctx, rt, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleListFormCatalogRows(RoutingContext ctx, DatasheetRuntime rt) {
        handleListFormDatasourceRows(ctx, rt, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleInsertFormCatalogRow(RoutingContext ctx, DatasheetRuntime rt) {
        s.executeGuardedInsert(ctx, rt, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleUpdateFormCatalogRow(RoutingContext ctx, DatasheetRuntime rt) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, rt, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteFormCatalogRow(RoutingContext ctx, DatasheetRuntime rt) {
        s.executeGuardedDelete(ctx, rt, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleListPerFormTables(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormService() == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, ctx.pathParam("id"), IamAction.READ);
            JsonSupport.sendJson(ctx, 200, Map.of("tables", rt.getFormService().listTables(dsId)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handlePerFormSchema(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        handleFormDatasourceSchema(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleListPerFormRows(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        handleListFormDatasourceRows(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleInsertPerFormRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleUpdatePerFormRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeletePerFormRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleFormDatasourceSchema(RoutingContext ctx, DatasheetRuntime rt, String dsId, String table) {
        if (rt.getFormService() == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        try {
            s.iamService.requireControlPlanePermission(dsId, table, "read");
            TableMetadata meta = s.enrichSchema(rt, rt.getFormService().inspectTable(dsId, table));
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleListFormDatasourceRows(RoutingContext ctx, DatasheetRuntime rt, String dsId, String table) {
        if (rt.getFormService() == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            s.iamService.requireControlPlanePermission(dsId, table, "read");
            QueryResult result = rt.getFormService().listRows(
                    dsId, table, RouterSupport.collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleListFormCodeBehindPlugins(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormCodeBehindService() == null) {
            JsonSupport.sendError(ctx, 503, "FormCodeBehindService unavailable");
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("plugins", rt.getFormCodeBehindService().listAvailableFormPlugins()));
    }

    private void handleSuggestFormViewWriteTargets(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormViewWriteService() == null) {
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
            JsonSupport.sendJson(ctx, 200, rt.getFormViewWriteService().suggestWriteTargetsForView(viewId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown view") ? 404 : 400;
            s.sendMissingOrRenamedError(ctx, rt, "VIEW", viewId, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGetFormResolvedSchema(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormViewWriteService() == null) {
            JsonSupport.sendError(ctx, 503, "FormViewWriteService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            FormDefinition form = rt.getFormService().getForm(id);
            if (form.datasourceId() != null && form.tableName() != null) {
                s.iamService.requireTablePermission(form.datasourceId(), form.tableName(), "read");
            }
            TableMetadata schema = rt.getFormViewWriteService().resolveEffectiveFormSchema(id, RouterSupport.extractViewParamValues(ctx));
            if (schema == null) {
                JsonSupport.sendJsonWithEtag(ctx, 200, Map.of("unbound", true, "columns", List.of(), "lookups", List.of()), "no-cache");
                return;
            }
            JsonSupport.sendJsonWithEtag(ctx, 200, s.enrichSchema(rt, schema), "no-cache");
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

    private void handleDispatchFormEvent(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormCodeBehindService() == null) {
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
            if (s.config.standaloneAppId() != null && rt.getApplicationCatalog() != null
                    && rt.getApplicationCatalog().find(s.config.standaloneAppId())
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
            FormEventResponse resp = rt.getFormCodeBehindService().dispatchEvent(id, req);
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

    private void handleDescribeFormCodeBehind(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormCodeBehindService() == null) {
            JsonSupport.sendError(ctx, 503, "FormCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, IamAction.READ);
            FormDefinition form = rt.getFormService().getForm(id);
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
            FormEventResponse resp = rt.getFormCodeBehindService().describePlugin(pluginName, runtime, gitRepo, gitCommit);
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

    private void handleScaffoldFormCodeBehind(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormCodeBehindService() == null) {
            JsonSupport.sendError(ctx, 503, "FormCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.FORM, id, IamAction.ALTER);
            FormDefinition form = rt.getFormService().getForm(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String language = RouterSupport.textOrNull(body, "language");
            String pluginName = RouterSupport.textOrNull(body, "pluginName");
            String gitRepo = RouterSupport.textOrNull(body, "gitRepo");
            String filePath = RouterSupport.textOrNull(body, "filePath");
            boolean commitToGit = body.path("commitToGit").asBoolean(false);
            boolean buildArtifact = body.path("buildArtifact").asBoolean(false);
            Map<String, Object> result = rt.getFormCodeBehindService().scaffoldCodeBehind(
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

    private void handleSaveFormRecord(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormViewWriteService() == null) {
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
            Map<String, Object> result = rt.getFormViewWriteService().saveRecord(
                    id, isNew, values, originalValues, pk, viewParams, subforms, txId,
                    ifMatch, expectedValues, optimisticLock);
            int status = result.get("httpStatus") instanceof Number n ? n.intValue() : 200;
            if (status == 200 && rt.getFormService().findForm(id)
                    .map(f -> DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(f.datasourceId())).orElse(false)) {
                rt.persist();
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

    private void handleDeleteFormRecord(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getFormViewWriteService() == null) {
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
            Map<String, Object> result = rt.getFormViewWriteService().deleteRecord(
                    id, values, originalValues, pk, viewParams, subforms, txId,
                    ifMatch, expectedValues, optimisticLock);
            int status = result.get("httpStatus") instanceof Number n ? n.intValue() : 200;
            if (status == 200 && rt.getFormService().findForm(id)
                    .map(f -> DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(f.datasourceId())).orElse(false)) {
                rt.persist();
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
