package org.reldb.datasheet.cell.engine.mcp;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.cell.engine.EngineVersion;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.app.ApplicationSchemas;
import org.reldb.datasheet.cell.engine.app.ApplicationService;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.datasheet.DatasourceRenamedException;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManager;
import org.reldb.datasheet.cell.engine.derived.DerivedDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.endpoint.OpenApiGenerator;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.file.FileDataService;
import org.reldb.datasheet.cell.engine.file.FileDatasourceCatalog;
import org.reldb.datasheet.cell.engine.file.FileDatasourceConfig;
import org.reldb.datasheet.cell.engine.form.FormSchemas;
import org.reldb.datasheet.cell.engine.form.FormService;
import org.reldb.datasheet.cell.engine.git.GitGridSchemas;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.iam.IamPrincipal;
import org.reldb.datasheet.cell.engine.iam.IamService;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.engine.report.ReportSchemas;
import org.reldb.datasheet.cell.engine.report.ReportService;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceService;
import org.reldb.datasheet.cell.engine.resource.ExternalDsCatalog;
import org.reldb.datasheet.cell.engine.resource.ExternalDsDataService;
import org.reldb.datasheet.cell.engine.rest.RestDataService;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceCatalog;
import org.reldb.datasheet.cell.engine.update.UpdateCatalog;
import org.reldb.datasheet.cell.engine.update.UpdateConfig;
import org.reldb.datasheet.cell.engine.update.UpdateService;
import org.reldb.datasheet.cell.engine.util.UrlPathSupport;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.SdkVersion;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Exposes Cell metadata, active Datasheet manifest, datasheet schemas, row previews, OpenAPI 3.1 specs,
 * and Git source files as MCP Resources and Resource Templates using {@code ds://} URIs.
 */
@RequiredArgsConstructor
public class McpResourceProvider {

    private final CellConfig config;
    private final DatasourceCatalog catalog;
    private final RestDatasourceCatalog restCatalog;
    private final ExternalDsCatalog externalDsCatalog;
    private final DerivedDatasourceCatalog derivedCatalog;
    private final SchemaIntrospector introspector;
    private final RestDataService restDataService;
    private final ExternalDsDataService externalDsDataService;
    private final DerivedDataService derivedDataService;
    private final ExposedResourceService exposedResourceService;
    private final DataProviderRegistry providerRegistry;
    private final GitRepositoryManager gitManager;
    private final HookRegistry hookRegistry;
    private final LogicExecutor logicExecutor;
    private final EndpointRegistry endpointRegistry;
    private final CellRegistry cellRegistry;
    private final DatasheetManager datasheetManager;
    @Setter
    private volatile ProgrammaticDatasourceCatalog programmaticCatalog;
    @Setter
    private volatile ProgrammaticDataService programmaticDataService;
    @Setter
    private volatile FileDatasourceCatalog fileCatalog;
    @Setter
    private volatile FileDataService fileDataService;
    @Setter
    private volatile FormService formService;
    @Setter
    private volatile ApplicationService applicationService;
    @Setter
    private volatile ReportService reportService;
    @Setter
    private volatile UpdateCatalog updateCatalog;
    @Setter
    private volatile UpdateService updateService;
    @Setter
    private volatile IamService iamService;

    public List<Map<String, Object>> listResources() {
        String cellId = config.cellId();
        boolean authEnabled = iamService != null && iamService.isAuthEnabled();
        IamPrincipal principal = authEnabled ? iamService.currentPrincipalOrDefault() : null;
        List<Map<String, Object>> resources = new ArrayList<>();

        resources.add(jsonResourceEntry(
                "ds://" + cellId + "/info",
                cellId + " Cell Info",
                "Identity, active datasheet, connected datasources, hosted endpoints, plugins, hooks, and peers."));

        if (!authEnabled || iamService.isAdmin(principal)) {
            resources.add(jsonResourceEntry(
                    "ds://" + cellId + "/datasheet",
                    "Active Datasheet Manifest (" + datasheetManager.getActiveId() + ")",
                    "Full redacted persisted Datasheet manifest (datasources, derived definitions, hooks, endpoints, peers)."));
        }

        resources.add(jsonResourceEntry(
                "ds://" + cellId + "/endpoints/openapi.json",
                "OpenAPI 3.1.0 Specification",
                "Live OpenAPI 3.1.0 specification for all enabled hosted /endpoints/* routes."));

        // SQL datasources
        for (DatasourceConfig.Summary ds : catalog.listSummaries()) {
            try {
                for (String table : introspector.listTables(ds.id())) {
                    addTableResources(resources, cellId, ds.id(), table, "SQL");
                }
            } catch (Exception ignored) {
            }
        }

        // External REST datasources
        for (Map<String, Object> r : restCatalog.listSummaries()) {
            String fullId = "rest:" + r.get("id");
            try {
                for (String table : restDataService.listResources(String.valueOf(r.get("id")))) {
                    addTableResources(resources, cellId, fullId, table, "REST");
                }
            } catch (Exception ignored) {
            }
        }

        // Linked ds:// datasources
        for (Map<String, Object> ds : externalDsCatalog.listSummaries()) {
            String fullId = "ds:" + ds.get("id");
            try {
                for (String table : externalDsDataService.listTables(String.valueOf(ds.get("id")))) {
                    addTableResources(resources, cellId, fullId, table, "DS");
                }
            } catch (Exception ignored) {
            }
        }

        // Programmatic datasources
        if (programmaticCatalog != null && programmaticDataService != null) {
            for (ProgrammaticDatasourceConfig prog : programmaticCatalog.listConfigs()) {
                try {
                    for (String table : programmaticDataService.listTables(prog.id())) {
                        addTableResources(resources, cellId, prog.fullDatasourceId(), table, "PROGRAMMATIC");
                    }
                } catch (Exception ignored) {
                }
            }
        }

        // File datasources (CSV, TXT, Excel)
        if (fileCatalog != null && fileDataService != null) {
            for (FileDatasourceConfig fileCfg : fileCatalog.listConfigs()) {
                try {
                    for (String table : fileDataService.listTables(fileCfg.id())) {
                        addTableResources(resources, cellId, fileCfg.fullDatasourceId(), table, "FILE");
                    }
                } catch (Exception ignored) {
                }
            }
        }

        // Derived Views (ds://<cellId>/views/<viewName>/(schema|rows))
        for (Map<String, Object> d : derivedCatalog.listSummaries()) {
            String viewName = String.valueOf(d.get("id"));
            addTableResources(resources, cellId, "views", viewName, "VIEW");
        }

        // Updates (ds://<cellId>/updates/<id>)
        if (updateCatalog != null) {
            List<Map<String, Object>> updateSummaries = updateService != null
                    ? updateService.listSummaries()
                    : updateCatalog.listSummaries();
            for (Map<String, Object> u : updateSummaries) {
                String updateId = String.valueOf(u.get("id"));
                String op = String.valueOf(u.getOrDefault("operation", "UPDATE"));
                String target = u.get("targetDatasourceId") + "/" + u.get("targetTableName");
                resources.add(jsonResourceEntry(
                        "ds://" + cellId + "/updates/" + encodeSeg(updateId),
                        "updates / " + updateId,
                        op + " Update definition targeting " + target));
            }
        }

        // Git virtual tables
        for (String repo : gitManager.listRepositories()) {
            String fullId = "git:" + repo;
            for (String table : GitGridSchemas.virtualTables()) {
                addTableResources(resources, cellId, fullId, table, "GIT");
            }
        }

        // Forms virtual tables
        if (formService != null) {
            for (String table : FormSchemas.catalogTables()) {
                addTableResources(resources, cellId, FormSchemas.FORMS_DATASOURCE_ID, table, "FORM");
            }
        }

        // Applications virtual tables
        if (applicationService != null) {
            for (String table : ApplicationSchemas.catalogTables()) {
                addTableResources(resources, cellId, ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, table, "APPLICATION");
            }
        }

        // Reports virtual tables
        if (reportService != null) {
            for (String table : ReportSchemas.catalogTables()) {
                addTableResources(resources, cellId, ReportSchemas.REPORTS_DATASOURCE_ID, table, "REPORT");
            }
        }

        // System virtual tables
        try {
            GridDataProvider sysProvider = providerRegistry.resolve(EndpointRegistry.SYSTEM_DATASOURCE_ID);
            for (String table : sysProvider.listTables(EndpointRegistry.SYSTEM_DATASOURCE_ID)) {
                addTableResources(resources, cellId, EndpointRegistry.SYSTEM_DATASOURCE_ID, table, "SYSTEM");
            }
        } catch (Exception ignored) {
        }

        return resources.stream()
                .filter(entry -> !authEnabled || isResourceEntryReadable(principal, String.valueOf(entry.get("uri"))))
                .toList();
    }

    private boolean isResourceEntryReadable(IamPrincipal principal, String uri) {
        if (principal == null || uri == null) {
            return true;
        }
        try {
            URI parsed = URI.create(uri);
            String rawPath = parsed.getRawPath();
            List<String> segs = (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath))
                    ? List.of()
                    : Arrays.stream(rawPath.split("/"))
                            .filter(s -> !s.isEmpty())
                            .map(UrlPathSupport::decodePathSegment)
                            .toList();
            if (segs.size() == 3 && ("schema".equalsIgnoreCase(segs.get(2)) || "rows".equalsIgnoreCase(segs.get(2)))) {
                return iamService.hasTablePermission(principal, segs.get(0), segs.get(1), "read");
            }
            if (segs.size() == 1 && "datasheet".equalsIgnoreCase(segs.getFirst())) {
                return iamService.isAdmin(principal);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public List<Map<String, Object>> listResourceTemplates() {
        String cellId = config.cellId();
        return List.of(
                templateEntry(
                        "ds://" + cellId + "/datasheets/{datasheetId}",
                        "Datasheet Workspace Manifest",
                        "Inspect a persisted Datasheet workspace manifest by ID.",
                        "application/json"),
                templateEntry(
                        "ds://" + cellId + "/{datasourceId}/{tableName}/schema",
                        "Datasheet Table Schema",
                        "Inspect TableMetadata (columns, types, primary keys, hooks) for any table.",
                        "application/json"),
                templateEntry(
                        "ds://" + cellId + "/{datasourceId}/{tableName}/rows",
                        "Datasheet Table Rows Preview",
                        "Read the first 50 rows of any datasheet table or virtual resource.",
                        "application/json"),
                templateEntry(
                        "ds://" + cellId + "/views/{viewName}/schema",
                        "View Schema",
                        "Inspect TableMetadata (columns, types, primary keys, hooks) for a View.",
                        "application/json"),
                templateEntry(
                        "ds://" + cellId + "/views/{viewName}/rows",
                        "View Rows Preview",
                        "Read the first 50 rows of any View.",
                        "application/json"),
                templateEntry(
                        "ds://" + cellId + "/updates/{updateId}",
                        "Update Definition",
                        "Inspect a parameterized Update definition and last execution summary.",
                        "application/json"),
                templateEntry(
                        "ds://" + cellId + "/git:{repo}/files/{+path}",
                        "Git Logic File",
                        "Read a file from HEAD of a Git-as-a-Database repository.",
                        "text/plain")
        );
    }

    public List<Map<String, Object>> readResource(String rawUri) throws Exception {
        if (rawUri == null || rawUri.isBlank()) {
            throw new IllegalArgumentException("Missing resource URI");
        }
        URI parsed = URI.create(rawUri.trim());
        if (!"ds".equalsIgnoreCase(parsed.getScheme())) {
            throw new IllegalArgumentException("Unsupported URI scheme (expected ds://): " + rawUri);
        }
        String uriCell = parsed.getHost() != null ? parsed.getHost() : parsed.getAuthority();
        if (uriCell == null || !uriCell.equalsIgnoreCase(config.cellId())) {
            throw new IllegalArgumentException(
                    "Resource URI belongs to Cell '" + uriCell + "', but this Cell is '" + config.cellId() + "'");
        }
        String rawPath = parsed.getRawPath();
        List<String> segments = (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath))
                ? List.of()
                : Arrays.stream(rawPath.split("/"))
                        .filter(s -> !s.isEmpty())
                        .map(UrlPathSupport::decodePathSegment)
                        .toList();

        if (segments.size() == 1 && "info".equalsIgnoreCase(segments.getFirst())) {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("cellId", config.cellId());
            info.put("engineVersion", EngineVersion.versionString());
            info.put("sdkVersion", SdkVersion.versionString());
            info.put("versions", EngineVersion.toMetadataMap());
            info.put("cellDataDir", config.dataDir().toAbsolutePath().normalize().toString());
            info.put("baseUrl", config.selfBaseUrl());
            info.put("runtimeMode", config.workerBaseUrl() == null ? "jvm-inprocess" : "jvm-container");
            info.put("activeDatasheet", datasheetManager.getActiveSummary());
            info.put("datasheets", datasheetManager.listSummaries());
            info.put("datasources", catalog.listSummaries());
            info.put("restDatasources", restCatalog.listSummaries());
            info.put("derivedDatasources", derivedCatalog.listSummaries());
            info.put("updates", updateService != null
                    ? updateService.listSummaries()
                    : (updateCatalog != null ? updateCatalog.listSummaries() : List.of()));
            info.put("exposedResources", exposedResourceService.listSummaries(config.cellId()));
            info.put("dsDatasources", externalDsCatalog.listSummaries());
            info.put("programmaticDatasources", programmaticCatalog != null ? programmaticCatalog.listSummaries() : List.of());
            info.put("fileDatasources", fileCatalog != null ? fileCatalog.listSummaries() : List.of());
            info.put("applications", applicationService != null ? applicationService.listApplications() : List.of());
            info.put("reports", reportService != null ? reportService.listReports() : List.of());
            info.put("datasourceRenames", datasheetManager.listDatasourceRenames());
            info.put("endpoints", endpointRegistry.listAll());
            info.put("gitRepos", gitManager.listRepositories());
            info.put("plugins", logicExecutor.listAvailablePlugins());
            info.put("hooks", hookRegistry.listAll());
            info.put("peers", cellRegistry.listPeers());
            return List.of(jsonContent(rawUri, info));
        }

        if (segments.size() == 1 && "datasheet".equalsIgnoreCase(segments.getFirst())) {
            if (iamService != null && iamService.isAuthEnabled()) {
                iamService.requireAdmin();
            }
            return List.of(jsonContent(rawUri, datasheetManager.getActiveManifest().redactedCopy()));
        }

        if (segments.size() == 2 && "datasheets".equalsIgnoreCase(segments.get(0))) {
            if (iamService != null && iamService.isAuthEnabled()) {
                iamService.requireAdmin();
            }
            return List.of(jsonContent(rawUri, datasheetManager.exportDatasheet(segments.get(1), true)));
        }

        if (segments.size() == 2
                && "endpoints".equalsIgnoreCase(segments.get(0))
                && "openapi.json".equalsIgnoreCase(segments.get(1))) {
            Map<String, Object> spec = OpenApiGenerator.generate(
                    config.cellId(), config.selfBaseUrl(), endpointRegistry.listAll());
            return List.of(jsonContent(rawUri, spec));
        }

        // ds://<cellId>/git:<repo>/files/<path...>
        if (segments.size() >= 3
                && segments.getFirst().toLowerCase().startsWith("git:")
                && "files".equalsIgnoreCase(segments.get(1))) {
            String repo = segments.getFirst().substring("git:".length());
            String filePath = String.join("/", segments.subList(2, segments.size()));
            try {
                String content = gitManager.readFile(repo, filePath)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "File not found in repo '" + repo + "': " + filePath));
                String mime = filePath.endsWith(".json") ? "application/json" : "text/plain";
                return List.of(Map.of("uri", rawUri, "mimeType", mime, "text", content));
            } catch (IllegalArgumentException e) {
                datasheetManager.findDatasourceRename("GIT", repo).ifPresent(rec -> {
                    throw new DatasourceRenamedException(rec);
                });
                throw e;
            }
        }

        if (segments.size() == 2 && "views".equalsIgnoreCase(segments.getFirst())) {
            String viewName = segments.get(1);
            try {
                QueryResult qr = derivedDataService.listRows(viewName, 50, 0, null, null, null, null, null, true);
                return List.of(jsonContent(rawUri, qr));
            } catch (IllegalArgumentException e) {
                datasheetManager.findDatasourceRename("VIEW", viewName).ifPresent(rec -> {
                    throw new DatasourceRenamedException(rec);
                });
                throw e;
            }
        }

        if (segments.size() == 1 && "views".equalsIgnoreCase(segments.getFirst())) {
            return List.of(jsonContent(rawUri, Map.of(
                    "datasourceId", "views",
                    "views", derivedCatalog.listSummaries())));
        }

        if (segments.size() == 1 && UpdateConfig.DATASOURCE_ID.equalsIgnoreCase(segments.getFirst())) {
            List<Map<String, Object>> updates = updateService != null
                    ? updateService.listSummaries()
                    : (updateCatalog != null ? updateCatalog.listSummaries() : List.of());
            return List.of(jsonContent(rawUri, Map.of(
                    "datasourceId", UpdateConfig.DATASOURCE_ID,
                    "updates", updates)));
        }

        if (segments.size() == 2 && UpdateConfig.DATASOURCE_ID.equalsIgnoreCase(segments.getFirst())) {
            String updateId = segments.get(1);
            if (updateCatalog == null) {
                throw new IllegalArgumentException("Update catalog is unavailable");
            }
            var entryOpt = updateCatalog.findEntry(updateId);
            if (entryOpt.isPresent()) {
                Map<String, Object> summary = updateService != null
                        ? updateService.summaryMap(entryOpt.get())
                        : UpdateCatalog.summaryMap(entryOpt.get());
                return List.of(jsonContent(rawUri, summary));
            }
            datasheetManager.findDatasourceRename("UPDATE", updateId).ifPresent(rec -> {
                throw new DatasourceRenamedException(rec);
            });
            throw new IllegalArgumentException("Unknown update: " + updateId);
        }

        if (segments.size() == 1 && ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(segments.getFirst())) {
            return List.of(jsonContent(rawUri, Map.of(
                    "datasourceId", ReportSchemas.REPORTS_DATASOURCE_ID,
                    "reports", reportService != null ? reportService.listReports() : List.of())));
        }

        if (segments.size() == 2 && ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(segments.getFirst())
                && reportService != null) {
            return List.of(jsonContent(rawUri, reportService.getReport(segments.get(1))));
        }

        // ds://<cellId>/<datasourceId>/<tableName>/(schema|rows)
        if (segments.size() == 3) {
            String dsId = segments.get(0);
            String tableName = segments.get(1);
            String aspect = segments.get(2);

            if ("schema".equalsIgnoreCase(aspect) || "rows".equalsIgnoreCase(aspect)) {
                try {
                    GridDataProvider provider = providerRegistry.resolve(dsId);
                    String canonical = provider.canonicalizeDatasourceId(dsId);
                    if ("schema".equalsIgnoreCase(aspect)) {
                        TableMetadata meta = provider.inspectTable(canonical, tableName);
                        return List.of(jsonContent(rawUri, meta));
                    }
                    QueryResult qr = provider.listRows(canonical, tableName, Map.of(), 50, 0, null, null, null, null, null, true);
                    return List.of(jsonContent(rawUri, qr));
                } catch (IllegalArgumentException e) {
                    if ("views".equalsIgnoreCase(dsId)) {
                        datasheetManager.findDatasourceRename("VIEW", tableName).ifPresent(rec -> {
                            throw new DatasourceRenamedException(rec);
                        });
                    } else {
                        datasheetManager.findDatasourceRenameAnyKind(dsId).ifPresent(rec -> {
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
            String cellId,
            String dsId,
            String tableName,
            String kind) {
        String encDs = encodeSeg(dsId);
        String encTable = encodeSeg(tableName);
        out.add(jsonResourceEntry(
                "ds://" + cellId + "/" + encDs + "/" + encTable + "/schema",
                dsId + " / " + tableName + " (schema)",
                kind + " table schema and attached plugins for " + dsId + "." + tableName));
        out.add(jsonResourceEntry(
                "ds://" + cellId + "/" + encDs + "/" + encTable + "/rows",
                dsId + " / " + tableName + " (rows)",
                kind + " table rows preview for " + dsId + "." + tableName));
    }

    private static String encodeSeg(String value) {
        // Keep ':' unencoded so rest:id, git:repo, ds:id, cell:system stay readable in URIs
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
