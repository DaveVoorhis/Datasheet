package org.reldb.datasheet.cell.engine.endpoint;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.cell.engine.execution.GuardedMutationService;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.iam.IamService;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.EndpointRequest;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;

import java.util.LinkedHashMap;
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

        return switch (def.handlerKind()) {
            case PLUGIN -> dispatchPlugin(def, request);
            case SQL -> sqlTemplateExecutor.execute(def, request);
            case TABLE_RESOURCE -> dispatchTableResource(def, request);
        };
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
            return switch (verb) {
                case "GET" -> {
                    if (pk != null) {
                        Optional<Map<String, Object>> row = provider.findByPrimaryKey(dsId, table, pk);
                        yield row.map(EndpointResponse::ok)
                                .orElseGet(() -> EndpointResponse.error(404, "Row not found: " + pk));
                    }
                    int limit = parseInt(request.queryParam("limit"), 100);
                    int offset = parseInt(request.queryParam("offset"), 0);
                    QueryResult qr = provider.listRows(
                            dsId, table, request.getQueryParams(), limit, offset,
                            request.queryParam("sortBy"), request.queryParam("sortDir"));
                    yield EndpointResponse.ok(Map.of(
                            "columns", qr.getColumns(),
                            "rows", qr.getRows(),
                            "count", qr.rowCount()));
                }
                case "POST" -> {
                    Map<String, Object> values = request.bodyAsMap();
                    var res = mutationService.insertRow(dsId, table, values, request.getTransactionId());
                    if (!res.approved()) {
                        yield rejectedResponse(res);
                    }
                    yield EndpointResponse.created(Map.of("status", "APPROVED", "row", res.row()));
                }
                case "PUT", "PATCH" -> {
                    if (pk == null) {
                        yield EndpointResponse.error(400, verb + " TABLE_RESOURCE requires a path parameter such as :id or :pk");
                    }
                    Map<String, Object> updates = request.bodyAsMap();
                    var res = mutationService.updateRow(dsId, table, pk, updates, verb, request.getTransactionId());
                    if (res.notFound()) {
                        yield EndpointResponse.error(404, res.rejectionReason());
                    }
                    if (!res.approved()) {
                        yield rejectedResponse(res);
                    }
                    yield EndpointResponse.ok(Map.of(
                            "status", "APPROVED",
                            "updated", res.affected(),
                            "row", res.row()));
                }
                case "DELETE" -> {
                    if (pk == null) {
                        yield EndpointResponse.error(400, "DELETE TABLE_RESOURCE requires a path parameter such as :id or :pk");
                    }
                    var res = mutationService.deleteRow(dsId, table, pk, request.getTransactionId());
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
        } catch (IllegalArgumentException e) {
            return EndpointResponse.error(400, e.getMessage());
        } catch (Exception e) {
            return EndpointResponse.error(500, "TABLE_RESOURCE error: " + e.getMessage());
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
