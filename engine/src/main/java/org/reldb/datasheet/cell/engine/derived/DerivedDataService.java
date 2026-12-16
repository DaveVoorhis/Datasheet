package org.reldb.datasheet.cell.engine.derived;

import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.catalog.PageCursor;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.PluginMetadata;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Evaluates, materializes, queries, and edits derived Views ({@code views/<id>}).
 */
@Slf4j
public class DerivedDataService implements AutoCloseable {

    private static final int MAX_INPUT_ROWS = 50_000;
    private static final int INPUT_PAGE_SIZE = 1000;
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$-]*");

    private final DerivedDatasourceCatalog catalog;
    private final DataProviderRegistry providerRegistry;
    private final HookRegistry hookRegistry;
    private final DatasourceCatalog materializedCatalog;
    private final SchemaIntrospector materializedIntrospector;
    private final JdbcDataService materializedJdbc;
    @Setter
    private volatile Path storageDir;

    public DerivedDataService(
            DerivedDatasourceCatalog catalog,
            DataProviderRegistry providerRegistry,
            HookRegistry hookRegistry,
            Path initialStorageDir) {
        this.catalog = catalog;
        this.providerRegistry = providerRegistry;
        this.hookRegistry = hookRegistry;
        this.materializedCatalog = new DatasourceCatalog();
        this.materializedIntrospector = new SchemaIntrospector(materializedCatalog, hookRegistry);
        this.materializedJdbc = new JdbcDataService(materializedCatalog, materializedIntrospector);
        this.storageDir = initialStorageDir;
    }

    public void clearMaterializedPools() {
        materializedCatalog.clear();
    }

    @Override
    public void close() {
        materializedCatalog.close();
    }

    public DerivedDatasourceConfig createOrUpdate(DerivedDatasourceConfig config, boolean refreshIfMaterialized) throws Exception {
        return createOrUpdate(config, refreshIfMaterialized, Map.of());
    }

    public DerivedDatasourceConfig createOrUpdate(
            DerivedDatasourceConfig config,
            boolean refreshIfMaterialized,
            Map<String, ?> paramValues) throws Exception {
        config = DerivedDefinitionTranslator.synchronizeConfig(config, this::resolveColumns);
        validateConfig(config);
        checkForCycles(config);

        catalog.register(config);
        if (config.materialized()) {
            boolean hasParams = ViewParameterSupport.hasAllRequiredValues(config, paramValues);
            if (refreshIfMaterialized || !isMaterializedPresent(config)) {
                if (hasParams) {
                    materialize(config, paramValues);
                } else if (!isMaterializedPresent(config)) {
                    materializedCatalog.unregister(config.id());
                    catalog.updateRefreshStatus(config.id(), 0L, null);
                } else {
                    ensureMaterializedRegistered(config);
                }
            } else {
                ensureMaterializedRegistered(config);
            }
        } else {
            materializedCatalog.unregister(config.id());
        }
        return config;
    }

    public Map<String, Object> preview(DerivedDatasourceConfig config) throws Exception {
        return preview(config, Map.of());
    }

    public Map<String, Object> preview(DerivedDatasourceConfig config, Map<String, ?> paramValues) throws Exception {
        config = DerivedDefinitionTranslator.synchronizeConfig(config, this::resolveColumns);
        validateConfig(config);
        QueryResult raw = evaluateRaw(config, paramValues, false);
        TableMetadata schema = buildVirtualSchema(config, raw);
        List<Map<String, Object>> sampleRows = raw.getRows().size() > 100
                ? raw.getRows().subList(0, 100)
                : raw.getRows();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schema", schema);
        out.put("columns", raw.getColumns());
        out.put("rows", sampleRows);
        out.put("rowCount", raw.getRows().size());
        out.put("truncated", raw.getRows().size() > 100);
        out.put("compiledSql", config.sql());
        out.put("compiledKind", config.kind().name());
        out.put("compiledInputs", config.inputs());
        out.put("parameters", config.effectiveParameters());
        return out;
    }

    public DerivedDefinitionTranslator.TranslationResult translateDefinition(
            DerivedDefinitionMode sourceMode,
            DerivedDefinitionMode targetMode,
            DerivedDatasourceConfig.DerivationKind kind,
            String sourceDatasourceId,
            List<DerivedDatasourceConfig.DerivedInput> inputs,
            String sql,
            DerivedGraphSpec graph,
            DerivedQbeSpec qbe) {
        return DerivedDefinitionTranslator.translate(
                sourceMode, targetMode, kind, sourceDatasourceId, inputs, sql, graph, qbe, this::resolveColumns);
    }

    public List<String> resolveColumns(String datasourceId, String tableName) {
        if (datasourceId == null || datasourceId.isBlank() || tableName == null || tableName.isBlank()) {
            return List.of();
        }
        try {
            GridDataProvider provider = providerRegistry.resolve(datasourceId);
            String canonical = provider.canonicalizeDatasourceId(datasourceId);
            TableMetadata meta = provider.inspectTable(canonical, tableName);
            return meta.columns().stream().map(ColumnMetadata::name).toList();
        } catch (Exception e) {
            log.debug("Could not resolve columns for {}/{}: {}", datasourceId, tableName, e.getMessage());
            return List.of();
        }
    }

    public DerivedDatasourceCatalog.Entry refresh(String id) throws Exception {
        return refresh(id, Map.of());
    }

    public DerivedDatasourceCatalog.Entry refresh(String id, Map<String, ?> paramValues) throws Exception {
        String key = DerivedDatasourceConfig.normalizeId(id);
        DerivedDatasourceConfig config = catalog.get(key);
        checkForCycles(config);
        if (config.materialized()) {
            materialize(config, paramValues);
        } else {
            QueryResult raw = evaluateRaw(config, paramValues, false);
            catalog.updateRefreshStatus(key, raw.rowCount(), null);
        }
        return catalog.findEntry(key).orElseThrow();
    }

    public synchronized DerivedDatasourceConfig rename(String oldId, String newId) throws Exception {
        String cleanOld = DerivedDatasourceConfig.normalizeId(oldId);
        String cleanNew = DerivedDatasourceConfig.normalizeId(newId);
        if (cleanNew.isBlank() || !SAFE_IDENTIFIER.matcher(cleanNew.replace('-', '_')).matches()) {
            throw new IllegalArgumentException("Invalid view name: " + newId);
        }
        DerivedDatasourceConfig existing = catalog.get(cleanOld);
        String actualOld = existing.id();
        if (actualOld.equals(cleanNew)) {
            return existing;
        }
        if (!actualOld.equalsIgnoreCase(cleanNew) && catalog.contains(cleanNew)) {
            throw new IllegalArgumentException("View already exists: " + cleanNew);
        }

        DerivedDatasourceConfig renamed = new DerivedDatasourceConfig(
                cleanNew,
                existing.kind(),
                existing.sourceDatasourceId(),
                existing.inputs(),
                existing.sql(),
                existing.primaryKeyColumn(),
                existing.materialized(),
                existing.editable(),
                existing.readOnly(),
                existing.description(),
                existing.definitionMode(),
                existing.graph(),
                existing.qbe(),
                existing.parameters());

        if (existing.materialized()) {
            materializedCatalog.checkpointSqliteIfOpen(actualOld);
            materializedCatalog.unregister(actualOld);
            Path oldDb = materializedDbPath(actualOld);
            Path newDb = materializedDbPath(cleanNew);
            if (Files.exists(oldDb)) {
                if (newDb.getParent() != null) {
                    Files.createDirectories(newDb.getParent());
                }
                if (!oldDb.toAbsolutePath().normalize().equals(newDb.toAbsolutePath().normalize())) {
                    Files.move(oldDb, newDb, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + newDb.toAbsolutePath())) {
                    try (Statement st = conn.createStatement()) {
                        if (actualOld.equalsIgnoreCase(cleanNew)) {
                            String tmpName = "__ds_rename_" + System.nanoTime();
                            st.executeUpdate("ALTER TABLE " + quoteId(actualOld) + " RENAME TO " + quoteId(tmpName));
                            st.executeUpdate("ALTER TABLE " + quoteId(tmpName) + " RENAME TO " + quoteId(cleanNew));
                        } else {
                            st.executeUpdate("ALTER TABLE " + quoteId(actualOld) + " RENAME TO " + quoteId(cleanNew));
                        }
                    }
                }
            }
            catalog.renameEntry(actualOld, renamed);
            if (Files.exists(newDb)) {
                ensureMaterializedRegistered(renamed);
            } else if (ViewParameterSupport.hasAllRequiredValues(renamed, Map.of())) {
                materialize(renamed, Map.of());
            }
        } else {
            catalog.renameEntry(actualOld, renamed);
        }
        return renamed;
    }

    public boolean delete(String id) {
        String key = DerivedDatasourceConfig.normalizeId(id);
        materializedCatalog.unregister(key);
        Path dbFile = materializedDbPath(key);
        try {
            Files.deleteIfExists(dbFile);
        } catch (Exception e) {
            log.warn("Could not delete materialized DB file {}: {}", dbFile, e.getMessage());
        }
        return catalog.unregister(key);
    }

    public List<String> listTables() {
        return catalog.listConfigs().stream()
                .map(DerivedDatasourceConfig::id)
                .toList();
    }

    public TableMetadata inspectTable(String tableName) throws Exception {
        return inspectTable(tableName, Map.of());
    }

    public TableMetadata inspectTable(String tableName, Map<String, ?> paramValues) throws Exception {
        DerivedDatasourceConfig cfg = catalog.get(tableName);
        if (cfg.materialized() && isMaterializedPresent(cfg)) {
            ensureMaterializedRegistered(cfg);
            TableMetadata rawMeta = materializedIntrospector.inspectTable(cfg.id(), cfg.id());
            List<PluginMetadata> plugins = hookRegistry.findForTable(DerivedDatasourceConfig.DATASOURCE_ID, cfg.id()).stream()
                    .map(h -> new PluginMetadata(
                            h.pluginName(), h.className(), h.gitRepo(), h.gitCommitHash(), h.runtime(), h.columnName()))
                    .toList();
            return new TableMetadata(
                    DerivedDatasourceConfig.DATASOURCE_ID,
                    cfg.id(),
                    cfg.effectiveReadOnly() ? "DERIVED_MATERIALIZED_RO" : "DERIVED_MATERIALIZED",
                    rawMeta.primaryKeyColumns(),
                    rawMeta.columns(),
                    plugins,
                    !cfg.effectiveReadOnly());
        }
        QueryResult raw = evaluateRaw(cfg, paramValues, true);
        return buildVirtualSchema(cfg, raw);
    }

    public QueryResult listRows(
            String tableName,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) throws Exception {
        return listRows(tableName, Map.of(), limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    public QueryResult listRows(
            String tableName,
            Map<String, ?> paramValues,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) throws Exception {
        DerivedDatasourceConfig cfg = catalog.get(tableName);

        if (cfg.materialized()) {
            if (!isMaterializedPresent(cfg)) {
                materialize(cfg, paramValues);
            } else {
                ensureMaterializedRegistered(cfg);
            }
            return materializedJdbc.listRows(
                    cfg.id(), cfg.id(), limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
        }

        QueryResult raw = evaluateRaw(cfg, paramValues, false);
        catalog.updateRefreshStatus(cfg.id(), raw.rowCount(), null);
        return filterSortAndPaginate(raw, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    public Map<String, Object> invoke(
            String tableName,
            Map<String, ?> paramValues,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) throws Exception {
        DerivedDatasourceConfig cfg = catalog.get(tableName);
        ViewParameterSupport.CompiledSql compiled = ViewParameterSupport.compileSql(
                cfg.id(), cfg.sql(), cfg.parameters(), paramValues, false);

        QueryResult rowsResult;
        TableMetadata schema;
        if (cfg.materialized()) {
            if ((paramValues != null && !paramValues.isEmpty()) || !isMaterializedPresent(cfg)) {
                materialize(cfg, paramValues);
            } else {
                ensureMaterializedRegistered(cfg);
            }
            schema = inspectTable(cfg.id(), paramValues);
            rowsResult = materializedJdbc.listRows(
                    cfg.id(), cfg.id(), limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
        } else {
            QueryResult raw = evaluateRaw(cfg, paramValues, false);
            catalog.updateRefreshStatus(cfg.id(), raw.rowCount(), null);
            schema = buildVirtualSchema(cfg, raw);
            rowsResult = filterSortAndPaginate(raw, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("view", DerivedDatasourceCatalog.summaryMap(catalog.findEntry(cfg.id()).orElseThrow()));
        out.put("schema", schema);
        out.put("columns", rowsResult.getColumns());
        out.put("rows", rowsResult.getRows());
        out.put("rowCount", rowsResult.rowCount());
        if (rowsResult.getPageInfo() != null) {
            out.put("pageInfo", rowsResult.getPageInfo());
        }
        out.put("parameters", cfg.effectiveParameters());
        out.put("resolvedParameters", compiled.resolvedValues());
        return out;
    }

    public QueryResult executeQuery(String sql, Object... params) throws Exception {
        assertReadOnlySql(sql);
        List<DerivedDatasourceConfig> allViews = catalog.listConfigs();
        Set<String> referencedIds = findReferencedViewIds(sql, allViews.stream().map(DerivedDatasourceConfig::id).toList());
        List<DerivedDatasourceConfig> targets = referencedIds.isEmpty()
                ? allViews
                : allViews.stream().filter(c -> referencedIds.contains(c.id().toLowerCase())).toList();

        if (targets.size() == 1 && targets.getFirst().materialized()) {
            DerivedDatasourceConfig single = targets.getFirst();
            ensureMaterializedRegistered(single);
            return materializedJdbc.executeQuery(single.id(), sql, params);
        }

        try (Connection mem = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            for (DerivedDatasourceConfig viewCfg : targets) {
                QueryResult rows = viewCfg.materialized()
                        ? loadMaterializedSnapshot(viewCfg)
                        : evaluateRaw(viewCfg);
                loadQueryResultIntoSqlite(mem, viewCfg.id(), rows);
            }
            try (PreparedStatement ps = mem.prepareStatement(sql)) {
                if (params != null) {
                    for (int i = 0; i < params.length; i++) {
                        ps.setObject(i + 1, params[i]);
                    }
                }
                try (ResultSet rs = ps.executeQuery()) {
                    return toQueryResult(rs);
                }
            }
        }
    }

    private QueryResult loadMaterializedSnapshot(DerivedDatasourceConfig viewCfg) throws Exception {
        ensureMaterializedRegistered(viewCfg);
        return materializedJdbc.listRows(
                viewCfg.id(), viewCfg.id(), MAX_INPUT_ROWS, 0, null, null, null, null, null, false);
    }

    public Optional<Map<String, Object>> findByPrimaryKey(String tableName, String pk) throws Exception {
        DerivedDatasourceConfig cfg = catalog.get(tableName);
        if (cfg.materialized()) {
            ensureMaterializedRegistered(cfg);
            return materializedJdbc.findByPrimaryKey(cfg.id(), cfg.id(), pk);
        }
        QueryResult raw = evaluateRaw(cfg);
        String pkCol = resolveVirtualPkColumn(cfg, raw);
        if (pkCol == null) {
            return Optional.empty();
        }
        for (Map<String, Object> row : raw.getRows()) {
            Object val = row.get(pkCol);
            if (val != null && String.valueOf(val).equals(pk)) {
                return Optional.of(row);
            }
        }
        return Optional.empty();
    }

    public Map<String, Object> insertRow(String tableName, Map<String, Object> values) throws Exception {
        DerivedDatasourceConfig cfg = catalog.get(tableName);
        requireWritable(cfg);
        ensureMaterializedRegistered(cfg);
        return materializedJdbc.insertRow(cfg.id(), cfg.id(), values);
    }

    public int updateRow(String tableName, String pk, Map<String, Object> updates) throws Exception {
        DerivedDatasourceConfig cfg = catalog.get(tableName);
        requireWritable(cfg);
        ensureMaterializedRegistered(cfg);
        return materializedJdbc.updateRow(cfg.id(), cfg.id(), pk, updates);
    }

    public int deleteRow(String tableName, String pk) throws Exception {
        DerivedDatasourceConfig cfg = catalog.get(tableName);
        requireWritable(cfg);
        ensureMaterializedRegistered(cfg);
        return materializedJdbc.deleteRow(cfg.id(), cfg.id(), pk);
    }

    public QueryResult evaluateRaw(DerivedDatasourceConfig cfg) throws Exception {
        return evaluateRaw(cfg, Map.of(), false);
    }

    public QueryResult evaluateRaw(
            DerivedDatasourceConfig cfg,
            Map<String, ?> paramValues,
            boolean allowNullForMissing) throws Exception {
        assertReadOnlySql(cfg.sql());
        ViewParameterSupport.CompiledSql compiled = ViewParameterSupport.compileSql(
                cfg.id(), cfg.sql(), cfg.parameters(), paramValues, allowNullForMissing);
        if (cfg.kind() == DerivedDatasourceConfig.DerivationKind.SQL_QUERY) {
            GridDataProvider provider = providerRegistry.resolve(cfg.sourceDatasourceId());
            if (!provider.supportsQuery(cfg.sourceDatasourceId())) {
                throw new IllegalArgumentException(
                        "Source datasource '" + cfg.sourceDatasourceId() + "' does not support direct SQL queries; "
                                + "use CROSS_SOURCE_SQL with explicit inputs instead.");
            }
            return provider.executeQuery(cfg.sourceDatasourceId(), compiled.sql(), compiled.positionalParams());
        }

        // CROSS_SOURCE_SQL: load each input table from any GridDataProvider into in-memory SQLite
        try (Connection mem = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            for (DerivedDatasourceConfig.DerivedInput input : cfg.inputs()) {
                GridDataProvider provider = providerRegistry.resolve(input.datasourceId());
                String canonicalDs = provider.canonicalizeDatasourceId(input.datasourceId());
                TableMetadata meta = provider.inspectTable(canonicalDs, input.tableName());
                List<Map<String, Object>> allRows;
                try {
                    allRows = fetchAllRows(provider, canonicalDs, input, paramValues);
                } catch (MissingViewParametersException e) {
                    if (!allowNullForMissing) {
                        throw e;
                    }
                    allRows = List.of();
                }
                loadTableIntoSqlite(mem, input.alias(), meta, allRows);
            }
            try (PreparedStatement ps = mem.prepareStatement(compiled.sql())) {
                Object[] bound = compiled.positionalParams();
                for (int i = 0; i < bound.length; i++) {
                    ps.setObject(i + 1, toSqliteParam(bound[i]));
                }
                try (ResultSet rs = ps.executeQuery()) {
                    return toQueryResult(rs);
                }
            }
        }
    }

    private void materialize(DerivedDatasourceConfig cfg, Map<String, ?> paramValues) throws Exception {
        QueryResult raw = evaluateRaw(cfg, paramValues, false);
        Path dbFile = materializedDbPath(cfg.id());
        if (dbFile.getParent() != null) {
            Files.createDirectories(dbFile.getParent());
        }

        // Close any existing pool before replacing table cleanly
        materializedCatalog.unregister(cfg.id());

        List<String> cols = raw.getColumns();
        if (cols.isEmpty()) {
            throw new IllegalArgumentException("Derived query produced no columns; cannot materialize");
        }

        String explicitPk = cfg.primaryKeyColumn();
        String chosenPk = null;
        boolean synthesizePk = false;

        if (explicitPk != null) {
            for (String c : cols) {
                if (c.equalsIgnoreCase(explicitPk)) {
                    chosenPk = c;
                    break;
                }
            }
            if (chosenPk == null) {
                throw new IllegalArgumentException(
                        "Specified primaryKeyColumn '" + explicitPk + "' does not exist in query result columns " + cols);
            }
        } else if (hasUniqueNonNullIdColumn(cols, raw.getRows())) {
            chosenPk = findCaseInsensitiveColumn(cols, "id");
        } else if (cfg.editable()) {
            synthesizePk = true;
            chosenPk = findCaseInsensitiveColumn(cols, "_id") == null ? "_id" : "_ds_row_id";
        }

        List<String> colDefs = new ArrayList<>();
        List<String> insertCols = new ArrayList<>();
        if (synthesizePk) {
            colDefs.add(quoteId(chosenPk) + " INTEGER PRIMARY KEY AUTOINCREMENT");
        }
        for (String col : cols) {
            DatasheetType inferred = inferColumnType(col, raw.getRows());
            String sqlType = toSqliteColumnType(inferred);
            StringBuilder def = new StringBuilder(quoteId(col)).append(' ').append(sqlType);
            if (!synthesizePk && col.equals(chosenPk)) {
                def.append(" PRIMARY KEY");
            }
            colDefs.add(def.toString());
            insertCols.add(col);
        }

        String tableId = quoteId(cfg.id());
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath())) {
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("DROP TABLE IF EXISTS " + tableId);
                st.executeUpdate("CREATE TABLE " + tableId + " (" + String.join(", ", colDefs) + ")");
            }
            if (!raw.getRows().isEmpty()) {
                String placeholders = String.join(", ", insertCols.stream().map(c -> "?").toList());
                String quotedCols = String.join(", ", insertCols.stream().map(DerivedDataService::quoteId).toList());
                String insSql = "INSERT INTO " + tableId + " (" + quotedCols + ") VALUES (" + placeholders + ")";
                try (PreparedStatement ps = conn.prepareStatement(insSql)) {
                    for (Map<String, Object> row : raw.getRows()) {
                        for (int i = 0; i < insertCols.size(); i++) {
                            ps.setObject(i + 1, toSqliteParam(row.get(insertCols.get(i))));
                        }
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            conn.commit();
        }

        ensureMaterializedRegistered(cfg);
        catalog.updateRefreshStatus(cfg.id(), raw.rowCount(), null);
        log.info("Materialized view '{}' ({} rows) into {}",
                cfg.id(), raw.rowCount(), dbFile);
    }

    private boolean isMaterializedPresent(DerivedDatasourceConfig cfg) {
        Path dbFile = materializedDbPath(cfg.id());
        if (!Files.exists(dbFile)) {
            return false;
        }
        try {
            ensureMaterializedRegistered(cfg);
            return materializedIntrospector.listTables(cfg.id()).stream()
                    .anyMatch(t -> t.equalsIgnoreCase(cfg.id()));
        } catch (Exception e) {
            return false;
        }
    }

    private void ensureMaterializedRegistered(DerivedDatasourceConfig cfg) {
        if (!materializedCatalog.exists(cfg.id())) {
            Path dbFile = materializedDbPath(cfg.id());
            try {
                if (dbFile.getParent() != null) {
                    Files.createDirectories(dbFile.getParent());
                }
            } catch (Exception ignored) {
            }
            materializedCatalog.register(new DatasourceConfig(
                    cfg.id(),
                    "jdbc:sqlite:" + dbFile.toAbsolutePath(),
                    null,
                    null,
                    "org.sqlite.JDBC",
                    cfg.effectiveReadOnly(),
                    1));
        }
    }

    private Path materializedDbPath(String id) {
        return storageDir.resolve(DerivedDatasourceConfig.normalizeId(id) + ".db");
    }

    private void validateConfig(DerivedDatasourceConfig cfg) {
        if (!SAFE_IDENTIFIER.matcher(cfg.id().replace('-', '_')).matches()) {
            throw new IllegalArgumentException("Invalid view name: " + cfg.id());
        }
        assertReadOnlySql(cfg.sql());
        ViewParameterSupport.validateParameterDefinitions(cfg.parameters());
        if (cfg.kind() == DerivedDatasourceConfig.DerivationKind.SQL_QUERY) {
            if (cfg.sourceDatasourceId() == null || cfg.sourceDatasourceId().isBlank()) {
                throw new IllegalArgumentException("SQL_QUERY view requires sourceDatasourceId");
            }
        } else {
            if (cfg.inputs().isEmpty()) {
                throw new IllegalArgumentException("CROSS_SOURCE_SQL view requires at least one input");
            }
            Set<String> aliases = new HashSet<>();
            for (DerivedDatasourceConfig.DerivedInput input : cfg.inputs()) {
                if (!SAFE_IDENTIFIER.matcher(input.alias()).matches()) {
                    throw new IllegalArgumentException("Invalid SQL table alias for view input: " + input.alias());
                }
                if (!aliases.add(input.alias().toLowerCase())) {
                    throw new IllegalArgumentException("Duplicate view input alias: " + input.alias());
                }
            }
        }
    }

    private void checkForCycles(DerivedDatasourceConfig candidate) {
        Set<String> visiting = new HashSet<>();
        visiting.add(candidate.id().toLowerCase());
        checkDeps(candidate, visiting);
    }

    private void checkDeps(DerivedDatasourceConfig cfg, Set<String> visiting) {
        Set<String> deps = new HashSet<>();
        if (cfg.sourceDatasourceId() != null
                && DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(cfg.sourceDatasourceId())) {
            List<String> knownIds = new ArrayList<>();
            catalog.listConfigs().forEach(c -> knownIds.add(c.id()));
            knownIds.addAll(visiting);
            deps.addAll(findReferencedViewIds(cfg.sql(), knownIds));
        }
        for (DerivedDatasourceConfig.DerivedInput input : cfg.inputs()) {
            if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(input.datasourceId())) {
                deps.add(DerivedDatasourceConfig.normalizeId(input.tableName()));
            }
        }
        for (String depId : deps) {
            String key = depId.toLowerCase();
            if (visiting.contains(key)) {
                throw new IllegalArgumentException(
                        "Cyclic dependency detected in view '" + cfg.id()
                                + "' referencing view '" + depId + "'");
            }
            catalog.findEntry(depId).ifPresent(entry -> {
                Set<String> next = new HashSet<>(visiting);
                next.add(key);
                checkDeps(entry.config(), next);
            });
        }
    }

    private static Set<String> findReferencedViewIds(String sql, Collection<String> viewIds) {
        if (sql == null || sql.isBlank() || viewIds == null || viewIds.isEmpty()) {
            return Set.of();
        }
        String stripped = sql.replaceAll("'([^']|'')*'", " ");
        Set<String> matched = new HashSet<>();
        for (String rawId : viewIds) {
            String id = DerivedDatasourceConfig.normalizeId(rawId);
            if (id.isEmpty()) {
                continue;
            }
            Pattern p = Pattern.compile(
                    "(?i)(?<![A-Za-z0-9_$-])\"?" + Pattern.quote(id) + "\"?(?![A-Za-z0-9_$-])");
            if (p.matcher(stripped).find()) {
                matched.add(id.toLowerCase());
            }
        }
        return matched;
    }

    private static void requireWritable(DerivedDatasourceConfig cfg) {
        if (cfg.effectiveReadOnly()) {
            throw new IllegalStateException(
                    "View '" + cfg.id()
                            + "' is read-only (must be materialized and editable to modify rows)");
        }
    }

    private static void assertReadOnlySql(String sql) {
        String trimmed = sql == null ? "" : sql.trim().toLowerCase();
        // Strip leading SQL line/block comments if present
        while (trimmed.startsWith("--") || trimmed.startsWith("/*")) {
            if (trimmed.startsWith("--")) {
                int nl = trimmed.indexOf('\n');
                trimmed = nl < 0 ? "" : trimmed.substring(nl + 1).trim();
            } else {
                int end = trimmed.indexOf("*/");
                trimmed = end < 0 ? "" : trimmed.substring(end + 2).trim();
            }
        }
        if (!(trimmed.startsWith("select ") || trimmed.startsWith("select\n") || trimmed.startsWith("select\t")
                || trimmed.startsWith("with ") || trimmed.startsWith("with\n")
                || trimmed.startsWith("values ") || trimmed.startsWith("pragma "))) {
            throw new IllegalArgumentException("Derived datasource SQL must be a read-only SELECT / WITH / VALUES query");
        }
    }

    private List<Map<String, Object>> fetchAllRows(
            GridDataProvider provider,
            String canonicalDs,
            DerivedDatasourceConfig.DerivedInput input,
            Map<String, ?> parentParamValues) throws Exception {
        Map<String, String> effectiveInputParams = mergeInputQueryParams(input, parentParamValues);
        List<Map<String, Object>> collected = new ArrayList<>();
        String cursor = null;
        int offset = 0;
        while (collected.size() < MAX_INPUT_ROWS) {
            QueryResult page = provider.listRows(
                    canonicalDs, input.tableName(), effectiveInputParams,
                    INPUT_PAGE_SIZE, offset, cursor, null, null, null, null, false);
            List<Map<String, Object>> rows = page.getRows();
            if (rows.isEmpty()) {
                break;
            }
            collected.addAll(rows);
            QueryResult.PageInfo info = page.getPageInfo();
            if (info == null || !info.hasMore()) {
                break;
            }
            if (info.nextCursor() != null && !info.nextCursor().isBlank()) {
                if (info.nextCursor().equals(cursor)) {
                    break;
                }
                cursor = info.nextCursor();
            } else {
                offset += rows.size();
            }
        }
        return collected;
    }

    private static Map<String, String> mergeInputQueryParams(
            DerivedDatasourceConfig.DerivedInput input,
            Map<String, ?> parentParamValues) {
        if ((parentParamValues == null || parentParamValues.isEmpty())
                && (input.queryParams() == null || input.queryParams().isEmpty())) {
            return Map.of();
        }
        Map<String, String> merged = new LinkedHashMap<>();
        if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(input.datasourceId())
                && parentParamValues != null) {
            parentParamValues.forEach((k, v) -> {
                if (k != null && v != null) {
                    merged.put(k, String.valueOf(v));
                }
            });
        }
        if (input.queryParams() != null) {
            merged.putAll(input.queryParams());
        }
        return merged;
    }

    private static void loadTableIntoSqlite(
            Connection conn,
            String alias,
            TableMetadata meta,
            List<Map<String, Object>> rows) throws SQLException {
        List<ColumnMetadata> cols = meta.columns();
        if (cols.isEmpty() && !rows.isEmpty()) {
            Set<String> keys = new LinkedHashSet<>();
            for (Map<String, Object> r : rows) {
                keys.addAll(r.keySet());
            }
            List<ColumnMetadata> inferred = new ArrayList<>();
            for (String k : keys) {
                inferred.add(new ColumnMetadata(k, "TEXT", inferColumnType(k, rows), true, false, false, null, null));
            }
            cols = inferred;
        }
        if (cols.isEmpty()) {
            // Empty table with single placeholder column so SQL queries don't fail syntax
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("CREATE TABLE " + quoteId(alias) + " (\"_empty\" TEXT)");
            }
            return;
        }

        List<String> defs = new ArrayList<>();
        List<String> colNames = new ArrayList<>();
        for (ColumnMetadata col : cols) {
            String sqlType = toSqliteColumnType(col.datasheetType());
            defs.add(quoteId(col.name()) + " " + sqlType);
            colNames.add(col.name());
        }
        String tableSql = quoteId(alias);
        conn.setAutoCommit(false);
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE " + tableSql + " (" + String.join(", ", defs) + ")");
        }
        if (!rows.isEmpty()) {
            String placeholders = String.join(", ", colNames.stream().map(c -> "?").toList());
            String quotedCols = String.join(", ", colNames.stream().map(DerivedDataService::quoteId).toList());
            String ins = "INSERT INTO " + tableSql + " (" + quotedCols + ") VALUES (" + placeholders + ")";
            try (PreparedStatement ps = conn.prepareStatement(ins)) {
                for (Map<String, Object> row : rows) {
                    for (int i = 0; i < colNames.size(); i++) {
                        ps.setObject(i + 1, toSqliteParam(row.get(colNames.get(i))));
                    }
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }
        conn.commit();
        conn.setAutoCommit(true);
    }

    private static void loadQueryResultIntoSqlite(Connection conn, String tableName, QueryResult result) throws SQLException {
        List<String> cols = result.getColumns();
        if (cols.isEmpty()) {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("CREATE TABLE " + quoteId(tableName) + " (\"_empty\" TEXT)");
            }
            return;
        }
        List<String> defs = new ArrayList<>();
        for (String col : cols) {
            DatasheetType t = inferColumnType(col, result.getRows());
            String sqlType = toSqliteColumnType(t);
            defs.add(quoteId(col) + " " + sqlType);
        }
        conn.setAutoCommit(false);
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE " + quoteId(tableName) + " (" + String.join(", ", defs) + ")");
        }
        if (!result.getRows().isEmpty()) {
            String placeholders = String.join(", ", cols.stream().map(c -> "?").toList());
            String quotedCols = String.join(", ", cols.stream().map(DerivedDataService::quoteId).toList());
            String ins = "INSERT INTO " + quoteId(tableName) + " (" + quotedCols + ") VALUES (" + placeholders + ")";
            try (PreparedStatement ps = conn.prepareStatement(ins)) {
                for (Map<String, Object> row : result.getRows()) {
                    for (int i = 0; i < cols.size(); i++) {
                        ps.setObject(i + 1, toSqliteParam(row.get(cols.get(i))));
                    }
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }
        conn.commit();
        conn.setAutoCommit(true);
    }

    private static Object toSqliteParam(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean b) {
            return b ? 1 : 0;
        }
        if (value instanceof Number || value instanceof String) {
            return value;
        }
        if (value instanceof Map<?, ?> || value instanceof List<?>) {
            try {
                return JsonSupport.MAPPER.writeValueAsString(value);
            } catch (Exception e) {
                return String.valueOf(value);
            }
        }
        return String.valueOf(value);
    }

    private TableMetadata buildVirtualSchema(DerivedDatasourceConfig cfg, QueryResult raw) {
        List<String> cols = raw.getColumns();
        String pkCol = resolveVirtualPkColumn(cfg, raw);
        List<ColumnMetadata> colMeta = new ArrayList<>(cols.size());
        for (String col : cols) {
            DatasheetType t = inferColumnType(col, raw.getRows());
            boolean isPk = col.equalsIgnoreCase(pkCol);
            colMeta.add(new ColumnMetadata(
                    col, t.name(), t, !isPk, isPk, false, null, null));
        }
        List<PluginMetadata> plugins = hookRegistry.findForTable(DerivedDatasourceConfig.DATASOURCE_ID, cfg.id()).stream()
                .map(h -> new PluginMetadata(
                        h.pluginName(), h.className(), h.gitRepo(), h.gitCommitHash(), h.runtime(), h.columnName()))
                .toList();
        return new TableMetadata(
                DerivedDatasourceConfig.DATASOURCE_ID,
                cfg.id(),
                "DERIVED_VIRTUAL",
                pkCol == null ? List.of() : List.of(pkCol),
                colMeta,
                plugins,
                false);
    }

    private static String resolveVirtualPkColumn(DerivedDatasourceConfig cfg, QueryResult raw) {
        if (cfg.primaryKeyColumn() != null) {
            return findCaseInsensitiveColumn(raw.getColumns(), cfg.primaryKeyColumn());
        }
        if (hasUniqueNonNullIdColumn(raw.getColumns(), raw.getRows())) {
            return findCaseInsensitiveColumn(raw.getColumns(), "id");
        }
        return null;
    }

    private static boolean hasUniqueNonNullIdColumn(List<String> cols, List<Map<String, Object>> rows) {
        String match = findCaseInsensitiveColumn(cols, "id");
        if (match == null) {
            return false;
        }
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> row : rows) {
            Object val = row.get(match);
            if (val == null || !seen.add(String.valueOf(val))) {
                return false;
            }
        }
        return true;
    }

    private static String findCaseInsensitiveColumn(List<String> cols, String target) {
        if (target == null) {
            return null;
        }
        for (String c : cols) {
            if (c.equalsIgnoreCase(target)) {
                return c;
            }
        }
        return null;
    }

    private static String toSqliteColumnType(DatasheetType type) {
        if (type == null) {
            return "TEXT";
        }
        return switch (type) {
            case INTEGER, BOOLEAN -> "INTEGER";
            case DECIMAL -> "REAL";
            case UUID -> "UUID";
            default -> "TEXT";
        };
    }

    private static DatasheetType inferColumnType(String colName, List<Map<String, Object>> rows) {
        DatasheetType detected = null;
        for (Map<String, Object> row : rows) {
            Object val = row.get(colName);
            if (val == null) {
                continue;
            }
            DatasheetType sample;
            if (val instanceof Boolean) {
                sample = DatasheetType.BOOLEAN;
            } else if (val instanceof Integer || val instanceof Long) {
                sample = DatasheetType.INTEGER;
            } else if (val instanceof Number) {
                sample = DatasheetType.DECIMAL;
            } else if (val instanceof Map<?, ?> || val instanceof List<?>) {
                sample = DatasheetType.JSON;
            } else if (val instanceof UUID || (val instanceof String s && DatasheetTypeService.parseUuidOrNull(s) != null)) {
                sample = DatasheetType.UUID;
            } else {
                sample = DatasheetType.STRING;
            }
            if (detected == null) {
                detected = sample;
            } else if (detected != sample) {
                if ((detected == DatasheetType.INTEGER && sample == DatasheetType.DECIMAL)
                        || (detected == DatasheetType.DECIMAL && sample == DatasheetType.INTEGER)) {
                    detected = DatasheetType.DECIMAL;
                } else {
                    return DatasheetType.STRING;
                }
            }
        }
        return detected == null ? DatasheetType.STRING : detected;
    }

    private static QueryResult toQueryResult(ResultSet rs) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int count = meta.getColumnCount();
        List<String> cols = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            cols.add(meta.getColumnLabel(i));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        while (rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>(count);
            for (int i = 1; i <= count; i++) {
                row.put(cols.get(i - 1), rs.getObject(i));
            }
            rows.add(row);
        }
        return new QueryResult(cols, rows);
    }

    private static QueryResult filterSortAndPaginate(
            QueryResult raw,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) {
        List<Map<String, Object>> filtered = new ArrayList<>(raw.getRows());
        if (filter != null && !filter.isBlank()) {
            String needle = filter.trim().toLowerCase();
            String colFilter = (filterColumn == null || filterColumn.isBlank()) ? null : filterColumn.trim();
            filtered.removeIf(r -> !matchesFilter(r, needle, colFilter));
        }

        if (sortBy != null && !sortBy.isBlank()) {
            String[] colTokens = sortBy.trim().split(",");
            String[] dirTokens = sortDir == null ? new String[0] : sortDir.trim().split(",");
            List<String> sortCols = new ArrayList<>();
            List<Boolean> sortDescs = new ArrayList<>();
            for (int i = 0; i < colTokens.length; i++) {
                String token = colTokens[i].trim();
                if (token.isEmpty()) continue;
                String sortCol = findCaseInsensitiveColumn(raw.getColumns(), token);
                if (sortCol != null) {
                    String rawDir = i < dirTokens.length
                            ? dirTokens[i].trim()
                            : (dirTokens.length == 1 ? dirTokens[0].trim() : "ASC");
                    sortCols.add(sortCol);
                    sortDescs.add("DESC".equalsIgnoreCase(rawDir));
                }
            }
            if (!sortCols.isEmpty()) {
                filtered.sort((a, b) -> {
                    for (int i = 0; i < sortCols.size(); i++) {
                        String sortCol = sortCols.get(i);
                        int cmp = compareValues(a.get(sortCol), b.get(sortCol), sortDescs.get(i));
                        if (cmp != 0) return cmp;
                    }
                    return 0;
                });
            }
        }

        int boundedLimit = Math.clamp(limit, 1, 1000);
        PageCursor cursor = PageCursor.decode(rawCursor);
        int boundedOffset = (cursor != null && PageCursor.MODE_OFFSET.equals(cursor.mode()) && cursor.offset() != null)
                ? Math.max(0, cursor.offset())
                : Math.max(0, offset);

        int fromIndex = Math.min(boundedOffset, filtered.size());
        int toIndex = Math.min(fromIndex + boundedLimit, filtered.size());
        List<Map<String, Object>> pageRows = filtered.subList(fromIndex, toIndex);
        boolean hasMore = toIndex < filtered.size();
        boolean hasPrev = fromIndex > 0;
        String nextCursor = hasMore ? PageCursor.offset(toIndex).encode() : null;
        String prevCursor = hasPrev ? PageCursor.offset(Math.max(0, fromIndex - boundedLimit)).encode() : null;

        return new QueryResult(
                raw.getColumns(),
                pageRows,
                new QueryResult.PageInfo(
                        boundedLimit,
                        hasMore,
                        hasPrev,
                        nextCursor,
                        prevCursor,
                        includeTotal ? (long) filtered.size() : null,
                        false,
                        sortBy,
                        sortDir,
                        filter));
    }

    private static boolean matchesFilter(Map<String, Object> row, String needle, String filterColumn) {
        if (filterColumn != null) {
            for (Map.Entry<String, Object> e : row.entrySet()) {
                if (e.getKey().equalsIgnoreCase(filterColumn)) {
                    return e.getValue() != null && String.valueOf(e.getValue()).toLowerCase().contains(needle);
                }
            }
            return false;
        }
        for (Object val : row.values()) {
            if (val != null && String.valueOf(val).toLowerCase().contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static int compareValues(Object a, Object b, boolean desc) {
        if (a == null && b == null) return 0;
        if (a == null) return 1;
        if (b == null) return -1;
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

    private static String quoteId(String identifier) {
        if (identifier == null || identifier.isBlank() || identifier.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid SQL identifier: " + identifier);
        }
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
