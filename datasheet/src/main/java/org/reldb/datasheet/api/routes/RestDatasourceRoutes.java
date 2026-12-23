package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.form.EndpointFormGenerator;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.rest.OpenApiImporter;
import org.reldb.datasheet.rest.RestActionMapping;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.rest.RestDatasourceConfig;
import org.reldb.datasheet.rest.RestResourceMapping;
import org.reldb.datasheet.sdk.CellResponse;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.store.DatasheetRuntime;

/**
 * Route module for RestDatasource.
 */
@RequiredArgsConstructor
public class RestDatasourceRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get(RouterSupport.DS_PREFIX + "/api/v1/rest").blockingHandler(s.blockingDs(this::handleListRestDatasources), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/rest").blockingHandler(s.blockingDs(this::handleRegisterRestDatasource), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/rest/preview-openapi").blockingHandler(s.blockingDs(this::handlePreviewOpenApi), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/rest/import-openapi").blockingHandler(s.blockingDs(this::handleImportOpenApiRestDatasource), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/config").blockingHandler(s.blockingDs(this::handleGetRestDatasourceConfig), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/rest/:id").blockingHandler(s.blockingDs(this::handleUpdateRestDatasource), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/rest/:id").blockingHandler(s.blockingDs(this::handleUpdateRestDatasource), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/rest/:id").blockingHandler(s.blockingDs(this::handleUnregisterRestDatasource), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/resources").blockingHandler(s.blockingDs(this::handleListRestResources), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/resources/:resource/schema").blockingHandler(s.blockingDs(this::handleRestResourceSchema), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/resources/:resource/rows").blockingHandler(s.blockingDs(this::handleListRestRows), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/resources/:resource/rows").blockingHandler(s.blockingDs(this::handleInsertRestRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/resources/:resource/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateRestRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/resources/:resource/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateRestRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/resources/:resource/rows/:pk").blockingHandler(s.blockingDs(this::handleDeleteRestRow), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/resources/:resource/actions/:action").blockingHandler(s.blockingDs(this::handleInvokeRestAction), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/operations/:operation/form-spec").blockingHandler(s.blockingDs(this::handleRestOperationFormSpec), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/operations/:operation/invoke").blockingHandler(s.blockingDs(this::handleInvokeRestOperation), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/proxy").blockingHandler(s.blockingDs(this::handleProxyRestRequest), false);
    }


    private void handleListRestDatasources(RoutingContext ctx, DatasheetRuntime rt) {
        List<Map<String, Object>> filtered = rt.getRestCatalog().listSummaries().stream()
                .filter(ds -> s.canReadDatasource(String.valueOf(ds.get("datasourceId"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("restDatasources", filtered));
    }

    private void handleRegisterRestDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireDatasourcePermission("rest:*", IamAction.ALTER);
            RestDatasourceConfig cfg = JsonSupport.readBody(ctx, RestDatasourceConfig.class);
            rt.getRestCatalog().register(cfg);
            rt.clearRenameRecord("REST", cfg.id());
            rt.persist();
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "registered",
                    "id", cfg.id(),
                    "datasourceId", "rest:" + cfg.id(),
                    "resources", cfg.resources().stream().map(RestResourceMapping::name).toList(),
                    "operations", cfg.operations().stream().map(RestActionMapping::name).toList()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePreviewOpenApi(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireDatasourcePermission("rest:*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String baseUrl = RouterSupport.textOrNull(body, "baseUrl");
            JsonNode spec = resolveOpenApiSpec(body);
            OpenApiImporter.ImportOptions options = parseImportOptions(body);
            JsonSupport.sendJson(ctx, 200, OpenApiImporter.preview(spec, baseUrl, options));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleImportOpenApiRestDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireDatasourcePermission("rest:*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String id = body.path("id").asText();
            String baseUrl = RouterSupport.textOrNull(body, "baseUrl");
            String authType = RouterSupport.textOrNull(body, "authType");
            String authToken = RouterSupport.textOrNull(body, "authToken");
            String authHeader = RouterSupport.textOrNull(body, "authHeader");
            JsonNode spec = resolveOpenApiSpec(body);
            OpenApiImporter.ImportOptions options = parseImportOptions(body);
            RestDatasourceConfig cfg = OpenApiImporter.fromOpenApi(
                    id, baseUrl, authType, authToken, authHeader, spec, options);
            rt.getRestCatalog().register(cfg);
            rt.clearRenameRecord("REST", cfg.id());
            rt.persist();
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "imported",
                    "id", cfg.id(),
                    "datasourceId", "rest:" + cfg.id(),
                    "baseUrl", cfg.baseUrl(),
                    "resources", cfg.resources().stream().map(RestResourceMapping::name).toList(),
                    "operations", cfg.operations().stream().map(RestActionMapping::name).toList()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGetRestDatasourceConfig(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("rest:" + RestDatasourceCatalog.normalizeId(id), IamAction.ALTER);
            RestDatasourceConfig cfg = rt.getRestCatalog().get(id);
            Map<String, String> safeHeaders = new LinkedHashMap<>(cfg.defaultHeaders());
            safeHeaders.replaceAll((k, v) -> isSensitiveHeader(k) ? "***" : v);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", cfg.id());
            out.put("datasourceId", "rest:" + cfg.id());
            out.put("baseUrl", cfg.baseUrl());
            out.put("authType", cfg.authType());
            boolean hasAuthToken = cfg.authToken() != null && !cfg.authToken().isBlank();
            out.put("authToken", hasAuthToken ? "***" : null);
            out.put("hasAuthToken", hasAuthToken);
            out.put("authHeader", cfg.authHeader());
            out.put("defaultHeaders", safeHeaders);
            out.put("resources", cfg.resources());
            out.put("operations", cfg.operations());
            out.put("readOnly", cfg.readOnly());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "REST", id, 404, e.getMessage());
        }
    }

    private void handleUpdateRestDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("rest:" + RestDatasourceCatalog.normalizeId(id), IamAction.ALTER);
            RestDatasourceConfig existing = rt.getRestCatalog().get(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);

            String baseUrl = body.has("baseUrl") && !body.get("baseUrl").isNull() && !body.get("baseUrl").asText().isBlank()
                    ? body.get("baseUrl").asText().trim()
                    : existing.baseUrl();
            String authType = body.has("authType") && !body.get("authType").isNull() && !body.get("authType").asText().isBlank()
                    ? body.get("authType").asText().trim()
                    : existing.authType();

            String authToken = existing.authToken();
            if (body.has("authToken")) {
                String rawTok = body.get("authToken").isNull() ? null : body.get("authToken").asText();
                if (rawTok == null || rawTok.isBlank()) {
                    if (body.path("clearAuthToken").asBoolean(false)) {
                        authToken = null;
                    }
                } else if (!"***".equals(rawTok)) {
                    authToken = rawTok;
                }
            }

            String authHeader = body.has("authHeader")
                    ? (body.get("authHeader").isNull() || body.get("authHeader").asText().isBlank()
                            ? null : body.get("authHeader").asText().trim())
                    : existing.authHeader();

            Map<String, String> defaultHeaders = existing.defaultHeaders();
            if (body.has("defaultHeaders") && body.get("defaultHeaders").isObject()) {
                Map<String, String> merged = new LinkedHashMap<>();
                for (Map.Entry<String, JsonNode> e : body.get("defaultHeaders").properties()) {
                    String val = e.getValue().isNull() ? "" : e.getValue().asText();
                    if ("***".equals(val) && existing.defaultHeaders().containsKey(e.getKey())) {
                        merged.put(e.getKey(), existing.defaultHeaders().get(e.getKey()));
                    } else {
                        merged.put(e.getKey(), val);
                    }
                }
                defaultHeaders = merged;
            }

            List<RestResourceMapping> resources = existing.resources();
            if (body.has("resources") && body.get("resources").isArray()) {
                resources = JsonSupport.MAPPER.convertValue(body.get("resources"), new TypeReference<>() {});
            }

            List<RestActionMapping> operations = existing.operations();
            if (body.has("operations") && body.get("operations").isArray()) {
                operations = JsonSupport.MAPPER.convertValue(body.get("operations"), new TypeReference<>() {});
            }

            boolean readOnly = body.has("readOnly") ? body.get("readOnly").asBoolean() : existing.readOnly();

            RestDatasourceConfig updated = new RestDatasourceConfig(
                    existing.id(), baseUrl, authType, authToken, authHeader,
                    defaultHeaders, resources, operations, readOnly);
            rt.getRestCatalog().register(updated);
            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !RestDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = rt.renameDatasource("REST", updated.id(), newId);
                s.publishDatasourceRenamedEvent(rt, renameRes);
                Map<String, Object> out = new LinkedHashMap<>(renameRes);
                out.put("baseUrl", updated.baseUrl());
                out.put("readOnly", updated.readOnly());
                out.put("resources", updated.resources().stream().map(RestResourceMapping::name).toList());
                out.put("operations", updated.operations().stream().map(RestActionMapping::name).toList());
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }
            rt.persist();

            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "updated",
                    "id", updated.id(),
                    "datasourceId", "rest:" + updated.id(),
                    "baseUrl", updated.baseUrl(),
                    "readOnly", updated.readOnly(),
                    "resources", updated.resources().stream().map(RestResourceMapping::name).toList(),
                    "operations", updated.operations().stream().map(RestActionMapping::name).toList()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "REST", id, rt.getRestCatalog().contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private static boolean isSensitiveHeader(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("authorization") || lower.contains("api-key")
                || lower.contains("token") || lower.contains("secret");
    }

    private static JsonNode resolveOpenApiSpec(JsonNode body) {
        if (body.has("spec") && !body.get("spec").isNull()) {
            JsonNode specNode = body.get("spec");
            return specNode.isTextual() ? OpenApiImporter.parseSpec(specNode.asText()) : specNode;
        }
        if (body.has("openapi") && !body.get("openapi").isNull()) {
            JsonNode specNode = body.get("openapi");
            return specNode.isTextual() ? OpenApiImporter.parseSpec(specNode.asText()) : specNode;
        }
        String specText = RouterSupport.textOrNull(body, "specText");
        if (specText != null && !specText.isBlank()) {
            return OpenApiImporter.parseSpec(specText);
        }
        String specUrl = RouterSupport.textOrNull(body, "specUrl");
        if (specUrl != null && !specUrl.isBlank()) {
            return OpenApiImporter.fetchSpec(
                    specUrl,
                    RouterSupport.textOrNull(body, "specAuthType"),
                    RouterSupport.textOrNull(body, "specAuthToken"),
                    RouterSupport.textOrNull(body, "specAuthHeader"));
        }
        throw new IllegalArgumentException("Provide 'spec', 'specText' (JSON/YAML), or 'specUrl'");
    }

    private static OpenApiImporter.ImportOptions parseImportOptions(JsonNode body) {
        return new OpenApiImporter.ImportOptions(
                RouterSupport.readStringList(body, "includePaths"),
                RouterSupport.readStringList(body, "includeTags"));
    }

    private void handleUnregisterRestDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String fullId = "rest:" + RestDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireDatasourcePermission(fullId, IamAction.DELETE);
            if (!rt.getRestCatalog().unregister(id)) {
                s.sendMissingOrRenamedError(ctx, rt, "REST", id, 404, "REST datasource not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(rt.getId(), IamResourceType.DATASOURCE, fullId);
            rt.persist();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", id));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleListRestResources(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String normDs = "rest:" + RestDatasourceCatalog.normalizeId(id);
        try {
            List<String> resources = s.filterReadableTables(normDs, rt.getRestDataService().listResources(id));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", normDs,
                    "resources", resources));
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "REST", id, 404, e.getMessage());
        }
    }

    private void handleRestResourceSchema(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String resource = ctx.pathParam("resource");
        try {
            s.iamService.requireTablePermission("rest:" + RestDatasourceCatalog.normalizeId(id), resource, "read");
            TableMetadata meta = s.enrichSchema(rt, rt.getRestDataService().inspectResource(id, resource));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "REST", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleListRestRows(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String resource = ctx.pathParam("resource");
        int limit = RouterSupport.parseIntParam(ctx, "limit", 100);
        int offset = RouterSupport.parseIntParam(ctx, "offset", 0);
        String cursor = ctx.queryParams().get("cursor");
        String sortBy = ctx.queryParams().get("sortBy");
        String sortDir = ctx.queryParams().get("sortDir");
        String filter = ctx.queryParams().get("filter");
        String filterColumn = ctx.queryParams().get("filterColumn");
        try {
            s.iamService.requireTablePermission("rest:" + RestDatasourceCatalog.normalizeId(id), resource, "read");
            QueryResult result = rt.getRestDataService().listRows(
                    id, resource, RouterSupport.collectQueryParams(ctx), limit, offset, cursor, sortBy, sortDir, filter, filterColumn);
            JsonSupport.sendJson(ctx, 200, RouterSupport.withRowEtags(result));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "REST", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleInsertRestRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "rest:" + RestDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, rt, dsId, ctx.pathParam("resource"));
    }

    private void handleUpdateRestRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "rest:" + RestDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        // Only pass explicit methodOverride when PUT is explicitly requested; PATCH defers to resource mapping default
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, rt, dsId, ctx.pathParam("resource"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteRestRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "rest:" + RestDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, rt, dsId, ctx.pathParam("resource"), ctx.pathParam("pk"));
    }

    private void handleInvokeRestAction(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String resource = ctx.pathParam("resource");
        String action = ctx.pathParam("action");
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            s.iamService.requireTablePermission("rest:" + RestDatasourceCatalog.normalizeId(id), resource, "write");
            Map<String, Object> reqBody = RouterSupport.readOptionalJsonMap(ctx);
            @SuppressWarnings("unchecked")
            Map<String, String> pathParams = RouterSupport.toStringMap((Map<String, Object>) reqBody.get("pathParams"));
            @SuppressWarnings("unchecked")
            Map<String, String> queryParams = RouterSupport.toStringMap((Map<String, Object>) reqBody.get("queryParams"));
            Map<String, String> headers = collectForwardHeaders(ctx, reqBody);
            Object payload = reqBody.containsKey("body") ? reqBody.get("body") : reqBody.get("payload");
            CellResponse response = rt.getRestDataService().invokeAction(id, resource, action, pathParams, queryParams, headers, payload, txId);
            RouterSupport.sendCellResponseEnvelope(ctx, response);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "REST", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleRestOperationFormSpec(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String operation = ctx.pathParam("operation");
        String normId = RestDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireTablePermission("rest:" + normId, "Operations", "read");
            RestDatasourceConfig cfg = rt.getRestCatalog().get(id);
            RestActionMapping op = rt.getRestDataService().findOperation(id, operation)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "REST operation '" + operation + "' not found on rest:" + normId));
            String displayBaseUrl = rt.getRestCatalog().resolveDisplayBaseUrl(cfg.baseUrl());
            JsonSupport.sendJsonWithEtag(ctx, 200, EndpointFormGenerator.describeRestOperation(cfg, displayBaseUrl, op), "no-cache");
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "REST", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleInvokeRestOperation(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String operation = ctx.pathParam("operation");
        String normId = RestDatasourceCatalog.normalizeId(id);
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            RestActionMapping op;
            try {
                op = rt.getRestDataService().findOperation(id, operation)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "REST operation '" + operation + "' not found on rest:" + normId));
            } catch (IllegalArgumentException notFound) {
                s.sendMissingOrRenamedError(ctx, rt, "REST", id, 404, notFound.getMessage());
                return;
            }
            String verb = op.method() == null ? "POST" : op.method().toUpperCase(java.util.Locale.ROOT);
            String permAction = ("GET".equals(verb) || "HEAD".equals(verb) || "OPTIONS".equals(verb)) ? "read" : "write";
            s.iamService.requireTablePermission("rest:" + normId, "Operations", permAction);
            Map<String, Object> reqBody = RouterSupport.readOptionalJsonMap(ctx);
            @SuppressWarnings("unchecked")
            Map<String, String> pathParams = RouterSupport.toStringMap((Map<String, Object>) reqBody.get("pathParams"));
            @SuppressWarnings("unchecked")
            Map<String, String> queryParams = RouterSupport.toStringMap((Map<String, Object>) reqBody.get("queryParams"));
            Map<String, String> headers = collectForwardHeaders(ctx, reqBody);
            Object payload = reqBody.containsKey("body") ? reqBody.get("body") : reqBody.get("payload");
            CellResponse response = rt.getRestDataService().invokeOperation(id, operation, pathParams, queryParams, headers, payload, txId);
            RouterSupport.sendCellResponseEnvelope(ctx, response);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleProxyRestRequest(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            s.iamService.requireAdmin();
            Map<String, Object> reqBody = RouterSupport.readOptionalJsonMap(ctx);
            String method = String.valueOf(reqBody.getOrDefault("method", "GET"));
            String path = String.valueOf(reqBody.getOrDefault("path", "/"));
            @SuppressWarnings("unchecked")
            Map<String, String> queryParams = RouterSupport.toStringMap((Map<String, Object>) reqBody.get("queryParams"));
            Map<String, String> headers = collectForwardHeaders(ctx, reqBody);
            Object payload = reqBody.containsKey("body") ? reqBody.get("body") : reqBody.get("payload");
            CellResponse response = rt.getRestDataService().rawRequest(id, method, path, queryParams, headers, payload, txId);
            RouterSupport.sendCellResponseEnvelope(ctx, response);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "REST", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> collectForwardHeaders(RoutingContext ctx, Map<String, Object> reqBody) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (reqBody != null && reqBody.get("headers") instanceof Map<?, ?> rawMap) {
            headers.putAll(RouterSupport.toStringMap((Map<String, Object>) rawMap));
        }
        for (String name : List.of("If-None-Match", "If-Match")) {
            if (HttpEtagSupport.firstHeaderIgnoreCase(headers, name) == null) {
                List<String> values = ctx.request().headers().getAll(name);
                if (values != null && !values.isEmpty()) {
                    headers.put(name, String.join(", ", values));
                }
            }
        }
        return headers;
    }
}
