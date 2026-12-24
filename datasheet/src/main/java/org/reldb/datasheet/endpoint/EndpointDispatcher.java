package org.reldb.datasheet.endpoint;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.PreconditionFailedException;
import org.reldb.datasheet.catalog.ProcedureExecutionResult;
import org.reldb.datasheet.catalog.SqlObjectService;
import org.reldb.datasheet.execution.GuardedMutationService;
import org.reldb.datasheet.execution.LogicExecutor;
import org.reldb.datasheet.execution.RowPrecondition;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.sdk.CellContext;
import org.reldb.datasheet.sdk.EndpointRequest;
import org.reldb.datasheet.sdk.EndpointResponse;
import org.reldb.datasheet.sdk.QueryResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Dispatches matched inbound REST requests to {@code PLUGIN}, declarative {@code SQL},
 * or hook-guarded {@code TABLE_RESOURCE} handlers.
 */
@RequiredArgsConstructor
public class EndpointDispatcher {

    private final EndpointRegistry endpointRegistry;
    private final LogicExecutor logicExecutor;
    private final SqlTemplateExecutor sqlTemplateExecutor;
    private final DataProviderRegistry providerRegistry;
    private final GuardedMutationService mutationService;
    @Setter
    private volatile IamService iamService;
    @Setter
    private volatile SqlObjectService sqlObjectService;

    public EndpointResponse dispatch(
            String method,
            String relativePath,
            Map<String, String> queryParams,
            Map<String, String> headers,
            Object body,
            String rawBody,
            String txId) {
        Optional<EndpointRegistry.MatchedEndpoint> matchedOpt = endpointRegistry.match(method, relativePath);
        if (matchedOpt.isEmpty()) {
            return EndpointResponse.error(404, "No hosted endpoint matches " + method + " " + relativePath);
        }
        EndpointRegistry.MatchedEndpoint matched = matchedOpt.get();
        EndpointDefinition def = matched.definition();
        if (iamService != null && iamService.isAuthEnabled()) {
            try {
                iamService.requireEndpointPermission(def, method, relativePath);
            } catch (SecurityException e) {
                return EndpointResponse.error(403, e.getMessage());
            }
        }

        EndpointRequest request = EndpointRequest.builder()
                .method(method)
                .path(relativePath)
                .pathTemplate(def.pathTemplate())
                .pathParams(matched.pathParams())
                .queryParams(queryParams)
                .headers(headers)
                .body(body)
                .rawBody(rawBody)
                .datasourceId(def.datasourceId())
                .transactionId(txId)
                .build();

        EndpointResponse resp = switch (def.handlerKind()) {
            case PLUGIN -> dispatchPlugin(def, request);
            case SQL -> sqlTemplateExecutor.execute(def, request);
            case TABLE_RESOURCE -> dispatchTableResource(def, request);
            case PROCEDURE -> dispatchProcedure(def, request);
        };
        if (def.handlerKind() == EndpointDefinition.HandlerKind.PLUGIN
                && resp.getStatusCode() == 200
                && ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method))
                && resp.getEtag() != null
                && HttpEtagSupport.matchesIfNoneMatch(request.getHeaders(), resp.getEtag())) {
            EndpointResponse notMod = EndpointResponse.notModified(resp.getEtag());
            String cacheControl = resp.header("Cache-Control");
            if (cacheControl != null && !cacheControl.isBlank()) {
                notMod = notMod.withHeader("Cache-Control", cacheControl);
            }
            String vary = resp.header("Vary");
            if (vary != null && !vary.isBlank()) {
                notMod = notMod.withHeader("Vary", vary);
            }
            return notMod;
        }
        return resp;
    }

    private EndpointResponse dispatchPlugin(EndpointDefinition def, EndpointRequest request) {
        if (def.pluginName() == null || def.pluginName().isBlank()) {
            return EndpointResponse.error(500, "PLUGIN endpoint missing pluginName: " + def.endpointId());
        }
        CellContext context = mutationService.createContext(def.datasourceId(), request.getTransactionId());
        return logicExecutor.executeEndpoint(def, request, context);
    }

    private EndpointResponse dispatchTableResource(EndpointDefinition def, EndpointRequest request) {
        if (def.datasourceId() == null || def.datasourceId().isBlank()
                || def.tableName() == null || def.tableName().isBlank()) {
            return EndpointResponse.error(500, "TABLE_RESOURCE endpoint requires datasourceId and tableName");
        }
        String dsId = def.datasourceId();
        String table = def.tableName();
        String pk = resolvePrimaryKeyParam(request.getPathParams());
        String verb = request.getMethod();

        try {
            GridDataProvider provider = providerRegistry.resolve(dsId);
            String canonicalDsId = provider.canonicalizeDatasourceId(dsId);
            return switch (verb) {
                case "GET" -> {
                    if (pk != null) {
                        Optional<Map<String, Object>> rowOpt = provider.findByPrimaryKey(canonicalDsId, table, pk);
                        if (rowOpt.isEmpty()) {
                            yield EndpointResponse.error(404, "Row not found: " + pk);
                        }
                        Map<String, Object> row = rowOpt.get();
                        String etag = HttpEtagSupport.strongEtagForJson(row);
                        if (HttpEtagSupport.matchesIfNoneMatch(request.getHeaders(), etag)) {
                            yield EndpointResponse.notModified(etag).withHeader("Cache-Control", "no-cache");
                        }
                        yield EndpointResponse.ok(row).withEtag(etag).withHeader("Cache-Control", "no-cache");
                    }
                    int limit = parseInt(request.queryParam("limit"), 100);
                    int offset = parseInt(request.queryParam("offset"), 0);
                    String cursor = request.queryParam("cursor");
                    String filter = request.queryParam("filter");
                    String filterColumn = request.queryParam("filterColumn");
                    boolean includeTotal = !"false".equalsIgnoreCase(request.queryParam("includeTotal"));
                    QueryResult qr = provider.listRows(
                            canonicalDsId, table, request.getQueryParams(), limit, offset,
                            cursor, request.queryParam("sortBy"), request.queryParam("sortDir"),
                            filter, filterColumn, includeTotal);
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("columns", qr.getColumns());
                    out.put("rows", qr.getRows());
                    out.put("count", qr.rowCount());
                    if (qr.getPageInfo() != null) {
                        out.put("pageInfo", qr.getPageInfo());
                    }
                    String etag = HttpEtagSupport.strongEtagForJson(out);
                    if (HttpEtagSupport.matchesIfNoneMatch(request.getHeaders(), etag)) {
                        yield EndpointResponse.notModified(etag).withHeader("Cache-Control", "no-cache");
                    }
                    yield EndpointResponse.ok(out).withEtag(etag).withHeader("Cache-Control", "no-cache");
                }
                case "POST" -> {
                    Map<String, Object> values = request.bodyAsMap();
                    var res = mutationService.insertRow(canonicalDsId, table, values, request.getTransactionId());
                    if (!res.approved()) {
                        yield rejectedResponse(res);
                    }
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("status", "APPROVED");
                    out.put("row", res.row());
                    EndpointResponse created = EndpointResponse.created(out);
                    yield res.row() != null ? created.withEtag(HttpEtagSupport.strongEtagForJson(res.row())) : created;
                }
                case "PUT", "PATCH" -> {
                    if (pk == null) {
                        yield EndpointResponse.error(400, verb + " TABLE_RESOURCE requires a path parameter such as :id or :pk");
                    }
                    RowPrecondition pre = RowPrecondition.ofIfMatch(
                            HttpEtagSupport.firstHeaderIgnoreCase(request.getHeaders(), "If-Match"));
                    Map<String, Object> updates = request.bodyAsMap();
                    var res = mutationService.updateRow(
                            canonicalDsId, table, pk, updates, verb, request.getTransactionId(), pre);
                    if (res.notFound()) {
                        yield EndpointResponse.error(404, res.rejectionReason());
                    }
                    if (!res.approved()) {
                        yield rejectedResponse(res);
                    }
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("status", "APPROVED");
                    out.put("updated", res.affected());
                    out.put("row", res.row());
                    String newEtag = HttpEtagSupport.strongEtagForRow(res.row());
                    if (newEtag != null) {
                        out.put("etag", newEtag);
                    }
                    EndpointResponse ok = EndpointResponse.ok(out);
                    yield newEtag != null ? ok.withEtag(newEtag) : ok;
                }
                case "DELETE" -> {
                    if (pk == null) {
                        yield EndpointResponse.error(400, "DELETE TABLE_RESOURCE requires a path parameter such as :id or :pk");
                    }
                    RowPrecondition pre = RowPrecondition.ofIfMatch(
                            HttpEtagSupport.firstHeaderIgnoreCase(request.getHeaders(), "If-Match"));
                    var res = mutationService.deleteRow(
                            canonicalDsId, table, pk, request.getTransactionId(), pre);
                    if (res.notFound()) {
                        yield EndpointResponse.error(404, res.rejectionReason());
                    }
                    if (!res.approved()) {
                        yield rejectedResponse(res);
                    }
                    yield EndpointResponse.ok(Map.of("status", "APPROVED", "deleted", res.affected()));
                }
                default -> EndpointResponse.error(405, "Unsupported method for TABLE_RESOURCE: " + verb);
            };
        } catch (PreconditionFailedException pfe) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", pfe.getMessage());
            body.put("status", pfe.getStatusCode());
            body.put("code", "PRECONDITION_FAILED");
            if (pfe.getCurrentEtag() != null) {
                body.put("currentEtag", pfe.getCurrentEtag());
            }
            if (pfe.getDetails() != null && !pfe.getDetails().isEmpty()) {
                body.putAll(pfe.getDetails());
            }
            EndpointResponse resp = EndpointResponse.status(pfe.getStatusCode(), body);
            return pfe.getCurrentEtag() != null ? resp.withEtag(pfe.getCurrentEtag()) : resp;
        } catch (SecurityException e) {
            return EndpointResponse.error(403, e.getMessage());
        } catch (IllegalArgumentException e) {
            return EndpointResponse.error(400, e.getMessage());
        } catch (Exception e) {
            return EndpointResponse.error(500, "TABLE_RESOURCE error: " + e.getMessage());
        }
    }

    private EndpointResponse dispatchProcedure(EndpointDefinition def, EndpointRequest request) {
        if (sqlObjectService == null) {
            return EndpointResponse.error(500, "SQL procedure execution service is not configured");
        }
        String dsId = def.datasourceId();
        String procName = (def.tableName() != null && !def.tableName().isBlank())
                ? def.tableName().trim()
                : (def.pluginName() != null ? def.pluginName().trim() : null);
        if (dsId == null || dsId.isBlank() || procName == null || procName.isBlank()) {
            return EndpointResponse.error(500, "PROCEDURE endpoint requires datasourceId and tableName (procedure name)");
        }
        try {
            Map<String, Object> namedParams = new LinkedHashMap<>();
            if (def.defaultParams() != null) {
                namedParams.putAll(def.defaultParams());
            }
            Map<String, Object> bodyMap = request.bodyAsMap();
            List<Object> positionalParams = new ArrayList<>();
            if (!bodyMap.isEmpty()) {
                Object paramsObj = bodyMap.get("params");
                if (paramsObj instanceof List<?> list) {
                    positionalParams.addAll(list);
                } else if (bodyMap.get("namedParams") instanceof Map<?, ?> nm) {
                    for (Map.Entry<?, ?> e : nm.entrySet()) {
                        if (e.getKey() != null) namedParams.put(String.valueOf(e.getKey()), e.getValue());
                    }
                } else {
                    namedParams.putAll(bodyMap);
                }
            }
            namedParams.putAll(request.getQueryParams());
            namedParams.putAll(request.getPathParams());
            int maxRows = parseInt(request.queryParam("maxRows"), 500);
            ProcedureExecutionResult res = sqlObjectService.executeProcedure(
                    dsId, procName, namedParams, positionalParams, maxRows);
            return EndpointResponse.ok(res);
        } catch (SecurityException e) {
            return EndpointResponse.error(403, e.getMessage());
        } catch (IllegalArgumentException | UnsupportedOperationException e) {
            return EndpointResponse.error(400, e.getMessage());
        } catch (Exception e) {
            return EndpointResponse.error(500, "PROCEDURE error: " + e.getMessage());
        }
    }

    private static EndpointResponse rejectedResponse(GuardedMutationService.MutationResult res) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "REJECTED");
        if (res.rejectedColumn() != null) {
            body.put("column", res.rejectedColumn());
        }
        body.put("reason", res.rejectionReason());
        return EndpointResponse.status(422, body);
    }

    private static String resolvePrimaryKeyParam(Map<String, String> pathParams) {
        if (pathParams == null || pathParams.isEmpty()) {
            return null;
        }
        for (String key : new String[]{"id", "pk", "key"}) {
            if (pathParams.containsKey(key)) {
                return pathParams.get(key);
            }
        }
        return pathParams.values().iterator().next();
    }

    private static int parseInt(String raw, int defaultVal) {
        if (raw == null || raw.isBlank()) {
            return defaultVal;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }
}
