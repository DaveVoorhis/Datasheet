package org.reldb.datasheet.cell.engine.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.EngineVersion;
import org.reldb.datasheet.cell.engine.app.ApplicationDefinition;
import org.reldb.datasheet.cell.engine.app.ApplicationSchemas;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManifest;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.file.FileDatasourceConfig;
import org.reldb.datasheet.cell.engine.form.FormDefinition;
import org.reldb.datasheet.cell.engine.form.FormSchemas;
import org.reldb.datasheet.cell.engine.git.GitGridSchemas;
import org.reldb.datasheet.cell.engine.mcp.McpServerContext;
import org.reldb.datasheet.cell.engine.mcp.McpToolModule;
import org.reldb.datasheet.cell.engine.mcp.McpToolRegistry.ToolSpec;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.engine.report.ReportDefinition;
import org.reldb.datasheet.cell.engine.report.ReportSchemas;
import org.reldb.datasheet.cell.sdk.CellUri;
import org.reldb.datasheet.cell.sdk.SdkVersion;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.prop;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.readOnlyHints;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.schema;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.writeHints;
import static org.reldb.datasheet.cell.engine.mcp.McpArgs.optText;
import static org.reldb.datasheet.cell.engine.mcp.McpArgs.requireText;

/**
 * MCP tools for Datasheet workspace management, Cell info, and unified datasource discovery.
 */
@RequiredArgsConstructor
public class DatasheetAndCellTools implements McpToolModule {

    private final McpServerContext ctx;

    @Override
    public void register(Consumer<ToolSpec> registrar) {
        registrar.accept(new ToolSpec(
                "list_datasheets",
                "List Datasheets",
                "List all persisted Datasheet workspaces in this Cell and see which Datasheet is currently active.",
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
                        "dataDir", prop("string", "Optional custom directory path for this Datasheet's files (defaults to '<cellDataDir>/datasheets/<id>')"),
                        "cloneActive", prop("boolean", "Clone the currently active Datasheet's datasources, local SQLite DBs, Git repos, derived definitions, hooks, and endpoints (default: false)"),
                        "activate", prop("boolean", "Switch to the new Datasheet immediately (default: true)")
                ), List.of("id")),
                writeHints(false),
                this::handleCreateDatasheet));

        registrar.accept(new ToolSpec(
                "mount_datasheet",
                "Mount Existing Datasheet Directory",
                "Mount an existing Datasheet directory (containing manifest.json) into this Cell and optionally activate it.",
                schema(Map.of(
                        "dataDir", prop("string", "Path to an existing Datasheet directory containing manifest.json"),
                        "id", prop("string", "Optional ID override for this Cell (defaults to the manifest ID)"),
                        "activate", prop("boolean", "Switch to the mounted Datasheet immediately (default: true)")
                ), List.of("dataDir")),
                writeHints(false),
                this::handleMountDatasheet));

        registrar.accept(new ToolSpec(
                "switch_datasheet",
                "Switch Active Datasheet",
                "Persist the current Datasheet and switch the Cell workspace to another persisted Datasheet ID.",
                schema(Map.of(
                        "id", prop("string", "Target Datasheet ID to activate")
                ), List.of("id")),
                writeHints(false),
                this::handleSwitchDatasheet));

        registrar.accept(new ToolSpec(
                "get_cell_info",
                "Get Cell Info",
                "Inspect this Datasheet Cell's identity, active Datasheet, connected SQL/REST/ds:// datasources, Views, Git repositories, hosted REST endpoints, plugins, hooks, and peer Cells.",
                schema(Map.of(), List.of()),
                readOnlyHints(),
                this::handleGetCellInfo));

        registrar.accept(new ToolSpec(
                "list_datasources",
                "List Datasources",
                "List all unified datasources in the active Datasheet across SQL (JDBC), Views ('views'), external REST (rest:<id>), programmatic (prog:<id>), files (file:<id>), Git (git:<repo>), linked ds:// resources (ds:<id>), and system datasources ('cell:system', 'forms', 'form:<id>', 'applications', 'app:<id>', 'reports', 'report:<id>').",
                schema(Map.of(
                        "includeTables", prop("boolean", "Whether to include table/resource names for each datasource (default: true)")
                ), List.of()),
                readOnlyHints(),
                this::handleListDatasources));
    }

    private Map<String, Object> handleListDatasheets(JsonNode args) {
        return Map.of(
                "activeDatasheetId", ctx.getDatasheetManager().getActiveId(),
                "activeDatasheet", ctx.getDatasheetManager().getActiveSummary(),
                "datasheets", ctx.getDatasheetManager().listSummaries());
    }

    private Map<String, Object> handleCreateDatasheet(JsonNode args) {
        ctx.requireAdmin();
        String id = requireText(args, "id");
        String name = optText(args, "name");
        String description = optText(args, "description");
        String customDir = optText(args, "dataDir");
        boolean cloneActive = args.path("cloneActive").asBoolean(false);
        boolean activate = !args.has("activate") || args.path("activate").asBoolean(true);
        DatasheetManifest created = ctx.getDatasheetManager().createDatasheet(
                id,
                name,
                description,
                cloneActive,
                activate,
                customDir == null ? null : Path.of(customDir));
        return Map.of(
                "status", "created",
                "activeDatasheetId", ctx.getDatasheetManager().getActiveId(),
                "dataDir", ctx.getDatasheetManager().getDataDir(created.id()).toString(),
                "datasheet", created.redactedCopy());
    }

    private Map<String, Object> handleMountDatasheet(JsonNode args) {
        ctx.requireAdmin();
        String rawDir = requireText(args, "dataDir");
        String idOverride = optText(args, "id");
        boolean activate = !args.has("activate") || args.path("activate").asBoolean(true);
        DatasheetManifest mounted = ctx.getDatasheetManager().mountDatasheet(Path.of(rawDir), idOverride, activate);
        return Map.of(
                "status", "mounted",
                "activeDatasheetId", ctx.getDatasheetManager().getActiveId(),
                "dataDir", ctx.getDatasheetManager().getDataDir(mounted.id()).toString(),
                "datasheet", mounted.redactedCopy());
    }

    private Map<String, Object> handleSwitchDatasheet(JsonNode args) {
        ctx.requireAdmin();
        String id = requireText(args, "id");
        DatasheetManifest active = ctx.getDatasheetManager().switchDatasheet(id);
        return Map.of(
                "status", "activated",
                "activeDatasheetId", active.id(),
                "dataDir", ctx.getDatasheetManager().getDataDir(active.id()).toString(),
                "datasheet", active.redactedCopy());
    }

    private Map<String, Object> handleGetCellInfo(JsonNode args) {
        var config = ctx.getConfig();
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("cellId", config.cellId());
        info.put("engineVersion", EngineVersion.versionString());
        info.put("sdkVersion", SdkVersion.versionString());
        info.put("versions", EngineVersion.toMetadataMap());
        info.put("cellDataDir", config.dataDir().toAbsolutePath().normalize().toString());
        info.put("baseUrl", config.selfBaseUrl());
        info.put("runtimeMode", config.workerBaseUrl() == null ? "jvm-inprocess" : "jvm-container");
        info.put("activeDatasheet", ctx.getDatasheetManager().getActiveSummary());
        info.put("datasheets", ctx.getDatasheetManager().listSummaries());
        info.put("datasources", ctx.getCatalog().listSummaries());
        info.put("restDatasources", ctx.getRestCatalog().listSummaries());
        info.put("derivedDatasources", ctx.getDerivedCatalog().listSummaries());
        info.put("exposedResources", ctx.getExposedResourceService().listSummaries(config.cellId()));
        info.put("dsDatasources", ctx.getExternalDsCatalog().listSummaries());
        info.put("programmaticDatasources",
                ctx.getProgrammaticCatalog() != null ? ctx.getProgrammaticCatalog().listSummaries() : List.of());
        info.put("fileDatasources",
                ctx.getFileCatalog() != null ? ctx.getFileCatalog().listSummaries() : List.of());
        if (ctx.getFormService() != null) {
            info.put("forms", ctx.getFormService().listForms());
        }
        if (ctx.getApplicationService() != null) {
            info.put("applications", ctx.getApplicationService().listApplications());
        }
        if (ctx.getReportService() != null) {
            info.put("reports", ctx.getReportService().listReports());
        }
        if (config.standaloneAppId() != null) {
            info.put("standaloneAppId", config.standaloneAppId());
        }
        info.put("endpoints", ctx.getEndpointRegistry().listAll());
        info.put("gitRepos", ctx.getGitManager().listRepositories());
        info.put("plugins", ctx.getLogicExecutor().listAvailablePlugins());
        info.put("hooks", ctx.getHookRegistry().listAll());
        info.put("peers", ctx.getCellRegistry().listPeers());
        if (ctx.getWorkerPool() != null) {
            info.put("workers", ctx.getWorkerPool().listAll());
        }
        return info;
    }

    private Map<String, Object> handleListDatasources(JsonNode args) {
        boolean includeTables = !args.has("includeTables") || args.get("includeTables").asBoolean(true);
        List<Map<String, Object>> items = new ArrayList<>();
        String cellId = ctx.getConfig().cellId();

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
            viewsItem.put("uri", "ds://" + cellId + "/views");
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

        if (ctx.getFormService() != null) {
            List<FormDefinition> forms = ctx.getFormService().listForms();
            Map<String, Object> formsItem = new LinkedHashMap<>();
            formsItem.put("id", FormSchemas.FORMS_DATASOURCE_ID);
            formsItem.put("kind", "FORM");
            formsItem.put("system", true);
            formsItem.put("uri", "ds://" + cellId + "/forms");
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

        if (ctx.getApplicationService() != null) {
            List<ApplicationDefinition> apps = ctx.getApplicationService().listApplications();
            Map<String, Object> appsItem = new LinkedHashMap<>();
            appsItem.put("id", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID);
            appsItem.put("kind", "APPLICATION");
            appsItem.put("system", true);
            appsItem.put("uri", "ds://" + cellId + "/applications");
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

        if (ctx.getReportService() != null) {
            List<ReportDefinition> reports = ctx.getReportService().listReports();
            Map<String, Object> reportsItem = new LinkedHashMap<>();
            reportsItem.put("id", ReportSchemas.REPORTS_DATASOURCE_ID);
            reportsItem.put("kind", "REPORT");
            reportsItem.put("system", true);
            reportsItem.put("readOnly", false);
            reportsItem.put("supportsQuery", false);
            reportsItem.put("reportCount", reports.size());
            reportsItem.put("uri", CellUri.forReports(cellId).toString());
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
                rItem.put("uri", CellUri.forReport(cellId, r.id()).toString());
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
        out.put("cellId", cellId);
        out.put("activeDatasheetId", ctx.getDatasheetManager().getActiveId());
        out.put("datasources", items);
        if (ctx.getFormService() != null) {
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
}
