package org.reldb.datasheet.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.app.ApplicationSchemas;
import org.reldb.datasheet.backup.BackupOptions;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.backup.RestoreOptions;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.mcp.McpArgs;
import org.reldb.datasheet.store.DatasheetManifest;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormSchemas;
import org.reldb.datasheet.git.GitGridSchemas;
import org.reldb.datasheet.mcp.McpServerContext;
import org.reldb.datasheet.mcp.McpToolModule;
import org.reldb.datasheet.mcp.McpToolRegistry.ToolSpec;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.report.ReportSchemas;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.sdk.SdkVersion;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.reldb.datasheet.mcp.JsonSchemaBuilder.prop;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.readOnlyHints;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.schema;
import static org.reldb.datasheet.mcp.JsonSchemaBuilder.writeHints;
import static org.reldb.datasheet.mcp.McpArgs.optText;
import static org.reldb.datasheet.mcp.McpArgs.requireText;

/**
 * MCP tools for Datasheet workspace management, Site info, and unified datasource discovery.
 */
@RequiredArgsConstructor
public class DatasheetAndSiteTools implements McpToolModule {

    private final McpServerContext ctx;

    @Override
    public void register(Consumer<ToolSpec> registrar) {
        registrar.accept(new ToolSpec(
                "list_datasheets",
                "List Datasheets",
                "List all persisted Datasheet workspaces in this Site and see which Datasheet is currently active.",
                schema(Map.of(), List.of()),
                readOnlyHints(),
                this::handleListDatasheets));

        registrar.accept(new ToolSpec(
                "create_datasheet",
                "Create Datasheet Workspace",
                "Create a new persisted Datasheet workspace (blank or cloned from the active Datasheet) with its own data directory, and optionally activate it immediately.",
                schema(Map.of(
                        "id", prop("string", "Unique Datasheet ID (e.g. 'finance-q1', 'sales-ops')"),
                        "name", prop("string", "Human-readable Datasheet name"),
                        "description", prop("string", "Optional description"),
                        "dataDir", prop("string", "Optional custom directory path for this Datasheet's files (defaults to '<siteDataDir>/datasheets/<id>')"),
                        "cloneActive", prop("boolean", "Clone the currently active Datasheet's datasources, local SQLite DBs, Git repos, derived definitions, hooks, and endpoints (default: false)"),
                        "activate", prop("boolean", "Switch to the new Datasheet immediately (default: true)")
                ), List.of("id")),
                writeHints(false),
                this::handleCreateDatasheet));

        registrar.accept(new ToolSpec(
                "mount_datasheet",
                "Mount Existing Datasheet Directory",
                "Mount an existing Datasheet directory (containing manifest.json) into this Site and optionally activate it.",
                schema(Map.of(
                        "dataDir", prop("string", "Path to an existing Datasheet directory containing manifest.json"),
                        "id", prop("string", "Optional ID override for this Site (defaults to the manifest ID)"),
                        "activate", prop("boolean", "Switch to the mounted Datasheet immediately (default: true)")
                ), List.of("dataDir")),
                writeHints(false),
                this::handleMountDatasheet));

        registrar.accept(new ToolSpec(
                "switch_datasheet",
                "Switch Active Datasheet",
                "Switch the active MCP session to another persisted Datasheet ID.",
                schema(Map.of(
                        "id", prop("string", "Target Datasheet ID to activate")
                ), List.of("id")),
                readOnlyHints(),
                this::handleSwitchDatasheet));

        registrar.accept(new ToolSpec(
                "get_site_info",
                "Get Site Info",
                "Inspect this Datasheet Site's identity, active Datasheet, connected SQL/REST/ds:// datasources, Views, Git repositories, hosted REST endpoints, plugins, hooks, and peer Sites.",
                schema(Map.of(), List.of()),
                readOnlyHints(),
                this::handleGetSiteInfo));

        registrar.accept(new ToolSpec(
                "list_datasources",
                "List Datasources",
                "List all unified datasources in the active Datasheet across SQL (JDBC), Views ('views'), external REST (rest:<id>), programmatic (prog:<id>), files (file:<id>), Git (git:<repo>), linked ds:// resources (ds:<id>), and system datasources ('site:system', 'forms', 'form:<id>', 'applications', 'app:<id>', 'reports', 'report:<id>').",
                schema(Map.of(
                        "includeTables", prop("boolean", "Whether to include table/resource names for each datasource (default: true)")
                ), List.of()),
                readOnlyHints(),
                this::handleListDatasources));

        registrar.accept(new ToolSpec(
                "backup_datasheet",
                "Backup Datasheet",
                "Create a full, SHA-256 checksummed .dsbackup.zip archive (including databases, files, code/ Git repo, views, forms, reports, and apps) confined inside '<dataDir>/exports/'.",
                schema(Map.of(
                        "id", prop("string", "Datasheet ID to back up (or 'active', default: 'active')"),
                        "outputPath", prop("string", "Optional relative filename/path inside '<dataDir>/exports/'"),
                        "includeDatabases", prop("boolean", "Include SQL databases (default: true)"),
                        "includeExternalDatabases", prop("boolean", "Include external non-SQLite JDBC snapshots (default: true)"),
                        "includeExternalFiles", prop("boolean", "Include external file datasources (default: true)"),
                        "includeDerived", prop("boolean", "Include materialized derived snapshots (default: true)"),
                        "includeMigrations", prop("boolean", "Include Liquibase migration archives (default: true)"),
                        "includeUiState", prop("boolean", "Include ui-state.json (default: false)"),
                        "includeSecrets", prop("boolean", "Include unredacted credentials (default: false)")
                ), List.of()),
                writeHints(false),
                this::handleBackupDatasheet));

        registrar.accept(new ToolSpec(
                "restore_datasheet",
                "Restore Datasheet Backup",
                "Restore a .dsbackup.zip archive located inside '<dataDir>/' (e.g. 'exports/default.dsbackup.zip') into this Site.",
                schema(Map.of(
                        "backupPath", prop("string", "Relative path inside '<dataDir>/' pointing to the .dsbackup.zip archive"),
                        "targetDatasheetId", prop("string", "Optional destination datasheet ID override"),
                        "overwrite", prop("boolean", "Overwrite existing datasheet if ID already exists (default: false)"),
                        "activate", prop("boolean", "Switch to the restored datasheet immediately (default: false)"),
                        "restoreDatabases", prop("boolean", "Restore database files/snapshots (default: true)"),
                        "externalDbStrategy", prop("string", "CONVERT_TO_SQLITE (default), RESTORE_TO_TARGET, or SKIP_DATA"),
                        "preserveExistingSecrets", prop("boolean", "Preserve local secrets when overwriting with a redacted backup (default: true)"),
                        "rewriteSiteReferences", prop("boolean", "Rewrite self-site ds:// URIs to this Site (default: true; alias: rewriteCellReferences)"),
                        "verifyChecksums", prop("boolean", "Verify SHA-256 entry checksums before restoring (default: true)")
                ), List.of("backupPath")),
                writeHints(true),
                this::handleRestoreDatasheet));

        registrar.accept(new ToolSpec(
                "transfer_datasheet",
                "Copy or Migrate Datasheet Between Sites",
                "Push or pull a whole Datasheet (including databases, code, and definitions) between this Site and another Site.",
                schema(Map.ofEntries(
                        Map.entry("direction", prop("string", "PUSH (default) or PULL")),
                        Map.entry("mode", prop("string", "COPY (default) or MIGRATE")),
                        Map.entry("datasheetId", prop("string", "Source datasheet ID (defaults to 'active')")),
                        Map.entry("remoteSiteUrl", prop("string", "Target (for PUSH) or source (for PULL) Site base URL (alias: remoteCellUrl)")),
                        Map.entry("peerSiteId", prop("string", "Registered peer Site ID (alternative to remoteSiteUrl; alias: peerCellId)")),
                        Map.entry("bearerToken", prop("string", "Optional Bearer JWT or API token for the remote Site")),
                        Map.entry("targetDatasheetId", prop("string", "Optional destination datasheet ID override")),
                        Map.entry("deleteSource", prop("boolean", "Delete source datasheet after verified MIGRATE (default: true for MIGRATE)")),
                        Map.entry("overwrite", prop("boolean", "Overwrite destination if ID exists (default: false)")),
                        Map.entry("activate", prop("boolean", "Activate destination datasheet after transfer (default: false)")),
                        Map.entry("includeSecrets", prop("boolean", "Include unredacted credentials (default: false)")),
                        Map.entry("externalDbStrategy", prop("string", "CONVERT_TO_SQLITE (default), RESTORE_TO_TARGET, or SKIP_DATA")),
                        Map.entry("rewriteSiteReferences", prop("boolean", "Rewrite self-site ds:// URIs (default: true; alias: rewriteCellReferences)"))
                ), List.of()),
                writeHints(true),
                this::handleTransferDatasheet));
    }

    private Map<String, Object> handleListDatasheets(JsonNode args) {
        return Map.of(
                "defaultDatasheetId", ctx.getDatasheetManager().getDefaultDatasheetId(),
                "selectedDatasheetId", ctx.getCurrentDatasheetId(),
                "loadedDatasheetIds", ctx.getDatasheetManager().getLoadedDatasheetIds(),
                "datasheets", ctx.getDatasheetManager().listSummaries());
    }

    private Map<String, Object> handleCreateDatasheet(JsonNode args) {
        ctx.requireAdmin();
        String id = requireText(args, "id");
        String name = optText(args, "name");
        String description = optText(args, "description");
        String customDir = optText(args, "dataDir");
        String cloneFromId = optText(args, "cloneFromId");
        if (cloneFromId == null && args.path("cloneActive").asBoolean(false)) {
            cloneFromId = ctx.getCurrentDatasheetId();
        }
        boolean selectInSession = !args.has("activate") || args.path("activate").asBoolean(false);
        DatasheetManifest created = ctx.getDatasheetManager().createDatasheet(
                id,
                name,
                description,
                cloneFromId,
                customDir == null ? null : Path.of(customDir));
        if (selectInSession && ctx.canSwitchSessionDatasheet()) {
            ctx.setSessionDatasheetId(created.id());
        }
        return Map.of(
                "status", "created",
                "defaultDatasheetId", ctx.getDatasheetManager().getDefaultDatasheetId(),
                "selectedDatasheetId", ctx.getCurrentDatasheetId(),
                "dataDir", ctx.getDatasheetManager().getDataDir(created.id()).toString(),
                "datasheet", created.redactedCopy());
    }

    private Map<String, Object> handleMountDatasheet(JsonNode args) {
        ctx.requireAdmin();
        String rawDir = requireText(args, "dataDir");
        String idOverride = optText(args, "id");
        boolean selectInSession = !args.has("activate") || args.path("activate").asBoolean(false);
        DatasheetManifest mounted = ctx.getDatasheetManager().mountDatasheet(Path.of(rawDir), idOverride);
        if (selectInSession && ctx.canSwitchSessionDatasheet()) {
            ctx.setSessionDatasheetId(mounted.id());
        }
        return Map.of(
                "status", "mounted",
                "defaultDatasheetId", ctx.getDatasheetManager().getDefaultDatasheetId(),
                "selectedDatasheetId", ctx.getCurrentDatasheetId(),
                "dataDir", ctx.getDatasheetManager().getDataDir(mounted.id()).toString(),
                "datasheet", mounted.redactedCopy());
    }

    private Map<String, Object> handleSwitchDatasheet(JsonNode args) {
        String id = requireText(args, "id");
        if (!ctx.getDatasheetManager().exists(id)) {
            throw new IllegalArgumentException("Datasheet not found: " + id);
        }
        if (ctx.isAuthEnabled() && !ctx.getIamService().hasAnyDatasheetReadAccess(
                ctx.getIamService().currentPrincipalOrDefault(), id)) {
            throw new SecurityException("Forbidden: missing read access to datasheet '" + id + "'");
        }
        ctx.setSessionDatasheetId(id);
        DatasheetManifest target = ctx.getDatasheetManager().getOrLoadRuntime(id).getManifest();
        return Map.of(
                "status", "selected",
                "selectedDatasheetId", id,
                "defaultDatasheetId", ctx.getDatasheetManager().getDefaultDatasheetId(),
                "dataDir", ctx.getDatasheetManager().getDataDir(id).toString(),
                "datasheet", target.redactedCopy());
    }

    private Map<String, Object> handleGetSiteInfo(JsonNode args) {
        var config = ctx.getConfig();
        var rt = ctx.getRuntime();
        String dsId = rt.getId();
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("siteId", config.siteId());
        info.put("datasheetId", dsId);
        info.put("defaultDatasheetId", ctx.getDatasheetManager().getDefaultDatasheetId());
        info.put("loadedDatasheetIds", ctx.getDatasheetManager().getLoadedDatasheetIds());
        info.put("engineVersion", EngineVersion.versionString());
        info.put("sdkVersion", SdkVersion.versionString());
        info.put("versions", EngineVersion.toMetadataMap());
        info.put("siteDataDir", config.dataDir().toAbsolutePath().normalize().toString());
        info.put("baseUrl", config.selfBaseUrl());
        info.put("runtimeMode", config.workerBaseUrl() == null ? "jvm-inprocess" : "jvm-container");
        info.put("datasheet", rt.getSummary(null, dsId.equals(ctx.getDatasheetManager().getDefaultDatasheetId())));
        info.put("datasheets", ctx.getDatasheetManager().listSummaries());
        info.put("datasources", ctx.getCatalog().listSummaries());
        info.put("restDatasources", ctx.getRestCatalog().listSummaries());
        info.put("derivedDatasources", ctx.getDerivedCatalog().listSummaries());
        info.put("exposedResources", ctx.getExposedResourceService().listSummaries(config.siteId()));
        info.put("dsDatasources", ctx.getExternalDsCatalog().listSummaries());
        info.put("programmaticDatasources",
                ctx.getProgrammaticCatalog() != null ? ctx.getProgrammaticCatalog().listSummaries() : List.of());
        info.put("fileDatasources",
                ctx.getFileCatalog() != null ? ctx.getFileCatalog().listSummaries() : List.of());
        boolean coreOnly = config.coreOnly();
        if (!coreOnly && ctx.getFormService() != null) {
            info.put("forms", ctx.getFormService().listForms());
        }
        if (!coreOnly && ctx.getApplicationService() != null) {
            info.put("applications", ctx.getApplicationService().listApplications());
        }
        if (!coreOnly && ctx.getReportService() != null) {
            info.put("reports", ctx.getReportService().listReports());
        }
        if (config.standaloneAppId() != null) {
            info.put("standaloneAppId", config.standaloneAppId());
        }
        info.put("endpoints", ctx.getEndpointRegistry().listAll());
        info.put("gitRepos", ctx.getGitManager().listRepositories());
        info.put("plugins", ctx.getLogicExecutor().listAvailablePlugins());
        info.put("hooks", ctx.getHookRegistry().listAll());
        info.put("peers", ctx.getSiteRegistry().listPeers());
        if (ctx.getWorkerPool() != null) {
            info.put("workers", ctx.getWorkerPool().listAll());
        }
        return info;
    }

    private Map<String, Object> handleListDatasources(JsonNode args) {
        boolean includeTables = !args.has("includeTables") || args.get("includeTables").asBoolean(true);
        List<Map<String, Object>> items = new ArrayList<>();
        String siteId = ctx.getConfig().siteId();
        String dsId = ctx.getCurrentDatasheetId();
        String dsUriBase = "ds://" + siteId + "/datasheets/" + org.reldb.datasheet.util.UrlPathSupport.encodePathSegment(dsId);

        for (DatasourceConfig.Summary s : ctx.getCatalog().listSummaries()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", s.id());
            item.put("kind", "SQL");
            item.put("readOnly", s.readOnly());
            item.put("supportsQuery", true);
            item.put("databaseProduct", s.databaseProduct());
            if (includeTables) {
                try {
                    item.put("tables", ctx.filterReadableTables(s.id(), ctx.getIntrospector().listTables(s.id())));
                } catch (Exception e) {
                    item.put("tablesError", e.getMessage());
                }
            }
            items.add(item);
        }

        for (Map<String, Object> r : ctx.getRestCatalog().listSummaries()) {
            String shortId = String.valueOf(r.get("id"));
            String fullId = "rest:" + shortId;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", fullId);
            item.put("shortId", shortId);
            item.put("kind", "REST");
            item.put("baseUrl", r.get("baseUrl"));
            item.put("readOnly", r.get("readOnly"));
            item.put("supportsQuery", false);
            if (includeTables) {
                item.put("tables", ctx.filterReadableTables(fullId, ctx.getRestDataService().listResources(shortId)));
            }
            items.add(item);
        }

        List<Map<String, Object>> viewSummaries = ctx.getDerivedCatalog().listSummaries();
        if (!viewSummaries.isEmpty()) {
            Map<String, Object> viewsItem = new LinkedHashMap<>();
            viewsItem.put("id", DerivedDatasourceConfig.DATASOURCE_ID);
            viewsItem.put("kind", "VIEW");
            viewsItem.put("uri", dsUriBase + "/views");
            viewsItem.put("readOnly", false);
            viewsItem.put("supportsQuery", true);
            viewsItem.put("views", viewSummaries);
            if (includeTables) {
                viewsItem.put("tables", ctx.filterReadableTables(
                        DerivedDatasourceConfig.DATASOURCE_ID,
                        ctx.getDerivedDataService().listTables()));
            }
            items.add(viewsItem);
        }

        for (String repo : ctx.getGitManager().listRepositories()) {
            String fullId = "git:" + repo;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", fullId);
            item.put("repo", repo);
            item.put("kind", "GIT");
            item.put("readOnly", false);
            item.put("supportsQuery", false);
            if (includeTables) {
                item.put("tables", ctx.filterReadableTables(fullId, GitGridSchemas.virtualTables()));
            }
            items.add(item);
        }

        for (Map<String, Object> ds : ctx.getExternalDsCatalog().listSummaries()) {
            String shortId = String.valueOf(ds.get("id"));
            String fullId = "ds:" + shortId;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", fullId);
            item.put("shortId", shortId);
            item.put("kind", "DS");
            item.put("resourceUri", ds.get("resourceUri"));
            item.put("readOnly", ds.get("readOnly"));
            item.put("supportsQuery", ds.get("allowQuery"));
            if (includeTables) {
                Object rawTables = ds.get("tables");
                if (rawTables instanceof List<?> list) {
                    item.put("tables", ctx.filterReadableTables(fullId, list.stream().map(String::valueOf).toList()));
                } else {
                    item.put("tables", rawTables);
                }
            }
            items.add(item);
        }

        if (ctx.getProgrammaticCatalog() != null) {
            for (ProgrammaticDatasourceConfig cfg : ctx.getProgrammaticCatalog().listConfigs()) {
                String fullId = cfg.fullDatasourceId();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", fullId);
                item.put("shortId", cfg.id());
                item.put("kind", "PROGRAMMATIC");
                item.put("pluginName", cfg.pluginName());
                item.put("runtime", cfg.runtime());
                boolean ro = cfg.readOnly();
                boolean sq = Boolean.TRUE.equals(cfg.supportsQuery());
                if (ctx.getProgrammaticDataService() != null) {
                    try {
                        ro = ctx.getProgrammaticDataService().isReadOnly(cfg.id());
                        sq = ctx.getProgrammaticDataService().supportsQuery(cfg.id());
                    } catch (Exception ignored) {
                    }
                }
                item.put("readOnly", ro);
                item.put("supportsQuery", sq);
                if (includeTables && ctx.getProgrammaticDataService() != null) {
                    try {
                        item.put("tables", ctx.filterReadableTables(
                                fullId, ctx.getProgrammaticDataService().listTables(cfg.id())));
                    } catch (Exception e) {
                        item.put("tablesError", e.getMessage());
                    }
                }
                items.add(item);
            }
        }

        if (ctx.getFileCatalog() != null) {
            for (FileDatasourceConfig cfg : ctx.getFileCatalog().listConfigs()) {
                String fullId = cfg.fullDatasourceId();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", fullId);
                item.put("shortId", cfg.id());
                item.put("kind", "FILE");
                item.put("filePath", cfg.filePath());
                try {
                    item.put("format", ctx.getFileCatalog().resolveFormat(cfg).name());
                } catch (Exception e) {
                    item.put("format", cfg.effectiveFormat().name());
                }
                boolean ro = cfg.readOnly();
                if (ctx.getFileDataService() != null) {
                    ro = ctx.getFileDataService().isReadOnly(cfg.id());
                }
                item.put("readOnly", ro);
                item.put("supportsQuery", false);
                if (includeTables && ctx.getFileDataService() != null) {
                    try {
                        item.put("tables", ctx.filterReadableTables(
                                fullId, ctx.getFileDataService().listTables(cfg.id())));
                    } catch (Exception e) {
                        item.put("tablesError", e.getMessage());
                    }
                }
                items.add(item);
            }
        }

        boolean coreOnly = ctx.getConfig() != null && ctx.getConfig().coreOnly();
        if (!coreOnly && ctx.getFormService() != null) {
            List<FormDefinition> forms = ctx.getFormService().listForms();
            Map<String, Object> formsItem = new LinkedHashMap<>();
            formsItem.put("id", FormSchemas.FORMS_DATASOURCE_ID);
            formsItem.put("kind", "FORM");
            formsItem.put("system", true);
            formsItem.put("uri", dsUriBase + "/forms");
            formsItem.put("readOnly", false);
            formsItem.put("supportsQuery", false);
            formsItem.put("formCount", forms.size());
            if (includeTables) {
                formsItem.put("tables", ctx.filterReadableTables(
                        FormSchemas.FORMS_DATASOURCE_ID, FormSchemas.catalogTables()));
            }
            items.add(formsItem);

            for (FormDefinition form : forms) {
                String fullId = form.fullDatasourceId();
                Map<String, Object> formItem = new LinkedHashMap<>();
                formItem.put("id", fullId);
                formItem.put("shortId", form.id());
                formItem.put("kind", "FORM");
                formItem.put("system", true);
                formItem.put("title", form.title());
                formItem.put("readOnly", false);
                formItem.put("supportsQuery", false);
                if (includeTables) {
                    formItem.put("tables", ctx.filterReadableTables(
                            fullId, ctx.getFormService().listTables(fullId)));
                }
                items.add(formItem);
            }
        }

        if (!coreOnly && ctx.getApplicationService() != null) {
            List<ApplicationDefinition> apps = ctx.getApplicationService().listApplications();
            Map<String, Object> appsItem = new LinkedHashMap<>();
            appsItem.put("id", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID);
            appsItem.put("kind", "APPLICATION");
            appsItem.put("system", true);
            appsItem.put("uri", dsUriBase + "/applications");
            appsItem.put("readOnly", false);
            appsItem.put("supportsQuery", false);
            appsItem.put("applications", apps);
            if (includeTables) {
                appsItem.put("tables", ctx.filterReadableTables(
                        ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ApplicationSchemas.catalogTables()));
            }
            items.add(appsItem);

            for (ApplicationDefinition app : apps) {
                String fullId = app.fullDatasourceId();
                Map<String, Object> appItem = new LinkedHashMap<>();
                appItem.put("id", fullId);
                appItem.put("shortId", app.id());
                appItem.put("kind", "APPLICATION");
                appItem.put("system", true);
                appItem.put("homeFormId", app.homeFormId());
                appItem.put("readOnly", false);
                appItem.put("supportsQuery", false);
                if (includeTables) {
                    appItem.put("tables", ctx.filterReadableTables(
                            fullId, ctx.getApplicationService().listTables(fullId)));
                }
                items.add(appItem);
            }
        }

        if (!coreOnly && ctx.getReportService() != null) {
            List<ReportDefinition> reports = ctx.getReportService().listReports();
            Map<String, Object> reportsItem = new LinkedHashMap<>();
            reportsItem.put("id", ReportSchemas.REPORTS_DATASOURCE_ID);
            reportsItem.put("kind", "REPORT");
            reportsItem.put("system", true);
            reportsItem.put("readOnly", false);
            reportsItem.put("supportsQuery", false);
            reportsItem.put("reportCount", reports.size());
            reportsItem.put("uri", SiteUri.forReports(siteId, dsId).toString());
            if (includeTables) {
                reportsItem.put("tables", ctx.filterReadableTables(
                        ReportSchemas.REPORTS_DATASOURCE_ID, ReportSchemas.catalogTables()));
            }
            items.add(reportsItem);

            for (ReportDefinition r : reports) {
                String fullId = r.fullDatasourceId();
                Map<String, Object> rItem = new LinkedHashMap<>();
                rItem.put("id", fullId);
                rItem.put("shortId", r.id());
                rItem.put("title", r.title());
                rItem.put("kind", "REPORT");
                rItem.put("system", true);
                rItem.put("readOnly", false);
                rItem.put("supportsQuery", false);
                rItem.put("uri", SiteUri.forReport(siteId, dsId, r.id()).toString());
                if (includeTables) {
                    rItem.put("tables", ctx.filterReadableTables(
                            fullId, ctx.getReportService().listTables(fullId)));
                }
                items.add(rItem);
            }
        }

        GridDataProvider sysProvider = ctx.getProviderRegistry().resolve(EndpointRegistry.SYSTEM_DATASOURCE_ID);
        Map<String, Object> sys = new LinkedHashMap<>();
        sys.put("id", EndpointRegistry.SYSTEM_DATASOURCE_ID);
        sys.put("kind", sysProvider.sourceKind());
        sys.put("system", true);
        sys.put("readOnly", sysProvider.isReadOnly(EndpointRegistry.SYSTEM_DATASOURCE_ID));
        sys.put("supportsQuery", sysProvider.supportsQuery(EndpointRegistry.SYSTEM_DATASOURCE_ID));
        if (includeTables) {
            try {
                sys.put("tables", ctx.filterReadableTables(
                        EndpointRegistry.SYSTEM_DATASOURCE_ID,
                        sysProvider.listTables(EndpointRegistry.SYSTEM_DATASOURCE_ID)));
            } catch (Exception e) {
                sys.put("tablesError", e.getMessage());
            }
        }
        items.add(sys);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("siteId", siteId);
        out.put("datasheetId", dsId);
        out.put("datasources", items);
        if (!coreOnly && ctx.getFormService() != null) {
            List<Map<String, Object>> formSummaries = ctx.getFormService().listForms().stream().map(f -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", f.id());
                m.put("title", f.title());
                if (f.datasourceId() != null) m.put("datasourceId", f.datasourceId());
                if (f.tableName() != null) m.put("tableName", f.tableName());
                m.put("rowCount", f.rowCount());
                m.put("columnCount", f.columnCount());
                return m;
            }).toList();
            out.put("forms", formSummaries);
        }
        return out;
    }

    private Map<String, Object> handleBackupDatasheet(JsonNode args) throws Exception {
        ctx.requireAdmin();
        DatasheetBackupService svc = ctx.getDatasheetBackupService();
        if (svc == null) {
            throw new IllegalStateException("DatasheetBackupService unavailable");
        }
        String id = optText(args, "id");
        String resolvedId = (id == null || "active".equalsIgnoreCase(id))
                ? ctx.getCurrentDatasheetId()
                : id;
        String requestedOut = optText(args, "outputPath");
        String relOut = requestedOut != null
                ? requestedOut
                : DatasheetBackupService.buildBackupFileName(resolvedId, true);
        BackupOptions opts = new BackupOptions(
                !args.has("includeDatabases") || args.path("includeDatabases").asBoolean(true),
                !args.has("includeExternalDatabases") || args.path("includeExternalDatabases").asBoolean(true),
                !args.has("includeExternalFiles") || args.path("includeExternalFiles").asBoolean(true),
                !args.has("includeDerived") || args.path("includeDerived").asBoolean(true),
                !args.has("includeMigrations") || args.path("includeMigrations").asBoolean(true),
                args.path("includeUiState").asBoolean(false),
                args.path("includeSecrets").asBoolean(false),
                true,
                true);
        Path tempZip = Files.createTempFile("ds-mcp-backup-", DatasheetBackupService.BACKUP_EXTENSION);
        try {
            DatasheetBackupService.BackupResult res = svc.createBackupToFile(resolvedId, tempZip, opts);
            byte[] bytes = Files.readAllBytes(tempZip);
            Path written = McpArgs.safeWriteExportFile(ctx.getConfig().dataDir(), relOut, bytes);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "backed_up");
            out.put("datasheetId", res.manifest().datasheetId());
            out.put("outputPath", written.toString());
            out.put("fileName", written.getFileName().toString());
            out.put("sizeBytes", res.sizeBytes());
            out.put("sha256", res.sha256());
            out.put("secretsRedacted", res.manifest().secretsRedacted());
            out.put("databases", res.manifest().databases());
            out.put("warnings", res.manifest().warnings());
            return out;
        } finally {
            Files.deleteIfExists(tempZip);
        }
    }

    private Map<String, Object> handleRestoreDatasheet(JsonNode args) throws Exception {
        ctx.requireAdmin();
        DatasheetBackupService svc = ctx.getDatasheetBackupService();
        if (svc == null) {
            throw new IllegalStateException("DatasheetBackupService unavailable");
        }
        String backupPath = requireText(args, "backupPath");
        byte[] bytes = McpArgs.safeReadConfinedFile(
                ctx.getConfig().dataDir(), backupPath, DatasheetBackupService.maxBackupBytes());
        Path tempZip = Files.createTempFile("ds-mcp-restore-", DatasheetBackupService.BACKUP_EXTENSION);
        try {
            Files.write(tempZip, bytes);
            RestoreOptions opts = new RestoreOptions(
                    optText(args, "targetDatasheetId"),
                    null,
                    args.path("overwrite").asBoolean(false),
                    args.path("activate").asBoolean(false),
                    !args.has("restoreDatabases") || args.path("restoreDatabases").asBoolean(true),
                    optText(args, "externalDbStrategy"),
                    Map.of(),
                    !args.has("preserveExistingSecrets") || args.path("preserveExistingSecrets").asBoolean(true),
                    true,
                    args.has("rewriteSiteReferences") ? args.path("rewriteSiteReferences").asBoolean(true)
                            : (!args.has("rewriteCellReferences") || args.path("rewriteCellReferences").asBoolean(true)),
                    !args.has("verifyChecksums") || args.path("verifyChecksums").asBoolean(true));
            DatasheetBackupService.RestoreResult res = svc.restoreBackupFile(tempZip, opts);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", res.status());
            out.put("datasheetId", res.datasheetId());
            out.put("datasheetName", res.datasheetName());
            out.put("overwritten", res.overwritten());
            out.put("activated", res.activated());
            out.put("dataDir", res.dataDir());
            out.put("databaseResults", res.databaseResults());
            out.put("externalFilesRestored", res.externalFilesRestored());
            out.put("warnings", res.warnings());
            return out;
        } finally {
            Files.deleteIfExists(tempZip);
        }
    }

    private Map<String, Object> handleTransferDatasheet(JsonNode args) throws Exception {
        ctx.requireAdmin();
        DatasheetBackupService svc = ctx.getDatasheetBackupService();
        if (svc == null) {
            throw new IllegalStateException("DatasheetBackupService unavailable");
        }
        String direction = optText(args, "direction");
        boolean isPull = "PULL".equalsIgnoreCase(direction);
        String dsId = optText(args, "datasheetId");
        String remoteUrl = optText(args, "remoteSiteUrl");
        if (remoteUrl == null) remoteUrl = optText(args, "remoteCellUrl");
        String peerSiteId = optText(args, "peerSiteId");
        if (peerSiteId == null) peerSiteId = optText(args, "peerCellId");
        String token = optText(args, "bearerToken");
        String mode = optText(args, "mode");
        String targetId = optText(args, "targetDatasheetId");
        Boolean deleteSource = args.has("deleteSource") ? args.path("deleteSource").asBoolean() : null;
        Boolean overwrite = args.has("overwrite") ? args.path("overwrite").asBoolean() : null;
        Boolean activate = args.has("activate") ? args.path("activate").asBoolean() : null;
        Boolean includeSecrets = args.has("includeSecrets") ? args.path("includeSecrets").asBoolean() : null;
        String extStrategy = optText(args, "externalDbStrategy");
        Boolean rewriteRefs = null;
        if (args.has("rewriteSiteReferences")) {
            rewriteRefs = args.path("rewriteSiteReferences").asBoolean();
        } else if (args.has("rewriteCellReferences")) {
            rewriteRefs = args.path("rewriteCellReferences").asBoolean();
        }

        DatasheetBackupService.TransferResult res;
        if (isPull) {
            res = svc.pullFromRemoteSite(new DatasheetBackupService.PullRequest(
                    remoteUrl, peerSiteId, dsId, token, targetId, mode, deleteSource,
                    overwrite, activate, includeSecrets, true, true, true,
                    extStrategy, rewriteRefs, Map.of()));
        } else {
            res = svc.transferToRemoteSite(dsId, new DatasheetBackupService.TransferRequest(
                    remoteUrl, peerSiteId, token, targetId, mode, deleteSource, null,
                    overwrite, activate, includeSecrets, true, true, true,
                    extStrategy, rewriteRefs, Map.of()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", res.status());
        out.put("direction", res.direction());
        out.put("mode", res.mode());
        out.put("sourceSiteId", res.sourceSiteId());
        out.put("sourceDatasheetId", res.sourceDatasheetId());
        out.put("targetSiteUrl", res.targetSiteUrl());
        out.put("targetDatasheetId", res.targetDatasheetId());
        out.put("sourceDeleted", res.sourceDeleted());
        out.put("switchedSourceActiveTo", res.switchedSourceActiveTo());
        out.put("sha256", res.sha256());
        out.put("archiveSizeBytes", res.archiveSizeBytes());
        out.put("warnings", res.warnings());
        return out;
    }
}
