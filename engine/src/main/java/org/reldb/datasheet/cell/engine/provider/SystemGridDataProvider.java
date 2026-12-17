package org.reldb.datasheet.cell.engine.provider;

import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.app.ApplicationCatalog;
import org.reldb.datasheet.cell.engine.app.ApplicationDefinition;
import org.reldb.datasheet.cell.engine.app.ApplicationSchemas;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.PageCursor;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManager;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.file.FileDataService;
import org.reldb.datasheet.cell.engine.file.FileDatasourceCatalog;
import org.reldb.datasheet.cell.engine.file.FileDatasourceConfig;
import org.reldb.datasheet.cell.engine.form.FormCatalog;
import org.reldb.datasheet.cell.engine.form.FormDefinition;
import org.reldb.datasheet.cell.engine.form.FormSchemas;
import org.reldb.datasheet.cell.engine.git.GitGridSchemas;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.cell.engine.report.ReportCatalog;
import org.reldb.datasheet.cell.engine.report.ReportDefinition;
import org.reldb.datasheet.cell.engine.report.ReportSchemas;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceRequest;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceService;
import org.reldb.datasheet.cell.engine.resource.ExternalDsCatalog;
import org.reldb.datasheet.cell.engine.rest.RestActionMapping;
import org.reldb.datasheet.cell.engine.rest.RestDataService;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceCatalog;
import org.reldb.datasheet.cell.engine.system.SystemSchemas;
import org.reldb.datasheet.cell.engine.tx.DistributedTransaction;
import org.reldb.datasheet.cell.engine.tx.TransactionCoordinator;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.PluginMetadata;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} exposing a Cell's internal structures (hosted endpoints,
 * plugin hooks, available plugins, datasources, datasheets, REST operations, exposed {@code ds://}
 * resources, peers, and 2PC transactions) under the {@code cell:system} virtual datasource.
 */
@RequiredArgsConstructor
public class SystemGridDataProvider implements GridDataProvider {

    private final CellConfig config;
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
    private final CellRegistry cellRegistry;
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

    @Override
    public boolean supportsDatasource(String datasourceId) {
        return datasourceId != null
                && SystemSchemas.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(datasourceId.trim());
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
        List<Map<String, Object>> rows = base.getRows();

        String trimmedFilter = (filter == null || filter.isBlank()) ? null : filter.trim();
        if (trimmedFilter != null) {
            String needle = trimmedFilter.toLowerCase();
            String colFilter = (filterColumn == null || filterColumn.isBlank()) ? null : filterColumn.trim();
            rows = rows.stream()
                    .filter(row -> matchesFilter(row, needle, colFilter))
                    .toList();
        }

        String effectiveSortBy = (sortBy == null || sortBy.isBlank()) ? null : sortBy.trim();
        String effectiveSortDir = (sortDir == null || sortDir.isBlank()) ? "ASC" : sortDir.trim();
        if (effectiveSortBy != null) {
            String[] colTokens = effectiveSortBy.split(",");
            String[] dirTokens = effectiveSortDir.split(",");
            List<String> sortCols = new ArrayList<>();
            List<Boolean> sortDescs = new ArrayList<>();
            for (int i = 0; i < colTokens.length; i++) {
                String col = colTokens[i].trim();
                if (col.isEmpty()) continue;
                String rawDir = i < dirTokens.length
                        ? dirTokens[i].trim()
                        : (dirTokens.length == 1 ? dirTokens[0].trim() : "ASC");
                sortCols.add(col);
                sortDescs.add("DESC".equalsIgnoreCase(rawDir));
            }
            if (!sortCols.isEmpty()) {
                rows = new ArrayList<>(rows);
                rows.sort((a, b) -> {
                    for (int i = 0; i < sortCols.size(); i++) {
                        String col = sortCols.get(i);
                        int cmp = compareCellValues(a.get(col), b.get(col), sortDescs.get(i));
                        if (cmp != 0) return cmp;
                    }
                    return 0;
                });
            }
        }

        int boundedLimit = Math.clamp(limit, 1, 1000);
        PageCursor cursor = PageCursor.decode(rawCursor);
        int effectiveOffset = (cursor != null && PageCursor.MODE_OFFSET.equals(cursor.mode()) && cursor.offset() != null)
                ? cursor.offset()
                : Math.max(0, offset);

        long totalCount = rows.size();
        List<Map<String, Object>> pageRows;
        boolean hasMore;
        if (effectiveOffset < rows.size()) {
            int end = Math.min(rows.size(), effectiveOffset + boundedLimit);
            pageRows = rows.subList(effectiveOffset, end);
            hasMore = end < rows.size();
        } else {
            pageRows = List.of();
            hasMore = false;
        }
        boolean hasPrev = effectiveOffset > 0;
        String nextCursor = hasMore ? PageCursor.offset(effectiveOffset + boundedLimit).encode() : null;
        String prevCursor = hasPrev ? PageCursor.offset(Math.max(0, effectiveOffset - boundedLimit)).encode() : null;

        QueryResult.PageInfo pageInfo = new QueryResult.PageInfo(
                boundedLimit,
                hasMore,
                hasPrev,
                nextCursor,
                prevCursor,
                includeTotal ? totalCount : null,
                false,
                effectiveSortBy,
                effectiveSortDir,
                trimmedFilter);
        return new QueryResult(base.getColumns(), pageRows, pageInfo);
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
                var saved = exposedResourceService.expose(config.cellId(), req);
                yield findByPrimaryKey(SystemSchemas.SYSTEM_DATASOURCE_ID, canonical, saved.resourceName())
                        .orElse(Map.of("resourceName", saved.resourceName()));
            }
            case SystemSchemas.TABLE_PEERS -> {
                String cellId = requireString(values, "cellId");
                String baseUrl = requireString(values, "baseUrl");
                cellRegistry.register(cellId, baseUrl);
                yield findByPrimaryKey(SystemSchemas.SYSTEM_DATASOURCE_ID, canonical, cellId)
                        .orElse(Map.of("cellId", cellId, "baseUrl", baseUrl));
            }
            case SystemSchemas.TABLE_DATASHEETS -> {
                String id = requireString(values, "id");
                String name = optString(values, "name");
                String description = optString(values, "description");
                String customDataDir = optString(values, "dataDir");
                boolean activate = Boolean.TRUE.equals(optBoolean(values, "active"));
                datasheetManager.createDatasheet(
                        id,
                        name,
                        description,
                        false,
                        activate,
                        customDataDir == null ? null : java.nio.file.Path.of(customDataDir));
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
                if (cellRegistry.resolveBaseUrl(primaryKey).isEmpty()) {
                    throw new IllegalArgumentException("Peer not found: " + primaryKey);
                }
                String baseUrl = requireString(updates, "baseUrl");
                cellRegistry.register(primaryKey, baseUrl);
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
                if (updates.containsKey("active")) {
                    Boolean desiredActive = optBoolean(updates, "active");
                    if (Boolean.TRUE.equals(desiredActive)) {
                        datasheetManager.switchDatasheet(cleanId);
                        updated = true;
                    } else if (Boolean.FALSE.equals(desiredActive) && cleanId.equals(datasheetManager.getActiveId())) {
                        throw new IllegalArgumentException(
                                "Cannot deactivate the active datasheet directly; set another datasheet's active=true to switch");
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
                if (config.cellId().equalsIgnoreCase(primaryKey)) {
                    throw new IllegalArgumentException("Cannot remove self cell entry '" + primaryKey + "'");
                }
                yield cellRegistry.remove(primaryKey) ? 1 : 0;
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

        if (formCatalog != null) {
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

        if (applicationCatalog != null) {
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

        if (reportCatalog != null) {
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
                "Cell system tables for " + config.cellId(),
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
            row.put("active", s.get("active"));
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
                if (item instanceof RestActionMapping(
                        String name,
                        String method,
                        String pathTemplate,
                        String description,
                        var queryParams,
                        Object sampleBody)) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("operationId", dsId + ":" + method + ":" + name);
                    row.put("datasourceId", dsId);
                    row.put("name", name);
                    row.put("method", method);
                    row.put("pathTemplate", pathTemplate);
                    row.put("description", description);
                    row.put("queryParams", queryParams.isEmpty() ? null : queryParams);
                    row.put("sampleBody", sampleBody);
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    private List<Map<String, Object>> loadExposedResourceRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> summary : exposedResourceService.listSummaries(config.cellId())) {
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
        for (CellRegistry.PeerCell peer : cellRegistry.listPeers()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("cellId", peer.cellId());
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
                    row.put("coordinatorCellId", tx.getCoordinatorCellId());
                    row.put("state", tx.getState().name());
                    row.put("participants", List.copyOf(tx.getParticipants()));
                    row.put("createdAt", tx.getCreatedAt().toString());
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
                    row.put("sourceCellId", def.sourceCellId());
                    row.put("sourceUri", def.sourceUri());
                    row.put("description", def.description());
                    return row;
                })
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
                : EndpointDefinition.HandlerKind.valueOf(rawKind.trim().toUpperCase());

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

    // ==================== Filter & Sort Helpers ====================

    private static boolean matchesFilter(Map<String, Object> row, String needle, String filterColumn) {
        if (filterColumn != null) {
            Object val = null;
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(filterColumn)) {
                    val = entry.getValue();
                    break;
                }
            }
            return val != null && String.valueOf(val).toLowerCase().contains(needle);
        }
        for (Object val : row.values()) {
            if (val != null && String.valueOf(val).toLowerCase().contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static int compareCellValues(Object a, Object b, boolean desc) {
        if (a == null && b == null) {
            return 0;
        }
        if (a == null) {
            return 1;
        }
        if (b == null) {
            return -1;
        }
        int cmp;
        if (a instanceof Number && b instanceof Number) {
            cmp = new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString()));
        } else if (a instanceof Boolean ab && b instanceof Boolean bb) {
            cmp = Boolean.compare(ab, bb);
        } else {
            cmp = String.valueOf(a).compareToIgnoreCase(String.valueOf(b));
        }
        return desc ? -cmp : cmp;
    }
}
