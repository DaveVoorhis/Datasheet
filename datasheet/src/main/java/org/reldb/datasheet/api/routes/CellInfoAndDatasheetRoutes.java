package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.store.DatasheetManifest;
import org.reldb.datasheet.store.DatasheetUiState;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.mcp.McpServerService;
import org.reldb.datasheet.sdk.SdkVersion;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;

/**
 * Route module for CellInfoAndDatasheet.
 */
@RequiredArgsConstructor
public class CellInfoAndDatasheetRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/cell/info").blockingHandler(s.blocking(this::handleCellInfo), false);
        router.get("/api/v1/datasheets").blockingHandler(s.blocking(this::handleListDatasheets), false);
        router.get("/api/v1/datasheets/active").blockingHandler(s.blocking(this::handleGetActiveDatasheet), false);
        router.post("/api/v1/datasheets").blockingHandler(s.blocking(this::handleCreateDatasheet), false);
        router.post("/api/v1/datasheets/mount").blockingHandler(s.blocking(this::handleMountDatasheet), false);
        router.post("/api/v1/datasheets/import").blockingHandler(s.blocking(this::handleImportDatasheet), false);
        router.post("/api/v1/datasheets/active/save").blockingHandler(s.blocking(this::handleSaveActiveDatasheet), false);
        router.put("/api/v1/datasheets/active/last-view").blockingHandler(s.blocking(this::handleSetLastDisplayedView), false);
        router.put("/api/v1/datasheets/:id/last-view").blockingHandler(s.blocking(this::handleSetLastDisplayedView), false);
        router.post("/api/v1/datasheets/:id/activate").blockingHandler(s.blocking(this::handleActivateDatasheet), false);
        router.patch("/api/v1/datasheets/:id").blockingHandler(s.blocking(this::handleUpdateDatasheetMetadata), false);
        router.delete("/api/v1/datasheets/:id").blockingHandler(s.blocking(this::handleDeleteDatasheet), false);
        router.get("/api/v1/datasheets/:id/export").blockingHandler(s.blocking(this::handleExportDatasheet), false);
    }


    private void handleCellInfo(RoutingContext ctx) {
        IamPrincipal principal = s.iamService.currentPrincipalOrDefault();
        boolean isAdmin = !s.iamService.isAuthEnabled() || s.iamService.isAdmin(principal);
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("cellId", s.config.cellId());
        info.put("engineVersion", EngineVersion.versionString());
        info.put("sdkVersion", SdkVersion.versionString());
        info.put("versions", EngineVersion.toMetadataMap());
        if (isAdmin) {
            info.put("cellDataDir", s.config.dataDir().toAbsolutePath().normalize().toString());
        }
        info.put("baseUrl", s.resolveRequestBaseUrl(ctx));
        info.put("runtimeMode", (s.config.workerBaseUrl() == null || s.config.workerBaseUrl().isBlank())
                ? "jvm-inprocess" : "jvm-container");
        String subject = principal.subject();
        Map<String, Object> activeDs = new LinkedHashMap<>(s.datasheetManager.getActiveSummary(subject));
        List<Map<String, Object>> dsSummaries = s.datasheetManager.listSummaries();
        List<Map<String, Object>> fileSummaries = s.buildFileSummaries();
        if (!isAdmin) {
            activeDs.remove("dataDir");
            activeDs.remove("codeDir");
            activeDs.remove("customCodeDir");
            dsSummaries = stripPathKeys(dsSummaries);
            fileSummaries = stripPathKeys(fileSummaries);
        }
        info.put("activeDatasheet", activeDs);
        info.put("datasheets", dsSummaries);
        List<org.reldb.datasheet.catalog.DatasourceConfig.Summary> sqlDs = s.catalog.listSummaries().stream()
                .filter(d -> s.canReadDatasource(d.id())).toList();
        List<Map<String, Object>> restDs = s.restCatalog.listSummaries().stream()
                .filter(d -> s.canReadDatasource(String.valueOf(d.get("datasourceId")))).toList();
        List<Map<String, Object>> derivedDs = s.derivedCatalog.listSummaries().stream()
                .filter(v -> s.canReadResource(IamResourceType.VIEW, String.valueOf(v.get("id")))
                        || s.iamService.hasTablePermission(principal, "views", String.valueOf(v.get("id")), "read")).toList();
        List<Map<String, Object>> updatesList = (s.updateService != null
                ? s.updateService.listSummaries()
                : (s.updateCatalog != null ? s.updateCatalog.listSummaries() : List.<Map<String, Object>>of())).stream()
                .filter(u -> s.canReadResource(IamResourceType.UPDATE, String.valueOf(u.get("id")))).toList();
        List<Map<String, Object>> exposedList = s.exposedResourceService.listSummaries(s.config.cellId()).stream()
                .filter(r -> s.canReadDatasource(String.valueOf(r.get("datasourceId")))).toList();
        List<Map<String, Object>> extDs = s.externalDsCatalog.listSummaries().stream()
                .filter(d -> s.canReadDatasource(String.valueOf(d.get("datasourceId")))).toList();
        List<Map<String, Object>> progDs = s.buildProgrammaticSummaries().stream()
                .filter(d -> s.canReadDatasource(String.valueOf(d.get("datasourceId")))).toList();
        List<Map<String, Object>> filteredFiles = fileSummaries.stream()
                .filter(d -> s.canReadDatasource(String.valueOf(d.get("datasourceId")))).toList();
        List<org.reldb.datasheet.form.FormDefinition> visibleForms = (s.formCatalog != null
                ? s.formCatalog.listForms()
                : List.<org.reldb.datasheet.form.FormDefinition>of()).stream()
                .filter(f -> s.canReadResource(IamResourceType.FORM, f.id())).toList();
        List<Map<String, Object>> visibleApps = s.buildApplicationSummaries().stream()
                .filter(a -> s.canReadResource(IamResourceType.APPLICATION, String.valueOf(a.get("id")))).toList();
        List<Map<String, Object>> visibleReports = s.buildReportSummaries().stream()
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
                visibleForms.stream().map(org.reldb.datasheet.form.FormDefinition::id).toList(),
                visibleReports.stream().map(r -> String.valueOf(r.get("id"))).toList(),
                visibleApps.stream().map(a -> String.valueOf(a.get("id"))).toList()));
        if (s.config.standaloneAppId() != null) {
            info.put("standaloneAppId", s.config.standaloneAppId());
        }
        info.put("datasourceRenames", s.datasheetManager.listDatasourceRenames());
        info.put("endpoints", s.endpointRegistry.listAll());
        info.put("openapiUrl", "/api/v1/endpoints/openapi.json");
        info.put("mcp", Map.of(
                "streamableHttp", "/mcp",
                "sse", "/mcp/sse",
                "protocolVersion", McpServerService.PROTOCOL_VERSION));
        info.put("streaming", Map.of(
                "sse", "/api/v1/stream/events",
                "websocket", "/api/v1/ws/grid",
                "formats", List.of("json", "cbor", "msgpack"),
                "subscribers", s.eventBus.subscriberCount()));
        info.put("iam", s.iamService.statusSummary(s.iamService.currentPrincipalOrDefault()));
        info.put("gitRepos", s.gitManager.listRepositories());
        info.put("plugins", s.logicExecutor.listAvailablePlugins());
        info.put("pluginDescriptors", s.logicExecutor.listPluginDescriptors());
        info.put("hooks", s.hookRegistry.listAll());
        info.put("workers", s.workerPool.listAll());
        info.put("artifacts", s.artifactService.listArtifacts());
        if (s.codeWorkspaceManager != null) {
            info.put("codeWorkspace", s.codeWorkspaceManager.getWorkspaceSummary(isAdmin));
        }
        info.put("peers", s.cellRegistry.listPeers());
        if (s.typeService != null) {
            info.put("datasheetTypes", s.typeService.listAllTypes());
            info.put("sharedTypes", s.typeService.listSharedTypes());
        }
        info.put("systemDatasource", s.buildSystemDatasourceSummary());
        info.put("systemDatasources", s.buildSystemDatasourcesSummary());
        JsonSupport.sendJsonWithEtag(ctx, 200, info, "no-cache", "Authorization");
    }

    private void handleListDatasheets(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "activeDatasheetId", s.datasheetManager.getActiveId(),
                "activeDatasheet", s.datasheetManager.getActiveSummary(),
                "datasheets", s.datasheetManager.listSummaries()));
    }

    private void handleGetActiveDatasheet(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, s.datasheetManager.getActiveManifest().redactedCopy());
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
            boolean cloneActive = body.path("cloneActive").asBoolean(false);
            boolean activate = !body.has("activate") || body.path("activate").asBoolean(true);
            DatasheetManifest created = s.datasheetManager.createDatasheet(
                    id,
                    name,
                    description,
                    cloneActive,
                    activate,
                    customDataDir == null ? null : Path.of(customDataDir),
                    customCodeDir);
            s.eventBus.publish("DATASHEET_CREATED", null, created.id());
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "created",
                    "activeDatasheetId", s.datasheetManager.getActiveId(),
                    "dataDir", s.datasheetManager.getDataDir(created.id()).toString(),
                    "datasheet", created.redactedCopy()));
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
            boolean activate = !body.has("activate") || body.path("activate").asBoolean(true);
            DatasheetManifest mounted = s.datasheetManager.mountDatasheet(Path.of(dir), idOverride, activate);
            s.eventBus.publish("DATASHEET_CREATED", null, mounted.id());
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "mounted",
                    "activeDatasheetId", s.datasheetManager.getActiveId(),
                    "dataDir", s.datasheetManager.getDataDir(mounted.id()).toString(),
                    "datasheet", mounted.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleActivateDatasheet(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        try {
            DatasheetManifest active = s.datasheetManager.switchDatasheet(id);
            s.eventBus.publish("DATASHEET_SWITCHED", null, active.id());
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "activated",
                    "activeDatasheetId", active.id(),
                    "dataDir", s.datasheetManager.getDataDir(active.id()).toString(),
                    "datasheet", active.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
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
            DatasheetManifest updated = s.datasheetManager.updateMetadata(id, name, description, codeDir, hasCodeDir);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "datasheet", updated.redactedCopy()));
        } catch (IllegalArgumentException e) {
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
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", id));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSaveActiveDatasheet(RoutingContext ctx) {
        s.iamService.requireAdmin();
        DatasheetManifest saved = s.datasheetManager.persistActive();
        JsonSupport.sendJson(ctx, 200, Map.of("status", "saved", "datasheet", saved.redactedCopy()));
    }

    private void handleSetLastDisplayedView(RoutingContext ctx) {
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String pathId = ctx.pathParam("id");
            String targetId = (pathId != null && !pathId.isBlank())
                    ? pathId
                    : RouterSupport.textOrNull(body, "datasheetId");
            if (targetId == null || targetId.isBlank()) {
                targetId = s.datasheetManager.getActiveId();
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
        } catch (IllegalArgumentException e) {
            String msg = e.getMessage();
            int status = (msg != null && msg.startsWith("Datasheet not found")) ? 404 : 400;
            JsonSupport.sendError(ctx, status, msg);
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
        try {
            DatasheetManifest exported = s.datasheetManager.exportDatasheet(id, true);
            JsonSupport.sendJson(ctx, 200, exported);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleImportDatasheet(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean overwrite = body.path("overwrite").asBoolean(false);
            boolean activate = !body.has("activate") || body.path("activate").asBoolean(true);
            JsonNode manifestNode = body.has("datasheet") ? body.get("datasheet") : body;
            DatasheetManifest manifest = JsonSupport.MAPPER.treeToValue(manifestNode, DatasheetManifest.class);
            DatasheetManifest imported = s.datasheetManager.importDatasheet(manifest, overwrite, activate);
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "imported",
                    "activeDatasheetId", s.datasheetManager.getActiveId(),
                    "datasheet", imported.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }
}
