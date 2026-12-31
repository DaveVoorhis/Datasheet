package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.mcp.McpPolicyConfig;
import org.reldb.datasheet.mcp.McpServerContext;
import org.reldb.datasheet.mcp.McpServerService;
import org.reldb.datasheet.sdk.SdkVersion;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.store.DatasheetManifest;
import org.reldb.datasheet.store.DatasheetNotFoundException;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.store.DatasheetUiState;
import org.reldb.datasheet.util.UrlPathSupport;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Route module for Site-level info/datasheet lifecycle and per-datasheet workspace info.
 */
@RequiredArgsConstructor
public class SiteInfoAndDatasheetRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        // Site-level routes (keep /api/v1/cell/info as backward-compatible alias)
        router.get("/api/v1/site/info").blockingHandler(s.blocking(this::handleSiteInfo), false);
        router.get("/api/v1/cell/info").blockingHandler(s.blocking(this::handleSiteInfo), false);
        router.get("/api/v1/datasheets").blockingHandler(s.blocking(this::handleListDatasheets), false);
        router.post("/api/v1/datasheets").blockingHandler(s.blocking(this::handleCreateDatasheet), false);
        router.post("/api/v1/datasheets/mount").blockingHandler(s.blocking(this::handleMountDatasheet), false);
        router.post("/api/v1/datasheets/import").blockingHandler(s.blocking(this::handleImportDatasheet), false);
        router.post("/api/v1/datasheets/:id/set-default").blockingHandler(s.blocking(this::handleSetDefaultDatasheet), false);
        router.post("/api/v1/datasheets/:id/unload").blockingHandler(s.blocking(this::handleUnloadDatasheet), false);
        router.post("/api/v1/datasheets/:id/save").blockingHandler(s.blocking(this::handleSaveDatasheet), false);
        router.put("/api/v1/datasheets/:id/last-view").blockingHandler(s.blocking(this::handleSetLastDisplayedView), false);
        router.patch("/api/v1/datasheets/:id").blockingHandler(s.blocking(this::handleUpdateDatasheetMetadata), false);
        router.delete("/api/v1/datasheets/:id").blockingHandler(s.blocking(this::handleDeleteDatasheet), false);
        router.get("/api/v1/datasheets/:id/export").blockingHandler(s.blocking(this::handleExportDatasheet), false);

        // Datasheet-scoped workspace info
        router.get(RouterSupport.DS_PREFIX + "/api/v1/info").blockingHandler(s.blockingDs(this::handleDatasheetInfo), false);
    }

    private void handleSiteInfo(RoutingContext ctx) {
        IamPrincipal principal = s.iamService.currentPrincipalOrDefault();
        boolean isAdmin = !s.iamService.isAuthEnabled() || s.iamService.isAdmin(principal);
        String defaultId = s.datasheetManager.getDefaultDatasheetId();
        List<Map<String, Object>> dsSummaries = s.datasheetManager.listSummaries();
        if (!isAdmin) {
            dsSummaries = stripPathKeys(dsSummaries);
        }
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("siteId", s.config.siteId());
        info.put("engineVersion", EngineVersion.versionString());
        info.put("sdkVersion", SdkVersion.versionString());
        info.put("versions", EngineVersion.toMetadataMap());
        if (isAdmin) {
            info.put("siteDataDir", s.config.dataDir().toAbsolutePath().normalize().toString());
        }
        info.put("baseUrl", s.resolveRequestBaseUrl(ctx));
        info.put("runtimeMode", (s.config.workerBaseUrl() == null || s.config.workerBaseUrl().isBlank())
                ? "jvm-inprocess" : "jvm-container");
        info.put("defaultDatasheetId", defaultId);
        info.put("loadedDatasheetIds", s.datasheetManager.getLoadedDatasheetIds());
        info.put("datasheets", dsSummaries);
        info.put("exposedResources", s.datasheetManager.listAllExposedResources(principal));
        if (s.config.standaloneAppId() != null) {
            info.put("standaloneAppId", s.config.standaloneAppId());
            info.put("standaloneDatasheetId",
                    s.config.standaloneDatasheetId() != null ? s.config.standaloneDatasheetId() : defaultId);
        }
        info.put("authEnabled", s.iamService.isAuthEnabled());
        info.put("iam", s.iamService.statusSummary(principal));
        info.put("workers", s.workerPool.listAll());
        Map<String, Object> mcpInfo = new LinkedHashMap<>();
        mcpInfo.put("streamableHttp", "/mcp");
        mcpInfo.put("sse", "/mcp/sse");
        mcpInfo.put("protocolVersion", McpServerService.PROTOCOL_VERSION);
        mcpInfo.put("profile", s.config.mcpPolicy().profile() != null
                ? s.config.mcpPolicy().profile().wireName() : "auto");
        if (!s.config.mcpPolicy().allowTools().isEmpty()) {
            mcpInfo.put("allowTools", s.config.mcpPolicy().allowTools());
        }
        if (!s.config.mcpPolicy().denyTools().isEmpty()) {
            mcpInfo.put("denyTools", s.config.mcpPolicy().denyTools());
        }
        info.put("mcp", mcpInfo);
        info.put("coreOnly", s.config.coreOnly());
        JsonSupport.sendJsonWithEtag(ctx, 200, info, "no-cache", "Authorization");
    }

    private void handleDatasheetInfo(RoutingContext ctx, DatasheetRuntime rt) {
        IamPrincipal principal = s.iamService.currentPrincipalOrDefault();
        boolean isAdmin = !s.iamService.isAuthEnabled() || s.iamService.isAdmin(principal);
        String dsId = rt.getId();
        String encDs = UrlPathSupport.encodePathSegment(dsId);
        String dsBasePath = "/datasheets/" + encDs;

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("siteId", s.config.siteId());
        info.put("datasheetId", dsId);
        info.put("defaultDatasheetId", s.datasheetManager.getDefaultDatasheetId());
        info.put("loadedDatasheetIds", s.datasheetManager.getLoadedDatasheetIds());
        info.put("engineVersion", EngineVersion.versionString());
        info.put("sdkVersion", SdkVersion.versionString());
        info.put("versions", EngineVersion.toMetadataMap());
        if (isAdmin) {
            info.put("siteDataDir", s.config.dataDir().toAbsolutePath().normalize().toString());
        }
        info.put("baseUrl", s.resolveRequestBaseUrl(ctx));
        info.put("runtimeMode", (s.config.workerBaseUrl() == null || s.config.workerBaseUrl().isBlank())
                ? "jvm-inprocess" : "jvm-container");

        boolean isDefault = dsId.equals(s.datasheetManager.getDefaultDatasheetId());
        Map<String, Object> dsSummary = new LinkedHashMap<>(rt.getSummary(principal.subject(), isDefault));
        List<Map<String, Object>> dsSummaries = s.datasheetManager.listSummaries();
        List<Map<String, Object>> fileSummaries = s.buildFileSummaries(rt);
        if (!isAdmin) {
            dsSummary.remove("dataDir");
            dsSummary.remove("codeDir");
            dsSummary.remove("customCodeDir");
            dsSummaries = stripPathKeys(dsSummaries);
            fileSummaries = stripPathKeys(fileSummaries);
        }
        info.put("datasheet", dsSummary);
        info.put("datasheets", dsSummaries);

        List<DatasourceConfig.Summary> sqlDs = rt.getCatalog().listSummaries().stream()
                .filter(d -> s.canReadDatasource(d.id())).toList();
        List<Map<String, Object>> restDs = rt.getRestCatalog().listSummaries().stream()
                .filter(d -> s.canReadDatasource(String.valueOf(d.get("datasourceId")))).toList();
        List<Map<String, Object>> derivedDs = rt.getDerivedCatalog().listSummaries().stream()
                .filter(v -> s.canReadResource(IamResourceType.VIEW, String.valueOf(v.get("id")))
                        || s.iamService.hasTablePermission(principal, "views", String.valueOf(v.get("id")), "read")).toList();
        List<Map<String, Object>> updatesList = rt.getUpdateService().listSummaries().stream()
                .filter(u -> s.canReadResource(IamResourceType.UPDATE, String.valueOf(u.get("id")))).toList();
        List<Map<String, Object>> exposedList = rt.getExposedResourceService().listSummaries(s.config.siteId()).stream()
                .filter(r -> s.canReadDatasource(String.valueOf(r.get("datasourceId")))).toList();
        List<Map<String, Object>> extDs = rt.getExternalDsCatalog().listSummaries().stream()
                .filter(d -> s.canReadDatasource(String.valueOf(d.get("datasourceId")))).toList();
        List<Map<String, Object>> progDs = s.buildProgrammaticSummaries(rt).stream()
                .filter(d -> s.canReadDatasource(String.valueOf(d.get("datasourceId")))).toList();
        List<Map<String, Object>> filteredFiles = fileSummaries.stream()
                .filter(d -> s.canReadDatasource(String.valueOf(d.get("datasourceId")))).toList();
        List<FormDefinition> visibleForms = s.config.coreOnly()
                ? List.of()
                : rt.getFormCatalog().listForms().stream()
                        .filter(f -> s.canReadResource(IamResourceType.FORM, f.id())).toList();
        List<Map<String, Object>> visibleApps = s.config.coreOnly()
                ? List.of()
                : s.buildApplicationSummaries(rt).stream()
                        .filter(a -> s.canReadResource(IamResourceType.APPLICATION, String.valueOf(a.get("id")))).toList();
        List<Map<String, Object>> visibleReports = s.config.coreOnly()
                ? List.of()
                : s.buildReportSummaries(rt).stream()
                        .filter(r -> s.canReadResource(IamResourceType.REPORT, String.valueOf(r.get("id")))).toList();

        info.put("datasources", sqlDs);
        info.put("restDatasources", restDs);
        info.put("derivedDatasources", derivedDs);
        info.put("updates", updatesList);
        info.put("exposedResources", exposedList);
        info.put("dsDatasources", extDs);
        info.put("programmaticDatasources", progDs);
        info.put("fileDatasources", filteredFiles);
        info.put("forms", visibleForms);
        info.put("applications", visibleApps);
        info.put("reports", visibleReports);

        List<String> allDsIds = new ArrayList<>();
        sqlDs.forEach(d -> allDsIds.add(d.id()));
        restDs.forEach(d -> allDsIds.add(String.valueOf(d.get("datasourceId"))));
        extDs.forEach(d -> allDsIds.add(String.valueOf(d.get("datasourceId"))));
        progDs.forEach(d -> allDsIds.add(String.valueOf(d.get("datasourceId"))));
        filteredFiles.forEach(d -> allDsIds.add(String.valueOf(d.get("datasourceId"))));
        info.put("capabilities", s.iamService.computeCapabilities(
                principal,
                allDsIds,
                visibleForms.stream().map(FormDefinition::id).toList(),
                visibleReports.stream().map(r -> String.valueOf(r.get("id"))).toList(),
                visibleApps.stream().map(a -> String.valueOf(a.get("id"))).toList()));
        if (s.config.standaloneAppId() != null) {
            info.put("standaloneAppId", s.config.standaloneAppId());
        }
        info.put("datasourceRenames", rt.listDatasourceRenames());
        info.put("endpoints", rt.getEndpointRegistry().listAll());
        info.put("openapiUrl", dsBasePath + "/api/v1/endpoints/openapi.json");
        Map<String, Object> mcpInfo = new LinkedHashMap<>();
        mcpInfo.put("streamableHttp", dsBasePath + "/mcp");
        mcpInfo.put("sse", dsBasePath + "/mcp/sse");
        mcpInfo.put("protocolVersion", McpServerService.PROTOCOL_VERSION);
        mcpInfo.put("effectiveProfile", s.mcpService.resolvePolicyForDatasheet(
                rt.getId(), McpServerContext.TransportKind.HTTP, true).effectiveProfile().wireName());
        if (rt.getMcpPolicy() != null && !rt.getMcpPolicy().isEmpty()) {
            mcpInfo.put("mcpPolicy", rt.getMcpPolicy().toSummaryMap());
        }
        info.put("mcp", mcpInfo);
        info.put("coreOnly", s.config.coreOnly());
        info.put("pendingChangesCount", rt.getPendingChangeService().countPending());
        info.put("streaming", Map.of(
                "sse", dsBasePath + "/stream/events",
                "websocket", dsBasePath + "/ws/grid",
                "formats", List.of("json", "cbor", "msgpack"),
                "subscribers", s.eventBus.subscriberCount()));
        info.put("iam", s.iamService.statusSummary(principal));
        info.put("gitRepos", rt.getGitManager().listRepositories());
        info.put("plugins", rt.getLogicExecutor().listAvailablePlugins());
        info.put("pluginDescriptors", rt.getLogicExecutor().listPluginDescriptors());
        info.put("hooks", rt.getHookRegistry().listAll());
        info.put("workers", s.workerPool.listAll());
        info.put("artifacts", rt.getGitArtifactService().listArtifacts());
        info.put("codeWorkspace", rt.getCodeWorkspaceManager().getWorkspaceSummary(isAdmin));
        info.put("peers", rt.getSiteRegistry().listPeers());
        info.put("datasheetTypes", rt.getTypeService().listAllTypes());
        info.put("sharedTypes", rt.getTypeService().listSharedTypes());
        info.put("systemDatasource", s.buildSystemDatasourceSummary());
        info.put("systemDatasources", s.buildSystemDatasourcesSummary(rt));
        JsonSupport.sendJsonWithEtag(ctx, 200, info, "no-cache", "Authorization");
    }

    private void handleListDatasheets(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "defaultDatasheetId", s.datasheetManager.getDefaultDatasheetId(),
                "loadedDatasheetIds", s.datasheetManager.getLoadedDatasheetIds(),
                "datasheets", s.datasheetManager.listSummaries()));
    }

    private void handleCreateDatasheet(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String id = RouterSupport.textOrNull(body, "id");
            if (id == null) {
                JsonSupport.sendError(ctx, 400, "Missing required 'id' field");
                return;
            }
            String name = RouterSupport.textOrNull(body, "name");
            String description = RouterSupport.textOrNull(body, "description");
            String customDataDir = RouterSupport.textOrNull(body, "dataDir");
            String customCodeDir = RouterSupport.textOrNull(body, "codeDir");
            String cloneFromId = RouterSupport.textOrNull(body, "cloneFromId");
            if (cloneFromId == null && body.path("cloneDefault").asBoolean(false)) {
                cloneFromId = s.datasheetManager.getDefaultDatasheetId();
            }
            DatasheetManifest created = s.datasheetManager.createDatasheet(
                    id,
                    name,
                    description,
                    cloneFromId,
                    customDataDir == null ? null : Path.of(customDataDir),
                    customCodeDir);
            s.eventBus.publishSiteEvent("DATASHEET_CREATED", null, created.id(), null);
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "created",
                    "defaultDatasheetId", s.datasheetManager.getDefaultDatasheetId(),
                    "dataDir", s.datasheetManager.getDataDir(created.id()).toString(),
                    "datasheet", created.redactedCopy()));
        } catch (DatasheetNotFoundException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleMountDatasheet(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String dir = RouterSupport.textOrNull(body, "dataDir");
            if (dir == null) {
                JsonSupport.sendError(ctx, 400, "Missing required 'dataDir' field");
                return;
            }
            String idOverride = RouterSupport.textOrNull(body, "id");
            DatasheetManifest mounted = s.datasheetManager.mountDatasheet(Path.of(dir), idOverride);
            s.eventBus.publishSiteEvent("DATASHEET_CREATED", null, mounted.id(), null);
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "mounted",
                    "defaultDatasheetId", s.datasheetManager.getDefaultDatasheetId(),
                    "dataDir", s.datasheetManager.getDataDir(mounted.id()).toString(),
                    "datasheet", mounted.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSetDefaultDatasheet(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        s.datasheetManager.setDefaultDatasheetId(id);
        JsonSupport.sendJson(ctx, 200, Map.of(
                "status", "default_updated",
                "defaultDatasheetId", s.datasheetManager.getDefaultDatasheetId()));
    }

    private void handleUnloadDatasheet(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        if (!s.datasheetManager.exists(id)) {
            JsonSupport.sendError(ctx, 404, "Datasheet not found: " + id);
            return;
        }
        boolean unloaded = s.datasheetManager.unloadDatasheet(id);
        JsonSupport.sendJson(ctx, 200, Map.of(
                "status", unloaded ? "unloaded" : "not_loaded",
                "id", id,
                "unloaded", unloaded,
                "loadedDatasheetIds", s.datasheetManager.getLoadedDatasheetIds()));
    }

    private void handleSaveDatasheet(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        DatasheetManifest saved = s.datasheetManager.persistDatasheet(id);
        JsonSupport.sendJson(ctx, 200, Map.of("status", "saved", "datasheet", saved.redactedCopy()));
    }

    private void handleUpdateDatasheetMetadata(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String name = RouterSupport.textOrNull(body, "name");
            String description = body.has("description") ? body.get("description").asText("") : null;
            boolean hasCodeDir = body.has("codeDir");
            String codeDir = hasCodeDir ? (body.get("codeDir").isNull() ? null : body.get("codeDir").asText("")) : null;
            boolean hasMcpPolicy = body.has("mcpPolicy");
            McpPolicyConfig mcpPolicy = null;
            if (hasMcpPolicy && !body.get("mcpPolicy").isNull()) {
                if (!body.get("mcpPolicy").isObject()) {
                    JsonSupport.sendError(ctx, 400, "mcpPolicy must be a JSON object or null");
                    return;
                }
                mcpPolicy = JsonSupport.MAPPER.treeToValue(body.get("mcpPolicy"), McpPolicyConfig.class);
            }
            DatasheetManifest updated = s.datasheetManager.updateMetadata(
                    id, name, description, codeDir, hasCodeDir, mcpPolicy, hasMcpPolicy);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "datasheet", updated.redactedCopy()));
        } catch (DatasheetNotFoundException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteDatasheet(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        boolean deleteFiles = Boolean.parseBoolean(ctx.queryParams().get("deleteFiles"));
        try {
            s.datasheetManager.deleteDatasheet(id, deleteFiles);
            s.eventBus.publishSiteEvent("DATASHEET_DELETED", null, id, null);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "deleted",
                    "id", id,
                    "defaultDatasheetId", s.datasheetManager.getDefaultDatasheetId()));
        } catch (DatasheetNotFoundException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSetLastDisplayedView(RoutingContext ctx) {
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String targetId = ctx.pathParam("id");
            if (targetId == null || targetId.isBlank()) {
                targetId = RouterSupport.textOrNull(body, "datasheetId");
            }
            if (targetId == null || targetId.isBlank()) {
                targetId = s.datasheetManager.getDefaultDatasheetId();
            }
            Long updatedAt = (body != null && body.has("updatedAt") && body.get("updatedAt").isNumber())
                    ? body.get("updatedAt").asLong()
                    : null;
            DatasheetUiState.LastDisplayedView view;
            if (body == null
                    || body.path("clear").asBoolean(false)
                    || !body.has("view")
                    || body.get("view").isNull()) {
                view = null;
            } else {
                view = JsonSupport.MAPPER.treeToValue(body.get("view"), DatasheetUiState.LastDisplayedView.class);
            }
            String subject = s.iamService.currentPrincipalOrDefault().subject();
            DatasheetUiState.LastViewEntry saved = s.datasheetManager.setLastDisplayedView(targetId, subject, view, updatedAt);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "ok");
            out.put("datasheetId", targetId);
            out.put("lastDisplayedView", saved);
            JsonSupport.sendJson(ctx, 200, out);
        } catch (DatasheetNotFoundException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            Throwable cause = e.getCause();
            String msg = (cause instanceof IllegalArgumentException && cause.getMessage() != null)
                    ? cause.getMessage()
                    : e.getMessage();
            JsonSupport.sendError(ctx, 400, msg);
        }
    }

    private static List<Map<String, Object>> stripPathKeys(List<Map<String, Object>> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>(items.size());
        for (Map<String, Object> item : items) {
            Map<String, Object> copy = new LinkedHashMap<>(item);
            copy.remove("dataDir");
            copy.remove("codeDir");
            copy.remove("customCodeDir");
            copy.remove("resolvedPath");
            copy.remove("filePath");
            out.add(copy);
        }
        return out;
    }

    private void handleExportDatasheet(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        DatasheetManifest exported = s.datasheetManager.exportDatasheet(id, true);
        JsonSupport.sendJson(ctx, 200, exported);
    }

    private void handleImportDatasheet(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean overwrite = body.path("overwrite").asBoolean(false);
            JsonNode manifestNode = body.has("datasheet") ? body.get("datasheet") : body;
            DatasheetManifest manifest = JsonSupport.MAPPER.treeToValue(manifestNode, DatasheetManifest.class);
            DatasheetManifest imported = s.datasheetManager.importDatasheet(manifest, overwrite);
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "imported",
                    "defaultDatasheetId", s.datasheetManager.getDefaultDatasheetId(),
                    "datasheet", imported.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }
}
