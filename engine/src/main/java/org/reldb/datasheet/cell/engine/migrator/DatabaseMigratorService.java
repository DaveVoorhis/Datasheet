package org.reldb.datasheet.cell.engine.migrator;

import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManager;
import org.reldb.datasheet.cell.engine.datasheet.DatasourceRenameSupport;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.form.FormService;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.iam.IamService;
import org.reldb.datasheet.cell.engine.lookup.LookupRegistry;
import org.reldb.datasheet.cell.engine.migrator.DbmsDialect.ColumnBlueprint;
import org.reldb.datasheet.cell.engine.migrator.DbmsDialect.IndexBlueprint;
import org.reldb.datasheet.cell.engine.migrator.DbmsDialect.TableBlueprint;
import org.reldb.datasheet.cell.engine.migrator.MigrationPlan.PlannedColumn;
import org.reldb.datasheet.cell.engine.migrator.MigrationPlan.PlannedForeignKey;
import org.reldb.datasheet.cell.engine.migrator.MigrationPlan.PlannedIndex;
import org.reldb.datasheet.cell.engine.migrator.MigrationPlan.PlannedTable;
import org.reldb.datasheet.cell.engine.migrator.MigrationResult.TableMigrationResult;
import org.reldb.datasheet.cell.engine.report.ReportService;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceService;
import org.reldb.datasheet.cell.engine.stream.GridEventBus;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
import org.reldb.datasheet.cell.engine.update.UpdateCatalog;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cross-DBMS database and table copy/migration engine supporting dry-run planning,
 * topological FK ordering, DDL generation, batched transactional row streaming,
 * identity sequence resets, Datasheet metadata copying, reference rewriting, and
 * optional source cleanup.
 */
@Slf4j
public class DatabaseMigratorService {

    private final DatasourceCatalog catalog;
    private final SchemaIntrospector introspector;
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();

    @Setter private volatile DatasheetManager datasheetManager;
    @Setter private volatile DatasheetTypeService typeService;
    @Setter private volatile LookupRegistry lookupRegistry;
    @Setter private volatile DerivedDatasourceCatalog derivedCatalog;
    @Setter private volatile UpdateCatalog updateCatalog;
    @Setter private volatile FormService formService;
    @Setter private volatile ReportService reportService;
    @Setter private volatile HookRegistry hookRegistry;
    @Setter private volatile EndpointRegistry endpointRegistry;
    @Setter private volatile ExposedResourceService exposedResourceService;
    @Setter private volatile GitRepositoryManager gitManager;
    @Setter private volatile GitEndpointManifestLoader manifestLoader;
    @Setter private volatile GridEventBus eventBus;
    @Setter private volatile IamService iamService;

    public DatabaseMigratorService(DatasourceCatalog catalog, SchemaIntrospector introspector) {
        this.catalog = Objects.requireNonNull(catalog, "catalog must not be null");
        this.introspector = Objects.requireNonNull(introspector, "introspector must not be null");
    }

    private record InternalPlan(
            MigrationPlan publicPlan,
            DbmsDialect sourceDialect,
            DbmsDialect targetDialect,
            List<TableBlueprint> orderedBlueprints,
            Map<String, String> actionBySourceLower,
            Map<String, List<PlannedForeignKey>> plannedFksBySourceLower,
            Map<String, Long> rowCountBySourceLower,
            Map<String, String> targetTableByLower,
            Set<String> allSourceBaseTablesLower) {
    }

    public MigrationPlan plan(MigrationRequest rawRequest) throws SQLException {
        return buildInternalPlan(rawRequest).publicPlan();
    }

    public MigrationResult execute(MigrationRequest rawRequest) throws SQLException {
        if (iamService != null) {
            iamService.requireAdmin();
        }
        Objects.requireNonNull(rawRequest, "Migration request must not be null");
        String sourceDs = requireNonBlank(rawRequest.sourceDatasourceId(), "sourceDatasourceId");
        String targetDs = requireNonBlank(rawRequest.targetDatasourceId(), "targetDatasourceId");

        // Lock datasources in deterministic alphabetical order to prevent deadlocks
        String firstKey = sourceDs.compareToIgnoreCase(targetDs) <= 0 ? sourceDs : targetDs;
        String secondKey = sourceDs.compareToIgnoreCase(targetDs) <= 0 ? targetDs : sourceDs;
        synchronized (lockFor(firstKey)) {
            synchronized (lockFor(secondKey)) {
                return executeLocked(rawRequest, sourceDs, targetDs);
            }
        }
    }

    private MigrationResult executeLocked(MigrationRequest rawRequest, String sourceDs, String targetDs)
            throws SQLException {
        Instant started = Instant.now();
        InternalPlan internal = buildInternalPlan(rawRequest);
        MigrationPlan plan = internal.publicPlan();

        if (!plan.canExecute()) {
            String msg = String.join("; ", plan.errors());
            boolean conflictOrReadOnly = plan.tables().stream().anyMatch(t -> "CONFLICT".equals(t.action()))
                    || plan.errors().stream().anyMatch(e -> e.toLowerCase(Locale.ROOT).contains("already exists")
                            || e.toLowerCase(Locale.ROOT).contains("read-only"));
            if (conflictOrReadOnly) {
                throw new IllegalStateException("Migration blocked: " + msg);
            }
            throw new IllegalArgumentException("Migration plan is invalid: " + msg);
        }

        DbmsDialect srcDialect = internal.sourceDialect();
        DbmsDialect tgtDialect = internal.targetDialect();
        boolean copyData = plan.copyData();
        boolean includeFks = plan.includeForeignKeys();
        boolean includeIndexes = plan.includeIndexes();
        boolean copyMetadata = plan.copyMetadata();
        boolean isMigrate = MigrationRequest.MODE_MIGRATE.equals(plan.mode());
        boolean isWholeDbScope = MigrationRequest.SCOPE_DATABASE.equals(plan.scope());
        int batchSize = plan.batchSize();

        List<String> warnings = new ArrayList<>(plan.warnings());
        List<String> newlyCreatedTables = new ArrayList<>();
        Map<String, TableMigrationResult> resultBySourceLower = new LinkedHashMap<>();
        int tablesMigrated = 0;
        int tablesSkipped = 0;
        long totalRowsCopied = 0L;
        int totalFksCreated = 0;
        int totalIndexesCreated = 0;

        List<TableBlueprint> toProcess = new ArrayList<>();
        List<TableBlueprint> toCreateOrReplace = new ArrayList<>();
        List<TableBlueprint> toReplace = new ArrayList<>();

        for (TableBlueprint bp : internal.orderedBlueprints()) {
            String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
            String action = internal.actionBySourceLower().getOrDefault(srcLower, "SKIP");
            if ("SKIP".equals(action)) {
                tablesSkipped++;
                resultBySourceLower.put(srcLower, new TableMigrationResult(
                        bp.sourceTable(), bp.targetTable(), "SKIP",
                        internal.rowCountBySourceLower().getOrDefault(srcLower, 0L),
                        0L, 0L, true, 0, 0, false,
                        "Skipped because target table already exists"));
            } else {
                toProcess.add(bp);
                if ("CREATE".equals(action) || "REPLACE".equals(action)) {
                    toCreateOrReplace.add(bp);
                    if ("REPLACE".equals(action)) {
                        toReplace.add(bp);
                    }
                }
            }
        }

        // Phases 1–3: Target schema prep, streaming row transfer, indexes & deferred FKs
        try {
            // Phase 1: Drop replaced target tables (reverse target FK order) and create tables
            if (!toReplace.isEmpty()) {
                List<String> replaceTargetOrder = orderTargetTablesForDrop(targetDs, toReplace);
                try (Connection tgtConn = catalog.getConnection(targetDs)) {
                    if (tgtDialect == DbmsDialect.SQLITE) {
                        disableSqliteForeignKeys(tgtConn);
                    }
                    try (Statement st = tgtConn.createStatement()) {
                        for (String existingTargetName : replaceTargetOrder) {
                            st.execute(tgtDialect.buildDropTableDdl(existingTargetName));
                        }
                    } finally {
                        if (tgtDialect == DbmsDialect.SQLITE) {
                            execPragmaQuietly(tgtConn, "PRAGMA foreign_keys = ON");
                        }
                    }
                }
            }

            if (!toCreateOrReplace.isEmpty()) {
                boolean inlineFks = includeFks && tgtDialect == DbmsDialect.SQLITE;
                try (Connection tgtConn = catalog.getConnection(targetDs);
                     Statement st = tgtConn.createStatement()) {
                    for (TableBlueprint bp : toCreateOrReplace) {
                        String ddl = tgtDialect.buildCreateTableDdl(
                                applyIncludedFks(bp, internal.plannedFksBySourceLower().get(bp.sourceTable().toLowerCase(Locale.ROOT))),
                                inlineFks, srcDialect, typeService, null);
                        st.execute(ddl);
                        newlyCreatedTables.add(bp.targetTable());
                        if (inlineFks) {
                            // Count inline FKs created on SQLite
                            int fkCount = (int) internal.plannedFksBySourceLower()
                                    .getOrDefault(bp.sourceTable().toLowerCase(Locale.ROOT), List.of())
                                    .stream().filter(PlannedForeignKey::included).count();
                            totalFksCreated += fkCount;
                        }
                    }
                }
            }

            // Phase 2: Streaming batched row transfer
            for (TableBlueprint bp : toProcess) {
                String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
                String action = internal.actionBySourceLower().get(srcLower);
                long srcCount = internal.rowCountBySourceLower().getOrDefault(srcLower, 0L);
                long rowsCopied = 0L;
                long targetAfter;
                boolean countVerified = true;
                String note;

                if (copyData) {
                    TransferOutcome outcome = transferTableData(
                            sourceDs, targetDs, srcDialect, tgtDialect, bp, action, batchSize, includeFks, warnings);
                    rowsCopied = outcome.rowsCopied();
                    targetAfter = outcome.targetRowsAfter();
                    countVerified = outcome.countVerified();
                    note = outcome.note();
                    totalRowsCopied += rowsCopied;
                    if (!countVerified) {
                        warnings.add("Row count verification mismatch on '" + bp.targetTable()
                                + "': expected " + outcome.expectedAfter() + ", got " + targetAfter);
                    }
                } else {
                    targetAfter = queryRowCount(targetDs, tgtDialect, bp.targetTable(), null);
                    note = "Schema only (copyData=false)";
                }

                int tableFks = (includeFks && tgtDialect == DbmsDialect.SQLITE && ("CREATE".equals(action) || "REPLACE".equals(action)))
                        ? (int) internal.plannedFksBySourceLower().getOrDefault(srcLower, List.of())
                                .stream().filter(PlannedForeignKey::included).count()
                        : 0;

                resultBySourceLower.put(srcLower, new TableMigrationResult(
                        bp.sourceTable(), bp.targetTable(), action,
                        srcCount, rowsCopied, targetAfter, countVerified,
                        tableFks, 0, false, note));
                tablesMigrated++;
            }

            // Phase 3: Secondary indexes and deferred foreign keys (non-SQLite)
            if (includeIndexes && !toCreateOrReplace.isEmpty()) {
                try (Connection tgtConn = catalog.getConnection(targetDs);
                     Statement st = tgtConn.createStatement()) {
                    for (TableBlueprint bp : toCreateOrReplace) {
                        if (bp.indexes() == null || bp.indexes().isEmpty()) {
                            continue;
                        }
                        int createdForTable = 0;
                        for (IndexBlueprint idx : bp.indexes()) {
                            try {
                                st.execute(tgtDialect.buildCreateIndexDdl(bp.targetTable(), idx));
                                createdForTable++;
                                totalIndexesCreated++;
                            } catch (SQLException e) {
                                warnings.add("Skipped index '" + idx.targetName() + "' on '"
                                        + bp.targetTable() + "': " + e.getMessage());
                            }
                        }
                        if (createdForTable > 0) {
                            String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
                            TableMigrationResult prev = resultBySourceLower.get(srcLower);
                            if (prev != null) {
                                resultBySourceLower.put(srcLower, new TableMigrationResult(
                                        prev.sourceTable(), prev.targetTable(), prev.action(),
                                        prev.sourceRows(), prev.rowsCopied(), prev.targetRowsAfter(),
                                        prev.countVerified(), prev.foreignKeysCreated(), createdForTable,
                                        prev.sourceDropped(), prev.note()));
                            }
                        }
                    }
                }
            }

            if (includeFks && tgtDialect != DbmsDialect.SQLITE && !toCreateOrReplace.isEmpty()) {
                try (Connection tgtConn = catalog.getConnection(targetDs);
                     Statement st = tgtConn.createStatement()) {
                    for (TableBlueprint bp : toCreateOrReplace) {
                        String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
                        List<PlannedForeignKey> fks = internal.plannedFksBySourceLower().getOrDefault(srcLower, List.of());
                        int createdForTable = 0;
                        for (PlannedForeignKey pfk : fks) {
                            if (!pfk.included()) {
                                continue;
                            }
                            ForeignKeyMetadata fkMeta = new ForeignKeyMetadata(
                                    pfk.name(), pfk.columns(), pfk.referencedTable(),
                                    pfk.referencedColumns(), pfk.onDelete(), pfk.onUpdate());
                            String fkDdl = tgtDialect.buildAddForeignKeyDdl(bp.targetTable(), fkMeta, null);
                            st.execute(fkDdl);
                            createdForTable++;
                            totalFksCreated++;
                        }
                        if (createdForTable > 0) {
                            TableMigrationResult prev = resultBySourceLower.get(srcLower);
                            if (prev != null) {
                                resultBySourceLower.put(srcLower, new TableMigrationResult(
                                        prev.sourceTable(), prev.targetTable(), prev.action(),
                                        prev.sourceRows(), prev.rowsCopied(), prev.targetRowsAfter(),
                                        prev.countVerified(), createdForTable, prev.indexesCreated(),
                                        prev.sourceDropped(), prev.note()));
                            }
                        }
                    }
                }
            }
        } catch (SQLException | RuntimeException ex) {
            rollbackNewlyCreatedTables(targetDs, tgtDialect, newlyCreatedTables);
            throw ex;
        }

        // Ensure target includedTables lists any newly created tables when autoIncludeTables=false
        updateIncludedTablesOnAdd(targetDs, newlyCreatedTables);

        // Build migrated table map (sourceLower -> targetTableName) for non-skipped tables
        Map<String, String> migratedTableMapLower = new LinkedHashMap<>();
        for (TableBlueprint bp : toProcess) {
            migratedTableMapLower.put(bp.sourceTable().toLowerCase(Locale.ROOT), bp.targetTable());
        }

        // Phase 4: Copy Datasheet metadata (custom types, UUID auto-gen, manual column lookups)
        int customTypesCopied = 0;
        int autoGenCopied = 0;
        int lookupsCopied = 0;
        if (copyMetadata && !toProcess.isEmpty()) {
            for (TableBlueprint bp : toProcess) {
                if (typeService != null) {
                    int[] counts = typeService.copyTableBindings(sourceDs, bp.sourceTable(), targetDs, bp.targetTable());
                    customTypesCopied += counts[0];
                    autoGenCopied += counts[1];
                }
                if (lookupRegistry != null) {
                    lookupsCopied += lookupRegistry.copyTableLookups(
                            sourceDs, bp.sourceTable(), targetDs, bp.targetTable(), migratedTableMapLower);
                }
            }
        }
        Map<String, Integer> metadataCopied = new LinkedHashMap<>();
        metadataCopied.put("customTypes", customTypesCopied);
        metadataCopied.put("autoGeneratedColumns", autoGenCopied);
        metadataCopied.put("lookups", lookupsCopied);

        // Phase 5: Reference rewriting & source cleanup (MIGRATE mode only)
        Map<String, Integer> updatedReferences = emptyRefBreakdown();
        int sourceTablesDropped = 0;
        boolean sourceDisconnected = false;

        if (isMigrate && !toProcess.isEmpty()) {
            boolean allBaseTablesMigrated = isWholeDbScope
                    && !internal.allSourceBaseTablesLower().isEmpty()
                    && migratedTableMapLower.keySet().containsAll(internal.allSourceBaseTablesLower());

            if (plan.updateReferences()) {
                updatedReferences = migrateReferences(sourceDs, targetDs, migratedTableMapLower, allBaseTablesMigrated);
            }

            if (rawRequest.dropsSourceTables()) {
                List<TableBlueprint> dropOrder = new ArrayList<>(toProcess);
                Collections.reverse(dropOrder);
                try (Connection srcConn = catalog.getConnection(sourceDs);
                     Statement st = srcConn.createStatement()) {
                    for (TableBlueprint bp : dropOrder) {
                        st.execute(srcDialect.buildDropTableDdl(bp.sourceTable()));
                        sourceTablesDropped++;
                        if (typeService != null) {
                            typeService.dropTable(sourceDs, bp.sourceTable());
                        }
                        if (lookupRegistry != null) {
                            lookupRegistry.dropTable(sourceDs, bp.sourceTable());
                        }
                        String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
                        TableMigrationResult prev = resultBySourceLower.get(srcLower);
                        if (prev != null) {
                            resultBySourceLower.put(srcLower, new TableMigrationResult(
                                    prev.sourceTable(), prev.targetTable(), prev.action(),
                                    prev.sourceRows(), prev.rowsCopied(), prev.targetRowsAfter(),
                                    prev.countVerified(), prev.foreignKeysCreated(), prev.indexesCreated(),
                                    true, prev.note()));
                        }
                    }
                }
                removeIncludedTablesOnDrop(sourceDs, dropOrder.stream().map(TableBlueprint::sourceTable).toList());
            }

            if (rawRequest.disconnectsSource()) {
                if (catalog.unregister(sourceDs)) {
                    sourceDisconnected = true;
                    if (datasheetManager != null) {
                        datasheetManager.updateDefaultDatasourceIfMatches(sourceDs, targetDs);
                    }
                }
            }
        }

        // Phase 6: Persist manifest & publish grid change events
        if (datasheetManager != null) {
            datasheetManager.persistActive();
        }
        publishEvents(sourceDs, targetDs, toProcess, newlyCreatedTables, sourceTablesDropped > 0, sourceDisconnected);

        Instant finished = Instant.now();
        long durationMs = Duration.between(started, finished).toMillis();
        String status = warnings.isEmpty() ? "COMPLETED" : "COMPLETED_WITH_WARNINGS";

        log.info("Migration {} {} ({} -> {}): {} migrated, {} skipped, {} rows, {} FKs, {} indexes, {}ms",
                plan.mode(), plan.scope(), sourceDs, targetDs,
                tablesMigrated, tablesSkipped, totalRowsCopied, totalFksCreated, totalIndexesCreated, durationMs);

        return new MigrationResult(
                status,
                plan.scope(),
                plan.mode(),
                sourceDs,
                srcDialect.name(),
                targetDs,
                tgtDialect.name(),
                started.toString(),
                finished.toString(),
                durationMs,
                tablesMigrated,
                tablesSkipped,
                totalRowsCopied,
                totalFksCreated,
                totalIndexesCreated,
                metadataCopied,
                sourceTablesDropped,
                sourceDisconnected,
                updatedReferences,
                List.copyOf(resultBySourceLower.values()),
                List.copyOf(warnings),
                plan.ddlScript());
    }

    // ==================== Planning ====================

    private InternalPlan buildInternalPlan(MigrationRequest rawRequest) throws SQLException {
        Objects.requireNonNull(rawRequest, "Migration request must not be null");
        String scope = rawRequest.normalizedScope();
        String mode = rawRequest.normalizedMode();
        String ifExists = rawRequest.normalizedIfTableExists();
        String sourceAction = rawRequest.normalizedSourceAction();
        boolean copyData = rawRequest.effectiveCopyData();
        boolean includeFks = rawRequest.effectiveIncludeForeignKeys();
        boolean includeIndexes = rawRequest.effectiveIncludeIndexes();
        boolean copyMetadata = rawRequest.effectiveCopyMetadata();
        boolean updateRefs = rawRequest.effectiveUpdateReferences();
        int batchSize = rawRequest.effectiveBatchSize();

        String sourceDs = requireNonBlank(rawRequest.sourceDatasourceId(), "sourceDatasourceId");
        String targetDs = requireNonBlank(rawRequest.targetDatasourceId(), "targetDatasourceId");

        DatasourceConfig sourceCfg = catalog.getConfig(sourceDs);
        DatasourceConfig targetCfg = catalog.getConfig(targetDs);

        String sourceProduct = safeProductName(sourceDs);
        String targetProduct = safeProductName(targetDs);
        DbmsDialect srcDialect = DbmsDialect.detect(sourceProduct, sourceCfg.jdbcUrl());
        DbmsDialect tgtDialect = DbmsDialect.detect(targetProduct, targetCfg.jdbcUrl());

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> skippedViews = new ArrayList<>();

        if (targetCfg.readOnly()) {
            errors.add("Target datasource '" + targetDs + "' is read-only.");
        }
        if (MigrationRequest.SCOPE_DATABASE.equals(scope) && sourceDs.equalsIgnoreCase(targetDs)) {
            errors.add("Source and target datasources must be different for whole-database operations.");
        }
        if (rawRequest.dropsSourceTables() && sourceCfg.readOnly()) {
            errors.add("Cannot drop tables from read-only source datasource '" + sourceDs + "'.");
        }
        if (rawRequest.disconnectsSource() && MigrationRequest.SCOPE_TABLE.equals(scope)) {
            errors.add("DISCONNECT_SOURCE is only supported for whole-database migrations.");
        }

        // Discover source base tables and views
        List<String> listedSourceTables = introspector.listTables(sourceDs);
        Map<String, TableMetadata> allSourceTableMetas = new LinkedHashMap<>();
        Set<String> allSourceBaseTablesLower = new LinkedHashSet<>();

        List<TableBlueprint> selectedBlueprints = new ArrayList<>();
        Map<String, String> targetTableRenameLower = new LinkedHashMap<>();

        if (MigrationRequest.SCOPE_TABLE.equals(scope)) {
            String srcTableReq = requireNonBlank(rawRequest.sourceTable(), "sourceTable");
            if (iamService != null) {
                iamService.requireTablePermission(sourceDs, srcTableReq, "read");
            }
            TableMetadata meta = enrichTableMeta(introspector.inspectTable(sourceDs, srcTableReq));
            String resolvedSrc = meta.tableName();
            String tgtTable = (rawRequest.targetTable() == null || rawRequest.targetTable().isBlank())
                    ? resolvedSrc
                    : rawRequest.targetTable().trim();
            validateTargetTableName(tgtTable, errors);

            if (sourceDs.equalsIgnoreCase(targetDs) && resolvedSrc.equalsIgnoreCase(tgtTable)) {
                errors.add("Source and target table names must differ when copying within the same database.");
            }
            boolean isView = "VIEW".equalsIgnoreCase(meta.tableType());
            if (isView) {
                warnings.add("Source '" + resolvedSrc + "' is a SQL VIEW; it will be materialized as a table in target '" + tgtTable + "'.");
                if (rawRequest.dropsSourceTables()) {
                    errors.add("Cannot drop SQL VIEW '" + resolvedSrc + "' as a migrated table.");
                }
            } else {
                allSourceBaseTablesLower.add(resolvedSrc.toLowerCase(Locale.ROOT));
            }
            targetTableRenameLower.put(resolvedSrc.toLowerCase(Locale.ROOT), tgtTable);
            selectedBlueprints.add(buildBlueprint(sourceDs, srcDialect, meta, tgtTable));

            // Populate remaining source base tables for FK-safety check when dropping source table
            if (rawRequest.dropsSourceTables()) {
                for (String tbl : listedSourceTables) {
                    if (!tbl.equalsIgnoreCase(resolvedSrc)) {
                        try {
                            TableMetadata other = introspector.inspectTable(sourceDs, tbl);
                            if (!"VIEW".equalsIgnoreCase(other.tableType())) {
                                allSourceTableMetas.put(other.tableName().toLowerCase(Locale.ROOT), other);
                                allSourceBaseTablesLower.add(other.tableName().toLowerCase(Locale.ROOT));
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        } else {
            if (iamService != null) {
                iamService.requireTablePermission(sourceDs, "*", "read");
            }
            Map<String, TableMetadata> baseByLower = new LinkedHashMap<>();
            for (String tbl : listedSourceTables) {
                TableMetadata meta = enrichTableMeta(introspector.inspectTable(sourceDs, tbl));
                if ("VIEW".equalsIgnoreCase(meta.tableType())) {
                    skippedViews.add(meta.tableName());
                } else {
                    baseByLower.put(meta.tableName().toLowerCase(Locale.ROOT), meta);
                    allSourceBaseTablesLower.add(meta.tableName().toLowerCase(Locale.ROOT));
                    allSourceTableMetas.put(meta.tableName().toLowerCase(Locale.ROOT), meta);
                }
            }
            if (!skippedViews.isEmpty()) {
                warnings.add("Skipped " + skippedViews.size() + " SQL view(s): " + String.join(", ", skippedViews));
            }

            List<String> requestedTables = rawRequest.tables();
            List<TableMetadata> chosen = new ArrayList<>();
            if (requestedTables != null && !requestedTables.isEmpty()) {
                Set<String> seen = new LinkedHashSet<>();
                for (String reqTbl : requestedTables) {
                    if (reqTbl == null || reqTbl.isBlank()) {
                        continue;
                    }
                    String key = reqTbl.trim().toLowerCase(Locale.ROOT);
                    if (!seen.add(key)) {
                        continue;
                    }
                    TableMetadata found = baseByLower.get(key);
                    if (found == null) {
                        errors.add("Requested source table not found (or is a SQL view): " + reqTbl.trim());
                    } else {
                        chosen.add(found);
                    }
                }
            } else {
                chosen.addAll(baseByLower.values());
            }

            if (chosen.isEmpty() && errors.isEmpty()) {
                errors.add("No base tables found to migrate in datasource '" + sourceDs + "'.");
            }
            if (rawRequest.disconnectsSource() && chosen.size() < baseByLower.size()) {
                errors.add("DISCONNECT_SOURCE requires all base tables in '" + sourceDs + "' to be included in the migration.");
            }

            for (TableMetadata meta : chosen) {
                targetTableRenameLower.put(meta.tableName().toLowerCase(Locale.ROOT), meta.tableName());
                selectedBlueprints.add(buildBlueprint(sourceDs, srcDialect, meta, meta.tableName()));
            }
        }

        // Topological sort by FKs among selected tables (parents before children)
        List<TableBlueprint> orderedBlueprints = topologicalSort(selectedBlueprints, warnings);

        // Inspect existing target tables (case-insensitive map of canonical target names)
        List<String> targetExistingList = introspector.discoverAllTables(targetDs);
        Map<String, String> targetTableByLower = new LinkedHashMap<>();
        for (String t : targetExistingList) {
            targetTableByLower.put(t.toLowerCase(Locale.ROOT), t);
        }

        // Assign per-table actions
        Map<String, String> actionBySourceLower = new LinkedHashMap<>();
        Set<String> migratingTargetLower = new LinkedHashSet<>();
        for (TableBlueprint bp : orderedBlueprints) {
            String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
            String tgtLower = bp.targetTable().toLowerCase(Locale.ROOT);
            boolean exists = targetTableByLower.containsKey(tgtLower);
            if (!exists) {
                actionBySourceLower.put(srcLower, "CREATE");
                migratingTargetLower.add(tgtLower);
            } else {
                switch (ifExists) {
                    case MigrationRequest.EXISTS_FAIL -> {
                        actionBySourceLower.put(srcLower, "CONFLICT");
                        errors.add("Target table '" + targetTableByLower.get(tgtLower)
                                + "' already exists in '" + targetDs + "' (policy=FAIL).");
                    }
                    case MigrationRequest.EXISTS_SKIP -> actionBySourceLower.put(srcLower, "SKIP");
                    case MigrationRequest.EXISTS_REPLACE -> {
                        actionBySourceLower.put(srcLower, "REPLACE");
                        migratingTargetLower.add(tgtLower);
                        warnings.add("Existing target table '" + targetTableByLower.get(tgtLower)
                                + "' will be dropped and replaced.");
                    }
                    case MigrationRequest.EXISTS_APPEND -> {
                        actionBySourceLower.put(srcLower, "APPEND");
                        migratingTargetLower.add(tgtLower);
                    }
                    case MigrationRequest.EXISTS_TRUNCATE_AND_LOAD -> {
                        actionBySourceLower.put(srcLower, "TRUNCATE_AND_LOAD");
                        migratingTargetLower.add(tgtLower);
                        warnings.add("Existing rows in target table '" + targetTableByLower.get(tgtLower)
                                + "' will be deleted before loading.");
                    }
                    default -> actionBySourceLower.put(srcLower, "CONFLICT");
                }
            }
        }

        // Safety check: when dropping source tables, ensure no unmigrated source table references them via FK
        if (rawRequest.dropsSourceTables()) {
            Set<String> droppingLower = new HashSet<>();
            for (TableBlueprint bp : orderedBlueprints) {
                String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
                String action = actionBySourceLower.get(srcLower);
                if (!"SKIP".equals(action) && !"CONFLICT".equals(action)) {
                    droppingLower.add(srcLower);
                }
            }
            for (TableMetadata other : allSourceTableMetas.values()) {
                String otherLower = other.tableName().toLowerCase(Locale.ROOT);
                if (droppingLower.contains(otherLower)) {
                    continue;
                }
                for (ForeignKeyMetadata fk : other.foreignKeys()) {
                    if (fk.referencedTable() != null
                            && droppingLower.contains(fk.referencedTable().toLowerCase(Locale.ROOT))) {
                        errors.add("Cannot drop source table '" + fk.referencedTable()
                                + "' because unmigrated source table '" + other.tableName()
                                + "' references it via FK '" + fk.name() + "'.");
                    }
                }
            }
        }

        // Analyze foreign keys
        Map<String, List<PlannedForeignKey>> plannedFksBySourceLower = new LinkedHashMap<>();
        int totalFks = 0;
        int totalIndexes = 0;
        long totalEstimatedRows = 0L;
        Map<String, Long> rowCountBySourceLower = new LinkedHashMap<>();

        List<PlannedTable> plannedTables = new ArrayList<>();
        StringBuilder combinedDdl = new StringBuilder();
        List<String> deferredFkDdls = new ArrayList<>();
        List<String> indexDdls = new ArrayList<>();

        for (TableBlueprint bp : orderedBlueprints) {
            String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
            String tgtLower = bp.targetTable().toLowerCase(Locale.ROOT);
            String action = actionBySourceLower.get(srcLower);
            boolean exists = targetTableByLower.containsKey(tgtLower);
            boolean isCreating = "CREATE".equals(action) || "REPLACE".equals(action);

            long rowCount = queryRowCount(sourceDs, srcDialect, bp.sourceTable(), warnings);
            rowCountBySourceLower.put(srcLower, rowCount);
            if (!"SKIP".equals(action)) {
                totalEstimatedRows += rowCount;
            }

            List<PlannedForeignKey> plannedFks = new ArrayList<>();
            if (includeFks && bp.foreignKeys() != null) {
                for (ForeignKeyMetadata fk : bp.foreignKeys()) {
                    String refSrcLower = fk.referencedTable().toLowerCase(Locale.ROOT);
                    String mappedRefTarget = targetTableRenameLower.getOrDefault(refSrcLower, fk.referencedTable());
                    String mappedRefLower = mappedRefTarget.toLowerCase(Locale.ROOT);

                    boolean refAvailable = migratingTargetLower.contains(mappedRefLower)
                            || targetTableByLower.containsKey(mappedRefLower);
                    if (refAvailable) {
                        String canonicalRefTarget = migratingTargetLower.contains(mappedRefLower)
                                ? mappedRefTarget
                                : targetTableByLower.get(mappedRefLower);
                        plannedFks.add(new PlannedForeignKey(
                                fk.name(), fk.columns(), canonicalRefTarget, fk.referencedColumns(),
                                fk.onDelete(), fk.onUpdate(), true, null));
                        if (isCreating) {
                            totalFks++;
                        }
                    } else {
                        String reason = "Referenced table '" + fk.referencedTable()
                                + "' is not in this migration and does not exist in target '" + targetDs + "'.";
                        plannedFks.add(new PlannedForeignKey(
                                fk.name(), fk.columns(), mappedRefTarget, fk.referencedColumns(),
                                fk.onDelete(), fk.onUpdate(), false, reason));
                        if (isCreating) {
                            warnings.add("Skipping FK '" + fk.name() + "' on '" + bp.targetTable() + "': " + reason);
                        }
                    }
                }
            }
            plannedFksBySourceLower.put(srcLower, plannedFks);

            // Build per-table column plan & DDL
            Set<String> keyColLower = collectKeyColumnsLower(bp);
            List<PlannedColumn> plannedCols = new ArrayList<>(bp.columns().size());
            List<String> tableDdlWarnings = new ArrayList<>();
            for (ColumnBlueprint col : bp.columns()) {
                String targetSqlType = tgtDialect.mapColumnType(
                        col, keyColLower.contains(col.name().toLowerCase(Locale.ROOT)), typeService);
                String targetDefault = tgtDialect.translateDefault(
                        bp.targetTable(), col, srcDialect, isCreating ? tableDdlWarnings : null);
                plannedCols.add(new PlannedColumn(
                        col.name(),
                        col.datasheetType() == null ? DatasheetType.STRING.name() : col.datasheetType().name(),
                        col.customType(),
                        col.nativeType(),
                        targetSqlType,
                        col.primaryKey(),
                        col.autoIncrement(),
                        col.autoGeneratedUuid(),
                        col.nullable(),
                        col.maxLength(),
                        col.precision(),
                        col.scale(),
                        col.defaultValue(),
                        targetDefault));
            }
            warnings.addAll(tableDdlWarnings);

            List<PlannedIndex> plannedIndexes = new ArrayList<>();
            if (includeIndexes && bp.indexes() != null) {
                for (IndexBlueprint idx : bp.indexes()) {
                    plannedIndexes.add(new PlannedIndex(idx.sourceName(), idx.targetName(), idx.columns(), idx.unique()));
                    if (isCreating) {
                        totalIndexes++;
                        indexDdls.add(tgtDialect.buildCreateIndexDdl(bp.targetTable(), idx) + ";");
                    }
                }
            }

            boolean inlineFks = includeFks && tgtDialect == DbmsDialect.SQLITE;
            String createDdl = tgtDialect.buildCreateTableDdl(
                    applyIncludedFks(bp, plannedFks), inlineFks, srcDialect, typeService, null);
            if (isCreating) {
                if (!combinedDdl.isEmpty()) {
                    combinedDdl.append("\n\n");
                }
                combinedDdl.append(createDdl).append(';');
                if (includeFks && tgtDialect != DbmsDialect.SQLITE) {
                    for (PlannedForeignKey pfk : plannedFks) {
                        if (pfk.included()) {
                            ForeignKeyMetadata fkMeta = new ForeignKeyMetadata(
                                    pfk.name(), pfk.columns(), pfk.referencedTable(),
                                    pfk.referencedColumns(), pfk.onDelete(), pfk.onUpdate());
                            deferredFkDdls.add(tgtDialect.buildAddForeignKeyDdl(bp.targetTable(), fkMeta, warnings) + ";");
                        }
                    }
                }
            }

            String note = switch (action) {
                case "SKIP" -> "Target table exists — will be skipped";
                case "REPLACE" -> "Existing target table will be dropped and recreated";
                case "APPEND" -> "Rows will be appended to existing target table";
                case "TRUNCATE_AND_LOAD" -> "Existing target rows will be cleared before loading";
                case "CONFLICT" -> "Target table already exists";
                default -> null;
            };

            plannedTables.add(new PlannedTable(
                    bp.sourceTable(),
                    bp.targetTable(),
                    bp.tableType(),
                    action,
                    exists,
                    rowCount,
                    bp.primaryKeyColumns(),
                    plannedCols,
                    plannedFks,
                    plannedIndexes,
                    createDdl,
                    note));
        }

        if (!indexDdls.isEmpty()) {
            combinedDdl.append("\n\n-- Secondary Indexes\n").append(String.join("\n", indexDdls));
        }
        if (!deferredFkDdls.isEmpty()) {
            combinedDdl.append("\n\n-- Foreign Key Constraints\n").append(String.join("\n", deferredFkDdls));
        }

        MigrationPlan plan = new MigrationPlan(
                scope,
                mode,
                sourceDs,
                sourceProduct,
                srcDialect.name(),
                targetDs,
                targetProduct,
                tgtDialect.name(),
                ifExists,
                sourceAction,
                copyData,
                includeFks,
                includeIndexes,
                copyMetadata,
                updateRefs,
                batchSize,
                errors.isEmpty(),
                List.copyOf(errors),
                List.copyOf(warnings),
                List.copyOf(skippedViews),
                List.copyOf(plannedTables),
                plannedTables.size(),
                totalEstimatedRows,
                totalFks,
                totalIndexes,
                combinedDdl.toString());

        return new InternalPlan(
                plan, srcDialect, tgtDialect, orderedBlueprints,
                actionBySourceLower, plannedFksBySourceLower, rowCountBySourceLower,
                targetTableByLower, allSourceBaseTablesLower);
    }

    // ==================== Schema Blueprint Introspection ====================

    private TableBlueprint buildBlueprint(
            String datasourceId,
            DbmsDialect srcDialect,
            TableMetadata meta,
            String targetTable) throws SQLException {
        Map<String, int[]> precScaleByColLower = new HashMap<>();
        boolean sqliteSingleIntPk = false;
        List<IndexBlueprint> indexes = new ArrayList<>();

        try (Connection conn = catalog.getConnection(datasourceId)) {
            DatabaseMetaData dbMeta = conn.getMetaData();
            String catalogName = conn.getCatalog();

            // Capture DECIMAL precision & scale from JDBC metadata
            try (ResultSet rs = dbMeta.getColumns(catalogName, null, meta.tableName(), "%")) {
                while (rs.next()) {
                    String tbl = rs.getString("TABLE_NAME");
                    if (tbl != null && !tbl.equalsIgnoreCase(meta.tableName())) {
                        continue;
                    }
                    String colName = rs.getString("COLUMN_NAME");
                    if (colName != null) {
                        int size = rs.getInt("COLUMN_SIZE");
                        int digits = rs.getInt("DECIMAL_DIGITS");
                        boolean digitsNull = rs.wasNull();
                        precScaleByColLower.put(colName.toLowerCase(Locale.ROOT),
                                new int[]{size, digitsNull ? -1 : digits});
                    }
                }
            } catch (SQLException ignored) {
            }

            // SQLite treats INTEGER PRIMARY KEY (with or without AUTOINCREMENT) as auto-increment rowid alias
            if (srcDialect == DbmsDialect.SQLITE && meta.primaryKeyColumns().size() == 1) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT sql FROM sqlite_master WHERE type='table' AND lower(name)=lower(?)")) {
                    ps.setString(1, meta.tableName());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            String rawSql = rs.getString(1);
                            if (rawSql != null && rawSql.toUpperCase(Locale.ROOT).contains("AUTOINCREMENT")) {
                                sqliteSingleIntPk = true;
                            }
                        }
                    }
                } catch (SQLException ignored) {
                }
            }

            // Secondary indexes (excluding statistics, sqlite autoindexes, and PK duplicates)
            if (!"VIEW".equalsIgnoreCase(meta.tableType())) {
                indexes = readSecondaryIndexes(dbMeta, catalogName, meta, targetTable);
            }
        }

        List<ColumnBlueprint> columns = new ArrayList<>(meta.columns().size());
        for (ColumnMetadata col : meta.columns()) {
            DatasheetType dt = col.datasheetType() == null ? DatasheetType.STRING : col.datasheetType();
            int[] ps = precScaleByColLower.get(col.name().toLowerCase(Locale.ROOT));
            Integer precision = (ps != null && ps[0] > 0) ? ps[0] : col.maxLength();
            Integer scale = (ps != null && ps[1] >= 0) ? ps[1] : null;
            boolean isAutoInc = col.primaryKey()
                    && meta.primaryKeyColumns().size() == 1
                    && dt == DatasheetType.INTEGER
                    && (col.autoGenerated() || sqliteSingleIntPk);
            boolean isAutoUuid = col.primaryKey() && dt == DatasheetType.UUID && col.autoGenerated();
            columns.add(new ColumnBlueprint(
                    col.name(), dt, col.nativeType(), col.customType(),
                    col.primaryKey(), isAutoInc, isAutoUuid, col.nullable(),
                    col.maxLength(), precision, scale, col.defaultValue()));
        }

        return new TableBlueprint(
                meta.tableName(),
                targetTable,
                meta.tableType() == null ? "TABLE" : meta.tableType(),
                meta.primaryKeyColumns(),
                columns,
                meta.foreignKeys(),
                indexes);
    }

    private List<IndexBlueprint> readSecondaryIndexes(
            DatabaseMetaData dbMeta,
            String catalogName,
            TableMetadata meta,
            String targetTable) {
        Map<String, IndexAcc> byName = readIndexRows(dbMeta, catalogName, meta.tableName());
        if (byName.isEmpty() && catalogName != null) {
            byName = readIndexRows(dbMeta, null, meta.tableName());
        }
        Set<String> pkColsLower = new LinkedHashSet<>();
        for (String pk : meta.primaryKeyColumns()) {
            if (pk != null) {
                pkColsLower.add(pk.toLowerCase(Locale.ROOT));
            }
        }
        List<IndexBlueprint> out = new ArrayList<>();
        Set<String> usedNames = new HashSet<>();
        for (IndexAcc acc : byName.values()) {
            String lowerName = acc.name.toLowerCase(Locale.ROOT);
            if (lowerName.startsWith("sqlite_autoindex_")) {
                continue;
            }
            acc.entries.sort(Comparator.comparingInt(e -> e.pos));
            List<String> cols = acc.entries.stream().map(e -> e.colName).toList();
            if (cols.isEmpty()) {
                continue;
            }
            Set<String> idxColsLower = new LinkedHashSet<>();
            for (String c : cols) {
                idxColsLower.add(c.toLowerCase(Locale.ROOT));
            }
            if (acc.unique && idxColsLower.equals(pkColsLower)) {
                continue;
            }
            // Prefix index name with target table when renamed so same-DB copies don't collide
            String baseTargetName = meta.tableName().equalsIgnoreCase(targetTable)
                    ? acc.name
                    : "idx_" + targetTable + "_" + String.join("_", cols);
            String candidate = baseTargetName;
            int seq = 2;
            while (!usedNames.add(candidate.toLowerCase(Locale.ROOT))) {
                candidate = baseTargetName + "_" + (seq++);
            }
            out.add(new IndexBlueprint(acc.name, candidate, cols, acc.unique));
        }
        return out;
    }

    private static Map<String, IndexAcc> readIndexRows(
            DatabaseMetaData dbMeta,
            String catalogName,
            String tableName) {
        Map<String, IndexAcc> byName = new LinkedHashMap<>();
        try (ResultSet rs = dbMeta.getIndexInfo(catalogName, null, tableName, false, false)) {
            while (rs.next()) {
                if (rs.getShort("TYPE") == DatabaseMetaData.tableIndexStatistic) {
                    continue;
                }
                String idxName = rs.getString("INDEX_NAME");
                String colName = rs.getString("COLUMN_NAME");
                if (idxName == null || idxName.isBlank() || colName == null || colName.isBlank()) {
                    continue;
                }
                boolean unique = !rs.getBoolean("NON_UNIQUE");
                int pos = rs.getShort("ORDINAL_POSITION");
                IndexAcc acc = byName.computeIfAbsent(idxName.toLowerCase(Locale.ROOT), _ -> new IndexAcc(idxName, unique));
                acc.entries.add(new IndexColEntry(pos, colName));
            }
        } catch (SQLException ignored) {
            return Map.of();
        }
        return byName;
    }

    private static final class IndexAcc {
        final String name;
        final boolean unique;
        final List<IndexColEntry> entries = new ArrayList<>();

        IndexAcc(String name, boolean unique) {
            this.name = name;
            this.unique = unique;
        }
    }

    private record IndexColEntry(int pos, String colName) {
    }

    // ==================== Data Streaming ====================

    private record TransferOutcome(
            long rowsCopied,
            long expectedAfter,
            long targetRowsAfter,
            boolean countVerified,
            String note) {
    }

    private TransferOutcome transferTableData(
            String sourceDs,
            String targetDs,
            DbmsDialect srcDialect,
            DbmsDialect tgtDialect,
            TableBlueprint bp,
            String action,
            int batchSize,
            boolean includeFks,
            List<String> warnings) throws SQLException {
        List<ColumnBlueprint> copySrcCols;
        List<ColumnBlueprint> copyTgtCols;
        if ("APPEND".equals(action) || "TRUNCATE_AND_LOAD".equals(action)) {
            TableMetadata targetMeta = introspector.inspectTable(targetDs, bp.targetTable());
            Map<String, ColumnMetadata> targetByLower = new HashMap<>();
            for (ColumnMetadata tc : targetMeta.columns()) {
                targetByLower.put(tc.name().toLowerCase(Locale.ROOT), tc);
            }
            copySrcCols = new ArrayList<>();
            copyTgtCols = new ArrayList<>();
            for (ColumnBlueprint sc : bp.columns()) {
                ColumnMetadata tc = targetByLower.get(sc.name().toLowerCase(Locale.ROOT));
                if (tc != null) {
                    copySrcCols.add(sc);
                    copyTgtCols.add(new ColumnBlueprint(
                            tc.name(),
                            tc.datasheetType() == null ? sc.datasheetType() : tc.datasheetType(),
                            tc.nativeType(), tc.customType(), tc.primaryKey(),
                            sc.autoIncrement(), sc.autoGeneratedUuid(), tc.nullable(),
                            tc.maxLength(), sc.precision(), sc.scale(), tc.defaultValue()));
                }
            }
            if (copySrcCols.isEmpty()) {
                throw new IllegalStateException(
                        "No matching columns found between source '" + bp.sourceTable()
                                + "' and existing target '" + bp.targetTable() + "'.");
            }
        } else {
            copySrcCols = bp.columns();
            copyTgtCols = bp.columns();
        }

        String selectSql = "SELECT "
                + String.join(", ", copySrcCols.stream().map(c -> srcDialect.quoteIdentifier(c.name())).toList())
                + " FROM " + srcDialect.quoteIdentifier(bp.sourceTable());
        String insertSql = "INSERT INTO " + tgtDialect.quoteIdentifier(bp.targetTable())
                + " (" + String.join(", ", copyTgtCols.stream().map(c -> tgtDialect.quoteIdentifier(c.name())).toList()) + ")"
                + " VALUES (" + String.join(", ", copyTgtCols.stream().map(tgtDialect::insertPlaceholder).toList()) + ")";

        int autoIncIdx = -1;
        ColumnBlueprint autoIncCol = null;
        for (int i = 0; i < copyTgtCols.size(); i++) {
            ColumnBlueprint c = copyTgtCols.get(i);
            if (c.primaryKey() && c.autoIncrement() && c.datasheetType() == DatasheetType.INTEGER) {
                autoIncIdx = i;
                autoIncCol = c;
                break;
            }
        }

        long targetBefore = 0L;
        long rowsCopied = 0L;
        long maxAutoIncId = 0L;
        boolean identityInsertEnabled = false;
        String note = null;

        try (Connection srcConn = catalog.getConnection(sourceDs);
             Connection tgtConn = catalog.getConnection(targetDs)) {
            if (tgtDialect == DbmsDialect.SQLITE) {
                disableSqliteForeignKeys(tgtConn);
            }
            boolean prevAutoCommit = tgtConn.getAutoCommit();
            tgtConn.setAutoCommit(false);
            try {
                if ("TRUNCATE_AND_LOAD".equals(action)) {
                    try (Statement st = tgtConn.createStatement()) {
                        st.execute(tgtDialect.buildDeleteAllDdl(bp.targetTable()));
                    }
                } else if ("APPEND".equals(action)) {
                    targetBefore = countOnConnection(tgtConn, tgtDialect, bp.targetTable());
                }

                if (autoIncCol != null && tgtDialect.requiresIdentityInsertToggle()) {
                    try (Statement st = tgtConn.createStatement()) {
                        st.execute(tgtDialect.buildSetIdentityInsert(bp.targetTable(), true));
                        identityInsertEnabled = true;
                    }
                }

                try (PreparedStatement selPs = srcConn.prepareStatement(selectSql);
                     PreparedStatement insPs = tgtConn.prepareStatement(insertSql)) {
                    try {
                        selPs.setFetchSize(batchSize);
                    } catch (SQLException ignored) {
                        // SQLite JDBC may reject custom fetch size hints
                    }
                    try (ResultSet rs = selPs.executeQuery()) {
                        int pending = 0;
                        while (rs.next()) {
                            for (int i = 0; i < copySrcCols.size(); i++) {
                                Object val = srcDialect.readSourceValue(rs, i + 1, copySrcCols.get(i));
                                if (i == autoIncIdx && val instanceof Number n) {
                                    maxAutoIncId = Math.max(maxAutoIncId, n.longValue());
                                }
                                tgtDialect.bindTargetParameter(insPs, i + 1, copyTgtCols.get(i), val);
                            }
                            insPs.addBatch();
                            pending++;
                            rowsCopied++;
                            if (pending >= batchSize) {
                                insPs.executeBatch();
                                pending = 0;
                            }
                        }
                        if (pending > 0) {
                            insPs.executeBatch();
                        }
                    }
                }

                if (identityInsertEnabled) {
                    try (Statement st = tgtConn.createStatement()) {
                        st.execute(tgtDialect.buildSetIdentityInsert(bp.targetTable(), false));
                        identityInsertEnabled = false;
                    }
                }

                tgtConn.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    tgtConn.rollback();
                } catch (SQLException suppressed) {
                    e.addSuppressed(suppressed);
                }
                throw e;
            } finally {
                if (identityInsertEnabled) {
                    try (Statement st = tgtConn.createStatement()) {
                        st.execute(tgtDialect.buildSetIdentityInsert(bp.targetTable(), false));
                    } catch (SQLException ignored) {
                    }
                }
                try {
                    tgtConn.setAutoCommit(prevAutoCommit);
                } catch (SQLException ignored) {
                }
                if (tgtDialect == DbmsDialect.SQLITE) {
                    execPragmaQuietly(tgtConn, "PRAGMA foreign_keys = ON");
                }
            }

            if (autoIncCol != null && maxAutoIncId > 0) {
                try {
                    tgtDialect.resetIdentitySequence(tgtConn, bp.targetTable(), autoIncCol, maxAutoIncId);
                } catch (SQLException e) {
                    warnings.add("Could not reset identity sequence for '" + bp.targetTable()
                            + "." + autoIncCol.name() + "': " + e.getMessage());
                }
            }

            if (tgtDialect == DbmsDialect.SQLITE && includeFks) {
                checkSqliteForeignKeys(tgtConn, bp.targetTable(), warnings);
            }

            long targetAfter = countOnConnection(tgtConn, tgtDialect, bp.targetTable());
            long expectedAfter = "APPEND".equals(action) ? targetBefore + rowsCopied : rowsCopied;
            boolean verified = targetAfter == expectedAfter;
            if (copySrcCols.size() < bp.columns().size()) {
                note = "Mapped " + copySrcCols.size() + "/" + bp.columns().size() + " matching columns";
            }
            return new TransferOutcome(rowsCopied, expectedAfter, targetAfter, verified, note);
        }
    }

    private void checkSqliteForeignKeys(Connection tgtConn, String tableName, List<String> warnings) {
        String sql = "PRAGMA foreign_key_check(" + DbmsDialect.SQLITE.quoteIdentifier(tableName) + ")";
        try (Statement st = tgtConn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            int violations = 0;
            while (rs.next()) {
                violations++;
            }
            if (violations > 0) {
                warnings.add("SQLite foreign_key_check reported " + violations
                        + " violation(s) on target table '" + tableName + "'.");
            }
        } catch (SQLException ignored) {
        }
    }

    // ==================== Ordering, Rollback & Helpers ====================

    private List<TableBlueprint> topologicalSort(List<TableBlueprint> tables, List<String> warnings) {
        if (tables.size() <= 1) {
            return List.copyOf(tables);
        }
        Map<String, TableBlueprint> byLower = new LinkedHashMap<>();
        for (TableBlueprint bp : tables) {
            byLower.put(bp.sourceTable().toLowerCase(Locale.ROOT), bp);
        }

        Map<String, Set<String>> childrenOf = new HashMap<>();
        Map<String, Integer> inDegree = new HashMap<>();
        for (String key : byLower.keySet()) {
            childrenOf.put(key, new LinkedHashSet<>());
            inDegree.put(key, 0);
        }

        for (TableBlueprint bp : tables) {
            String child = bp.sourceTable().toLowerCase(Locale.ROOT);
            if (bp.foreignKeys() == null) {
                continue;
            }
            for (ForeignKeyMetadata fk : bp.foreignKeys()) {
                if (fk == null || fk.referencedTable() == null) {
                    continue;
                }
                String parent = fk.referencedTable().toLowerCase(Locale.ROOT);
                if (parent.equals(child) || !byLower.containsKey(parent)) {
                    continue;
                }
                if (childrenOf.get(parent).add(child)) {
                    inDegree.put(child, inDegree.get(child) + 1);
                }
            }
        }

        TreeSet<String> ready = new TreeSet<>();
        for (Map.Entry<String, Integer> e : inDegree.entrySet()) {
            if (e.getValue() == 0) {
                ready.add(e.getKey());
            }
        }

        List<TableBlueprint> ordered = new ArrayList<>(tables.size());
        Set<String> placed = new HashSet<>();
        while (!ready.isEmpty()) {
            String current = ready.pollFirst();
            placed.add(current);
            ordered.add(byLower.get(current));
            for (String child : childrenOf.get(current)) {
                int nextDeg = inDegree.get(child) - 1;
                inDegree.put(child, nextDeg);
                if (nextDeg == 0) {
                    ready.add(child);
                }
            }
        }

        if (ordered.size() < tables.size()) {
            List<String> cyclic = byLower.keySet().stream()
                    .filter(k -> !placed.contains(k))
                    .sorted()
                    .toList();
            for (String k : cyclic) {
                ordered.add(byLower.get(k));
            }
            if (warnings != null) {
                warnings.add("Detected circular foreign-key dependency involving: "
                        + String.join(", ", cyclic.stream().map(k -> byLower.get(k).sourceTable()).toList())
                        + ". Tables will still be migrated cleanly.");
            }
        }
        return ordered;
    }

    private List<String> orderTargetTablesForDrop(String targetDs, List<TableBlueprint> toReplace) {
        List<TableBlueprint> reversed = new ArrayList<>(toReplace);
        Collections.reverse(reversed);
        List<String> fallback = reversed.stream().map(TableBlueprint::targetTable).toList();
        try {
            List<TableBlueprint> targetAsSrc = new ArrayList<>();
            for (TableBlueprint bp : toReplace) {
                try {
                    TableMetadata tm = introspector.inspectTable(targetDs, bp.targetTable());
                    targetAsSrc.add(new TableBlueprint(
                            tm.tableName(), tm.tableName(), tm.tableType(),
                            tm.primaryKeyColumns(), List.of(), tm.foreignKeys(), List.of()));
                } catch (Exception ignored) {
                }
            }
            if (targetAsSrc.size() == toReplace.size()) {
                List<TableBlueprint> ordered = new ArrayList<>(topologicalSort(targetAsSrc, null));
                Collections.reverse(ordered);
                return ordered.stream().map(TableBlueprint::sourceTable).toList();
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private void rollbackNewlyCreatedTables(String targetDs, DbmsDialect tgtDialect, List<String> createdTables) {
        if (createdTables.isEmpty()) {
            return;
        }
        Deque<String> stack = new ArrayDeque<>(createdTables);
        try (Connection tgtConn = catalog.getConnection(targetDs)) {
            if (tgtDialect == DbmsDialect.SQLITE) {
                execPragmaQuietly(tgtConn, "PRAGMA foreign_keys = OFF");
            }
            try (Statement st = tgtConn.createStatement()) {
                while (!stack.isEmpty()) {
                    String tbl = stack.removeLast();
                    try {
                        st.execute(tgtDialect.buildDropTableDdl(tbl));
                    } catch (SQLException e) {
                        log.warn("Rollback could not drop table '{}' on '{}': {}", tbl, targetDs, e.getMessage());
                    }
                }
            } finally {
                if (tgtDialect == DbmsDialect.SQLITE) {
                    execPragmaQuietly(tgtConn, "PRAGMA foreign_keys = ON");
                }
            }
        } catch (SQLException e) {
            log.warn("Rollback failed acquiring connection to '{}': {}", targetDs, e.getMessage());
        }
    }

    private Map<String, Integer> migrateReferences(
            String sourceDs,
            String targetDs,
            Map<String, String> migratedTableMapLower,
            boolean wholeDatabase) {
        int views = DatasourceRenameSupport.migrateDerivedTableReferences(
                derivedCatalog, sourceDs, targetDs, migratedTableMapLower, wholeDatabase);
        int updates = DatasourceRenameSupport.migrateUpdateTableReferences(
                updateCatalog, sourceDs, targetDs, migratedTableMapLower, wholeDatabase);
        int forms = formService == null ? 0
                : formService.migrateTableReferences(sourceDs, targetDs, migratedTableMapLower, wholeDatabase);
        int reports = reportService == null ? 0
                : reportService.migrateTableReferences(sourceDs, targetDs, migratedTableMapLower, wholeDatabase);
        int hooks = hookRegistry == null ? 0
                : hookRegistry.migrateTableReferences(sourceDs, targetDs, migratedTableMapLower, wholeDatabase);
        int lookups = lookupRegistry == null ? 0
                : lookupRegistry.migrateTableReferences(sourceDs, targetDs, migratedTableMapLower, wholeDatabase);
        int endpoints = endpointRegistry == null ? 0
                : endpointRegistry.migrateTableReferences(sourceDs, targetDs, migratedTableMapLower, wholeDatabase);
        int gitManifests = DatasourceRenameSupport.migrateGitEndpointTableReferences(
                gitManager, manifestLoader, sourceDs, targetDs, migratedTableMapLower, wholeDatabase);
        int exposed = exposedResourceService == null ? 0
                : exposedResourceService.migrateTableReferences(sourceDs, targetDs, migratedTableMapLower, wholeDatabase);
        int total = views + updates + forms + reports + hooks + lookups + endpoints + gitManifests + exposed;

        Map<String, Integer> out = new LinkedHashMap<>();
        out.put("views", views);
        out.put("updates", updates);
        out.put("forms", forms);
        out.put("reports", reports);
        out.put("hooks", hooks);
        out.put("lookups", lookups);
        out.put("endpoints", endpoints);
        out.put("gitEndpointManifests", gitManifests);
        out.put("exposedResources", exposed);
        out.put("total", total);
        return out;
    }

    private static Map<String, Integer> emptyRefBreakdown() {
        Map<String, Integer> out = new LinkedHashMap<>();
        out.put("views", 0);
        out.put("updates", 0);
        out.put("forms", 0);
        out.put("reports", 0);
        out.put("hooks", 0);
        out.put("lookups", 0);
        out.put("endpoints", 0);
        out.put("gitEndpointManifests", 0);
        out.put("exposedResources", 0);
        out.put("total", 0);
        return out;
    }

    private void updateIncludedTablesOnAdd(String targetDs, List<String> createdTables) {
        if (createdTables.isEmpty()) {
            return;
        }
        DatasourceConfig cfg = catalog.getConfig(targetDs);
        if (cfg.effectiveAutoIncludeTables()) {
            return;
        }
        List<String> next = new ArrayList<>(cfg.includedTables());
        boolean changed = false;
        for (String tbl : createdTables) {
            if (next.stream().noneMatch(existing -> existing.equalsIgnoreCase(tbl))) {
                next.add(tbl);
                changed = true;
            }
        }
        if (changed) {
            catalog.register(cfg.withTableSelection(false, next));
        }
    }

    private void removeIncludedTablesOnDrop(String sourceDs, List<String> droppedTables) {
        if (droppedTables.isEmpty()) {
            return;
        }
        DatasourceConfig cfg = catalog.getConfig(sourceDs);
        if (cfg.effectiveAutoIncludeTables()) {
            return;
        }
        Set<String> droppedLower = new HashSet<>();
        for (String t : droppedTables) {
            droppedLower.add(t.toLowerCase(Locale.ROOT));
        }
        List<String> next = cfg.includedTables().stream()
                .filter(t -> !droppedLower.contains(t.toLowerCase(Locale.ROOT)))
                .toList();
        catalog.register(cfg.withTableSelection(false, next));
    }

    private void publishEvents(
            String sourceDs,
            String targetDs,
            List<TableBlueprint> processed,
            List<String> newlyCreated,
            boolean droppedAnySource,
            boolean sourceDisconnected) {
        if (eventBus == null) {
            return;
        }
        if (!newlyCreated.isEmpty()) {
            eventBus.publish("SCHEMA_CREATED", targetDs, newlyCreated.size() == 1 ? newlyCreated.getFirst() : null);
        } else if (!processed.isEmpty()) {
            eventBus.publish("SCHEMA_ALTERED", targetDs, processed.size() == 1 ? processed.getFirst().targetTable() : null);
        }
        if (droppedAnySource) {
            eventBus.publish("SCHEMA_DROPPED", sourceDs, null);
        }
        if (sourceDisconnected) {
            eventBus.publish("DATASOURCE_REMOVED", sourceDs, null);
        }
    }

    private TableMetadata enrichTableMeta(TableMetadata meta) {
        return typeService != null ? typeService.enrichSchema(meta) : meta;
    }

    private long queryRowCount(String datasourceId, DbmsDialect dialect, String tableName, List<String> warnings) {
        try (Connection conn = catalog.getConnection(datasourceId)) {
            return countOnConnection(conn, dialect, tableName);
        } catch (SQLException e) {
            if (warnings != null) {
                warnings.add("Could not count rows in '" + datasourceId + "." + tableName + "': " + e.getMessage());
            }
            return 0L;
        }
    }

    private static long countOnConnection(Connection conn, DbmsDialect dialect, String tableName) throws SQLException {
        String sql = "SELECT COUNT(*) FROM " + dialect.quoteIdentifier(tableName);
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private static TableBlueprint applyIncludedFks(TableBlueprint bp, List<PlannedForeignKey> plannedFks) {
        if (plannedFks == null) {
            return bp;
        }
        List<ForeignKeyMetadata> included = plannedFks.stream()
                .filter(PlannedForeignKey::included)
                .map(pfk -> new ForeignKeyMetadata(
                        pfk.name(), pfk.columns(), pfk.referencedTable(),
                        pfk.referencedColumns(), pfk.onDelete(), pfk.onUpdate()))
                .toList();
        return new TableBlueprint(
                bp.sourceTable(), bp.targetTable(), bp.tableType(),
                bp.primaryKeyColumns(), bp.columns(), included, bp.indexes());
    }

    private static Set<String> collectKeyColumnsLower(TableBlueprint bp) {
        Set<String> out = new HashSet<>();
        if (bp.primaryKeyColumns() != null) {
            for (String pk : bp.primaryKeyColumns()) {
                if (pk != null) {
                    out.add(pk.toLowerCase(Locale.ROOT));
                }
            }
        }
        if (bp.indexes() != null) {
            for (IndexBlueprint idx : bp.indexes()) {
                if (idx.unique()) {
                    for (String c : idx.columns()) {
                        if (c != null) {
                            out.add(c.toLowerCase(Locale.ROOT));
                        }
                    }
                }
            }
        }
        return out;
    }

    private String safeProductName(String datasourceId) {
        try {
            return catalog.getDatabaseProduct(datasourceId);
        } catch (Exception e) {
            return "Unknown";
        }
    }

    private static void validateTargetTableName(String tableName, List<String> errors) {
        if (tableName == null || tableName.isBlank() || tableName.indexOf('\0') >= 0) {
            errors.add("Invalid target table name: '" + tableName + "'.");
        }
    }

    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.trim();
    }

    private static void disableSqliteForeignKeys(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys = OFF");
        }
    }

    private static void execPragmaQuietly(Connection conn, String sql) {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        } catch (SQLException ignored) {
        }
    }

    private Object lockFor(String datasourceId) {
        return locks.computeIfAbsent(datasourceId.toLowerCase(Locale.ROOT), _ -> new Object());
    }
}
