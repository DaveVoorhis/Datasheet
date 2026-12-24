package org.reldb.datasheet.migrator;

import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.catalog.ForeignKeySpec;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.catalog.SqlObjectService;
import org.reldb.datasheet.catalog.SqlViewMetadata;
import org.reldb.datasheet.derived.DerivedDataService;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.derived.ViewParameterSupport;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.file.FileDataService;
import org.reldb.datasheet.file.FileDatasourceCatalog;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.file.FileDatasourceFormat;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.lookup.LookupRegistry;
import org.reldb.datasheet.migration.LiquibaseMigrationService;
import org.reldb.datasheet.migrator.DbmsDialect.ColumnBlueprint;
import org.reldb.datasheet.migrator.DbmsDialect.IndexBlueprint;
import org.reldb.datasheet.migrator.DbmsDialect.TableBlueprint;
import org.reldb.datasheet.migrator.MigrationPlan.PlannedColumn;
import org.reldb.datasheet.migrator.MigrationPlan.PlannedForeignKey;
import org.reldb.datasheet.migrator.MigrationPlan.PlannedIndex;
import org.reldb.datasheet.migrator.MigrationPlan.PlannedTable;
import org.reldb.datasheet.migrator.MigrationPlan.PlannedView;
import org.reldb.datasheet.migrator.MigrationRequest.ColumnOverride;
import org.reldb.datasheet.migrator.MigrationRequest.NewDatasheetViewSpec;
import org.reldb.datasheet.migrator.MigrationRequest.NewFileTargetSpec;
import org.reldb.datasheet.migrator.MigrationRequest.NewSqlDatabaseSpec;
import org.reldb.datasheet.migrator.MigrationResult.TableMigrationResult;
import org.reldb.datasheet.migrator.MigrationResult.ViewMigrationResult;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.report.ReportService;
import org.reldb.datasheet.resource.ExposedResourceService;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.store.DatasourceRenameSupport;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.update.UpdateCatalog;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.sdk.TableMetadata;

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
import java.util.function.BiConsumer;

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

    @Setter private volatile BiConsumer<String, String> onDefaultDatasourceRenamed;
    @Setter private volatile Runnable onPersist;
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
    @Setter private volatile LiquibaseMigrationService migrationService;
    @Setter private volatile SqlObjectService sqlObjectService;
    @Setter private volatile DataProviderRegistry providerRegistry;
    @Setter private volatile DerivedDataService derivedDataService;
    @Setter private volatile FileDatasourceCatalog fileCatalog;
    @Setter private volatile FileDataService fileDataService;

    public DatabaseMigratorService(DatasourceCatalog catalog, SchemaIntrospector introspector) {
        this.catalog = Objects.requireNonNull(catalog, "catalog must not be null");
        this.introspector = Objects.requireNonNull(introspector, "introspector must not be null");
    }

    private record InternalPlan(
            MigrationPlan publicPlan,
            DbmsDialect sourceDialect,
            DbmsDialect targetDialect,
            boolean sourceIsSql,
            String sourceKind,
            String targetKind,
            String resolvedSourceDs,
            String resolvedSourceTable,
            List<TableBlueprint> orderedBlueprints,
            Map<String, List<ColumnBlueprint>> sourceColsBySourceLower,
            Map<String, String> actionBySourceLower,
            Map<String, List<PlannedForeignKey>> plannedFksBySourceLower,
            Map<String, Long> rowCountBySourceLower,
            Map<String, String> targetTableByLower,
            Set<String> allSourceBaseTablesLower,
            List<PlannedView> plannedViews,
            DatasourceConfig pendingNewSqlDb,
            FileDatasourceConfig pendingNewFileCfg,
            DerivedDatasourceConfig pendingNewDatasheetView) {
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
        String targetKind = rawRequest.normalizedTargetKind();
        String targetDs = resolveLockTargetId(rawRequest, targetKind, sourceDs);

        // Lock datasources in deterministic alphabetical order to prevent deadlocks
        String firstKey = sourceDs.compareToIgnoreCase(targetDs) <= 0 ? sourceDs : targetDs;
        String secondKey = sourceDs.compareToIgnoreCase(targetDs) <= 0 ? targetDs : sourceDs;
        synchronized (lockFor(firstKey)) {
            synchronized (lockFor(secondKey)) {
                return executeLocked(rawRequest);
            }
        }
    }

    private static String resolveLockTargetId(MigrationRequest req, String targetKind, String sourceDs) {
        if (MigrationRequest.TARGET_NEW_SQL_DATABASE.equals(targetKind)) {
            return (req.newSqlDatabase() != null && req.newSqlDatabase().id() != null && !req.newSqlDatabase().id().isBlank())
                    ? req.newSqlDatabase().id().trim()
                    : (req.targetDatasourceId() != null && !req.targetDatasourceId().isBlank()
                            ? req.targetDatasourceId().trim() : "__new_db__");
        }
        if (MigrationRequest.TARGET_FILE_DATASOURCE.equals(targetKind)) {
            return (req.newFileTarget() != null && req.newFileTarget().id() != null && !req.newFileTarget().id().isBlank())
                    ? "file:" + req.newFileTarget().id().trim()
                    : "__new_file__";
        }
        if (MigrationRequest.TARGET_DATASHEET_VIEW.equals(targetKind)) {
            return DerivedDatasourceConfig.DATASOURCE_ID;
        }
        return (req.targetDatasourceId() != null && !req.targetDatasourceId().isBlank())
                ? req.targetDatasourceId().trim()
                : sourceDs;
    }

    private MigrationResult executeLocked(MigrationRequest rawRequest)
            throws SQLException {
        Instant started = Instant.now();
        InternalPlan internal = buildInternalPlan(rawRequest);
        MigrationPlan plan = internal.publicPlan();

        if (!plan.canExecute()) {
            String msg = String.join("; ", plan.errors());
            boolean conflictOrReadOnly = plan.tables().stream().anyMatch(t -> "CONFLICT".equals(t.action()))
                    || plan.views().stream().anyMatch(v -> "CONFLICT".equals(v.action()))
                    || plan.errors().stream().anyMatch(e -> e.toLowerCase(Locale.ROOT).contains("already exists")
                            || e.toLowerCase(Locale.ROOT).contains("read-only"));
            if (conflictOrReadOnly) {
                throw new IllegalStateException("Migration blocked: " + msg);
            }
            throw new IllegalArgumentException("Migration plan is invalid: " + msg);
        }

        return switch (internal.targetKind()) {
            case MigrationRequest.TARGET_FILE_DATASOURCE -> executeToFileTarget(rawRequest, internal, started);
            case MigrationRequest.TARGET_SQL_VIEW -> executeToSqlViewTarget(rawRequest, internal, started);
            case MigrationRequest.TARGET_DATASHEET_VIEW -> executeToDatasheetViewTarget(rawRequest, internal, started);
            default -> executeToSqlTarget(rawRequest, internal, started);
        };
    }

    private MigrationResult executeToSqlTarget(MigrationRequest rawRequest, InternalPlan internal, Instant started)
            throws SQLException {
        MigrationPlan plan = internal.publicPlan();
        String sourceDs = internal.resolvedSourceDs();
        String targetDs = plan.targetDatasourceId();
        boolean isNewSqlDb = MigrationRequest.TARGET_NEW_SQL_DATABASE.equals(internal.targetKind());
        boolean registeredNewDb = false;

        if (isNewSqlDb) {
            if (internal.pendingNewSqlDb() == null) {
                throw new IllegalArgumentException("newSqlDatabase specification is required");
            }
            catalog.register(internal.pendingNewSqlDb());
            registeredNewDb = true;
            targetDs = internal.pendingNewSqlDb().id();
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
        List<String> liquibaseChangeSetIds = new ArrayList<>();
        Map<String, TableMigrationResult> resultBySourceLower = new LinkedHashMap<>();
        List<ViewMigrationResult> viewResults = new ArrayList<>();
        int tablesMigrated = 0;
        int tablesSkipped = 0;
        long totalRowsCopied = 0L;
        int totalFksCreated = 0;
        int totalIndexesCreated = 0;
        int viewsMigrated = 0;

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

        // Phases 1–3: Target schema prep (via Liquibase), streaming row transfer, indexes & deferred FKs (via Liquibase)
        try {
            if (!toReplace.isEmpty()) {
                List<String> replaceTargetOrder = orderTargetTablesForDrop(targetDs, toReplace);
                if (migrationService != null) {
                    liquibaseChangeSetIds.addAll(migrationService.dropTablesForMigrator(targetDs, replaceTargetOrder));
                } else {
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
            }

            if (!toCreateOrReplace.isEmpty()) {
                boolean inlineFks = includeFks && tgtDialect == DbmsDialect.SQLITE;
                List<TableBlueprint> createBps = toCreateOrReplace.stream()
                        .map(bp -> applyIncludedFks(bp,
                                internal.plannedFksBySourceLower().get(bp.sourceTable().toLowerCase(Locale.ROOT))))
                        .toList();
                if (migrationService != null) {
                    liquibaseChangeSetIds.addAll(migrationService.createTablesFromBlueprints(
                            targetDs, tgtDialect, srcDialect, createBps, inlineFks));
                } else {
                    try (Connection tgtConn = catalog.getConnection(targetDs);
                         Statement st = tgtConn.createStatement()) {
                        for (TableBlueprint bp : createBps) {
                            st.execute(tgtDialect.buildCreateTableDdl(bp, inlineFks, srcDialect, typeService, null));
                        }
                    }
                }
                for (TableBlueprint bp : toCreateOrReplace) {
                    newlyCreatedTables.add(bp.targetTable());
                    if (inlineFks) {
                        int fkCount = (int) internal.plannedFksBySourceLower()
                                .getOrDefault(bp.sourceTable().toLowerCase(Locale.ROOT), List.of())
                                .stream().filter(PlannedForeignKey::included).count();
                        totalFksCreated += fkCount;
                    }
                }
            }

            // Phase 2: Streaming batched row transfer (SQL or non-SQL provider)
            for (TableBlueprint bp : toProcess) {
                String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
                String action = internal.actionBySourceLower().getOrDefault(srcLower, "CREATE");
                long srcCount = internal.rowCountBySourceLower().getOrDefault(srcLower, 0L);
                long rowsCopied = 0L;
                long targetAfter;
                boolean countVerified = true;
                String note;

                List<ColumnBlueprint> srcCols = internal.sourceColsBySourceLower()
                        .getOrDefault(srcLower, bp.columns());

                if (copyData) {
                    TransferOutcome outcome = internal.sourceIsSql()
                            ? transferTableData(
                                    sourceDs, targetDs, srcDialect, tgtDialect, bp, srcCols, action, batchSize, includeFks, warnings)
                            : transferProviderData(
                                    sourceDs, targetDs, tgtDialect, bp, srcCols, rawRequest.effectiveSourceParams(),
                                    action, batchSize, includeFks, warnings);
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

            // Phase 3: Secondary indexes and deferred foreign keys via Liquibase
            if (includeIndexes && !toCreateOrReplace.isEmpty()) {
                List<Map.Entry<String, IndexBlueprint>> allIdxEntries = new ArrayList<>();
                for (TableBlueprint bp : toCreateOrReplace) {
                    if (bp.indexes() != null) {
                        for (IndexBlueprint idx : bp.indexes()) {
                            allIdxEntries.add(Map.entry(bp.targetTable(), idx));
                        }
                    }
                }
                if (!allIdxEntries.isEmpty()) {
                    List<Map.Entry<String, IndexBlueprint>> succeeded = new ArrayList<>();
                    if (migrationService != null) {
                        try {
                            liquibaseChangeSetIds.addAll(
                                    migrationService.createIndexesFromBlueprints(targetDs, allIdxEntries));
                            succeeded.addAll(allIdxEntries);
                        } catch (SQLException batchEx) {
                            // Fall back to per-index creation so a single unsupported index becomes a warning
                            for (Map.Entry<String, IndexBlueprint> entry : allIdxEntries) {
                                try {
                                    liquibaseChangeSetIds.addAll(
                                            migrationService.createIndexesFromBlueprints(targetDs, List.of(entry)));
                                    succeeded.add(entry);
                                } catch (SQLException e) {
                                    warnings.add("Skipped index '" + entry.getValue().targetName() + "' on '"
                                            + entry.getKey() + "': " + e.getMessage());
                                }
                            }
                        }
                    } else {
                        try (Connection tgtConn = catalog.getConnection(targetDs);
                             Statement st = tgtConn.createStatement()) {
                            for (Map.Entry<String, IndexBlueprint> entry : allIdxEntries) {
                                try {
                                    st.execute(tgtDialect.buildCreateIndexDdl(entry.getKey(), entry.getValue()));
                                    succeeded.add(entry);
                                } catch (SQLException e) {
                                    warnings.add("Skipped index '" + entry.getValue().targetName() + "' on '"
                                            + entry.getKey() + "': " + e.getMessage());
                                }
                            }
                        }
                    }
                    Map<String, Integer> createdByTarget = new HashMap<>();
                    for (Map.Entry<String, IndexBlueprint> entry : succeeded) {
                        createdByTarget.merge(entry.getKey().toLowerCase(Locale.ROOT), 1, Integer::sum);
                        totalIndexesCreated++;
                    }
                    for (TableBlueprint bp : toCreateOrReplace) {
                        int c = createdByTarget.getOrDefault(bp.targetTable().toLowerCase(Locale.ROOT), 0);
                        if (c > 0) {
                            String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
                            TableMigrationResult prev = resultBySourceLower.get(srcLower);
                            if (prev != null) {
                                resultBySourceLower.put(srcLower, new TableMigrationResult(
                                        prev.sourceTable(), prev.targetTable(), prev.action(),
                                        prev.sourceRows(), prev.rowsCopied(), prev.targetRowsAfter(),
                                        prev.countVerified(), prev.foreignKeysCreated(), c,
                                        prev.sourceDropped(), prev.note()));
                            }
                        }
                    }
                }
            }

            if (includeFks && tgtDialect != DbmsDialect.SQLITE && !toCreateOrReplace.isEmpty()) {
                List<Map.Entry<String, ForeignKeySpec>> fkEntries = new ArrayList<>();
                Map<String, Integer> fkCountByTarget = new HashMap<>();
                for (TableBlueprint bp : toCreateOrReplace) {
                    String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
                    List<PlannedForeignKey> fks = internal.plannedFksBySourceLower().getOrDefault(srcLower, List.of());
                    for (PlannedForeignKey pfk : fks) {
                        if (!pfk.included()) {
                            continue;
                        }
                        fkEntries.add(Map.entry(bp.targetTable(), new ForeignKeySpec(
                                pfk.name(), pfk.columns(), pfk.referencedTable(),
                                pfk.referencedColumns(), pfk.onDelete(), pfk.onUpdate())));
                        fkCountByTarget.merge(bp.targetTable().toLowerCase(Locale.ROOT), 1, Integer::sum);
                        totalFksCreated++;
                    }
                }
                if (!fkEntries.isEmpty()) {
                    if (migrationService != null) {
                        liquibaseChangeSetIds.addAll(migrationService.addForeignKeysFromMigrator(targetDs, fkEntries));
                    } else {
                        try (Connection tgtConn = catalog.getConnection(targetDs);
                             Statement st = tgtConn.createStatement()) {
                            for (Map.Entry<String, ForeignKeySpec> entry : fkEntries) {
                                ForeignKeySpec spec = entry.getValue();
                                ForeignKeyMetadata fkMeta = new ForeignKeyMetadata(
                                        spec.name(), spec.columns(), spec.referencedTable(),
                                        spec.referencedColumns(), spec.onDelete(), spec.onUpdate());
                                st.execute(tgtDialect.buildAddForeignKeyDdl(entry.getKey(), fkMeta, null));
                            }
                        }
                    }
                    for (TableBlueprint bp : toCreateOrReplace) {
                        int c = fkCountByTarget.getOrDefault(bp.targetTable().toLowerCase(Locale.ROOT), 0);
                        if (c > 0) {
                            String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
                            TableMigrationResult prev = resultBySourceLower.get(srcLower);
                            if (prev != null) {
                                resultBySourceLower.put(srcLower, new TableMigrationResult(
                                        prev.sourceTable(), prev.targetTable(), prev.action(),
                                        prev.sourceRows(), prev.rowsCopied(), prev.targetRowsAfter(),
                                        prev.countVerified(), c, prev.indexesCreated(),
                                        prev.sourceDropped(), prev.note()));
                            }
                        }
                    }
                }
            }

            // Phase 3b: Optional SQL Views (when includeSqlViews=true)
            if (internal.plannedViews() != null && !internal.plannedViews().isEmpty() && migrationService != null) {
                for (PlannedView pv : internal.plannedViews()) {
                    if ("SKIP".equals(pv.action())) {
                        viewResults.add(new ViewMigrationResult(
                                pv.viewName(), pv.targetViewName(), "SKIP", pv.note()));
                        continue;
                    }
                    try {
                        boolean replace = "REPLACE".equals(pv.action());
                        String csId = migrationService.createView(targetDs, pv.targetViewName(), pv.selectSql(), replace);
                        liquibaseChangeSetIds.add(csId);
                        viewsMigrated++;
                        viewResults.add(new ViewMigrationResult(
                                pv.viewName(), pv.targetViewName(), pv.action(), pv.note()));
                    } catch (SQLException | RuntimeException e) {
                        warnings.add("Failed migrating SQL view '" + pv.viewName() + "': " + e.getMessage());
                        viewResults.add(new ViewMigrationResult(
                                pv.viewName(), pv.targetViewName(), "FAILED", e.getMessage()));
                    }
                }
            }
        } catch (SQLException | RuntimeException ex) {
            rollbackNewlyCreatedTables(targetDs, tgtDialect, newlyCreatedTables);
            if (migrationService != null && !liquibaseChangeSetIds.isEmpty()) {
                migrationService.rollbackChangeSets(targetDs, liquibaseChangeSetIds);
            }
            if (registeredNewDb) {
                catalog.unregister(targetDs);
            }
            throw ex;
        }

        // Ensure target includedTables lists any newly created tables/views when autoIncludeTables=false
        List<String> createdObjectNames = new ArrayList<>(newlyCreatedTables);
        for (ViewMigrationResult vr : viewResults) {
            if (!"SKIP".equals(vr.action()) && !"FAILED".equals(vr.action())) {
                createdObjectNames.add(vr.targetView());
            }
        }
        updateIncludedTablesOnAdd(targetDs, createdObjectNames);

        // Build migrated table map (sourceLower -> targetTableName) for non-skipped tables
        Map<String, String> migratedTableMapLower = new LinkedHashMap<>();
        for (TableBlueprint bp : toProcess) {
            migratedTableMapLower.put(bp.sourceTable().toLowerCase(Locale.ROOT), bp.targetTable());
        }

        // Phase 4: Copy Datasheet metadata (custom types, UUID auto-gen, manual column lookups)
        int customTypesCopied = 0;
        int autoGenCopied = 0;
        int lookupsCopied = 0;
        if (copyMetadata && internal.sourceIsSql() && !toProcess.isEmpty()) {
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

        // Phase 5: Reference rewriting & source cleanup (MIGRATE mode only, SQL sources)
        Map<String, Integer> updatedReferences = emptyRefBreakdown();
        int sourceTablesDropped = 0;
        boolean sourceDisconnected = false;

        if (isMigrate && internal.sourceIsSql() && !toProcess.isEmpty()) {
            boolean allBaseTablesMigrated = isWholeDbScope
                    && !internal.allSourceBaseTablesLower().isEmpty()
                    && migratedTableMapLower.keySet().containsAll(internal.allSourceBaseTablesLower());

            if (plan.updateReferences()) {
                updatedReferences = migrateReferences(sourceDs, targetDs, migratedTableMapLower, allBaseTablesMigrated);
            }

            if (rawRequest.dropsSourceTables()) {
                List<TableBlueprint> dropOrder = new ArrayList<>(toProcess);
                Collections.reverse(dropOrder);
                List<String> dropNames = dropOrder.stream().map(TableBlueprint::sourceTable).toList();
                if (migrationService != null) {
                    migrationService.dropTablesForMigrator(sourceDs, dropNames);
                } else {
                    try (Connection srcConn = catalog.getConnection(sourceDs);
                         Statement st = srcConn.createStatement()) {
                        for (String name : dropNames) {
                            st.execute(srcDialect.buildDropTableDdl(name));
                        }
                    }
                }
                for (TableBlueprint bp : dropOrder) {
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
                removeIncludedTablesOnDrop(sourceDs, dropNames);
            }

            if (rawRequest.disconnectsSource()) {
                if (catalog.unregister(sourceDs)) {
                    sourceDisconnected = true;
                    BiConsumer<String, String> renamedCb = this.onDefaultDatasourceRenamed;
                    if (renamedCb != null) {
                        renamedCb.accept(sourceDs, targetDs);
                    }
                }
            }
        }

        // Phase 6: Persist manifest & publish grid change events
        Runnable persistCb = this.onPersist;
        if (persistCb != null) {
            persistCb.run();
        }
        publishEvents(sourceDs, targetDs, toProcess, createdObjectNames, sourceTablesDropped > 0, sourceDisconnected);

        Instant finished = Instant.now();
        long durationMs = Duration.between(started, finished).toMillis();
        String status = warnings.isEmpty() ? "COMPLETED" : "COMPLETED_WITH_WARNINGS";

        log.info("Migration {} {} ({} -> {} [{}]): {} migrated, {} skipped, {} views, {} rows, {} FKs, {} indexes, {} Liquibase changeSet(s), {}ms",
                plan.mode(), plan.scope(), sourceDs, targetDs, internal.targetKind(),
                tablesMigrated, tablesSkipped, viewsMigrated, totalRowsCopied,
                totalFksCreated, totalIndexesCreated, liquibaseChangeSetIds.size(), durationMs);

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
                plan.ddlScript(),
                internal.sourceKind(),
                internal.targetKind(),
                List.copyOf(liquibaseChangeSetIds),
                viewsMigrated,
                List.copyOf(viewResults),
                isNewSqlDb ? targetDs : null,
                isNewSqlDb ? MigrationRequest.TARGET_NEW_SQL_DATABASE : MigrationRequest.TARGET_SQL_TABLE);
    }

    // ==================== Non-SQL Target Executors ====================

    private MigrationResult executeToFileTarget(MigrationRequest rawRequest, InternalPlan internal, Instant started)
            throws SQLException {
        if (fileDataService == null || fileCatalog == null) {
            throw new IllegalStateException("File datasource services are not configured on DatabaseMigratorService");
        }
        FileDatasourceConfig fileCfg = internal.pendingNewFileCfg();
        if (fileCfg == null) {
            throw new IllegalArgumentException("newFileTarget specification is required");
        }
        MigrationPlan plan = internal.publicPlan();
        String sourceDs = internal.resolvedSourceDs();
        List<String> warnings = new ArrayList<>(plan.warnings());
        List<FileDataService.TableExportData> exports = new ArrayList<>();
        List<TableMigrationResult> tableResults = new ArrayList<>();
        long totalRows = 0L;

        for (TableBlueprint bp : internal.orderedBlueprints()) {
            String srcLower = bp.sourceTable().toLowerCase(Locale.ROOT);
            String action = internal.actionBySourceLower().getOrDefault(srcLower, "CREATE");
            if ("SKIP".equals(action)) {
                continue;
            }
            List<ColumnBlueprint> srcCols = internal.sourceColsBySourceLower().getOrDefault(srcLower, bp.columns());
            List<String> targetColNames = bp.columns().stream().map(ColumnBlueprint::name).toList();
            List<Map<String, Object>> rows = readAllRowsFromSource(
                    sourceDs, internal.sourceIsSql(), internal.sourceDialect(),
                    bp.sourceTable(), srcCols, bp.columns(), rawRequest.effectiveSourceParams(),
                    plan.batchSize());
            exports.add(new FileDataService.TableExportData(bp.targetTable(), targetColNames, rows));
            totalRows += rows.size();
            tableResults.add(new TableMigrationResult(
                    bp.sourceTable(), bp.targetTable(), "CREATE",
                    rows.size(), rows.size(), rows.size(), true, 0, 0, false,
                    "Exported to " + fileCfg.fullDatasourceId()));
        }

        try {
            fileDataService.writeNewFileFromTables(fileCfg, exports);
        } catch (Exception e) {
            throw new SQLException("Failed writing file target '" + fileCfg.filePath() + "': " + e.getMessage(), e);
        }
        fileCatalog.register(fileCfg);

        Map<String, Integer> updatedReferences = emptyRefBreakdown();
        if (MigrationRequest.MODE_MIGRATE.equals(plan.mode()) && plan.updateReferences()) {
            Map<String, String> migratedMap = new LinkedHashMap<>();
            for (TableBlueprint bp : internal.orderedBlueprints()) {
                migratedMap.put(bp.sourceTable().toLowerCase(Locale.ROOT), bp.targetTable());
            }
            updatedReferences = migrateReferences(sourceDs, fileCfg.fullDatasourceId(), migratedMap,
                    MigrationRequest.SCOPE_DATABASE.equals(plan.scope()));
        }

        Runnable persistCb = this.onPersist;
        if (persistCb != null) {
            persistCb.run();
        }
        if (eventBus != null) {
            eventBus.publish("SCHEMA_CREATED", fileCfg.fullDatasourceId(),
                    exports.size() == 1 ? exports.getFirst().tableName() : null);
        }

        Instant finished = Instant.now();
        return new MigrationResult(
                warnings.isEmpty() ? "COMPLETED" : "COMPLETED_WITH_WARNINGS",
                plan.scope(), plan.mode(),
                sourceDs, internal.sourceDialect().name(),
                fileCfg.fullDatasourceId(), "FILE",
                started.toString(), finished.toString(),
                Duration.between(started, finished).toMillis(),
                tableResults.size(), 0, totalRows, 0, 0,
                Map.of("customTypes", 0, "autoGeneratedColumns", 0, "lookups", 0),
                0, false, updatedReferences, tableResults, List.copyOf(warnings), "",
                internal.sourceKind(), MigrationRequest.TARGET_FILE_DATASOURCE,
                List.of(), 0, List.of(),
                fileCfg.fullDatasourceId(), MigrationRequest.TARGET_FILE_DATASOURCE);
    }

    private MigrationResult executeToSqlViewTarget(MigrationRequest rawRequest, InternalPlan internal, Instant started)
            throws SQLException {
        if (migrationService == null) {
            throw new IllegalStateException("LiquibaseMigrationService is required to create SQL views");
        }
        MigrationPlan plan = internal.publicPlan();
        String sourceDs = internal.resolvedSourceDs();
        String targetDs = plan.targetDatasourceId();
        List<String> warnings = new ArrayList<>(plan.warnings());
        List<String> changeSetIds = new ArrayList<>();
        List<ViewMigrationResult> viewResults = new ArrayList<>();
        int viewsMigrated = 0;

        for (PlannedView pv : internal.plannedViews()) {
            if ("SKIP".equals(pv.action())) {
                viewResults.add(new ViewMigrationResult(pv.viewName(), pv.targetViewName(), "SKIP", pv.note()));
                continue;
            }
            boolean replace = "REPLACE".equals(pv.action());
            String csId = migrationService.createView(targetDs, pv.targetViewName(), pv.selectSql(), replace);
            changeSetIds.add(csId);
            viewsMigrated++;
            viewResults.add(new ViewMigrationResult(pv.viewName(), pv.targetViewName(), pv.action(), pv.note()));
        }

        List<String> createdViews = viewResults.stream()
                .filter(v -> !"SKIP".equals(v.action()))
                .map(ViewMigrationResult::targetView)
                .toList();
        updateIncludedTablesOnAdd(targetDs, createdViews);

        Map<String, Integer> updatedReferences = emptyRefBreakdown();
        int sourceDropped = 0;
        boolean isMigrate = MigrationRequest.MODE_MIGRATE.equals(plan.mode());
        if (isMigrate && viewsMigrated > 0) {
            String srcObj = internal.resolvedSourceTable();
            String tgtView = viewResults.getFirst().targetView();
            if (plan.updateReferences() && srcObj != null) {
                Map<String, String> map = Map.of(srcObj.toLowerCase(Locale.ROOT), tgtView);
                updatedReferences = migrateReferences(sourceDs, targetDs, map, false);
            }
            if (rawRequest.dropsSourceTables() && srcObj != null) {
                if (("VIEW".equalsIgnoreCase(internal.sourceKind())
                        || "DERIVED".equalsIgnoreCase(internal.sourceKind())
                        || DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(sourceDs))
                        && derivedDataService != null) {
                    if (derivedDataService.delete(srcObj)) {
                        sourceDropped = 1;
                    }
                } else if (internal.sourceIsSql() && sqlObjectService != null) {
                    sqlObjectService.dropView(sourceDs, srcObj);
                    sourceDropped = 1;
                }
            }
        }

        Runnable persistCb = this.onPersist;
        if (persistCb != null) {
            persistCb.run();
        }
        if (eventBus != null && !createdViews.isEmpty()) {
            eventBus.publish("SCHEMA_CREATED", targetDs, createdViews.getFirst());
        }

        Instant finished = Instant.now();
        String firstCreated = createdViews.isEmpty() ? null : createdViews.getFirst();
        return new MigrationResult(
                warnings.isEmpty() ? "COMPLETED" : "COMPLETED_WITH_WARNINGS",
                plan.scope(), plan.mode(),
                sourceDs, internal.sourceDialect().name(),
                targetDs, internal.targetDialect().name(),
                started.toString(), finished.toString(),
                Duration.between(started, finished).toMillis(),
                0, 0, 0L, 0, 0,
                Map.of("customTypes", 0, "autoGeneratedColumns", 0, "lookups", 0),
                sourceDropped, false, updatedReferences,
                List.of(), List.copyOf(warnings), plan.ddlScript(),
                internal.sourceKind(), MigrationRequest.TARGET_SQL_VIEW,
                List.copyOf(changeSetIds), viewsMigrated, List.copyOf(viewResults),
                firstCreated, MigrationRequest.TARGET_SQL_VIEW);
    }

    private MigrationResult executeToDatasheetViewTarget(MigrationRequest rawRequest, InternalPlan internal, Instant started)
            throws SQLException {
        if (derivedDataService == null || derivedCatalog == null) {
            throw new IllegalStateException("DerivedDataService is not configured on DatabaseMigratorService");
        }
        DerivedDatasourceConfig viewCfg = internal.pendingNewDatasheetView();
        if (viewCfg == null) {
            throw new IllegalArgumentException("Datasheet View specification could not be constructed");
        }
        MigrationPlan plan = internal.publicPlan();
        String sourceDs = internal.resolvedSourceDs();
        List<String> warnings = new ArrayList<>(plan.warnings());
        List<ViewMigrationResult> viewResults = new ArrayList<>();
        Map<String, Integer> updatedReferences = emptyRefBreakdown();
        int viewsMigrated = 0;
        int sourceDropped = 0;

        PlannedView planned = internal.plannedViews().isEmpty() ? null : internal.plannedViews().getFirst();
        if (planned != null && "SKIP".equals(planned.action())) {
            viewResults.add(new ViewMigrationResult(
                    planned.viewName(), planned.targetViewName(), "SKIP", planned.note()));
        } else {
            try {
                derivedDataService.createOrUpdate(viewCfg, true, rawRequest.effectiveSourceParams());
                viewsMigrated = 1;
                viewResults.add(new ViewMigrationResult(
                        planned != null ? planned.viewName() : internal.resolvedSourceTable(),
                        viewCfg.id(),
                        planned != null ? planned.action() : "CREATE",
                        "Created Datasheet View views/" + viewCfg.id()));
            } catch (Exception e) {
                throw new SQLException("Failed creating Datasheet View '" + viewCfg.id() + "': " + e.getMessage(), e);
            }

            if (MigrationRequest.MODE_MIGRATE.equals(plan.mode())
                    && plan.updateReferences()
                    && internal.resolvedSourceTable() != null) {
                Map<String, String> refMap = Map.of(
                        internal.resolvedSourceTable().toLowerCase(Locale.ROOT), viewCfg.id());
                updatedReferences = migrateReferences(
                        sourceDs, DerivedDatasourceConfig.DATASOURCE_ID, refMap, false);
            }

            if (MigrationRequest.MODE_MIGRATE.equals(plan.mode())
                    && rawRequest.dropsSourceTables()
                    && internal.sourceIsSql()
                    && sqlObjectService != null
                    && internal.resolvedSourceTable() != null) {
                sqlObjectService.dropView(sourceDs, internal.resolvedSourceTable());
                sourceDropped = 1;
            }
        }

        Runnable persistCb = this.onPersist;
        if (persistCb != null) {
            persistCb.run();
        }
        if (eventBus != null && viewsMigrated > 0) {
            eventBus.publish("SCHEMA_CREATED", DerivedDatasourceConfig.DATASOURCE_ID, viewCfg.id());
        }

        Instant finished = Instant.now();
        return new MigrationResult(
                warnings.isEmpty() ? "COMPLETED" : "COMPLETED_WITH_WARNINGS",
                plan.scope(), plan.mode(),
                sourceDs, internal.sourceDialect().name(),
                DerivedDatasourceConfig.DATASOURCE_ID, "DERIVED",
                started.toString(), finished.toString(),
                Duration.between(started, finished).toMillis(),
                0, 0, 0L, 0, 0,
                Map.of("customTypes", 0, "autoGeneratedColumns", 0, "lookups", 0),
                sourceDropped, false, updatedReferences,
                List.of(), List.copyOf(warnings), plan.ddlScript(),
                internal.sourceKind(), MigrationRequest.TARGET_DATASHEET_VIEW,
                List.of(), viewsMigrated, List.copyOf(viewResults),
                viewCfg.id(), MigrationRequest.TARGET_DATASHEET_VIEW);
    }

    // ==================== Planning ====================

    private InternalPlan buildInternalPlan(MigrationRequest rawRequest) throws SQLException {
        Objects.requireNonNull(rawRequest, "Migration request must not be null");
        String targetKind = rawRequest.normalizedTargetKind();
        String scope = rawRequest.normalizedScope();
        String mode = rawRequest.normalizedMode();
        String ifExists = rawRequest.normalizedIfTableExists();
        String sourceAction = rawRequest.normalizedSourceAction();
        boolean copyData = rawRequest.effectiveCopyData();
        boolean includeFks = rawRequest.effectiveIncludeForeignKeys();
        boolean includeIndexes = rawRequest.effectiveIncludeIndexes();
        boolean copyMetadata = rawRequest.effectiveCopyMetadata();
        boolean includeSqlViews = rawRequest.effectiveIncludeSqlViews();
        boolean updateRefs = rawRequest.effectiveUpdateReferences();
        int batchSize = rawRequest.effectiveBatchSize();

        String rawSourceDs = requireNonBlank(rawRequest.sourceDatasourceId(), "sourceDatasourceId");
        String rawSourceTable = rawRequest.sourceTable();
        // Accept shorthand "views/<viewId>" as sourceDatasourceId
        if (rawSourceDs.startsWith(DerivedDatasourceConfig.DATASOURCE_ID + "/")
                && (rawSourceTable == null || rawSourceTable.isBlank())) {
            rawSourceTable = rawSourceDs.substring((DerivedDatasourceConfig.DATASOURCE_ID + "/").length()).trim();
            rawSourceDs = DerivedDatasourceConfig.DATASOURCE_ID;
            scope = MigrationRequest.SCOPE_TABLE;
        }

        boolean sourceIsSql = catalog.exists(rawSourceDs);
        String sourceKind = sourceIsSql ? "SQL" : resolveNonSqlSourceKind(rawSourceDs);

        if (MigrationRequest.TARGET_SQL_VIEW.equals(targetKind)) {
            return buildPlanToSqlView(rawRequest, rawSourceDs, rawSourceTable, sourceIsSql, sourceKind,
                    mode, ifExists, sourceAction, updateRefs, batchSize);
        }
        if (MigrationRequest.TARGET_DATASHEET_VIEW.equals(targetKind)) {
            return buildPlanToDatasheetView(rawRequest, rawSourceDs, rawSourceTable, sourceIsSql, sourceKind,
                    mode, ifExists, sourceAction, updateRefs, batchSize);
        }
        if (MigrationRequest.TARGET_FILE_DATASOURCE.equals(targetKind)) {
            return buildPlanToFileTarget(rawRequest, scope, mode, rawSourceDs, rawSourceTable, sourceIsSql, sourceKind,
                    ifExists, sourceAction, copyData, updateRefs, batchSize);
        }

        boolean isNewSqlDb = MigrationRequest.TARGET_NEW_SQL_DATABASE.equals(targetKind);
        String targetDs;
        DatasourceConfig targetCfg;
        DatasourceConfig pendingNewSqlDb = null;
        String targetProduct;
        DbmsDialect tgtDialect;
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        if (isNewSqlDb) {
            NewSqlDatabaseSpec spec = rawRequest.newSqlDatabase();
            String newId = (spec != null && spec.id() != null && !spec.id().isBlank())
                    ? spec.id().trim()
                    : (rawRequest.targetDatasourceId() != null ? rawRequest.targetDatasourceId().trim() : "");
            if (newId.isBlank()) {
                errors.add("newSqlDatabase.id is required when targetKind is NEW_SQL_DATABASE.");
                newId = "new_db";
            } else if (catalog.exists(newId)) {
                errors.add("SQL datasource '" + newId + "' already exists.");
            }
            String slug = newId.replaceAll("[^A-Za-z0-9_-]+", "_").replaceAll("^_+|_+$", "");
            if (slug.isEmpty()) slug = "new_db";
            String jdbcUrl = (spec != null && spec.jdbcUrl() != null && !spec.jdbcUrl().isBlank())
                    ? spec.jdbcUrl().trim()
                    : "jdbc:sqlite:db/" + slug + ".db";
            pendingNewSqlDb = new DatasourceConfig(
                    newId, jdbcUrl,
                    spec != null ? spec.username() : null,
                    spec != null ? spec.password() : null,
                    spec != null ? spec.driverClassName() : null,
                    false, 4);
            targetDs = newId;
            targetCfg = pendingNewSqlDb;
            targetProduct = guessProductFromJdbcUrl(jdbcUrl);
            tgtDialect = DbmsDialect.detect(targetProduct, jdbcUrl);
        } else {
            targetDs = requireNonBlank(rawRequest.targetDatasourceId(), "targetDatasourceId");
            targetCfg = catalog.getConfig(targetDs);
            targetProduct = safeProductName(targetDs);
            tgtDialect = DbmsDialect.detect(targetProduct, targetCfg.jdbcUrl());
        }

        if (sourceIsSql) {
            return buildPlanFromSqlToSql(
                    rawRequest, scope, mode, ifExists, sourceAction, targetKind, isNewSqlDb, pendingNewSqlDb,
                    copyData, includeFks, includeIndexes, copyMetadata, includeSqlViews, updateRefs, batchSize,
                    rawSourceDs, rawSourceTable, targetDs, targetCfg, targetProduct, tgtDialect, errors, warnings);
        }
        return buildPlanFromNonSqlToSql(
                rawRequest, scope, mode, ifExists, sourceAction, targetKind, isNewSqlDb, pendingNewSqlDb,
                copyData, includeFks, includeIndexes, updateRefs, batchSize,
                rawSourceDs, rawSourceTable, sourceKind, targetDs, targetCfg, targetProduct, tgtDialect, errors, warnings);
    }

    private InternalPlan buildPlanFromSqlToSql(
            MigrationRequest rawRequest,
            String scope,
            String mode,
            String ifExists,
            String sourceAction,
            String targetKind,
            boolean isNewSqlDb,
            DatasourceConfig pendingNewSqlDb,
            boolean copyData,
            boolean includeFks,
            boolean includeIndexes,
            boolean copyMetadata,
            boolean includeSqlViews,
            boolean updateRefs,
            int batchSize,
            String sourceDs,
            String rawSourceTable,
            String targetDs,
            DatasourceConfig targetCfg,
            String targetProduct,
            DbmsDialect tgtDialect,
            List<String> errors,
            List<String> warnings) throws SQLException {

        DatasourceConfig sourceCfg = catalog.getConfig(sourceDs);
        String sourceProduct = safeProductName(sourceDs);
        DbmsDialect srcDialect = DbmsDialect.detect(sourceProduct, sourceCfg.jdbcUrl());
        List<String> skippedViews = new ArrayList<>();
        List<PlannedView> plannedViews = new ArrayList<>();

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
        Map<String, List<ColumnBlueprint>> sourceColsBySourceLower = new LinkedHashMap<>();
        Map<String, String> targetTableRenameLower = new LinkedHashMap<>();

        if (MigrationRequest.SCOPE_TABLE.equals(scope)) {
            String srcTableReq = requireNonBlank(rawSourceTable, "sourceTable");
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
            TableBlueprint rawBp = buildBlueprint(sourceDs, srcDialect, meta, tgtTable);
            AppliedOverrides applied = applyOverridesAndFks(
                    rawBp, rawRequest.effectiveColumnOverrides(), rawRequest.effectiveAdditionalForeignKeys(), warnings);
            selectedBlueprints.add(applied.blueprint());
            sourceColsBySourceLower.put(resolvedSrc.toLowerCase(Locale.ROOT), applied.sourceColumns());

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
            List<String> sourceViewNames = new ArrayList<>();
            for (String tbl : listedSourceTables) {
                TableMetadata meta = enrichTableMeta(introspector.inspectTable(sourceDs, tbl));
                if ("VIEW".equalsIgnoreCase(meta.tableType())) {
                    sourceViewNames.add(meta.tableName());
                } else {
                    baseByLower.put(meta.tableName().toLowerCase(Locale.ROOT), meta);
                    allSourceBaseTablesLower.add(meta.tableName().toLowerCase(Locale.ROOT));
                    allSourceTableMetas.put(meta.tableName().toLowerCase(Locale.ROOT), meta);
                }
            }

            if (includeSqlViews && sqlObjectService != null) {
                Map<String, String> existingTargetTypes = isNewSqlDb
                        ? Map.of()
                        : introspector.discoverAllTablesWithTypes(targetDs);
                for (String viewName : sourceViewNames) {
                    try {
                        SqlViewMetadata vm = sqlObjectService.getView(sourceDs, viewName);
                        String existingType = findCaseInsensitiveValue(existingTargetTypes, viewName);
                        String viewAction = "CREATE";
                        String note = null;
                        if (existingType != null) {
                            if (!"VIEW".equalsIgnoreCase(existingType)) {
                                viewAction = "CONFLICT";
                                errors.add("Target base table '" + viewName + "' conflicts with migrated SQL view.");
                            } else if (MigrationRequest.EXISTS_SKIP.equals(ifExists)) {
                                viewAction = "SKIP";
                                note = "Target view already exists — will be skipped";
                            } else if (MigrationRequest.EXISTS_REPLACE.equals(ifExists)) {
                                viewAction = "REPLACE";
                                note = "Existing target view will be replaced";
                            } else {
                                viewAction = "CONFLICT";
                                errors.add("Target SQL view '" + viewName + "' already exists in '" + targetDs + "' (policy=" + ifExists + ").");
                            }
                        }
                        plannedViews.add(new PlannedView(viewName, viewName, vm.selectSql(), viewAction, note));
                    } catch (Exception e) {
                        warnings.add("Could not introspect SQL view '" + viewName + "': " + e.getMessage());
                        skippedViews.add(viewName);
                    }
                }
            } else {
                skippedViews.addAll(sourceViewNames);
                if (!skippedViews.isEmpty()) {
                    warnings.add("Skipped " + skippedViews.size() + " SQL view(s): " + String.join(", ", skippedViews));
                }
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

            if (chosen.isEmpty() && plannedViews.isEmpty() && errors.isEmpty()) {
                errors.add("No base tables found to migrate in datasource '" + sourceDs + "'.");
            }
            if (rawRequest.disconnectsSource() && chosen.size() < baseByLower.size()) {
                errors.add("DISCONNECT_SOURCE requires all base tables in '" + sourceDs + "' to be included in the migration.");
            }

            for (TableMetadata meta : chosen) {
                targetTableRenameLower.put(meta.tableName().toLowerCase(Locale.ROOT), meta.tableName());
                TableBlueprint bp = buildBlueprint(sourceDs, srcDialect, meta, meta.tableName());
                selectedBlueprints.add(bp);
                sourceColsBySourceLower.put(meta.tableName().toLowerCase(Locale.ROOT), bp.columns());
            }
        }

        // Topological sort by FKs among selected tables (parents before children)
        List<TableBlueprint> orderedBlueprints = topologicalSort(selectedBlueprints, warnings);

        // Inspect existing target tables (case-insensitive map of canonical target names)
        List<String> targetExistingList = isNewSqlDb ? List.of() : introspector.discoverAllTables(targetDs);
        Map<String, String> targetTableByLower = new LinkedHashMap<>();
        for (String t : targetExistingList) {
            targetTableByLower.put(t.toLowerCase(Locale.ROOT), t);
        }

        return finalizeSqlTargetPlan(
                scope, mode, ifExists, sourceAction, targetKind, isNewSqlDb, pendingNewSqlDb,
                true, "SQL", sourceDs, sourceProduct, srcDialect,
                targetDs, targetProduct, tgtDialect,
                copyData, includeFks, includeIndexes, copyMetadata, updateRefs, batchSize,
                rawRequest.dropsSourceTables(),
                orderedBlueprints, sourceColsBySourceLower, targetTableRenameLower,
                targetTableByLower, allSourceTableMetas, allSourceBaseTablesLower,
                skippedViews, plannedViews, errors, warnings);
    }

    private InternalPlan buildPlanFromNonSqlToSql(
            MigrationRequest rawRequest,
            String scope,
            String mode,
            String ifExists,
            String sourceAction,
            String targetKind,
            boolean isNewSqlDb,
            DatasourceConfig pendingNewSqlDb,
            boolean copyData,
            boolean includeFks,
            boolean includeIndexes,
            boolean updateRefs,
            int batchSize,
            String sourceDs,
            String rawSourceTable,
            String sourceKind,
            String targetDs,
            DatasourceConfig targetCfg,
            String targetProduct,
            DbmsDialect tgtDialect,
            List<String> errors,
            List<String> warnings) throws SQLException {

        if (providerRegistry == null) {
            throw new IllegalStateException("DataProviderRegistry is not configured on DatabaseMigratorService");
        }
        GridDataProvider provider = providerRegistry.resolve(sourceDs);
        String canonicalSourceDs = provider.canonicalizeDatasourceId(sourceDs);

        if (targetCfg.readOnly()) {
            errors.add("Target datasource '" + targetDs + "' is read-only.");
        }
        if (rawRequest.dropsSourceTables()) {
            warnings.add("Source '" + canonicalSourceDs + "' is a non-SQL datastore (" + sourceKind + "); source objects will not be dropped.");
        }
        if (rawRequest.disconnectsSource()) {
            warnings.add("DISCONNECT_SOURCE applies only to SQL datasources.");
        }

        List<String> tableList;
        try {
            if (MigrationRequest.SCOPE_TABLE.equals(scope)) {
                String t = requireNonBlank(rawSourceTable, "sourceTable");
                tableList = List.of(t);
            } else if (rawRequest.tables() != null && !rawRequest.tables().isEmpty()) {
                tableList = rawRequest.tables();
            } else {
                tableList = provider.listTables(canonicalSourceDs);
            }
        } catch (Exception e) {
            errors.add("Failed listing tables in '" + canonicalSourceDs + "': " + e.getMessage());
            tableList = List.of();
        }

        List<TableBlueprint> selectedBlueprints = new ArrayList<>();
        Map<String, List<ColumnBlueprint>> sourceColsBySourceLower = new LinkedHashMap<>();
        Map<String, String> targetTableRenameLower = new LinkedHashMap<>();
        Map<String, Long> precomputedRowCounts = new LinkedHashMap<>();

        for (String srcTbl : tableList) {
            if (srcTbl == null || srcTbl.isBlank()) {
                continue;
            }
            if (iamService != null) {
                iamService.requireTablePermission(canonicalSourceDs, srcTbl, "read");
            }
            String tgtTbl = (MigrationRequest.SCOPE_TABLE.equals(scope)
                    && rawRequest.targetTable() != null && !rawRequest.targetTable().isBlank())
                    ? rawRequest.targetTable().trim()
                    : sanitizeDefaultSqlTableName(srcTbl);
            validateTargetTableName(tgtTbl, errors);

            try {
                TableMetadata meta = inspectProviderTable(provider, canonicalSourceDs, srcTbl, rawRequest.effectiveSourceParams());
                QueryResult sample = sampleProviderRows(provider, canonicalSourceDs, srcTbl, rawRequest.effectiveSourceParams(), 200);
                TableBlueprint inferredBp = buildBlueprintFromProvider(meta, tgtTbl, sample.getRows());
                if (MigrationRequest.SCOPE_TABLE.equals(scope)) {
                    AppliedOverrides applied = applyOverridesAndFks(
                            inferredBp, rawRequest.effectiveColumnOverrides(), rawRequest.effectiveAdditionalForeignKeys(), warnings);
                    selectedBlueprints.add(applied.blueprint());
                    sourceColsBySourceLower.put(inferredBp.sourceTable().toLowerCase(Locale.ROOT), applied.sourceColumns());
                } else {
                    selectedBlueprints.add(inferredBp);
                    sourceColsBySourceLower.put(inferredBp.sourceTable().toLowerCase(Locale.ROOT), inferredBp.columns());
                }
                targetTableRenameLower.put(inferredBp.sourceTable().toLowerCase(Locale.ROOT), tgtTbl);
                long estCount = (sample.getPageInfo() != null && sample.getPageInfo().totalCount() != null)
                        ? sample.getPageInfo().totalCount()
                        : sample.rowCount();
                precomputedRowCounts.put(inferredBp.sourceTable().toLowerCase(Locale.ROOT), estCount);
            } catch (Exception e) {
                errors.add("Failed inspecting '" + canonicalSourceDs + "." + srcTbl + "': " + e.getMessage());
            }
        }

        if (selectedBlueprints.isEmpty() && errors.isEmpty()) {
            errors.add("No tables found in source datastore '" + canonicalSourceDs + "'.");
        }

        List<String> targetExistingList = isNewSqlDb ? List.of() : introspector.discoverAllTables(targetDs);
        Map<String, String> targetTableByLower = new LinkedHashMap<>();
        for (String t : targetExistingList) {
            targetTableByLower.put(t.toLowerCase(Locale.ROOT), t);
        }

        InternalPlan built = finalizeSqlTargetPlan(
                scope, mode, ifExists, sourceAction, targetKind, isNewSqlDb, pendingNewSqlDb,
                false, sourceKind, canonicalSourceDs, sourceKind, DbmsDialect.STANDARD,
                targetDs, targetProduct, tgtDialect,
                copyData, includeFks, includeIndexes, false, updateRefs, batchSize,
                false,
                selectedBlueprints, sourceColsBySourceLower, targetTableRenameLower,
                targetTableByLower, Map.of(), Set.of(),
                List.of(), List.of(), errors, warnings);

        // Patch estimated row counts with provider counts
        built.rowCountBySourceLower().putAll(precomputedRowCounts);
        long totalEst = 0L;
        List<PlannedTable> refreshedTables = new ArrayList<>(built.publicPlan().tables().size());
        for (PlannedTable pt : built.publicPlan().tables()) {
            long est = precomputedRowCounts.getOrDefault(pt.sourceTable().toLowerCase(Locale.ROOT), pt.estimatedRows());
            if (!"SKIP".equals(pt.action())) {
                totalEst += est;
            }
            refreshedTables.add(new PlannedTable(
                    pt.sourceTable(), pt.targetTable(), pt.tableType(), pt.action(), pt.targetExists(),
                    est, pt.primaryKeyColumns(), pt.columns(), pt.foreignKeys(), pt.indexes(),
                    pt.createTableDdl(), pt.note()));
        }
        MigrationPlan orig = built.publicPlan();
        String summary = isNewSqlDb
                ? "Create new " + tgtDialect.displayName() + " database '" + targetDs + "' (" + pendingNewSqlDb.jdbcUrl() + ")"
                : null;
        MigrationPlan updatedPlan = new MigrationPlan(
                orig.scope(), orig.mode(), orig.sourceDatasourceId(), orig.sourceProduct(), orig.sourceDialect(),
                orig.targetDatasourceId(), orig.targetProduct(), orig.targetDialect(), orig.ifTableExists(),
                orig.sourceAction(), orig.copyData(), orig.includeForeignKeys(), orig.includeIndexes(),
                orig.copyMetadata(), orig.updateReferences(), orig.batchSize(), orig.canExecute(),
                orig.errors(), orig.warnings(), orig.skippedViews(), refreshedTables,
                refreshedTables.size(), totalEst, orig.totalForeignKeys(), orig.totalIndexes(), orig.ddlScript(),
                sourceKind, targetKind, orig.views(), summary);

        return new InternalPlan(
                updatedPlan, built.sourceDialect(), built.targetDialect(),
                false, sourceKind, targetKind, canonicalSourceDs, rawSourceTable,
                built.orderedBlueprints(), built.sourceColsBySourceLower(), built.actionBySourceLower(),
                built.plannedFksBySourceLower(), built.rowCountBySourceLower(), built.targetTableByLower(),
                built.allSourceBaseTablesLower(), built.plannedViews(),
                pendingNewSqlDb, null, null);
    }

    private InternalPlan finalizeSqlTargetPlan(
            String scope,
            String mode,
            String ifExists,
            String sourceAction,
            String targetKind,
            boolean isNewSqlDb,
            DatasourceConfig pendingNewSqlDb,
            boolean sourceIsSql,
            String sourceKind,
            String sourceDs,
            String sourceProduct,
            DbmsDialect srcDialect,
            String targetDs,
            String targetProduct,
            DbmsDialect tgtDialect,
            boolean copyData,
            boolean includeFks,
            boolean includeIndexes,
            boolean copyMetadata,
            boolean updateRefs,
            int batchSize,
            boolean dropsSourceTables,
            List<TableBlueprint> orderedBlueprints,
            Map<String, List<ColumnBlueprint>> sourceColsBySourceLower,
            Map<String, String> targetTableRenameLower,
            Map<String, String> targetTableByLower,
            Map<String, TableMetadata> allSourceTableMetas,
            Set<String> allSourceBaseTablesLower,
            List<String> skippedViews,
            List<PlannedView> plannedViews,
            List<String> errors,
            List<String> warnings) {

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
        if (dropsSourceTables) {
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

            long rowCount = sourceIsSql ? queryRowCount(sourceDs, srcDialect, bp.sourceTable(), warnings) : 0L;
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
        for (PlannedView pv : plannedViews) {
            if (!"SKIP".equals(pv.action())) {
                combinedDdl.append("\n\n-- SQL View: ").append(pv.targetViewName())
                        .append("\nCREATE VIEW ").append(tgtDialect.quoteIdentifier(pv.targetViewName()))
                        .append(" AS\n").append(pv.selectSql()).append(';');
            }
        }

        String summary = isNewSqlDb && pendingNewSqlDb != null
                ? "Create new " + tgtDialect.displayName() + " database '" + targetDs + "' (" + pendingNewSqlDb.jdbcUrl() + ")"
                : null;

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
                combinedDdl.toString(),
                sourceKind,
                targetKind,
                List.copyOf(plannedViews),
                summary);

        return new InternalPlan(
                plan, srcDialect, tgtDialect, sourceIsSql, sourceKind, targetKind, sourceDs, null,
                orderedBlueprints, sourceColsBySourceLower, actionBySourceLower,
                plannedFksBySourceLower, rowCountBySourceLower, targetTableByLower,
                allSourceBaseTablesLower, List.copyOf(plannedViews),
                pendingNewSqlDb, null, null);
    }

    private InternalPlan buildPlanToFileTarget(
            MigrationRequest rawRequest,
            String scope,
            String mode,
            String sourceDs,
            String rawSourceTable,
            boolean sourceIsSql,
            String sourceKind,
            String ifExists,
            String sourceAction,
            boolean copyData,
            boolean updateRefs,
            int batchSize) throws SQLException {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        NewFileTargetSpec spec = rawRequest.newFileTarget();
        if (fileCatalog == null || fileDataService == null) {
            errors.add("File datasource services are not configured.");
        }
        String fileId = (spec != null && spec.id() != null && !spec.id().isBlank())
                ? spec.id().trim()
                : "export_" + sanitizeSlug(sourceDs);
        if (fileCatalog != null && fileCatalog.contains(fileId)) {
            errors.add("File datasource 'file:" + fileId + "' already exists.");
        }
        String rawFormat = (spec != null && spec.format() != null && !spec.format().isBlank())
                ? spec.format().trim().toUpperCase(Locale.ROOT)
                : "CSV";
        FileDatasourceFormat fmt;
        try {
            fmt = FileDatasourceFormat.valueOf(rawFormat);
            if (fmt == FileDatasourceFormat.AUTO) {
                fmt = FileDatasourceFormat.CSV;
            }
        } catch (IllegalArgumentException e) {
            errors.add("Unsupported file target format: " + rawFormat + " (use CSV, XLSX, XLS, or TXT)");
            fmt = FileDatasourceFormat.CSV;
        }
        String ext = "." + fmt.name().toLowerCase(Locale.ROOT);
        String filePath = (spec != null && spec.filePath() != null && !spec.filePath().isBlank())
                ? spec.filePath().trim()
                : "files/" + sanitizeSlug(fileId) + ext;

        FileDatasourceConfig fileCfg = new FileDatasourceConfig(
                fileId, filePath, fmt, false,
                spec != null ? spec.hasHeader() : Boolean.TRUE,
                spec != null ? spec.delimiter() : null,
                spec != null ? spec.charset() : null,
                spec != null ? spec.primaryKeyColumn() : null,
                spec != null ? spec.tableName() : null,
                null, null, null, null, null,
                spec != null ? spec.description() : null);

        DbmsDialect srcDialect = sourceIsSql
                ? DbmsDialect.detect(safeProductName(sourceDs), catalog.getConfig(sourceDs).jdbcUrl())
                : DbmsDialect.STANDARD;

        List<String> srcTables;
        if (MigrationRequest.SCOPE_TABLE.equals(scope)) {
            srcTables = List.of(requireNonBlank(rawSourceTable, "sourceTable"));
        } else if (rawRequest.tables() != null && !rawRequest.tables().isEmpty()) {
            srcTables = rawRequest.tables();
        } else if (sourceIsSql) {
            srcTables = introspector.listTables(sourceDs);
        } else if (providerRegistry != null) {
            try {
                srcTables = providerRegistry.resolve(sourceDs).listTables(sourceDs);
            } catch (Exception e) {
                errors.add("Failed listing tables in '" + sourceDs + "': " + e.getMessage());
                srcTables = List.of();
            }
        } else {
            srcTables = List.of();
        }

        if (!fmt.isExcel() && srcTables.size() > 1) {
            errors.add("CSV/TXT file export supports only a single table (selected " + srcTables.size() + "). Choose XLSX or XLS for multi-table export.");
        }

        List<TableBlueprint> blueprints = new ArrayList<>();
        Map<String, List<ColumnBlueprint>> srcColsMap = new LinkedHashMap<>();
        List<PlannedTable> plannedTables = new ArrayList<>();
        long totalRows = 0L;

        for (String tbl : srcTables) {
            try {
                TableBlueprint bp;
                long estCount;
                if (sourceIsSql) {
                    TableMetadata meta = enrichTableMeta(introspector.inspectTable(sourceDs, tbl));
                    String tgt = (MigrationRequest.SCOPE_TABLE.equals(scope)
                            && rawRequest.targetTable() != null && !rawRequest.targetTable().isBlank())
                            ? rawRequest.targetTable().trim()
                            : meta.tableName();
                    bp = buildBlueprint(sourceDs, srcDialect, meta, tgt);
                    estCount = queryRowCount(sourceDs, srcDialect, meta.tableName(), warnings);
                } else {
                    GridDataProvider provider = providerRegistry.resolve(sourceDs);
                    TableMetadata meta = inspectProviderTable(provider, sourceDs, tbl, rawRequest.effectiveSourceParams());
                    QueryResult sample = sampleProviderRows(provider, sourceDs, tbl, rawRequest.effectiveSourceParams(), 50);
                    String tgt = (MigrationRequest.SCOPE_TABLE.equals(scope)
                            && rawRequest.targetTable() != null && !rawRequest.targetTable().isBlank())
                            ? rawRequest.targetTable().trim()
                            : meta.tableName();
                    bp = buildBlueprintFromProvider(meta, tgt, sample.getRows());
                    estCount = (sample.getPageInfo() != null && sample.getPageInfo().totalCount() != null)
                            ? sample.getPageInfo().totalCount() : sample.rowCount();
                }
                if (MigrationRequest.SCOPE_TABLE.equals(scope)) {
                    AppliedOverrides applied = applyOverridesAndFks(
                            bp, rawRequest.effectiveColumnOverrides(), List.of(), warnings);
                    bp = applied.blueprint();
                    srcColsMap.put(bp.sourceTable().toLowerCase(Locale.ROOT), applied.sourceColumns());
                } else {
                    srcColsMap.put(bp.sourceTable().toLowerCase(Locale.ROOT), bp.columns());
                }
                blueprints.add(bp);
                totalRows += estCount;
                final String fmtName = fmt.name();
                List<PlannedColumn> cols = bp.columns().stream()
                        .map(c -> new PlannedColumn(
                                c.name(), c.datasheetType().name(), c.customType(), c.nativeType(),
                                fmtName, c.primaryKey(), c.autoIncrement(), c.autoGeneratedUuid(),
                                c.nullable(), c.maxLength(), c.precision(), c.scale(), c.defaultValue(), null))
                        .toList();
                plannedTables.add(new PlannedTable(
                        bp.sourceTable(), bp.targetTable(), bp.tableType(), "CREATE", false, estCount,
                        bp.primaryKeyColumns(), cols, List.of(), List.of(), "", "Export to " + fmtName + " file"));
            } catch (Exception e) {
                errors.add("Failed inspecting '" + sourceDs + "." + tbl + "': " + e.getMessage());
            }
        }

        if (blueprints.isEmpty() && errors.isEmpty()) {
            errors.add("No tables selected for file export.");
        }

        String summary = "Create " + fmt.name() + " file datasource '" + fileCfg.fullDatasourceId() + "' at " + fileCfg.filePath();
        MigrationPlan plan = new MigrationPlan(
                scope, mode, sourceDs, sourceIsSql ? safeProductName(sourceDs) : sourceKind, srcDialect.name(),
                fileCfg.fullDatasourceId(), fmt.name(), "FILE", ifExists, sourceAction,
                copyData, false, false, false, updateRefs, batchSize,
                errors.isEmpty(), List.copyOf(errors), List.copyOf(warnings), List.of(),
                plannedTables, plannedTables.size(), totalRows, 0, 0, "",
                sourceKind, MigrationRequest.TARGET_FILE_DATASOURCE, List.of(), summary);

        Map<String, String> actionMap = new LinkedHashMap<>();
        for (TableBlueprint bp : blueprints) {
            actionMap.put(bp.sourceTable().toLowerCase(Locale.ROOT), "CREATE");
        }
        return new InternalPlan(
                plan, srcDialect, DbmsDialect.STANDARD, sourceIsSql, sourceKind,
                MigrationRequest.TARGET_FILE_DATASOURCE, sourceDs, rawSourceTable,
                blueprints, srcColsMap, actionMap, Map.of(), Map.of(), Map.of(), Set.of(),
                List.of(), null, fileCfg, null);
    }

    private InternalPlan buildPlanToSqlView(
            MigrationRequest rawRequest,
            String sourceDs,
            String rawSourceTable,
            boolean sourceIsSql,
            String sourceKind,
            String mode,
            String ifExists,
            String sourceAction,
            boolean updateRefs,
            int batchSize) throws SQLException {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String targetDs = requireNonBlank(rawRequest.targetDatasourceId(), "targetDatasourceId");
        DatasourceConfig targetCfg = catalog.getConfig(targetDs);
        String targetProduct = safeProductName(targetDs);
        DbmsDialect tgtDialect = DbmsDialect.detect(targetProduct, targetCfg.jdbcUrl());
        if (targetCfg.readOnly()) {
            errors.add("Target datasource '" + targetDs + "' is read-only.");
        }

        String srcObj = requireNonBlank(rawSourceTable, "sourceTable");
        String targetViewName = (rawRequest.targetTable() == null || rawRequest.targetTable().isBlank())
                ? sanitizeDefaultSqlTableName(srcObj)
                : rawRequest.targetTable().trim();
        validateTargetTableName(targetViewName, errors);

        String selectSql = "";
        if ("VIEW".equalsIgnoreCase(sourceKind)
                || "DERIVED".equalsIgnoreCase(sourceKind)
                || DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(sourceDs)) {
            if (derivedCatalog == null || !derivedCatalog.contains(srcObj)) {
                errors.add("Datasheet View '" + srcObj + "' not found.");
            } else {
                DerivedDatasourceConfig vCfg = derivedCatalog.get(srcObj);
                if (vCfg.kind() == DerivedDatasourceConfig.DerivationKind.SQL_QUERY) {
                    if (vCfg.sourceDatasourceId() == null || !vCfg.sourceDatasourceId().equalsIgnoreCase(targetDs)) {
                        errors.add("Datasheet View '" + srcObj + "' queries '" + vCfg.sourceDatasourceId()
                                + "' which differs from target SQL database '" + targetDs
                                + "'. Use targetKind=SQL_TABLE to materialize it as a table instead.");
                    } else {
                        selectSql = vCfg.sql();
                    }
                } else {
                    boolean allSameTargetDb = !vCfg.inputs().isEmpty();
                    List<String> ctes = new ArrayList<>();
                    for (DerivedDatasourceConfig.DerivedInput inp : vCfg.inputs()) {
                        if (!inp.datasourceId().equalsIgnoreCase(targetDs)) {
                            allSameTargetDb = false;
                            errors.add("Cross-source Datasheet View '" + srcObj + "' reads from '"
                                    + inp.datasourceId() + "', not '" + targetDs
                                    + "'. Use targetKind=SQL_TABLE to materialize it as a table instead.");
                        } else if (!inp.alias().equalsIgnoreCase(inp.tableName())) {
                            ctes.add(tgtDialect.quoteIdentifier(inp.alias())
                                    + " AS (SELECT * FROM " + tgtDialect.quoteIdentifier(inp.tableName()) + ")");
                        }
                    }
                    if (allSameTargetDb) {
                        selectSql = prependCtes(ctes, vCfg.sql());
                    }
                }
                if (!selectSql.isBlank() && !vCfg.effectiveParameters().isEmpty()) {
                    try {
                        ViewParameterSupport.CompiledSql compiled = ViewParameterSupport.compileSql(
                                vCfg.id(), selectSql, vCfg.effectiveParameters(),
                                rawRequest.effectiveSourceParams(), false);
                        selectSql = inlineParametersAsSqlLiterals(selectSql, compiled.resolvedValues(), tgtDialect);
                        warnings.add("Parameterized Datasheet View values were inlined as SQL literals in SQL view '"
                                + targetViewName + "'.");
                    } catch (Exception e) {
                        errors.add("Missing/invalid parameters for Datasheet View '" + srcObj + "': " + e.getMessage());
                    }
                }
            }
        } else if (sourceIsSql) {
            if (!sourceDs.equalsIgnoreCase(targetDs)) {
                errors.add("Source SQL object '" + sourceDs + "." + srcObj
                        + "' is on a different database than target '" + targetDs
                        + "'. Use targetKind=SQL_TABLE to copy cross-database data instead.");
            } else {
                TableMetadata meta = introspector.inspectTable(sourceDs, srcObj);
                if ("VIEW".equalsIgnoreCase(meta.tableType()) && sqlObjectService != null) {
                    selectSql = sqlObjectService.getView(sourceDs, meta.tableName()).selectSql();
                } else {
                    selectSql = "SELECT * FROM " + tgtDialect.quoteIdentifier(meta.tableName());
                }
            }
        } else {
            errors.add("Non-SQL datasource '" + sourceDs + "' cannot be translated directly into a native SQL view. "
                    + "Use targetKind=SQL_TABLE to materialize it into '" + targetDs + "'.");
        }

        String action = "CREATE";
        String note = "Create SQL view via Liquibase";
        Map<String, String> targetTypes = introspector.discoverAllTablesWithTypes(targetDs);
        String existingType = findCaseInsensitiveValue(targetTypes, targetViewName);
        if (existingType != null) {
            if (!"VIEW".equalsIgnoreCase(existingType)) {
                action = "CONFLICT";
                errors.add("A base table named '" + targetViewName + "' already exists in '" + targetDs + "'.");
            } else if (MigrationRequest.EXISTS_SKIP.equals(ifExists)) {
                action = "SKIP";
                note = "SQL view already exists — skipped";
            } else if (MigrationRequest.EXISTS_REPLACE.equals(ifExists)) {
                action = "REPLACE";
                note = "Existing SQL view will be replaced via Liquibase";
            } else {
                action = "CONFLICT";
                errors.add("SQL view '" + targetViewName + "' already exists in '" + targetDs + "' (policy=" + ifExists + ").");
            }
        }

        PlannedView pv = new PlannedView(srcObj, targetViewName, selectSql, action, note);
        String ddl = selectSql.isBlank()
                ? ""
                : "CREATE VIEW " + tgtDialect.quoteIdentifier(targetViewName) + " AS\n" + selectSql + ";";
        String summary = "Create SQL view '" + targetViewName + "' in '" + targetDs + "' via Liquibase";

        MigrationPlan plan = new MigrationPlan(
                MigrationRequest.SCOPE_TABLE, mode, sourceDs, sourceIsSql ? safeProductName(sourceDs) : sourceKind,
                sourceIsSql ? tgtDialect.name() : "STANDARD",
                targetDs, targetProduct, tgtDialect.name(), ifExists, sourceAction,
                false, false, false, false, updateRefs, batchSize,
                errors.isEmpty(), List.copyOf(errors), List.copyOf(warnings), List.of(),
                List.of(), 0, 0L, 0, 0, ddl,
                sourceKind, MigrationRequest.TARGET_SQL_VIEW, List.of(pv), summary);

        return new InternalPlan(
                plan, tgtDialect, tgtDialect, sourceIsSql, sourceKind, MigrationRequest.TARGET_SQL_VIEW,
                sourceDs, srcObj, List.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Set.of(),
                List.of(pv), null, null, null);
    }

    private InternalPlan buildPlanToDatasheetView(
            MigrationRequest rawRequest,
            String sourceDs,
            String rawSourceTable,
            boolean sourceIsSql,
            String sourceKind,
            String mode,
            String ifExists,
            String sourceAction,
            boolean updateRefs,
            int batchSize) throws SQLException {
        List<String> errors = new ArrayList<>();
        String srcObj = requireNonBlank(rawSourceTable, "sourceTable");
        NewDatasheetViewSpec spec = rawRequest.newDatasheetView();
        String rawId = (spec != null && spec.id() != null && !spec.id().isBlank())
                ? spec.id().trim()
                : (rawRequest.targetTable() != null && !rawRequest.targetTable().isBlank()
                        ? rawRequest.targetTable().trim()
                        : srcObj);
        String viewId = DerivedDatasourceConfig.normalizeId(rawId);

        String action = "CREATE";
        String note = "Create Datasheet View views/" + viewId;
        if (derivedCatalog != null && derivedCatalog.contains(viewId)) {
            if (MigrationRequest.EXISTS_SKIP.equals(ifExists)) {
                action = "SKIP";
                note = "Datasheet View already exists — skipped";
            } else if (MigrationRequest.EXISTS_REPLACE.equals(ifExists)) {
                action = "REPLACE";
                note = "Existing Datasheet View will be replaced";
            } else {
                action = "CONFLICT";
                errors.add("Datasheet View 'views/" + viewId + "' already exists (policy=" + ifExists + ").");
            }
        }

        DerivedDatasourceConfig viewCfg;
        String selectSql;
        DbmsDialect srcDialect = DbmsDialect.STANDARD;

        if (sourceIsSql) {
            srcDialect = DbmsDialect.detect(safeProductName(sourceDs), catalog.getConfig(sourceDs).jdbcUrl());
            TableMetadata meta = introspector.inspectTable(sourceDs, srcObj);
            boolean isView = "VIEW".equalsIgnoreCase(meta.tableType());
            if (rawRequest.dropsSourceTables() && !isView) {
                errors.add("Cannot drop base SQL table '" + meta.tableName()
                        + "' when migrating to a virtual Datasheet View. Only SQL views can be dropped.");
            }
            if (isView && sqlObjectService != null) {
                selectSql = sqlObjectService.getView(sourceDs, meta.tableName()).selectSql();
            } else {
                selectSql = "SELECT * FROM " + srcDialect.quoteIdentifier(meta.tableName());
            }
            viewCfg = new DerivedDatasourceConfig(
                    viewId,
                    DerivedDatasourceConfig.DerivationKind.SQL_QUERY,
                    sourceDs,
                    List.of(),
                    selectSql,
                    spec != null ? spec.primaryKeyColumn() : null,
                    spec != null && Boolean.TRUE.equals(spec.materialized()),
                    spec != null && Boolean.TRUE.equals(spec.editable()),
                    false,
                    spec != null ? spec.description() : "Migrated from " + sourceDs + "." + meta.tableName(),
                    org.reldb.datasheet.derived.DerivedDefinitionMode.SQL,
                    null, null, List.of(),
                    spec != null ? spec.group() : null);
        } else {
            String alias = sanitizeAlias(srcObj);
            selectSql = "SELECT * FROM " + DbmsDialect.SQLITE.quoteIdentifier(alias);
            viewCfg = new DerivedDatasourceConfig(
                    viewId,
                    DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL,
                    null,
                    List.of(new DerivedDatasourceConfig.DerivedInput(
                            alias, sourceDs, srcObj, rawRequest.effectiveSourceParams())),
                    selectSql,
                    spec != null ? spec.primaryKeyColumn() : null,
                    spec != null && Boolean.TRUE.equals(spec.materialized()),
                    spec != null && Boolean.TRUE.equals(spec.editable()),
                    false,
                    spec != null ? spec.description() : "Derived from " + sourceDs + "." + srcObj,
                    org.reldb.datasheet.derived.DerivedDefinitionMode.SQL,
                    null, null, List.of(),
                    spec != null ? spec.group() : null);
        }

        PlannedView pv = new PlannedView(srcObj, viewId, selectSql, action, note);
        String summary = "Create Datasheet View 'views/" + viewId + "'"
                + (viewCfg.materialized() ? " (materialized)" : " (live query)");

        MigrationPlan plan = new MigrationPlan(
                MigrationRequest.SCOPE_TABLE, mode, sourceDs, sourceIsSql ? safeProductName(sourceDs) : sourceKind,
                srcDialect.name(),
                DerivedDatasourceConfig.DATASOURCE_ID, "Datasheet View", "DERIVED", ifExists, sourceAction,
                false, false, false, false, updateRefs, batchSize,
                errors.isEmpty(), List.copyOf(errors), List.of(), List.of(),
                List.of(), 0, 0L, 0, 0, selectSql,
                sourceKind, MigrationRequest.TARGET_DATASHEET_VIEW, List.of(pv), summary);

        return new InternalPlan(
                plan, srcDialect, DbmsDialect.STANDARD, sourceIsSql, sourceKind,
                MigrationRequest.TARGET_DATASHEET_VIEW, sourceDs, srcObj,
                List.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Set.of(),
                List.of(pv), null, null, viewCfg);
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
            List<ColumnBlueprint> sourceColsForBp,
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
            for (int i = 0; i < bp.columns().size(); i++) {
                ColumnBlueprint targetBpCol = bp.columns().get(i);
                ColumnBlueprint srcBpCol = i < sourceColsForBp.size() ? sourceColsForBp.get(i) : targetBpCol;
                ColumnMetadata tc = targetByLower.get(targetBpCol.name().toLowerCase(Locale.ROOT));
                if (tc != null) {
                    copySrcCols.add(srcBpCol);
                    copyTgtCols.add(new ColumnBlueprint(
                            tc.name(),
                            tc.datasheetType() == null ? targetBpCol.datasheetType() : tc.datasheetType(),
                            tc.nativeType(), tc.customType(), tc.primaryKey(),
                            targetBpCol.autoIncrement(), targetBpCol.autoGeneratedUuid(), tc.nullable(),
                            tc.maxLength(), targetBpCol.precision(), targetBpCol.scale(), tc.defaultValue()));
                }
            }
            if (copySrcCols.isEmpty()) {
                throw new IllegalStateException(
                        "No matching columns found between source '" + bp.sourceTable()
                                + "' and existing target '" + bp.targetTable() + "'.");
            }
        } else {
            copySrcCols = sourceColsForBp.size() == bp.columns().size() ? sourceColsForBp : bp.columns();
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

    // ==================== Non-SQL Provider, Override & View Helpers ====================

    private record AppliedOverrides(TableBlueprint blueprint, List<ColumnBlueprint> sourceColumns) {
    }

    private AppliedOverrides applyOverridesAndFks(
            TableBlueprint bp,
            List<ColumnOverride> overrides,
            List<ForeignKeySpec> additionalFks,
            List<String> warnings) {
        Map<String, ColumnOverride> bySourceLower = new HashMap<>();
        if (overrides != null) {
            for (ColumnOverride ov : overrides) {
                if (ov != null && ov.sourceColumn() != null && !ov.sourceColumn().isBlank()) {
                    bySourceLower.put(ov.sourceColumn().trim().toLowerCase(Locale.ROOT), ov);
                }
            }
        }

        List<ColumnBlueprint> nextTgtCols = new ArrayList<>(bp.columns().size());
        List<ColumnBlueprint> keptSrcCols = new ArrayList<>(bp.columns().size());
        List<String> nextPks = new ArrayList<>();
        for (ColumnBlueprint col : bp.columns()) {
            ColumnOverride ov = bySourceLower.get(col.name().toLowerCase(Locale.ROOT));
            String tgtName = (ov != null && ov.targetName() != null && !ov.targetName().isBlank())
                    ? ov.targetName().trim() : col.name();
            DatasheetType dt = col.datasheetType();
            if (ov != null && ov.datasheetType() != null && !ov.datasheetType().isBlank()) {
                try {
                    dt = DatasheetType.valueOf(ov.datasheetType().trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    warnings.add("Unknown override type '" + ov.datasheetType() + "' for column '" + col.name() + "'; kept " + dt);
                }
            }
            boolean nullable = (ov != null && ov.nullable() != null) ? ov.nullable() : col.nullable();
            boolean pk = (ov != null && ov.primaryKey() != null) ? ov.primaryKey() : col.primaryKey();
            Integer maxLen = (ov != null && ov.maxLength() != null) ? ov.maxLength() : col.maxLength();
            String defVal = (ov != null && ov.defaultValue() != null) ? ov.defaultValue() : col.defaultValue();
            if (pk) {
                nullable = false;
                nextPks.add(tgtName);
            }
            nextTgtCols.add(new ColumnBlueprint(
                    tgtName, dt, col.nativeType(), col.customType(),
                    pk, pk && col.autoIncrement(), pk && col.autoGeneratedUuid(),
                    nullable, maxLen, col.precision(), col.scale(), defVal));
            keptSrcCols.add(col);
        }

        List<ForeignKeyMetadata> nextFks = new ArrayList<>();
        if (bp.foreignKeys() != null) {
            nextFks.addAll(bp.foreignKeys());
        }
        if (additionalFks != null) {
            for (ForeignKeySpec spec : additionalFks) {
                if (spec == null || spec.referencedTable() == null || spec.referencedTable().isBlank()) {
                    continue;
                }
                String fkName = spec.resolvedName(bp.targetTable());
                nextFks.add(new ForeignKeyMetadata(
                        fkName, spec.columns(), spec.referencedTable(),
                        spec.referencedColumns(), spec.onDelete(), spec.onUpdate()));
            }
        }
        return new AppliedOverrides(
                new TableBlueprint(bp.sourceTable(), bp.targetTable(), bp.tableType(),
                        nextPks, nextTgtCols, nextFks, bp.indexes()),
                keptSrcCols);
    }

    private TableMetadata inspectProviderTable(
            GridDataProvider provider,
            String sourceDs,
            String tableName,
            Map<String, String> sourceParams) throws Exception {
        if ("DERIVED".equalsIgnoreCase(provider.sourceKind()) && derivedDataService != null) {
            return derivedDataService.inspectTable(tableName, sourceParams);
        }
        return provider.inspectTable(sourceDs, tableName);
    }

    private QueryResult sampleProviderRows(
            GridDataProvider provider,
            String sourceDs,
            String tableName,
            Map<String, String> sourceParams,
            int limit) throws Exception {
        if ("DERIVED".equalsIgnoreCase(provider.sourceKind())
                && derivedDataService != null && derivedCatalog != null && derivedCatalog.contains(tableName)) {
            DerivedDatasourceConfig cfg = derivedCatalog.get(tableName);
            return derivedDataService.evaluateRaw(cfg, sourceParams, false);
        }
        return provider.listRows(sourceDs, tableName, sourceParams, limit, 0, null, null, null, null, null, true);
    }

    private TableBlueprint buildBlueprintFromProvider(
            TableMetadata meta,
            String targetTable,
            List<Map<String, Object>> sampleRows) {
        List<ColumnBlueprint> cols = new ArrayList<>(meta.columns().size());
        for (ColumnMetadata col : meta.columns()) {
            DatasheetType dt = col.datasheetType() == null ? DatasheetType.UNKNOWN : col.datasheetType();
            if (dt == DatasheetType.UNKNOWN) {
                dt = inferDatasheetType(col.name(), sampleRows);
            }
            cols.add(new ColumnBlueprint(
                    col.name(), dt, col.nativeType(), col.customType(),
                    col.primaryKey(), false, false, col.nullable(),
                    col.maxLength(), null, null, col.defaultValue()));
        }
        return new TableBlueprint(
                meta.tableName(), targetTable,
                meta.tableType() == null ? "TABLE" : meta.tableType(),
                meta.primaryKeyColumns() == null ? List.of() : meta.primaryKeyColumns(),
                cols, List.of(), List.of());
    }

    private static DatasheetType inferDatasheetType(String colName, List<Map<String, Object>> sampleRows) {
        if (sampleRows == null || sampleRows.isEmpty()) {
            return DatasheetType.STRING;
        }
        DatasheetType inferred = null;
        for (Map<String, Object> row : sampleRows) {
            if (row == null) continue;
            Object v = row.get(colName);
            if (v == null) continue;
            DatasheetType sample;
            if (v instanceof Boolean) sample = DatasheetType.BOOLEAN;
            else if (v instanceof Byte || v instanceof Short || v instanceof Integer || v instanceof Long) sample = DatasheetType.INTEGER;
            else if (v instanceof Number) sample = DatasheetType.DECIMAL;
            else if (v instanceof java.util.UUID) sample = DatasheetType.UUID;
            else if (v instanceof byte[]) sample = DatasheetType.BINARY;
            else if (v instanceof String s && s.length() > 255) sample = DatasheetType.TEXT;
            else sample = DatasheetType.STRING;
            if (inferred == null) inferred = sample;
            else if (inferred != sample) {
                if ((inferred == DatasheetType.INTEGER && sample == DatasheetType.DECIMAL)
                        || (inferred == DatasheetType.DECIMAL && sample == DatasheetType.INTEGER)) {
                    inferred = DatasheetType.DECIMAL;
                } else {
                    inferred = DatasheetType.STRING;
                    break;
                }
            }
        }
        return inferred == null ? DatasheetType.STRING : inferred;
    }

    private TransferOutcome transferProviderData(
            String sourceDs,
            String targetDs,
            DbmsDialect tgtDialect,
            TableBlueprint bp,
            List<ColumnBlueprint> srcCols,
            Map<String, String> sourceParams,
            String action,
            int batchSize,
            boolean includeFks,
            List<String> warnings) throws SQLException {
        List<Map<String, Object>> rows = readAllRowsFromSource(
                sourceDs, false, DbmsDialect.STANDARD, bp.sourceTable(), srcCols, bp.columns(),
                sourceParams, batchSize);
        List<ColumnBlueprint> copyTgtCols;
        if ("APPEND".equals(action) || "TRUNCATE_AND_LOAD".equals(action)) {
            TableMetadata targetMeta = introspector.inspectTable(targetDs, bp.targetTable());
            Map<String, ColumnMetadata> targetByLower = new HashMap<>();
            for (ColumnMetadata tc : targetMeta.columns()) {
                targetByLower.put(tc.name().toLowerCase(Locale.ROOT), tc);
            }
            copyTgtCols = new ArrayList<>();
            for (ColumnBlueprint bpCol : bp.columns()) {
                ColumnMetadata tc = targetByLower.get(bpCol.name().toLowerCase(Locale.ROOT));
                if (tc != null) {
                    copyTgtCols.add(new ColumnBlueprint(
                            tc.name(),
                            tc.datasheetType() == null ? bpCol.datasheetType() : tc.datasheetType(),
                            tc.nativeType(), tc.customType(), tc.primaryKey(),
                            bpCol.autoIncrement(), bpCol.autoGeneratedUuid(), tc.nullable(),
                            tc.maxLength(), bpCol.precision(), bpCol.scale(), tc.defaultValue()));
                }
            }
            if (copyTgtCols.isEmpty()) {
                throw new IllegalStateException(
                        "No matching columns found between source '" + bp.sourceTable()
                                + "' and existing target '" + bp.targetTable() + "'.");
            }
        } else {
            copyTgtCols = bp.columns();
        }

        String insertSql = "INSERT INTO " + tgtDialect.quoteIdentifier(bp.targetTable())
                + " (" + String.join(", ", copyTgtCols.stream().map(c -> tgtDialect.quoteIdentifier(c.name())).toList()) + ")"
                + " VALUES (" + String.join(", ", copyTgtCols.stream().map(tgtDialect::insertPlaceholder).toList()) + ")";

        long targetBefore = 0L;
        long rowsCopied = 0L;
        try (Connection tgtConn = catalog.getConnection(targetDs)) {
            if (tgtDialect == DbmsDialect.SQLITE) {
                disableSqliteForeignKeys(tgtConn);
            }
            boolean prevAuto = tgtConn.getAutoCommit();
            tgtConn.setAutoCommit(false);
            try {
                if ("TRUNCATE_AND_LOAD".equals(action)) {
                    try (Statement st = tgtConn.createStatement()) {
                        st.execute(tgtDialect.buildDeleteAllDdl(bp.targetTable()));
                    }
                } else if ("APPEND".equals(action)) {
                    targetBefore = countOnConnection(tgtConn, tgtDialect, bp.targetTable());
                }
                try (PreparedStatement insPs = tgtConn.prepareStatement(insertSql)) {
                    int pending = 0;
                    for (Map<String, Object> row : rows) {
                        for (int i = 0; i < copyTgtCols.size(); i++) {
                            Object val = row.get(copyTgtCols.get(i).name());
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
                tgtConn.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    tgtConn.rollback();
                } catch (SQLException suppressed) {
                    e.addSuppressed(suppressed);
                }
                throw e;
            } finally {
                try {
                    tgtConn.setAutoCommit(prevAuto);
                } catch (SQLException ignored) {
                }
                if (tgtDialect == DbmsDialect.SQLITE) {
                    execPragmaQuietly(tgtConn, "PRAGMA foreign_keys = ON");
                }
            }
            if (tgtDialect == DbmsDialect.SQLITE && includeFks) {
                checkSqliteForeignKeys(tgtConn, bp.targetTable(), warnings);
            }
            long targetAfter = countOnConnection(tgtConn, tgtDialect, bp.targetTable());
            long expectedAfter = "APPEND".equals(action) ? targetBefore + rowsCopied : rowsCopied;
            return new TransferOutcome(rowsCopied, expectedAfter, targetAfter, targetAfter == expectedAfter, null);
        }
    }

    private List<Map<String, Object>> readAllRowsFromSource(
            String sourceDs,
            boolean sourceIsSql,
            DbmsDialect srcDialect,
            String tableName,
            List<ColumnBlueprint> srcCols,
            List<ColumnBlueprint> tgtCols,
            Map<String, String> sourceParams,
            int batchSize) throws SQLException {
        if (sourceIsSql) {
            List<Map<String, Object>> out = new ArrayList<>();
            String selectSql = "SELECT "
                    + String.join(", ", srcCols.stream().map(c -> srcDialect.quoteIdentifier(c.name())).toList())
                    + " FROM " + srcDialect.quoteIdentifier(tableName);
            try (Connection srcConn = catalog.getConnection(sourceDs);
                 PreparedStatement ps = srcConn.prepareStatement(selectSql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 0; i < srcCols.size(); i++) {
                        String key = i < tgtCols.size() ? tgtCols.get(i).name() : srcCols.get(i).name();
                        row.put(key, srcDialect.readSourceValue(rs, i + 1, srcCols.get(i)));
                    }
                    out.add(row);
                }
            }
            return out;
        }
        try {
            GridDataProvider provider = providerRegistry.resolve(sourceDs);
            String canonical = provider.canonicalizeDatasourceId(sourceDs);
            if ("DERIVED".equalsIgnoreCase(provider.sourceKind())
                    && derivedDataService != null && derivedCatalog != null && derivedCatalog.contains(tableName)) {
                DerivedDatasourceConfig cfg = derivedCatalog.get(tableName);
                QueryResult raw = derivedDataService.evaluateRaw(cfg, sourceParams, false);
                return remapRowKeys(raw.getRows(), srcCols, tgtCols);
            }
            List<Map<String, Object>> collected = new ArrayList<>();
            int pageSize = Math.clamp(batchSize, 100, 1000);
            int offset = 0;
            String cursor = null;
            int safetyPages = 0;
            while (safetyPages++ < 500) {
                QueryResult page = provider.listRows(
                        canonical, tableName, sourceParams, pageSize, offset,
                        cursor, null, null, null, null, false);
                if (page.getRows().isEmpty()) {
                    break;
                }
                collected.addAll(remapRowKeys(page.getRows(), srcCols, tgtCols));
                if (page.getPageInfo() == null || !page.getPageInfo().hasMore()) {
                    break;
                }
                String nextCursor = page.getPageInfo().nextCursor();
                if (nextCursor != null && !nextCursor.isBlank() && !nextCursor.equals(cursor)) {
                    cursor = nextCursor;
                    offset = 0;
                } else {
                    offset += page.getRows().size();
                }
            }
            return collected;
        } catch (Exception e) {
            throw new SQLException("Failed reading rows from '" + sourceDs + "." + tableName + "': " + e.getMessage(), e);
        }
    }

    private static List<Map<String, Object>> remapRowKeys(
            List<Map<String, Object>> rows,
            List<ColumnBlueprint> srcCols,
            List<ColumnBlueprint> tgtCols) {
        if (srcCols.size() != tgtCols.size()) {
            return rows;
        }
        boolean anyRenamed = false;
        for (int i = 0; i < srcCols.size(); i++) {
            if (!srcCols.get(i).name().equals(tgtCols.get(i).name())) {
                anyRenamed = true;
                break;
            }
        }
        if (!anyRenamed) {
            return rows;
        }
        List<Map<String, Object>> remapped = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> next = new LinkedHashMap<>();
            for (int i = 0; i < srcCols.size(); i++) {
                next.put(tgtCols.get(i).name(), row.get(srcCols.get(i).name()));
            }
            remapped.add(next);
        }
        return remapped;
    }

    private String resolveNonSqlSourceKind(String sourceDs) {
        if (providerRegistry == null) {
            return "CUSTOM";
        }
        try {
            return providerRegistry.resolve(sourceDs).sourceKind();
        } catch (Exception ignored) {
            return "CUSTOM";
        }
    }

    private static String guessProductFromJdbcUrl(String jdbcUrl) {
        if (jdbcUrl == null) return "SQLite";
        String lower = jdbcUrl.toLowerCase(Locale.ROOT);
        if (lower.startsWith("jdbc:sqlite:")) return "SQLite";
        if (lower.startsWith("jdbc:h2:")) return "H2";
        if (lower.startsWith("jdbc:postgresql:")) return "PostgreSQL";
        if (lower.startsWith("jdbc:mariadb:")) return "MariaDB";
        if (lower.startsWith("jdbc:mysql:")) return "MySQL";
        if (lower.startsWith("jdbc:sqlserver:")) return "Microsoft SQL Server";
        if (lower.startsWith("jdbc:oracle:")) return "Oracle";
        return "SQL";
    }

    private static String findCaseInsensitiveValue(Map<String, String> map, String key) {
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static String prependCtes(List<String> ctes, String sql) {
        if (ctes.isEmpty()) {
            return sql;
        }
        String trimmed = sql.trim();
        if (trimmed.toUpperCase(Locale.ROOT).startsWith("WITH ")) {
            return "WITH " + String.join(",\n     ", ctes) + ",\n     " + trimmed.substring(5).trim();
        }
        return "WITH " + String.join(",\n     ", ctes) + "\n" + trimmed;
    }

    private static String inlineParametersAsSqlLiterals(
            String sql,
            Map<String, Object> resolvedValues,
            DbmsDialect dialect) {
        return ViewParameterSupport.scanSql(sql, (name, _, _) -> {
            Object val = null;
            for (Map.Entry<String, Object> e : resolvedValues.entrySet()) {
                if (e.getKey().equalsIgnoreCase(name)) {
                    val = e.getValue();
                    break;
                }
            }
            return switch (val) {
                case null -> "NULL";
                case Number n -> String.valueOf(n);
                case Boolean b -> (dialect == DbmsDialect.SQLITE || dialect == DbmsDialect.ORACLE || dialect == DbmsDialect.SQLSERVER)
                        ? (b ? "1" : "0") : (b ? "TRUE" : "FALSE");
                default -> "'" + String.valueOf(val).replace("'", "''") + "'";
            };
        }, false);
    }

    private static String sanitizeSlug(String raw) {
        String s = raw == null ? "item" : raw.trim().replaceAll("[^A-Za-z0-9_-]+", "_").replaceAll("^_+|_+$", "");
        return s.isEmpty() ? "item" : s;
    }

    private static String sanitizeDefaultSqlTableName(String raw) {
        String s = raw == null ? "table" : raw.trim().replaceAll("[^A-Za-z0-9_]+", "_").replaceAll("^_+|_+$", "");
        return s.isEmpty() ? "table_data" : s;
    }

    private static String sanitizeAlias(String raw) {
        String s = sanitizeDefaultSqlTableName(raw);
        return Character.isDigit(s.charAt(0)) ? "t_" + s : s;
    }
}
