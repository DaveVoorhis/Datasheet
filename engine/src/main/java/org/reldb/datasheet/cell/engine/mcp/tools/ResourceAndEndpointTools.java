package org.reldb.datasheet.cell.engine.mcp.tools;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.endpoint.OpenApiGenerator;
import org.reldb.datasheet.cell.engine.mcp.McpServerContext;
import org.reldb.datasheet.cell.engine.mcp.McpServerContext.ToolExecutionException;
import org.reldb.datasheet.cell.engine.mcp.McpToolModule;
import org.reldb.datasheet.cell.engine.mcp.McpToolRegistry.ToolSpec;
import org.reldb.datasheet.cell.engine.resource.ExposedDatasourceResource;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceRequest;
import org.reldb.datasheet.cell.engine.resource.ExternalDsConfig;
import org.reldb.datasheet.cell.engine.resource.ExternalDsDataService;
import org.reldb.datasheet.cell.sdk.EndpointResponse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.enumProp;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.prop;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.readOnlyHints;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.schema;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.stringArrayProp;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.writeHints;
import static org.reldb.datasheet.cell.engine.mcp.McpArgs.optText;
import static org.reldb.datasheet.cell.engine.mcp.McpArgs.readStringList;
import static org.reldb.datasheet.cell.engine.mcp.McpArgs.readStringMap;
import static org.reldb.datasheet.cell.engine.mcp.McpArgs.requireText;

/**
 * MCP tools for exposing/linking {@code ds://} resources and managing/invoking hosted REST endpoints.
 */
@RequiredArgsConstructor
public class ResourceAndEndpointTools implements McpToolModule {

    private final McpServerContext ctx;

    @Override
    public void register(Consumer<ToolSpec> registrar) {
        registrar.accept(new ToolSpec(
                "expose_resource",
                "Manage Exposed ds:// Resources",
                "Expose a local datasource as a shareable 'ds://<cellId>/resources/<resourceName>' URI, update its policy, unexpose it, or list all exposed resources.",
                schema(Map.of(
                        "action", enumProp("Operation to perform (default: expose)", List.of("expose", "update", "unexpose", "list")),
                        "datasourceId", prop("string", "Local datasource ID to expose (required for 'expose')"),
                        "resourceName", prop("string", "Public resource name (required for 'update'/'unexpose', optional for 'expose')"),
                        "description", prop("string", "Optional description"),
                        "includedTables", stringArrayProp("Optional allow-list of table names (empty = all tables)"),
                        "readOnly", prop("boolean", "Expose as read-only"),
                        "allowQuery", prop("boolean", "Allow remote parameterized SQL queries"),
                        "enabled", prop("boolean", "Enable/disable access")
                ), List.of()),
                writeHints(true),
                this::handleExposeResource));

        registrar.accept(new ToolSpec(
                "discover_peer_resources",
                "Discover Peer Cell ds:// Resources",
                "Query a peer Datasheet Cell's identity and list its exposed ds:// resources.",
                schema(Map.of(
                        "target", prop("string", "Peer base URL (e.g. 'http://localhost:8081'), registered cellId, or ds:// URI")
                ), List.of("target")),
                readOnlyHints(),
                this::handleDiscoverPeerResources));

        registrar.accept(new ToolSpec(
                "link_ds_resource",
                "Link External ds:// Resource",
                "Link a local or remote ds:// resource URI into this Cell as a virtual 'ds:<id>' datasource.",
                schema(Map.of(
                        "resourceUri", prop("string", "Target ds:// URI (e.g. 'ds://cell-a/resources/inventory-feed')"),
                        "id", prop("string", "Optional local short ID (mounted as 'ds:<id>')"),
                        "peerBaseUrl", prop("string", "Peer HTTP base URL if the cellId is not already registered"),
                        "readOnly", prop("boolean", "Mount as read-only locally (default: false)"),
                        "description", prop("string", "Optional description")
                ), List.of("resourceUri")),
                writeHints(false),
                this::handleLinkDsResource));

        registrar.accept(new ToolSpec(
                "list_endpoints",
                "List Hosted REST Endpoints",
                "List all hosted /endpoints/* REST routes on this Cell and optionally export the live OpenAPI 3.1.0 specification.",
                schema(Map.of(
                        "includeOpenApi", prop("boolean", "Include the full OpenAPI 3.1.0 specification JSON (default: false)")
                ), List.of()),
                readOnlyHints(),
                this::handleListEndpoints));

        registrar.accept(new ToolSpec(
                "manage_endpoint",
                "Manage Hosted REST Endpoint",
                "Register, update, or delete a hosted /endpoints/* REST route (handlerKind: TABLE_RESOURCE, SQL, or PLUGIN).",
                schema(Map.ofEntries(
                        Map.entry("action", enumProp("Operation to perform", List.of("register", "update", "delete"))),
                        Map.entry("endpointId", prop("string", "Endpoint ID (required for update/delete; optional for register)")),
                        Map.entry("method", prop("string", "HTTP method: GET, POST, PUT, PATCH, DELETE")),
                        Map.entry("pathTemplate", prop("string", "Route template relative to /endpoints (e.g. '/orders/:id')")),
                        Map.entry("handlerKind", enumProp("Handler type", List.of("TABLE_RESOURCE", "SQL", "PLUGIN"))),
                        Map.entry("pluginName", prop("string", "RestEndpointPlugin name (for PLUGIN)")),
                        Map.entry("datasourceId", prop("string", "Target datasource ID")),
                        Map.entry("tableName", prop("string", "Target table name (for TABLE_RESOURCE)")),
                        Map.entry("sqlTemplate", prop("string", "Parameterized SQL with :param placeholders (for SQL)")),
                        Map.entry("defaultParams", prop("object", "Default parameter values")),
                        Map.entry("description", prop("string", "Endpoint description")),
                        Map.entry("requestSchema", prop("object", "Optional JSON Schema for request body")),
                        Map.entry("responseSchema", prop("object", "Optional JSON Schema for response body")),
                        Map.entry("enabled", prop("boolean", "Whether endpoint is active (default: true)"))
                ), List.of("action")),
                writeHints(true),
                this::handleManageEndpoint));

        registrar.accept(new ToolSpec(
                "invoke_endpoint",
                "Invoke Hosted REST Endpoint",
                "Invoke one of this Cell's hosted /endpoints/* REST routes directly.",
                schema(Map.of(
                        "path", prop("string", "Endpoint path relative to /endpoints (e.g. '/quotes/SKU-1001' or '/inventory/items')"),
                        "method", prop("string", "HTTP method (default: GET)"),
                        "queryParams", prop("object", "Optional query parameters"),
                        "headers", prop("object", "Optional headers"),
                        "body", prop("object", "Optional JSON request body"),
                        "txId", prop("string", "Optional transaction ID")
                ), List.of("path")),
                writeHints(false),
                this::handleInvokeEndpoint));
    }

    private Map<String, Object> handleExposeResource(JsonNode args) throws Exception {
        String cellId = ctx.getConfig().cellId();
        String action = optText(args, "action");
        if (action == null) {
            action = "expose";
        }
        switch (action.toLowerCase(Locale.ROOT)) {
            case "list" -> {
                return Map.of("cellId", cellId,
                        "resources", ctx.getExposedResourceService().listSummaries(cellId));
            }
            case "expose" -> {
                ctx.requireAdmin();
                String dsId = requireText(args, "datasourceId");
                String resourceName = optText(args, "resourceName");
                String description = optText(args, "description");
                List<String> includedTables = readStringList(args, "includedTables");
                Boolean readOnly = args.has("readOnly") && !args.get("readOnly").isNull()
                        ? args.get("readOnly").asBoolean() : null;
                Boolean allowQuery = args.has("allowQuery") && !args.get("allowQuery").isNull()
                        ? args.get("allowQuery").asBoolean() : null;
                Boolean enabled = args.has("enabled") && !args.get("enabled").isNull()
                        ? args.get("enabled").asBoolean() : null;
                ExposedDatasourceResource saved = ctx.getExposedResourceService().expose(
                        cellId,
                        new ExposedResourceRequest(resourceName, dsId, description, includedTables, readOnly, allowQuery, enabled));
                ctx.getDatasheetManager().persistActive();
                return ctx.getExposedResourceService().toSummary(cellId, saved, false);
            }
            case "update" -> {
                ctx.requireAdmin();
                String resourceName = requireText(args, "resourceName");
                Map<String, Object> updates = JsonSupport.MAPPER.convertValue(args, new TypeReference<>() {});
                updates.remove("action");
                updates.remove("resourceName");
                ExposedDatasourceResource updated = ctx.getExposedResourceService().patch(resourceName, updates);
                ctx.getDatasheetManager().persistActive();
                return ctx.getExposedResourceService().toSummary(cellId, updated, false);
            }
            case "unexpose" -> {
                ctx.requireAdmin();
                String resourceName = requireText(args, "resourceName");
                boolean removed = ctx.getExposedResourceService().unexpose(resourceName);
                if (!removed) {
                    throw new IllegalArgumentException("Exposed resource not found: " + resourceName);
                }
                ctx.getDatasheetManager().persistActive();
                return Map.of("status", "unexposed", "resourceName", resourceName);
            }
            default -> throw new IllegalArgumentException("Unknown expose_resource action: " + action);
        }
    }

    private Map<String, Object> handleDiscoverPeerResources(JsonNode args) {
        if (ctx.isAuthEnabled()) {
            ctx.requireAdmin();
        }
        String target = requireText(args, "target");
        ExternalDsDataService.PeerDiscoveryResult discovered = ctx.getExternalDsDataService().discoverPeer(target);
        return JsonSupport.MAPPER.convertValue(discovered, new TypeReference<>() {});
    }

    private Map<String, Object> handleLinkDsResource(JsonNode args) {
        ctx.requireAdmin();
        String resourceUri = requireText(args, "resourceUri");
        String id = optText(args, "id");
        String peerBaseUrl = optText(args, "peerBaseUrl");
        boolean readOnly = args.path("readOnly").asBoolean(false);
        String description = optText(args, "description");

        ExternalDsConfig cfg = ctx.getExternalDsDataService().link(id, resourceUri, peerBaseUrl, readOnly, description);
        ctx.getDatasheetManager().persistActive();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "linked");
        out.put("id", cfg.id());
        out.put("datasourceId", cfg.fullDatasourceId());
        out.put("resourceUri", cfg.resourceUri());
        out.put("cellId", cfg.cellId());
        out.put("peerBaseUrl", cfg.peerBaseUrl());
        out.put("targetKind", cfg.targetKind());
        out.put("tables", cfg.tables());
        out.put("readOnly", cfg.effectiveReadOnly());
        out.put("allowQuery", cfg.allowQuery());
        out.put("description", cfg.description());
        return out;
    }

    private Map<String, Object> handleListEndpoints(JsonNode args) {
        boolean includeOpenApi = args.path("includeOpenApi").asBoolean(false);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("endpoints", ctx.getEndpointRegistry().listAll());
        if (includeOpenApi) {
            out.put("openApi", OpenApiGenerator.generate(
                    ctx.getConfig().cellId(), ctx.getConfig().selfBaseUrl(), ctx.getEndpointRegistry().listAll()));
        }
        return out;
    }

    private Map<String, Object> handleManageEndpoint(JsonNode args) {
        ctx.requireAdmin();
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        switch (action) {
            case "register" -> {
                Map<String, Object> map = JsonSupport.MAPPER.convertValue(args, new TypeReference<>() {});
                map.remove("action");
                EndpointDefinition def = JsonSupport.MAPPER.convertValue(map, EndpointDefinition.class);
                EndpointDefinition saved = ctx.getEndpointRegistry().register(def);
                ctx.getDatasheetManager().persistActive();
                return Map.of("status", "registered", "endpoint", saved);
            }
            case "update" -> {
                String endpointId = requireText(args, "endpointId");
                Map<String, Object> updates = JsonSupport.MAPPER.convertValue(args, new TypeReference<>() {});
                updates.remove("action");
                updates.remove("endpointId");
                EndpointDefinition updated = ctx.getEndpointRegistry().patch(endpointId, updates);
                ctx.getDatasheetManager().persistActive();
                return Map.of("status", "updated", "endpoint", updated);
            }
            case "delete" -> {
                String endpointId = requireText(args, "endpointId");
                if (!ctx.getEndpointRegistry().remove(endpointId)) {
                    throw new IllegalArgumentException("Endpoint not found: " + endpointId);
                }
                ctx.getDatasheetManager().persistActive();
                return Map.of("status", "deleted", "endpointId", endpointId);
            }
            default -> throw new IllegalArgumentException("Unknown manage_endpoint action: " + action);
        }
    }

    private Map<String, Object> handleInvokeEndpoint(JsonNode args) throws Exception {
        String path = requireText(args, "path");
        String method = optText(args, "method");
        if (method == null) {
            method = "GET";
        }
        Map<String, String> queryParams = readStringMap(args, "queryParams");
        Map<String, String> headers = readStringMap(args, "headers");
        Object body = null;
        String rawBody = null;
        if (args.has("body") && !args.get("body").isNull()) {
            body = JsonSupport.MAPPER.convertValue(args.get("body"), Object.class);
            rawBody = JsonSupport.MAPPER.writeValueAsString(body);
        }
        String txId = optText(args, "txId");

        EndpointResponse response = ctx.getEndpointDispatcher().dispatch(
                method, path, queryParams, headers, body, rawBody, txId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("statusCode", response.getStatusCode());
        out.put("headers", response.getHeaders());
        out.put("body", response.getBody());
        if (response.getStatusCode() >= 400) {
            throw new ToolExecutionException("Endpoint returned HTTP " + response.getStatusCode(), out);
        }
        return out;
    }
}
