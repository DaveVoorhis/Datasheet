package org.reldb.datasheet.provider;

import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.app.ApplicationCatalog;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.app.ApplicationSchemas;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.util.InMemoryGridQueryEngine;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.store.DatasheetContext;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.execution.LogicExecutor;
import org.reldb.datasheet.execution.PluginHook;
import org.reldb.datasheet.file.FileDataService;
import org.reldb.datasheet.file.FileDatasourceCatalog;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.form.FormCatalog;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormSchemas;
import org.reldb.datasheet.git.GitGridSchemas;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.mcp.McpAuditRecord;
import org.reldb.datasheet.peer.SiteRegistry;
import org.reldb.datasheet.pending.PendingChange;
import org.reldb.datasheet.pending.PendingChangeService;
import org.reldb.datasheet.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.report.ReportCatalog;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.report.ReportSchemas;
import org.reldb.datasheet.resource.ExposedResourceRequest;
import org.reldb.datasheet.resource.ExposedResourceService;
import org.reldb.datasheet.resource.ExternalDsCatalog;
import org.reldb.datasheet.rest.RestActionMapping;
import org.reldb.datasheet.rest.RestDataService;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.system.SystemSchemas;
import org.reldb.datasheet.tx.DistributedTransaction;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.PluginMetadata;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} exposing a Site's internal structures (hosted endpoints,
 * plugin hooks, available plugins, datasources, datasheets, REST operations, exposed {@code ds://}
 * resources, peers, and 2PC transactions) under the {@code site:system} virtual datasource.
 */
@RequiredArgsConstructor
public class SystemGridDataProvider implements GridDataProvider {

    private final SiteConfig config;
    private final DatasourceCatalog catalog;
    private final RestDatasourceCatalog restCatalog;
    private final ExternalDsCatalog externalDsCatalog;
    private final DerivedDatasourceCatalog derivedCatalog;
    private final SchemaIntrospector introspector;
    private final RestDataService restDataService;
    private final ExposedResourceService exposedResourceService;
    private final GitRepositoryManager gitManager;
    private final HookRegistry hookRegistry;
    private final LogicExecutor logicExecutor;
    private final EndpointRegistry endpointRegistry;
    private final SiteRegistry siteRegistry;
    private final TransactionCoordinator txCoordinator;
    private final DatasheetManager datasheetManager;
    @Setter
    private volatile ProgrammaticDatasourceCatalog programmaticCatalog;
    @Setter
    private volatile ProgrammaticDataService programmaticDataService;
    @Setter
    private volatile DatasheetTypeService typeService;
    @Setter
    private volatile FileDatasourceCatalog fileCatalog;
    @Setter
    private volatile FileDataService fileDataService;
    @Setter
    private volatile FormCatalog formCatalog;
    @Setter
    private volatile ApplicationCatalog applicationCatalog;
    @Setter
    private volatile ReportCatalog reportCatalog;
    @Setter
    private volatile IamService iamService;
    @Setter
    private volatile PendingChangeService pendingChangeService;
    @Setter
    private volatile String datasheetId;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        if (datasourceId == null) {
            return false;
        }
        String trimmed = datasourceId.trim();
        return SystemSchemas.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || SystemSchemas.LEGACY_SYSTEM_DATASOURCE_ID.equalsIgnoreCase(trimmed);
    }

    @Override
    public String sourceKind() {
        return "SYSTEM";
    }

    @Override
    public String canonicalizeDatasourceId(String datasourceId) {
        return SystemSchemas.SYSTEM_DATASOURCE_ID;
    }

    @Override
    public List<String> listTables(String datasourceId) {
        return SystemSchemas.virtualTables();
    }

    @Override
    public boolean isTableReadOnly(String datasourceId, String tableName) {
        return SystemSchemas.isReadOnlyTable(SystemSchemas.canonicalizeTableName(tableName));
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) {
        String canonical = SystemSchemas.canonicalizeTableName(tableName);
        List<PluginMetadata> plugins = hookRegistry.findForTable(SystemSchemas.SYSTEM_DATASOURCE_ID, canonical).stream()
                .map(h -> new PluginMetadata(
                        h.pluginName(),
                        h.className(),
                        h.gitRepo(),
                        h.gitCommitHash(),
                        h.runtime(),
                        h.columnName()))
                .toList();
        return SystemSchemas.schemaFor(canonical, plugins);
    }

    @Override
    public QueryResult listRows(
            String datasourceId,
            String tableName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String sortBy,
            String sortDir) {
        return listRows(datasourceId, tableName, queryParams, limit, offset, null, sortBy, sortDir, null, null, true);
    }

    @Override
    public QueryResult listRows(
            String datasourceId,
            String tableName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) {
        String canonical = SystemSchemas.canonicalizeTableName(tableName);
        QueryResult base = loadAllRows(canonical);
        return InMemoryGridQueryEngine.queryRows(
                base.getColumns(),
                base.getRows(),
                limit,
                offset,
                rawCursor,
                sortBy,
                sortDir,
                filter,
                filterColumn,
                includeTotal).result();
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) {
        if (primaryKey == null) {
            return Optional.empty();
        }
        String canonical = SystemSchemas.canonicalizeTableName(tableName);
        String pkCol = SystemSchemas.schemaFor(canonical, List.of()).primaryKeyColumns().getFirst();
        return loadAllRows(canonical).getRows().stream()
                .filter(row -> primaryKey.equals(String.valueOf(row.get(pkCol))))
                .findFirst();
    }

    @Override
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) throws Exception {
        String canonical = SystemSchemas.canonicalizeTableName(tableName);
        if (SystemSchemas.isReadOnlyTable(canonical)) {
            throw new SecurityException("System table '" + canonical + "' is read-only");
        }
        return switch (canonical) {
            case SystemSchemas.TABLE_ENDPOINTS -> {
                EndpointDefinition def = toEndpointDefinition(values);
                EndpointDefinition saved = endpointRegistry.register(def);
                yield findByPrimaryKey(SystemSchemas.SYSTEM_DATASOURCE_ID, canonical, saved.endpointId())
                        .orElse(Map.of("endpointId", saved.endpointId()));
            }
            case SystemSchemas.TABLE_HOOKS -> {
                PluginHook hook = toPluginHook(values);
                PluginHook saved = hookRegistry.register(hook);
                yield toHookRow(saved);
            }
            case SystemSchemas.TABLE_EXPOSED_RESOURCES -> {
                ExposedResourceRequest req = new ExposedResourceRequest(
                        optString(values, "resourceName"),
                        requireString(values, "datasourceId"),
                        optString(values, "description"),
                        parseStringList(values.get("includedTables")),
                        optBoolean(values, "readOnly"),
                        optBoolean(values, "allowQuery"),
                        optBoolean(values, "enabled"));
                var saved = exposedResourceService.expose(config.siteId(), req);
                yield findByPrimaryKey(SystemSchemas.SYSTEM_DATASOURCE_ID, canonical, saved.resourceName())
                        .orElse(Map.of("resourceName", saved.resourceName()));
            }
            case SystemSchemas.TABLE_PEERS -> {
                String siteId = optString(values, "siteId");
                if (siteId == null || siteId.isBlank()) {
                    siteId = requireString(values, "cellId");
                }
                String baseUrl = requireString(values, "baseUrl");
                siteRegistry.register(siteId, baseUrl);
                yield findByPrimaryKey(SystemSchemas.SYSTEM_DATASOURCE_ID, canonical, siteId)
                        .orElse(Map.of("siteId", siteId, "baseUrl", baseUrl));
            }
            case SystemSchemas.TABLE_DATASHEETS -> {
                String id = requireString(values, "id");
                String name = optString(values, "name");
                String description = optString(values, "description");
                String customDataDir = optString(values, "dataDir");
                boolean setDefault = Boolean.TRUE.equals(optBoolean(values, "isDefault"));
                datasheetManager.createDatasheet(
                        id,
                        name,
                        description,
                        optString(values, "cloneFromId"),
                        customDataDir == null ? null : java.nio.file.Path.of(customDataDir));
                if (setDefault) {
                    datasheetManager.setDefaultDatasheetId(id);
                }
                yield findByPrimaryKey(SystemSchemas.SYSTEM_DATASOURCE_ID, canonical, id)
                        .orElse(Map.of("id", id));
            }
            default -> throw new SecurityException("System table '" + canonical + "' is read-only");
        };
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) throws Exception {
        String canonical = SystemSchemas.canonicalizeTableName(tableName);
        if (SystemSchemas.isReadOnlyTable(canonical)) {
            throw new SecurityException("System table '" + canonical + "' is read-only");
        }
        switch (canonical) {
            case SystemSchemas.TABLE_ENDPOINTS -> {
                Map<String, Object> normalized = normalizeEndpointUpdates(updates);
                endpointRegistry.patch(primaryKey, normalized);
                return 1;
            }
            case SystemSchemas.TABLE_HOOKS -> {
                PluginHook existing = hookRegistry.listAll().stream()
                        .filter(h -> primaryKey.equals(h.hookId()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Hook not found: " + primaryKey));
                PluginHook updated = mergePluginHook(existing, updates);
                hookRegistry.register(updated);
                return 1;
            }
            case SystemSchemas.TABLE_EXPOSED_RESOURCES -> {
                Map<String, Object> normalized = new LinkedHashMap<>(updates);
                if (normalized.containsKey("includedTables")) {
                    normalized.put("includedTables", parseStringList(normalized.get("includedTables")));
                }
                exposedResourceService.patch(primaryKey, normalized);
                return 1;
            }
            case SystemSchemas.TABLE_PEERS -> {
                if (siteRegistry.resolveBaseUrl(primaryKey).isEmpty()) {
                    throw new IllegalArgumentException("Peer not found: " + primaryKey);
                }
                String baseUrl = requireString(updates, "baseUrl");
                siteRegistry.register(primaryKey, baseUrl);
                return 1;
            }
            case SystemSchemas.TABLE_DATASHEETS -> {
                String cleanId = primaryKey == null ? "" : primaryKey.trim();
                boolean updated = false;
                if (updates.containsKey("name") || updates.containsKey("description")) {
                    String name = updates.containsKey("name") ? optString(updates, "name") : null;
                    String description = updates.containsKey("description")
                            ? (updates.get("description") == null ? "" : String.valueOf(updates.get("description")).trim())
                            : null;
                    datasheetManager.updateMetadata(cleanId, name, description);
                    updated = true;
                }
                if (updates.containsKey("isDefault")) {
                    Boolean desiredDefault = optBoolean(updates, "isDefault");
                    if (Boolean.TRUE.equals(desiredDefault)) {
                        datasheetManager.setDefaultDatasheetId(cleanId);
                        updated = true;
                    } else if (Boolean.FALSE.equals(desiredDefault) && cleanId.equals(datasheetManager.getDefaultDatasheetId())) {
                        throw new IllegalArgumentException(
                                "Cannot unset the default datasheet directly; set another datasheet's isDefault=true");
                    }
                }
                if (updates.containsKey("loaded")) {
                    Boolean desiredLoaded = optBoolean(updates, "loaded");
                    if (Boolean.TRUE.equals(desiredLoaded)) {
                        datasheetManager.getOrLoadRuntime(cleanId);
                        updated = true;
                    } else if (Boolean.FALSE.equals(desiredLoaded)) {
                        datasheetManager.unloadDatasheet(cleanId);
                        updated = true;
                    }
                }
                if (!updated) {
                    datasheetManager.exportDatasheet(cleanId, true);
                }
                return 1;
            }
            default -> throw new SecurityException("System table '" + canonical + "' is read-only");
        }
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) {
        String canonical = SystemSchemas.canonicalizeTableName(tableName);
        if (SystemSchemas.isReadOnlyTable(canonical)) {
            throw new SecurityException("System table '" + canonical + "' is read-only");
        }
        return switch (canonical) {
            case SystemSchemas.TABLE_ENDPOINTS -> endpointRegistry.remove(primaryKey) ? 1 : 0;
            case SystemSchemas.TABLE_HOOKS -> hookRegistry.remove(primaryKey) ? 1 : 0;
            case SystemSchemas.TABLE_EXPOSED_RESOURCES -> exposedResourceService.unexpose(primaryKey) ? 1 : 0;
            case SystemSchemas.TABLE_PEERS -> {
                if (config.siteId().equalsIgnoreCase(primaryKey)) {
                    throw new IllegalArgumentException("Cannot remove self site entry '" + primaryKey + "'");
                }
                yield siteRegistry.remove(primaryKey) ? 1 : 0;
            }
            case SystemSchemas.TABLE_DATASHEETS -> {
                datasheetManager.deleteDatasheet(primaryKey);
                yield 1;
            }
            default -> throw new SecurityException("System table '" + canonical + "' is read-only");
        };
    }

    // ==================== Table Projections ====================

    private QueryResult loadAllRows(String canonicalTable) {
        if (SystemSchemas.TABLE_ENDPOINTS.equals(canonicalTable)) {
            return endpointRegistry.toGridRows();
        }
        List<String> columns = SystemSchemas.schemaFor(canonicalTable, List.of()).columns().stream()
                .map(ColumnMetadata::name)
                .toList();
        List<Map<String, Object>> rows = switch (canonicalTable) {
            case SystemSchemas.TABLE_HOOKS -> loadHookRows();
            case SystemSchemas.TABLE_PLUGINS -> loadPluginRows();
            case SystemSchemas.TABLE_DATASOURCES -> loadDatasourceRows();
            case SystemSchemas.TABLE_DATASHEETS -> loadDatasheetRows();
            case SystemSchemas.TABLE_REST_OPERATIONS -> loadRestOperationRows();
            case SystemSchemas.TABLE_EXPOSED_RESOURCES -> loadExposedResourceRows();
            case SystemSchemas.TABLE_PEERS -> loadPeerRows();
            case SystemSchemas.TABLE_TRANSACTIONS -> loadTransactionRows();
            case SystemSchemas.TABLE_TYPES -> loadTypeRows();
            case SystemSchemas.TABLE_MCP_AUDIT -> loadMcpAuditRows();
            case SystemSchemas.TABLE_PENDING_CHANGES -> loadPendingChangeRows();
            default -> throw new IllegalArgumentException("Unknown system table: " + canonicalTable);
        };
        return new QueryResult(columns, rows);
    }

    private List<Map<String, Object>> loadHookRows() {
        return hookRegistry.listAll().stream()
                .sorted(Comparator.comparing(PluginHook::datasourceId, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(PluginHook::tableName, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(PluginHook::hookId, String.CASE_INSENSITIVE_ORDER))
                .map(SystemGridDataProvider::toHookRow)
                .toList();
    }

    private static Map<String, Object> toHookRow(PluginHook h) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("hookId", h.hookId());
        row.put("datasourceId", h.datasourceId());
        row.put("tableName", h.tableName());
        row.put("columnName", h.columnName());
        row.put("pluginName", h.pluginName());
        row.put("className", h.className());
        row.put("gitRepo", h.gitRepo());
        row.put("gitCommitHash", h.gitCommitHash());
        row.put("runtime", h.runtime());
        return row;
    }

    private List<Map<String, Object>> loadPluginRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> desc : logicExecutor.listPluginDescriptors()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("pluginName", desc.get("pluginName"));
            row.put("runtime", desc.get("runtime"));
            rows.add(row);
        }
        return rows;
    }

    private List<Map<String, Object>> loadDatasourceRows() {
        List<Map<String, Object>> rows = new ArrayList<>();

        for (DatasourceConfig.Summary s : catalog.listSummaries()) {
            List<String> tables = List.of();
            try {
                tables = introspector.listTables(s.id());
            } catch (Exception ignored) {
            }
            rows.add(datasourceRow(s.id(), "SQL", false, s.readOnly(), true, s.databaseProduct(), tables));
        }

        for (Map<String, Object> r : restCatalog.listSummaries()) {
            String shortId = String.valueOf(r.get("id"));
            List<String> tables = List.of();
            try {
                tables = restDataService.listResources(shortId);
            } catch (Exception ignored) {
            }
            rows.add(datasourceRow(
                    "rest:" + shortId,
                    "REST",
                    false,
                    Boolean.TRUE.equals(r.get("readOnly")),
                    false,
                    String.valueOf(r.get("baseUrl")),
                    tables));
        }

        for (String repo : gitManager.listRepositories()) {
            rows.add(datasourceRow(
                    "git:" + repo,
                    "GIT",
                    false,
                    false,
                    false,
                    "JGit repository '" + repo + "'",
                    GitGridSchemas.virtualTables()));
        }

        for (Map<String, Object> ds : externalDsCatalog.listSummaries()) {
            String shortId = String.valueOf(ds.get("id"));
            List<String> tables = ds.get("tables") instanceof List<?> list
                    ? list.stream().map(String::valueOf).toList()
                    : List.of();
            rows.add(datasourceRow(
                    "ds:" + shortId,
                    "DS",
                    false,
                    Boolean.TRUE.equals(ds.get("readOnly")),
                    Boolean.TRUE.equals(ds.get("allowQuery")),
                    String.valueOf(ds.get("resourceUri")),
                    tables));
        }

        if (!derivedCatalog.listConfigs().isEmpty()) {
            List<String> viewNames = derivedCatalog.listConfigs().stream()
                    .map(DerivedDatasourceConfig::id)
                    .toList();
            rows.add(datasourceRow(
                    DerivedDatasourceConfig.DATASOURCE_ID,
                    "VIEW",
                    false,
                    false,
                    true,
                    "Derived Views (" + viewNames.size() + ")",
                    viewNames));
        }

        if (programmaticCatalog != null) {
            for (ProgrammaticDatasourceConfig cfg : programmaticCatalog.listConfigs()) {
                List<String> tables = List.of();
                boolean ro = cfg.readOnly();
                boolean sq = Boolean.TRUE.equals(cfg.supportsQuery());
                if (programmaticDataService != null) {
                    try {
                        tables = programmaticDataService.listTables(cfg.id());
                        ro = programmaticDataService.isReadOnly(cfg.id());
                        sq = programmaticDataService.supportsQuery(cfg.id());
                    } catch (Exception ignored) {
                    }
                }
                rows.add(datasourceRow(
                        cfg.fullDatasourceId(),
                        "PROGRAMMATIC",
                        false,
                        ro,
                        sq,
                        cfg.pluginName() + " (" + cfg.runtime() + ")",
                        tables));
            }
        }

        if (fileCatalog != null) {
            for (FileDatasourceConfig cfg : fileCatalog.listConfigs()) {
                List<String> tables = List.of();
                boolean ro = cfg.readOnly();
                String fmtLabel = cfg.effectiveFormat().name();
                try {
                    fmtLabel = fileCatalog.resolveFormat(cfg).name();
                } catch (Exception ignored) {
                }
                if (fileDataService != null) {
                    try {
                        tables = fileDataService.listTables(cfg.id());
                        ro = fileDataService.isReadOnly(cfg.id());
                    } catch (Exception ignored) {
                    }
                }
                rows.add(datasourceRow(
                        cfg.fullDatasourceId(),
                        "FILE",
                        false,
                        ro,
                        false,
                        fmtLabel + ": " + cfg.filePath(),
                        tables));
            }
        }

        if (!config.coreOnly() && formCatalog != null) {
            List<FormDefinition> forms = formCatalog.listForms();
            rows.add(datasourceRow(
                    FormSchemas.FORMS_DATASOURCE_ID,
                    "FORM",
                    true,
                    false,
                    false,
                    "Form definitions (" + forms.size() + ")",
                    FormSchemas.catalogTables()));
            for (FormDefinition form : forms) {
                rows.add(datasourceRow(
                        form.fullDatasourceId(),
                        "FORM",
                        true,
                        false,
                        false,
                        "Form '" + form.title() + "' (" + form.rowCount() + "x" + form.columnCount() + ")",
                        FormSchemas.perFormTables()));
            }
        }

        if (!config.coreOnly() && applicationCatalog != null) {
            List<ApplicationDefinition> apps = applicationCatalog.listApplications();
            rows.add(datasourceRow(
                    ApplicationSchemas.APPLICATIONS_DATASOURCE_ID,
                    "APPLICATION",
                    true,
                    false,
                    false,
                    "Application definitions (" + apps.size() + ")",
                    ApplicationSchemas.catalogTables()));
            for (ApplicationDefinition app : apps) {
                rows.add(datasourceRow(
                        app.fullDatasourceId(),
                        "APPLICATION",
                        true,
                        false,
                        false,
                        "Application '" + app.name() + "' (home: " + app.homeFormId() + ")",
                        ApplicationSchemas.perAppTables()));
            }
        }

        if (!config.coreOnly() && reportCatalog != null) {
            List<ReportDefinition> reports = reportCatalog.listReports();
            rows.add(datasourceRow(
                    ReportSchemas.REPORTS_DATASOURCE_ID,
                    "REPORT",
                    true,
                    false,
                    false,
                    "Report definitions (" + reports.size() + ")",
                    ReportSchemas.catalogTables()));
            for (ReportDefinition rpt : reports) {
                rows.add(datasourceRow(
                        rpt.fullDatasourceId(),
                        "REPORT",
                        true,
                        false,
                        false,
                        "Report '" + rpt.title() + "' (" + rpt.datasourceId() + "/" + rpt.tableName() + ")",
                        ReportSchemas.perReportTables()));
            }
        }

        rows.add(datasourceRow(
                SystemSchemas.SYSTEM_DATASOURCE_ID,
                "SYSTEM",
                true,
                false,
                false,
                "Site system tables for " + config.siteId(),
                SystemSchemas.virtualTables()));

        return rows;
    }

    private static Map<String, Object> datasourceRow(
            String id,
            String kind,
            boolean system,
            boolean readOnly,
            boolean supportsQuery,
            String details,
            List<String> tables) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("kind", kind);
        row.put("system", system);
        row.put("readOnly", readOnly);
        row.put("supportsQuery", supportsQuery);
        row.put("details", details);
        row.put("tables", tables);
        return row;
    }

    private List<Map<String, Object>> loadDatasheetRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> s : datasheetManager.listSummaries()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", s.get("id"));
            row.put("name", s.get("name"));
            row.put("description", s.get("description"));
            row.put("dataDir", s.get("dataDir"));
            row.put("uri", s.get("uri"));
            row.put("loaded", s.get("loaded"));
            row.put("isDefault", s.get("isDefault"));
            row.put("sqlCount", s.get("sqlCount"));
            row.put("restCount", s.get("restCount"));
            row.put("dsCount", s.get("dsCount"));
            row.put("derivedCount", s.get("derivedCount"));
            row.put("programmaticCount", s.get("programmaticCount"));
            row.put("fileCount", s.get("fileCount"));
            row.put("formCount", s.get("formCount"));
            row.put("applicationCount", s.get("applicationCount"));
            row.put("reportCount", s.get("reportCount"));
            row.put("gitCount", s.get("gitCount"));
            row.put("hookCount", s.get("hookCount"));
            row.put("endpointCount", s.get("endpointCount"));
            row.put("createdAt", s.get("createdAt"));
            row.put("updatedAt", s.get("updatedAt"));
            rows.add(row);
        }
        return rows;
    }

    private List<Map<String, Object>> loadRestOperationRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> summary : restCatalog.listSummaries()) {
            String dsId = String.valueOf(summary.get("datasourceId"));
            Object opsObj = summary.get("operations");
            if (!(opsObj instanceof List<?> ops)) {
                continue;
            }
            for (Object item : ops) {
                if (item instanceof RestActionMapping action) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("operationId", dsId + ":" + action.method() + ":" + action.name());
                    row.put("datasourceId", dsId);
                    row.put("name", action.name());
                    row.put("method", action.method());
                    row.put("pathTemplate", action.pathTemplate());
                    row.put("description", action.description());
                    row.put("pathParams", action.pathParams().isEmpty() ? null : action.pathParams());
                    row.put("queryParams", action.queryParams().isEmpty() ? null : action.queryParams());
                    row.put("requestSchema", action.requestSchema());
                    row.put("sampleBody", action.sampleBody());
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    private List<Map<String, Object>> loadExposedResourceRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> summary : exposedResourceService.listSummaries(config.siteId())) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("resourceName", summary.get("resourceName"));
            row.put("datasourceId", summary.get("datasourceId"));
            row.put("sourceKind", summary.get("sourceKind"));
            row.put("resourceUri", summary.get("resourceUri"));
            row.put("description", summary.get("description"));
            row.put("includedTables", summary.get("includedTables"));
            row.put("readOnly", summary.get("readOnly"));
            row.put("allowQuery", summary.get("allowQuery"));
            row.put("enabled", summary.get("enabled"));
            row.put("createdAt", summary.get("createdAt") != null ? String.valueOf(summary.get("createdAt")) : null);
            rows.add(row);
        }
        return rows;
    }

    private List<Map<String, Object>> loadPeerRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (SiteRegistry.PeerSite peer : siteRegistry.listPeers()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("siteId", peer.siteId());
            row.put("baseUrl", peer.baseUrl());
            rows.add(row);
        }
        return rows;
    }

    private List<Map<String, Object>> loadTransactionRows() {
        return txCoordinator.listAll().stream()
                .sorted(Comparator.comparing(DistributedTransaction::getCreatedAt).reversed())
                .map(tx -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("txId", tx.getTxId());
                    row.put("coordinatorSiteId", tx.getCoordinatorSiteId());
                    row.put("state", tx.getState().name());
                    row.put("participants", List.copyOf(tx.getParticipants()));
                    row.put("createdAt", tx.getCreatedAt().toString());
                    row.put("role", tx.getRole() == null ? "COORDINATOR" : tx.getRole().name());
                    row.put("recoveredFromWal", tx.isRecoveredFromWal());
                    row.put("recoveryAttempts", tx.getRecoveryAttempts());
                    row.put("failureReason", tx.getFailureReason());
                    return row;
                })
                .toList();
    }

    private List<Map<String, Object>> loadTypeRows() {
        if (typeService == null) {
            return List.of();
        }
        return typeService.listAllTypes().stream()
                .map(def -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("name", def.name());
                    row.put("baseType", def.baseType() == null ? "STRING" : def.baseType().name());
                    row.put("builtIn", def.builtIn());
                    row.put("programmatic", def.programmatic());
                    row.put("shareable", def.shareable());
                    row.put("pluginName", def.pluginName());
                    row.put("runtime", def.runtime());
                    row.put("sourceSiteId", def.sourceSiteId());
                    row.put("sourceUri", def.sourceUri());
                    row.put("description", def.description());
                    return row;
                })
                .toList();
    }

    private List<Map<String, Object>> loadMcpAuditRows() {
        if (iamService == null || iamService.getRepository() == null) {
            return List.of();
        }
        List<McpAuditRecord> records;
        if (!iamService.isAuthEnabled() || iamService.isAdmin(iamService.currentPrincipalOrDefault())) {
            records = iamService.getRepository().listMcpAuditRecords(10_000);
        } else {
            String activeDs = (datasheetId != null && !datasheetId.isBlank())
                    ? datasheetId
                    : DatasheetContext.currentId();
            if (activeDs == null || activeDs.isBlank()) {
                return List.of();
            }
            records = iamService.getRepository().listMcpAuditRecordsForDatasheet(activeDs, 10_000);
        }
        return records.stream()
                .map(McpAuditRecord::toRowMap)
                .toList();
    }

    private List<Map<String, Object>> loadPendingChangeRows() {
        if (pendingChangeService == null) {
            return List.of();
        }
        return pendingChangeService.list(null).stream()
                .map(PendingChange::toGridRow)
                .toList();
    }

    // ==================== Mutation Converters ====================

    private static EndpointDefinition toEndpointDefinition(Map<String, Object> values) {
        String pathTemplate = optString(values, "pathTemplate");
        if (pathTemplate == null || pathTemplate.isBlank()) {
            throw new IllegalArgumentException("Missing required 'pathTemplate'");
        }
        String method = optString(values, "method");
        String rawKind = optString(values, "handlerKind");
        EndpointDefinition.HandlerKind handlerKind = rawKind == null
                ? null
                : EndpointDefinition.HandlerKind.valueOf(rawKind.trim().toUpperCase(Locale.ROOT));

        return new EndpointDefinition(
                optString(values, "endpointId"),
                method == null ? "GET" : method,
                pathTemplate,
                handlerKind,
                optString(values, "pluginName"),
                optString(values, "datasourceId"),
                optString(values, "tableName"),
                optString(values, "sqlTemplate"),
                parseJsonMap(values.get("defaultParams")),
                optString(values, "gitRepo"),
                optString(values, "gitCommitHash"),
                optString(values, "runtime"),
                optString(values, "description"),
                parseJsonMap(values.get("requestSchema")),
                parseJsonMap(values.get("responseSchema")),
                optBoolean(values, "enabled"),
                optBoolean(values, "managedByGit"));
    }

    private static Map<String, Object> normalizeEndpointUpdates(Map<String, Object> updates) {
        Map<String, Object> out = new LinkedHashMap<>(updates);
        if (out.containsKey("defaultParams")) {
            out.put("defaultParams", parseJsonMap(out.get("defaultParams")));
        }
        if (out.containsKey("requestSchema")) {
            out.put("requestSchema", parseJsonMap(out.get("requestSchema")));
        }
        if (out.containsKey("responseSchema")) {
            out.put("responseSchema", parseJsonMap(out.get("responseSchema")));
        }
        return out;
    }

    private static PluginHook toPluginHook(Map<String, Object> values) {
        return new PluginHook(
                optString(values, "hookId"),
                requireString(values, "datasourceId"),
                requireString(values, "tableName"),
                optString(values, "columnName"),
                requireString(values, "pluginName"),
                optString(values, "className"),
                optString(values, "gitRepo"),
                optString(values, "gitCommitHash"),
                optString(values, "runtime"));
    }

    private static PluginHook mergePluginHook(PluginHook existing, Map<String, Object> updates) {
        return new PluginHook(
                existing.hookId(),
                updates.containsKey("datasourceId") ? requireString(updates, "datasourceId") : existing.datasourceId(),
                updates.containsKey("tableName") ? requireString(updates, "tableName") : existing.tableName(),
                updates.containsKey("columnName") ? optString(updates, "columnName") : existing.columnName(),
                updates.containsKey("pluginName") ? requireString(updates, "pluginName") : existing.pluginName(),
                updates.containsKey("className") ? optString(updates, "className") : existing.className(),
                updates.containsKey("gitRepo") ? optString(updates, "gitRepo") : existing.gitRepo(),
                updates.containsKey("gitCommitHash") ? optString(updates, "gitCommitHash") : existing.gitCommitHash(),
                updates.containsKey("runtime") ? optString(updates, "runtime") : existing.runtime());
    }

    private static String requireString(Map<String, Object> map, String key) {
        String val = optString(map, key);
        if (val == null || val.isBlank()) {
            throw new IllegalArgumentException("Missing required field '" + key + "'");
        }
        return val;
    }

    private static String optString(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        String text = String.valueOf(map.get(key)).trim();
        return text.isEmpty() ? null : text;
    }

    private static Boolean optBoolean(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object raw = map.get(key);
        if (raw instanceof Boolean b) {
            return b;
        }
        String s = String.valueOf(raw).trim();
        if (s.isEmpty()) {
            return null;
        }
        return Boolean.parseBoolean(s);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseJsonMap(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
            return null;
        }
        try {
            return JsonSupport.MAPPER.readValue(text, new TypeReference<>() {});
        } catch (Exception e) {
            throw new IllegalArgumentException("Expected JSON object: " + e.getMessage(), e);
        }
    }

    private static List<String> parseStringList(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (raw instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item).trim());
                }
            }
            return out;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
            return List.of();
        }
        if (text.startsWith("[")) {
            try {
                return JsonSupport.MAPPER.readValue(text, new TypeReference<>() {});
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid JSON array for list field: " + e.getMessage(), e);
            }
        }
        List<String> out = new ArrayList<>();
        for (String part : text.split(",")) {
            if (!part.isBlank()) {
                out.add(part.trim());
            }
        }
        return out;
    }
}
