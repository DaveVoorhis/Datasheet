package org.reldb.datasheet.mcp;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.endpoint.OpenApiGenerator;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.form.FormSchemas;
import org.reldb.datasheet.git.GitGridSchemas;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.report.ReportSchemas;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.SdkVersion;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.store.DatasheetContext;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.store.DatasourceRenamedException;
import org.reldb.datasheet.update.UpdateConfig;
import org.reldb.datasheet.util.UrlPathSupport;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Exposes Site metadata, Datasheet manifests, schemas, row previews, OpenAPI 3.1 specs,
 * and Git source files as MCP Resources using canonical {@code ds://<siteId>/datasheets/<dsId>/...} URIs.
 */
@RequiredArgsConstructor
public class McpResourceProvider {

    private final SiteConfig config;
    private final DatasheetManager datasheetManager;
    private final IamService iamService;

    public List<Map<String, Object>> listResources(String sessionDatasheetId) {
        String siteId = config.siteId();
        boolean authEnabled = iamService != null && iamService.isAuthEnabled();
        IamPrincipal principal = authEnabled ? iamService.currentPrincipalOrDefault() : null;
        List<Map<String, Object>> resources = new ArrayList<>();

        resources.add(jsonResourceEntry(
                "ds://" + siteId + "/info",
                siteId + " Site Info",
                "Identity, default/loaded datasheets, exposed resources, and Site-level metadata."));

        String targetDsId = (sessionDatasheetId != null && !sessionDatasheetId.isBlank())
                ? sessionDatasheetId
                : datasheetManager.getDefaultDatasheetId();
        DatasheetRuntime rt = datasheetManager.getOrLoadRuntime(targetDsId);
        String dsPrefix = "ds://" + siteId + "/datasheets/" + UrlPathSupport.encodePathSegment(rt.getId());

        if (!authEnabled || iamService.isAdmin(principal)) {
            resources.add(jsonResourceEntry(
                    dsPrefix,
                    "Datasheet Manifest (" + rt.getId() + ")",
                    "Full redacted persisted Datasheet manifest for '" + rt.getId() + "'."));
        }

        resources.add(jsonResourceEntry(
                dsPrefix + "/endpoints/openapi.json",
                "OpenAPI 3.1.0 Specification (" + rt.getId() + ")",
                "Live OpenAPI 3.1.0 specification for all enabled hosted endpoints in '" + rt.getId() + "'."));

        // SQL datasources
        for (DatasourceConfig.Summary ds : rt.getCatalog().listSummaries()) {
            try {
                for (String table : rt.getIntrospector().listTables(ds.id())) {
                    addTableResources(resources, dsPrefix, ds.id(), table, "SQL");
                }
            } catch (Exception ignored) {
            }
        }

        // External REST datasources
        for (Map<String, Object> r : rt.getRestCatalog().listSummaries()) {
            String fullId = "rest:" + r.get("id");
            try {
                for (String table : rt.getRestDataService().listResources(String.valueOf(r.get("id")))) {
                    addTableResources(resources, dsPrefix, fullId, table, "REST");
                }
            } catch (Exception ignored) {
            }
        }

        // Linked ds:// datasources
        for (Map<String, Object> ds : rt.getExternalDsCatalog().listSummaries()) {
            String fullId = "ds:" + ds.get("id");
            try {
                for (String table : rt.getExternalDsDataService().listTables(String.valueOf(ds.get("id")))) {
                    addTableResources(resources, dsPrefix, fullId, table, "DS");
                }
            } catch (Exception ignored) {
            }
        }

        // Programmatic datasources
        for (ProgrammaticDatasourceConfig prog : rt.getProgrammaticCatalog().listConfigs()) {
            try {
                for (String table : rt.getProgrammaticDataService().listTables(prog.id())) {
                    addTableResources(resources, dsPrefix, prog.fullDatasourceId(), table, "PROGRAMMATIC");
                }
            } catch (Exception ignored) {
            }
        }

        // File datasources
        for (FileDatasourceConfig fileCfg : rt.getFileCatalog().listConfigs()) {
            try {
                for (String table : rt.getFileDataService().listTables(fileCfg.id())) {
                    addTableResources(resources, dsPrefix, fileCfg.fullDatasourceId(), table, "FILE");
                }
            } catch (Exception ignored) {
            }
        }

        // Derived Views
        for (Map<String, Object> d : rt.getDerivedCatalog().listSummaries()) {
            addTableResources(resources, dsPrefix, "views", String.valueOf(d.get("id")), "VIEW");
        }

        // Updates
        for (Map<String, Object> u : rt.getUpdateService().listSummaries()) {
            String updateId = String.valueOf(u.get("id"));
            String op = String.valueOf(u.getOrDefault("operation", "UPDATE"));
            String target = u.get("targetDatasourceId") + "/" + u.get("targetTableName");
            resources.add(jsonResourceEntry(
                    dsPrefix + "/updates/" + encodeSeg(updateId),
                    "updates / " + updateId,
                    op + " Update definition targeting " + target));
        }

        // Git virtual tables
        for (String repo : rt.getGitManager().listRepositories()) {
            for (String table : GitGridSchemas.virtualTables()) {
                addTableResources(resources, dsPrefix, "git:" + repo, table, "GIT");
            }
        }

        // Forms, Applications, Reports, System
        if (!config.coreOnly()) {
            for (String table : FormSchemas.catalogTables()) {
                addTableResources(resources, dsPrefix, FormSchemas.FORMS_DATASOURCE_ID, table, "FORM");
            }
            for (String table : org.reldb.datasheet.app.ApplicationSchemas.catalogTables()) {
                addTableResources(resources, dsPrefix, org.reldb.datasheet.app.ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, table, "APPLICATION");
            }
            for (String table : ReportSchemas.catalogTables()) {
                addTableResources(resources, dsPrefix, ReportSchemas.REPORTS_DATASOURCE_ID, table, "REPORT");
            }
        }
        try {
            GridDataProvider sysProvider = rt.getProviderRegistry().resolve(EndpointRegistry.SYSTEM_DATASOURCE_ID);
            for (String table : sysProvider.listTables(EndpointRegistry.SYSTEM_DATASOURCE_ID)) {
                addTableResources(resources, dsPrefix, EndpointRegistry.SYSTEM_DATASOURCE_ID, table, "SYSTEM");
            }
        } catch (Exception ignored) {
        }

        return resources.stream()
                .filter(entry -> !authEnabled || isResourceEntryReadable(rt.getId(), principal, String.valueOf(entry.get("uri"))))
                .toList();
    }

    private boolean isResourceEntryReadable(String dsScope, IamPrincipal principal, String uri) {
        if (principal == null || uri == null) {
            return true;
        }
        try {
            SiteUri parsed = SiteUri.parse(uri);
            if (!parsed.hasDatasheetScope()) {
                return true;
            }
            List<String> segs = parsed.getResourceSegments();
            if (segs.isEmpty()) {
                return iamService.isAdmin(principal);
            }
            return Boolean.TRUE.equals(iamService.evaluateForDatasheet(dsScope, () -> {
                if (segs.size() == 3 && ("schema".equalsIgnoreCase(segs.get(2)) || "rows".equalsIgnoreCase(segs.get(2)))) {
                    String dsId = segs.get(0);
                    String name = segs.get(1);
                    if ("views".equalsIgnoreCase(dsId)) {
                        return iamService.hasResourcePermission(principal, IamResourceType.VIEW, name, IamAction.READ)
                                || iamService.hasTablePermission(principal, dsId, name, "read");
                    }
                    return iamService.hasTablePermission(principal, dsId, name, "read");
                }
                if (segs.size() == 2 && "updates".equalsIgnoreCase(segs.get(0))) {
                    return iamService.hasResourcePermission(principal, IamResourceType.UPDATE, segs.get(1), IamAction.READ);
                }
                if (segs.size() == 2 && "reports".equalsIgnoreCase(segs.get(0))) {
                    return iamService.hasResourcePermission(principal, IamResourceType.REPORT, segs.get(1), IamAction.READ)
                            || iamService.hasTablePermission(principal, "reports", segs.get(1), "read");
                }
                return true;
            }));
        } catch (Exception e) {
            return false;
        }
    }

    public List<Map<String, Object>> listResourceTemplates() {
        String siteId = config.siteId();
        return List.of(
                templateEntry(
                        "ds://" + siteId + "/datasheets/{datasheetId}",
                        "Datasheet Workspace Manifest",
                        "Inspect a persisted Datasheet workspace manifest by ID.",
                        "application/json"),
                templateEntry(
                        "ds://" + siteId + "/datasheets/{datasheetId}/{datasourceId}/{tableName}/schema",
                        "Datasheet Table Schema",
                        "Inspect TableMetadata (columns, types, primary keys, hooks) for any table.",
                        "application/json"),
                templateEntry(
                        "ds://" + siteId + "/datasheets/{datasheetId}/{datasourceId}/{tableName}/rows",
                        "Datasheet Table Rows Preview",
                        "Read the first 50 rows of any datasheet table or virtual resource.",
                        "application/json"),
                templateEntry(
                        "ds://" + siteId + "/datasheets/{datasheetId}/views/{viewName}/schema",
                        "View Schema",
                        "Inspect TableMetadata (columns, types, primary keys, hooks) for a View.",
                        "application/json"),
                templateEntry(
                        "ds://" + siteId + "/datasheets/{datasheetId}/views/{viewName}/rows",
                        "View Rows Preview",
                        "Read the first 50 rows of any View.",
                        "application/json"),
                templateEntry(
                        "ds://" + siteId + "/datasheets/{datasheetId}/updates/{updateId}",
                        "Update Definition",
                        "Inspect a parameterized Update definition and last execution summary.",
                        "application/json"),
                templateEntry(
                        "ds://" + siteId + "/datasheets/{datasheetId}/git:{repo}/files/{+path}",
                        "Git Logic File",
                        "Read a file from HEAD of a Git-as-a-Database repository.",
                        "text/plain")
        );
    }

    public List<Map<String, Object>> readResource(String rawUri) throws Exception {
        if (rawUri == null || rawUri.isBlank()) {
            throw new IllegalArgumentException("Missing resource URI");
        }
        SiteUri parsed = SiteUri.parse(rawUri.trim());
        if (!parsed.getSiteId().equalsIgnoreCase(config.siteId())) {
            throw new IllegalArgumentException(
                    "Resource URI belongs to Site '" + parsed.getSiteId() + "', but this Site is '" + config.siteId() + "'");
        }
        List<String> rawSegments = parsed.getSegments();
        if (rawSegments.size() == 1 && "info".equalsIgnoreCase(rawSegments.getFirst())) {
            boolean authEnabled = iamService != null && iamService.isAuthEnabled();
            IamPrincipal principal = authEnabled ? iamService.currentPrincipalOrDefault() : null;
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("siteId", config.siteId());
            info.put("engineVersion", EngineVersion.versionString());
            info.put("sdkVersion", SdkVersion.versionString());
            info.put("versions", EngineVersion.toMetadataMap());
            info.put("siteDataDir", config.dataDir().toAbsolutePath().normalize().toString());
            info.put("baseUrl", config.selfBaseUrl());
            info.put("runtimeMode", config.workerBaseUrl() == null ? "jvm-inprocess" : "jvm-container");
            info.put("defaultDatasheetId", datasheetManager.getDefaultDatasheetId());
            info.put("loadedDatasheetIds", datasheetManager.getLoadedDatasheetIds());
            info.put("datasheets", datasheetManager.listSummaries());
            info.put("exposedResources", datasheetManager.listAllExposedResources(principal));
            return List.of(jsonContent(rawUri, info));
        }

        if (!parsed.hasDatasheetScope()) {
            throw new IllegalArgumentException(
                    "Resource URI must include datasheet scope (ds://<siteId>/datasheets/<dsId>/...): " + rawUri);
        }

        String dsIdScope = parsed.getDatasheetId();
        @SuppressWarnings("resource")
        DatasheetRuntime rt = DatasheetContext.current();
        if (rt == null || !rt.getId().equalsIgnoreCase(dsIdScope)) {
            rt = datasheetManager.getOrLoadRuntime(dsIdScope);
        }
        List<String> segments = parsed.getResourceSegments();
        if (config.coreOnly() && !segments.isEmpty()
                && DataProviderRegistry.isTier3VirtualDatasource(segments.getFirst())) {
            throw new SecurityException("Resource URI '" + rawUri + "' is disabled in --core-only mode");
        }
        if (segments.isEmpty()) {
            if (iamService != null && iamService.isAuthEnabled()) {
                iamService.requireAdmin();
            }
            return List.of(jsonContent(rawUri, rt.persist().redactedCopy()));
        }

        if (segments.size() == 1 && "info".equalsIgnoreCase(segments.getFirst())) {
            boolean authEnabled = iamService != null && iamService.isAuthEnabled();
            IamPrincipal principal = authEnabled ? iamService.currentPrincipalOrDefault() : null;
            boolean isDefault = rt.getId().equals(datasheetManager.getDefaultDatasheetId());
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("siteId", config.siteId());
            info.put("datasheetId", rt.getId());
            info.put("datasheet", rt.getSummary(principal != null ? principal.subject() : null, isDefault));
            info.put("datasources", rt.getCatalog().listSummaries().stream()
                    .filter(d -> !authEnabled || iamService.hasAnyDatasourceReadAccess(principal, d.id(), List.of()))
                    .toList());
            info.put("restDatasources", rt.getRestCatalog().listSummaries().stream()
                    .filter(d -> !authEnabled || iamService.hasAnyDatasourceReadAccess(principal, String.valueOf(d.get("datasourceId")), List.of()))
                    .toList());
            info.put("derivedDatasources", rt.getDerivedCatalog().listSummaries().stream()
                    .filter(v -> !authEnabled || iamService.hasResourcePermission(principal, IamResourceType.VIEW, String.valueOf(v.get("id")), IamAction.READ)
                            || iamService.hasTablePermission(principal, "views", String.valueOf(v.get("id")), "read"))
                    .toList());
            info.put("updates", rt.getUpdateService().listSummaries().stream()
                    .filter(u -> !authEnabled || iamService.hasResourcePermission(principal, IamResourceType.UPDATE, String.valueOf(u.get("id")), IamAction.READ))
                    .toList());
            info.put("exposedResources", rt.getExposedResourceService().listSummaries(config.siteId()).stream()
                    .filter(r -> !authEnabled || iamService.hasAnyDatasourceReadAccess(principal, String.valueOf(r.get("datasourceId")), List.of()))
                    .toList());
            info.put("dsDatasources", rt.getExternalDsCatalog().listSummaries().stream()
                    .filter(d -> !authEnabled || iamService.hasAnyDatasourceReadAccess(principal, String.valueOf(d.get("datasourceId")), List.of()))
                    .toList());
            info.put("programmaticDatasources", rt.getProgrammaticCatalog().listSummaries().stream()
                    .filter(d -> !authEnabled || iamService.hasAnyDatasourceReadAccess(principal, String.valueOf(d.get("datasourceId")), List.of()))
                    .toList());
            info.put("fileDatasources", rt.getFileCatalog().listSummaries().stream()
                    .filter(d -> !authEnabled || iamService.hasAnyDatasourceReadAccess(principal, String.valueOf(d.get("datasourceId")), List.of()))
                    .toList());
            info.put("applications", config.coreOnly()
                    ? List.of()
                    : rt.getApplicationService().listApplications().stream()
                            .filter(a -> !authEnabled || iamService.hasResourcePermission(principal, IamResourceType.APPLICATION, a.id(), IamAction.READ))
                            .toList());
            info.put("reports", config.coreOnly()
                    ? List.of()
                    : rt.getReportService().listReports().stream()
                            .filter(r -> !authEnabled || iamService.hasResourcePermission(principal, IamResourceType.REPORT, r.id(), IamAction.READ))
                            .toList());
            info.put("datasourceRenames", rt.listDatasourceRenames());
            info.put("endpoints", rt.getEndpointRegistry().listAll());
            info.put("gitRepos", rt.getGitManager().listRepositories());
            info.put("plugins", rt.getLogicExecutor().listAvailablePlugins());
            info.put("hooks", rt.getHookRegistry().listAll());
            info.put("peers", rt.getSiteRegistry().listPeers());
            return List.of(jsonContent(rawUri, info));
        }

        if (segments.size() == 2
                && "endpoints".equalsIgnoreCase(segments.get(0))
                && "openapi.json".equalsIgnoreCase(segments.get(1))) {
            Map<String, Object> spec = OpenApiGenerator.generate(
                    config.siteId(), rt.getId(), config.selfBaseUrl(), rt.getEndpointRegistry().listAll());
            return List.of(jsonContent(rawUri, spec));
        }

        if (segments.size() >= 3
                && segments.getFirst().toLowerCase().startsWith("git:")
                && "files".equalsIgnoreCase(segments.get(1))) {
            String repo = segments.getFirst().substring("git:".length());
            String filePath = String.join("/", segments.subList(2, segments.size()));
            try {
                String content = rt.getGitManager().readFile(repo, filePath)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "File not found in repo '" + repo + "': " + filePath));
                String mime = filePath.endsWith(".json") ? "application/json" : "text/plain";
                return List.of(Map.of("uri", rawUri, "mimeType", mime, "text", content));
            } catch (IllegalArgumentException e) {
                rt.findDatasourceRename("GIT", repo).ifPresent(rec -> {
                    throw new DatasourceRenamedException(rec);
                });
                throw e;
            }
        }

        if (segments.size() == 2 && "views".equalsIgnoreCase(segments.getFirst())) {
            String viewName = segments.get(1);
            if (iamService != null && iamService.isAuthEnabled()) {
                IamPrincipal p = iamService.currentPrincipalOrDefault();
                if (!iamService.hasResourcePermission(p, IamResourceType.VIEW, viewName, IamAction.READ)
                        && !iamService.hasTablePermission(p, "views", viewName, "read")) {
                    throw new SecurityException("Forbidden: missing 'read' permission on view '" + viewName + "'");
                }
            }
            try {
                QueryResult qr = rt.getDerivedDataService().listRows(viewName, 50, 0, null, null, null, null, null, true);
                return List.of(jsonContent(rawUri, qr));
            } catch (IllegalArgumentException e) {
                rt.findDatasourceRename("VIEW", viewName).ifPresent(rec -> {
                    throw new DatasourceRenamedException(rec);
                });
                throw e;
            }
        }

        if (segments.size() == 1 && "views".equalsIgnoreCase(segments.getFirst())) {
            boolean authEnabled = iamService != null && iamService.isAuthEnabled();
            IamPrincipal p = authEnabled ? iamService.currentPrincipalOrDefault() : null;
            List<Map<String, Object>> views = rt.getDerivedCatalog().listSummaries().stream()
                    .filter(v -> !authEnabled
                            || iamService.hasResourcePermission(p, IamResourceType.VIEW, String.valueOf(v.get("id")), IamAction.READ)
                            || iamService.hasTablePermission(p, "views", String.valueOf(v.get("id")), "read"))
                    .toList();
            return List.of(jsonContent(rawUri, Map.of("datasourceId", "views", "views", views)));
        }

        if (segments.size() == 1 && UpdateConfig.DATASOURCE_ID.equalsIgnoreCase(segments.getFirst())) {
            boolean authEnabled = iamService != null && iamService.isAuthEnabled();
            IamPrincipal p = authEnabled ? iamService.currentPrincipalOrDefault() : null;
            List<Map<String, Object>> updates = rt.getUpdateService().listSummaries().stream()
                    .filter(u -> !authEnabled || iamService.hasResourcePermission(p, IamResourceType.UPDATE, String.valueOf(u.get("id")), IamAction.READ))
                    .toList();
            return List.of(jsonContent(rawUri, Map.of("datasourceId", UpdateConfig.DATASOURCE_ID, "updates", updates)));
        }

        if (segments.size() == 2 && UpdateConfig.DATASOURCE_ID.equalsIgnoreCase(segments.getFirst())) {
            String updateId = segments.get(1);
            if (iamService != null && iamService.isAuthEnabled()) {
                iamService.requireResourcePermission(IamResourceType.UPDATE, updateId, IamAction.READ);
            }
            var entryOpt = rt.getUpdateCatalog().findEntry(updateId);
            if (entryOpt.isPresent()) {
                return List.of(jsonContent(rawUri, rt.getUpdateService().summaryMap(entryOpt.get())));
            }
            rt.findDatasourceRename("UPDATE", updateId).ifPresent(rec -> {
                throw new DatasourceRenamedException(rec);
            });
            throw new IllegalArgumentException("Unknown update: " + updateId);
        }

        if (segments.size() == 1 && ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(segments.getFirst())) {
            boolean authEnabled = iamService != null && iamService.isAuthEnabled();
            IamPrincipal p = authEnabled ? iamService.currentPrincipalOrDefault() : null;
            List<org.reldb.datasheet.report.ReportDefinition> reports = rt.getReportService().listReports().stream()
                    .filter(r -> !authEnabled
                            || iamService.hasResourcePermission(p, IamResourceType.REPORT, r.id(), IamAction.READ)
                            || iamService.hasTablePermission(p, "reports", r.id(), "read"))
                    .toList();
            return List.of(jsonContent(rawUri, Map.of("datasourceId", ReportSchemas.REPORTS_DATASOURCE_ID, "reports", reports)));
        }

        if (segments.size() == 2 && ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(segments.getFirst())) {
            String reportId = segments.get(1);
            if (iamService != null && iamService.isAuthEnabled()) {
                IamPrincipal p = iamService.currentPrincipalOrDefault();
                if (!iamService.hasResourcePermission(p, IamResourceType.REPORT, reportId, IamAction.READ)
                        && !iamService.hasTablePermission(p, "reports", reportId, "read")) {
                    throw new SecurityException("Forbidden: missing 'read' permission on report '" + reportId + "'");
                }
            }
            return List.of(jsonContent(rawUri, rt.getReportService().getReport(reportId)));
        }

        if (segments.size() == 3) {
            String dsId = segments.get(0);
            String tableName = segments.get(1);
            String aspect = segments.get(2);
            if ("schema".equalsIgnoreCase(aspect) || "rows".equalsIgnoreCase(aspect)) {
                try {
                    GridDataProvider provider = rt.getProviderRegistry().resolve(dsId);
                    String canonical = provider.canonicalizeDatasourceId(dsId);
                    if ("schema".equalsIgnoreCase(aspect)) {
                        TableMetadata meta = provider.inspectTable(canonical, tableName);
                        return List.of(jsonContent(rawUri, meta));
                    }
                    QueryResult qr = provider.listRows(canonical, tableName, Map.of(), 50, 0, null, null, null, null, null, true);
                    return List.of(jsonContent(rawUri, qr));
                } catch (IllegalArgumentException e) {
                    if ("views".equalsIgnoreCase(dsId)) {
                        rt.findDatasourceRename("VIEW", tableName).ifPresent(rec -> {
                            throw new DatasourceRenamedException(rec);
                        });
                    } else {
                        rt.findDatasourceRenameAnyKind(dsId).ifPresent(rec -> {
                            throw new DatasourceRenamedException(rec);
                        });
                    }
                    throw e;
                }
            }
        }

        throw new IllegalArgumentException("Unknown MCP resource URI: " + rawUri);
    }

    private static void addTableResources(
            List<Map<String, Object>> out,
            String dsPrefix,
            String dsId,
            String tableName,
            String kind) {
        String encDs = encodeSeg(dsId);
        String encTable = encodeSeg(tableName);
        out.add(jsonResourceEntry(
                dsPrefix + "/" + encDs + "/" + encTable + "/schema",
                dsId + " / " + tableName + " (schema)",
                kind + " table schema and attached plugins for " + dsId + "." + tableName));
        out.add(jsonResourceEntry(
                dsPrefix + "/" + encDs + "/" + encTable + "/rows",
                dsId + " / " + tableName + " (rows)",
                kind + " table rows preview for " + dsId + "." + tableName));
    }

    private static String encodeSeg(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("%3A", ":");
    }

    private static Map<String, Object> jsonResourceEntry(String uri, String name, String description) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uri", uri);
        m.put("name", name);
        m.put("description", description);
        m.put("mimeType", "application/json");
        return m;
    }

    private static Map<String, Object> templateEntry(String uriTemplate, String name, String description, String mimeType) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uriTemplate", uriTemplate);
        m.put("name", name);
        m.put("description", description);
        m.put("mimeType", mimeType);
        return m;
    }

    private static Map<String, Object> jsonContent(String uri, Object payload) throws Exception {
        return Map.of(
                "uri", uri,
                "mimeType", "application/json",
                "text", JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(payload));
    }
}
