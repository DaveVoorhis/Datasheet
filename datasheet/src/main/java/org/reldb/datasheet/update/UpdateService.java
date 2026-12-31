package org.reldb.datasheet.update;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.config.EnvPlaceholderResolver;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.derived.MissingViewParametersException;
import org.reldb.datasheet.derived.ViewParameterSupport;
import org.reldb.datasheet.execution.GuardedMutationService;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.tx.TxBranchManager;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Validates, previews (dry-run), manages, and executes declarative Updates
 * ({@code INSERT}, {@code MERGE}, {@code DELETE}) from any source datasource (SQL, REST, linked
 * {@code ds://}, Programmatic, File, Git, View, or System) into any writeable target datasource.
 */
@RequiredArgsConstructor
public class UpdateService {

    private static final int MAX_SAMPLE_OUTCOMES = 100;
    private static final int INPUT_PAGE_SIZE = 5000;
    private static final int MAX_INPUT_ROWS = 100_000;
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$-]*");

    private final UpdateCatalog catalog;
    private final DerivedDatasourceCatalog derivedCatalog;
    private final DataProviderRegistry providerRegistry;
    private final GuardedMutationService mutationService;
    private final JdbcDataService jdbcDataService;
    private final DatasourceCatalog sqlCatalog;
    private final TxBranchManager txBranchManager;

    @Setter
    private volatile IamService iamService;
    @Setter
    private volatile GridEventBus eventBus;

    private record ValidatedSource(
            GridDataProvider provider,
            String canonicalDatasourceId,
            TableMetadata schema,
            String canonicalTableName) {
    }

    private record ValidatedTarget(
            GridDataProvider provider,
            String canonicalDatasourceId,
            TableMetadata schema,
            String canonicalTableName) {
    }

    private record ColumnMappingPlan(
            List<String> inputColumns,
            List<String> targetColumns,
            Map<String, String> inputToTarget,
            List<String> matchedColumns,
            List<String> ignoredColumns,
            List<String> targetToInputPkCols,
            List<String> warnings) {
    }

    private record SourceReadResult(
            List<String> columns,
            List<Map<String, Object>> rows) {
    }

    public List<DerivedDatasourceConfig.ViewParameter> effectiveParameters(UpdateConfig cfg) {
        if (cfg == null || !DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(cfg.sourceDatasourceId())
                || derivedCatalog == null) {
            return List.of();
        }
        List<DerivedDatasourceConfig.ViewParameter> collected = new ArrayList<>();
        Set<String> visitedViews = new LinkedHashSet<>();
        Set<String> seenLower = new LinkedHashSet<>();
        collectViewParameters(cfg.sourceTableName(), visitedViews, seenLower, Set.of(), collected);
        if (collected.isEmpty()) {
            return List.of();
        }
        Map<String, String> bound = cfg.sourceParams();
        if (bound == null || bound.isEmpty()) {
            return List.copyOf(collected);
        }
        List<DerivedDatasourceConfig.ViewParameter> withDefaults = new ArrayList<>(collected.size());
        for (DerivedDatasourceConfig.ViewParameter p : collected) {
            String boundVal = lookupStringValue(bound, p.name());
            if (isNonBlankValue(boundVal)) {
                withDefaults.add(new DerivedDatasourceConfig.ViewParameter(
                        p.name(), p.type(), p.label(), p.description(), p.required(), boundVal));
            } else {
                withDefaults.add(p);
            }
        }
        return List.copyOf(withDefaults);
    }

    private void collectViewParameters(
            String viewName,
            Set<String> visitedViews,
            Set<String> seenLower,
            Set<String> boundByParentLower,
            List<DerivedDatasourceConfig.ViewParameter> out) {
        if (viewName == null || viewName.isBlank()) {
            return;
        }
        String viewKey = viewName.trim().toLowerCase(Locale.ROOT);
        if (!visitedViews.add(viewKey)) {
            return;
        }
        Optional<DerivedDatasourceCatalog.Entry> entryOpt = derivedCatalog.findEntry(viewName);
        if (entryOpt.isEmpty()) {
            return;
        }
        DerivedDatasourceConfig vCfg = entryOpt.get().config();
        for (DerivedDatasourceConfig.ViewParameter vp : vCfg.effectiveParameters()) {
            if (vp == null) {
                continue;
            }
            String key = vp.name().toLowerCase(Locale.ROOT);
            if (!boundByParentLower.contains(key) && seenLower.add(key)) {
                out.add(vp);
            }
        }
        if (vCfg.inputs() != null) {
            for (DerivedDatasourceConfig.DerivedInput input : vCfg.inputs()) {
                if (input == null || !DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(input.datasourceId())) {
                    continue;
                }
                Set<String> childBound = new LinkedHashSet<>(boundByParentLower);
                if (input.queryParams() != null) {
                    input.queryParams().keySet().forEach(k -> {
                        if (k != null && !k.isBlank()) {
                            String clean = k.trim().toLowerCase(Locale.ROOT);
                            childBound.add(clean);
                            if (clean.startsWith("param.")) {
                                childBound.add(clean.substring("param.".length()));
                            }
                        }
                    });
                }
                collectViewParameters(input.tableName(), visitedViews, seenLower, childBound, out);
            }
        }
    }

    public Map<String, Object> summaryMap(UpdateCatalog.Entry entry) {
        return UpdateCatalog.summaryMap(entry, effectiveParameters(entry.config()));
    }

    public List<Map<String, Object>> listSummaries() {
        return catalog.listConfigs().stream()
                .map(cfg -> catalog.findEntry(cfg.id()).orElseThrow())
                .map(this::summaryMap)
                .toList();
    }

    public UpdateConfig createOrUpdate(UpdateConfig config) throws Exception {
        validateId(config.id());
        ValidatedSource source = resolveAndValidateSource(config);
        ValidatedTarget target = resolveAndValidateTarget(config);
        UpdateConfig canonical = config
                .withSource(source.canonicalDatasourceId(), source.canonicalTableName())
                .withTarget(target.canonicalDatasourceId(), target.canonicalTableName());
        catalog.register(canonical);
        if (eventBus != null) {
            eventBus.publish("UPDATE_SAVED", UpdateConfig.DATASOURCE_ID, canonical.id());
        }
        return canonical;
    }

    public synchronized UpdateConfig rename(String oldId, String newId) {
        String cleanOld = UpdateConfig.normalizeId(oldId);
        String cleanNew = UpdateConfig.normalizeId(newId);
        validateId(cleanNew);
        UpdateConfig existing = catalog.get(cleanOld);
        String actualOld = existing.id();
        if (actualOld.equals(cleanNew)) {
            return existing;
        }
        if (!actualOld.equalsIgnoreCase(cleanNew) && catalog.contains(cleanNew)) {
            throw new IllegalArgumentException("Update already exists: " + cleanNew);
        }
        UpdateConfig renamed = existing.withId(cleanNew);
        catalog.renameEntry(actualOld, renamed);
        if (eventBus != null) {
            eventBus.publish("UPDATE_SAVED", UpdateConfig.DATASOURCE_ID, renamed.id());
        }
        return renamed;
    }

    public boolean delete(String id) {
        String key = UpdateConfig.normalizeId(id);
        validateId(key);
        boolean removed = catalog.unregister(key);
        if (removed && eventBus != null) {
            eventBus.publish("UPDATE_DELETED", UpdateConfig.DATASOURCE_ID, key);
        }
        return removed;
    }

    public record PreviewWithDigest(UpdateExecutionResult result, String digest) {
    }

    public boolean hasUpdate(String id) {
        return id != null && !id.isBlank() && catalog.contains(UpdateConfig.normalizeId(id));
    }

    public void enforceWritePermissions(String id) throws Exception {
        UpdateConfig cfg = catalog.get(UpdateConfig.normalizeId(id));
        validateId(cfg.id());
        ValidatedSource source = resolveAndValidateSource(cfg);
        ValidatedTarget target = resolveAndValidateTarget(cfg);
        UpdateConfig canonical = cfg
                .withSource(source.canonicalDatasourceId(), source.canonicalTableName())
                .withTarget(target.canonicalDatasourceId(), target.canonicalTableName());
        enforcePermissions(canonical, source, target, false);
    }

    public PreviewWithDigest previewWithDigest(
            String id,
            Map<String, ?> paramValues,
            Boolean continueOnErrorOverride,
            String txId) throws Exception {
        UpdateConfig cfg = catalog.get(UpdateConfig.normalizeId(id));
        validateId(cfg.id());
        ValidatedSource source = resolveAndValidateSource(cfg);
        ValidatedTarget target = resolveAndValidateTarget(cfg);
        UpdateConfig canonical = cfg
                .withSource(source.canonicalDatasourceId(), source.canonicalTableName())
                .withTarget(target.canonicalDatasourceId(), target.canonicalTableName());
        enforcePermissions(canonical, source, target, true);
        boolean continueOnError = continueOnErrorOverride != null
                ? continueOnErrorOverride
                : canonical.continueOnError();
        MessageDigest digest = newSha256();
        UpdateExecutionResult result = executeInternal(
                canonical, source, target, paramValues, true, continueOnError, txId, digest);
        return new PreviewWithDigest(result, "sha256:" + HexFormat.of().formatHex(digest.digest()));
    }

    public UpdateExecutionResult preview(UpdateConfig config, Map<String, ?> paramValues) throws Exception {
        validateId(config.id());
        ValidatedSource source = resolveAndValidateSource(config);
        ValidatedTarget target = resolveAndValidateTarget(config);
        UpdateConfig canonical = config
                .withSource(source.canonicalDatasourceId(), source.canonicalTableName())
                .withTarget(target.canonicalDatasourceId(), target.canonicalTableName());
        enforcePermissions(canonical, source, target, true);
        return executeInternal(canonical, source, target, paramValues, true, true, null, null);
    }

    public UpdateExecutionResult previewSaved(String id, Map<String, ?> paramValues) throws Exception {
        UpdateConfig cfg = catalog.get(UpdateConfig.normalizeId(id));
        validateId(cfg.id());
        ValidatedSource source = resolveAndValidateSource(cfg);
        ValidatedTarget target = resolveAndValidateTarget(cfg);
        UpdateConfig canonical = cfg
                .withSource(source.canonicalDatasourceId(), source.canonicalTableName())
                .withTarget(target.canonicalDatasourceId(), target.canonicalTableName());
        enforcePermissions(canonical, source, target, true);
        return executeInternal(canonical, source, target, paramValues, true, true, null, null);
    }

    public UpdateExecutionResult execute(
            String id,
            Map<String, ?> paramValues,
            boolean dryRun,
            Boolean continueOnErrorOverride,
            String txId) throws Exception {
        UpdateConfig cfg = catalog.get(UpdateConfig.normalizeId(id));
        validateId(cfg.id());
        ValidatedSource source = resolveAndValidateSource(cfg);
        ValidatedTarget target = resolveAndValidateTarget(cfg);
        UpdateConfig canonical = cfg
                .withSource(source.canonicalDatasourceId(), source.canonicalTableName())
                .withTarget(target.canonicalDatasourceId(), target.canonicalTableName());
        enforcePermissions(canonical, source, target, dryRun);

        boolean continueOnError = continueOnErrorOverride != null
                ? continueOnErrorOverride
                : canonical.continueOnError();

        UpdateExecutionResult result = executeInternal(canonical, source, target, paramValues, dryRun, continueOnError, txId, null);
        if (!dryRun) {
            String status;
            String errorMsg = null;
            if (result.rolledBack()) {
                status = "ROLLED_BACK";
                errorMsg = firstFailureMessage(result);
            } else if (result.hasFailures()) {
                int applied = result.insertedCount() + result.updatedCount() + result.deletedCount();
                status = applied > 0 ? "PARTIAL" : "FAILED";
                errorMsg = firstFailureMessage(result);
            } else {
                status = "OK";
            }
            catalog.updateExecutionStatus(canonical.id(), status, result.toSummary(), errorMsg);
            if (!result.rolledBack()
                    && (result.insertedCount() + result.updatedCount() + result.deletedCount()) > 0
                    && eventBus != null) {
                eventBus.publish("UPDATE_EXECUTED", target.canonicalDatasourceId(), target.canonicalTableName());
            }
        }
        return result;
    }

    private static void validateId(String id) {
        if (id == null || id.isBlank() || !SAFE_IDENTIFIER.matcher(id.replace('-', '_')).matches()) {
            throw new IllegalArgumentException("Invalid update name: " + id);
        }
    }

    private ValidatedSource resolveAndValidateSource(UpdateConfig cfg) throws Exception {
        GridDataProvider provider = providerRegistry.resolve(cfg.sourceDatasourceId());
        String canonicalDs = provider.canonicalizeDatasourceId(cfg.sourceDatasourceId());
        TableMetadata meta = provider.inspectTable(canonicalDs, cfg.sourceTableName());
        String canonicalTable = (meta.tableName() == null || meta.tableName().isBlank())
                ? cfg.sourceTableName()
                : meta.tableName();
        return new ValidatedSource(provider, canonicalDs, meta, canonicalTable);
    }

    private ValidatedTarget resolveAndValidateTarget(UpdateConfig cfg) throws Exception {
        GridDataProvider provider = providerRegistry.resolve(cfg.targetDatasourceId());
        String canonicalDs = provider.canonicalizeDatasourceId(cfg.targetDatasourceId());
        if (provider.isTableReadOnly(canonicalDs, cfg.targetTableName())) {
            throw new IllegalArgumentException(
                    "Target '" + canonicalDs + "/" + cfg.targetTableName() + "' is read-only and cannot be updated");
        }
        TableMetadata meta = provider.inspectTable(canonicalDs, cfg.targetTableName());
        String canonicalTable = (meta.tableName() == null || meta.tableName().isBlank())
                ? cfg.targetTableName()
                : meta.tableName();
        if ("VIEW".equalsIgnoreCase(meta.tableType())) {
            throw new IllegalArgumentException(
                    "Target '" + canonicalDs + "/" + canonicalTable + "' is a SQL view and cannot be updated");
        }
        if (cfg.operation() == UpdateConfig.UpdateOperation.DELETE && "GIT".equalsIgnoreCase(provider.sourceKind())) {
            throw new IllegalArgumentException(
                    "DELETE is not supported on Git target '" + canonicalDs + "/" + canonicalTable + "'");
        }
        if (cfg.operation() == UpdateConfig.UpdateOperation.MERGE
                || cfg.operation() == UpdateConfig.UpdateOperation.DELETE) {
            if (meta.primaryKeyColumns().isEmpty()) {
                throw new IllegalArgumentException(
                        cfg.operation() + " requires target '" + canonicalDs + "/" + canonicalTable
                                + "' to have a primary key");
            }
            if (meta.primaryKeyColumns().size() > 1 && !"SQL".equalsIgnoreCase(provider.sourceKind())) {
                throw new IllegalArgumentException(
                        cfg.operation() + " on composite primary key " + meta.primaryKeyColumns()
                                + " is only supported for SQL targets (got " + provider.sourceKind() + ")");
            }
        }
        if (!cfg.columnMappings().isEmpty() && !meta.columns().isEmpty()) {
            for (Map.Entry<String, String> entry : cfg.columnMappings().entrySet()) {
                String targetCol = entry.getValue();
                if (meta.findColumn(targetCol).isEmpty()) {
                    throw new IllegalArgumentException(
                            "Mapped target column '" + targetCol + "' does not exist in '"
                                    + canonicalDs + "/" + canonicalTable + "'");
                }
            }
        }
        return new ValidatedTarget(provider, canonicalDs, meta, canonicalTable);
    }

    private void enforcePermissions(
            UpdateConfig cfg, ValidatedSource source, ValidatedTarget target, boolean dryRun) {
        IamService iam = this.iamService;
        if (iam == null || !iam.isAuthEnabled()) {
            return;
        }
        iam.requireTablePermission(source.canonicalDatasourceId(), source.canonicalTableName(), "read");
        String ds = target.canonicalDatasourceId();
        String tbl = target.canonicalTableName();
        if (dryRun) {
            iam.requireTablePermission(ds, tbl, "read");
            return;
        }
        switch (cfg.operation()) {
            case INSERT -> iam.requireTablePermission(ds, tbl, "insert");
            case MERGE -> {
                iam.requireTablePermission(ds, tbl, "read");
                iam.requireTablePermission(ds, tbl, "insert");
                iam.requireTablePermission(ds, tbl, "update");
            }
            case DELETE -> {
                iam.requireTablePermission(ds, tbl, "read");
                iam.requireTablePermission(ds, tbl, "delete");
            }
        }
    }

    private UpdateExecutionResult executeInternal(
            UpdateConfig cfg,
            ValidatedSource source,
            ValidatedTarget target,
            Map<String, ?> paramValues,
            boolean dryRun,
            boolean continueOnError,
            String callerTxId,
            MessageDigest digest) throws Exception {
        long startNanos = System.nanoTime();
        List<DerivedDatasourceConfig.ViewParameter> effectiveParams = effectiveParameters(cfg);

        Map<String, Object> mergedParams = new LinkedHashMap<>();
        if (cfg.sourceParams() != null) {
            cfg.sourceParams().forEach((k, v) -> putNormalizedParam(mergedParams, k, v));
        }
        if (paramValues != null) {
            paramValues.forEach((k, v) -> putNormalizedParam(mergedParams, k, v));
        }

        Map<String, Object> resolvedParams = new LinkedHashMap<>();
        Map<String, String> queryParams = new LinkedHashMap<>();
        mergedParams.forEach((k, v) -> {
            if (isNonBlankValue(v)) {
                queryParams.put(k, String.valueOf(v));
            }
        });

        List<String> missing = new ArrayList<>();
        for (DerivedDatasourceConfig.ViewParameter p : effectiveParams) {
            Object raw = lookupObjectValue(mergedParams, p.name());
            if (!isNonBlankValue(raw) && p.defaultValue() != null) {
                raw = p.defaultValue();
            }
            if (!isNonBlankValue(raw)) {
                if (p.isRequired()) {
                    missing.add(p.name());
                } else {
                    resolvedParams.put(p.name(), null);
                }
            } else {
                Object coerced = ViewParameterSupport.coerceValue(p, raw);
                resolvedParams.put(p.name(), coerced);
                removeParamCaseInsensitive(queryParams, p.name());
                queryParams.put(p.name(), String.valueOf(coerced));
            }
        }
        if (!missing.isEmpty()) {
            throw new MissingUpdateParametersException(cfg.id(), missing, effectiveParams);
        }

        // Read ALL source rows into memory FIRST so read connections are closed before any target writes
        // (avoids locks/deadlocks on self-referential updates such as inventory/Inventory -> inventory/Inventory).
        SourceReadResult raw;
        try {
            raw = fetchAllSourceRows(source, queryParams);
        } catch (MissingViewParametersException e) {
            throw new MissingUpdateParametersException(cfg.id(), e.getMissingParameters(), effectiveParams);
        }

        List<String> inputCols = raw.columns();
        List<Map<String, Object>> inputRows = raw.rows();
        List<String> targetCols = target.schema().columns().stream().map(ColumnMetadata::name).toList();
        List<String> targetPkCols = target.schema().primaryKeyColumns();

        if (digest != null) {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("updateId", cfg.id());
            header.put("operation", cfg.operation().name());
            header.put("sourceDatasourceId", source.canonicalDatasourceId());
            header.put("sourceTableName", source.canonicalTableName());
            header.put("targetDatasourceId", target.canonicalDatasourceId());
            header.put("targetTableName", target.canonicalTableName());
            header.put("resolvedParameters", resolvedParams);
            feedDigest(digest, header);
        }

        ColumnMappingPlan plan = buildMappingPlan(cfg, inputCols, target);
        List<String> warnings = new ArrayList<>(plan.warnings());
        List<UpdateExecutionResult.RowOutcome> sampleOutcomes = new ArrayList<>();
        boolean outcomesTruncated = false;

        int inserted = 0;
        int updated = 0;
        int deleted = 0;
        int unchanged = 0;
        int unmatched = 0;
        int rejected = 0;
        int errors = 0;
        boolean rolledBack = false;

        boolean hasCallerTx = callerTxId != null && !callerTxId.isBlank();
        boolean useLocalTx = !dryRun
                && !continueOnError
                && !hasCallerTx
                && "SQL".equalsIgnoreCase(target.provider().sourceKind())
                && txBranchManager != null
                && canUseImplicitLocalTransaction(target.canonicalDatasourceId());
        String effectiveTxId = useLocalTx
                ? ("upd-" + UUID.randomUUID())
                : (hasCallerTx ? callerTxId.trim() : null);

        boolean aborted = false;
        Set<String> seenDeleteKeys = new LinkedHashSet<>();

        try {
            for (int i = 0; i < inputRows.size(); i++) {
                Map<String, Object> inRow = inputRows.get(i);
                UpdateExecutionResult.RowOutcome outcome;
                try {
                    outcome = switch (cfg.operation()) {
                        case INSERT -> processInsertRow(i, inRow, target, plan, dryRun, effectiveTxId, warnings);
                        case MERGE -> processMergeRow(i, inRow, target, plan, dryRun, effectiveTxId);
                        case DELETE -> processDeleteRow(i, inRow, target, plan, dryRun, effectiveTxId, seenDeleteKeys);
                    };
                } catch (Exception e) {
                    String msg = (e.getMessage() == null || e.getMessage().isBlank())
                            ? e.getClass().getSimpleName()
                            : e.getMessage();
                    outcome = new UpdateExecutionResult.RowOutcome(i, "ERROR", null, inRow, null, msg, null);
                }

                if (outcome == null) {
                    // Duplicate delete key skipped cleanly
                    unchanged++;
                    continue;
                }

                switch (outcome.action()) {
                    case "INSERT" -> inserted++;
                    case "UPDATE" -> updated++;
                    case "DELETE" -> deleted++;
                    case "UNCHANGED" -> unchanged++;
                    case "UNMATCHED" -> unmatched++;
                    case "REJECTED" -> rejected++;
                    case "ERROR" -> errors++;
                    default -> {
                    }
                }

                boolean isFailure = "REJECTED".equals(outcome.action()) || "ERROR".equals(outcome.action());
                if (digest != null) {
                    feedOutcomeDigest(digest, outcome, inRow, target, plan, dryRun);
                }
                if (sampleOutcomes.size() < MAX_SAMPLE_OUTCOMES) {
                    sampleOutcomes.add(outcome);
                } else {
                    outcomesTruncated = true;
                    if (isFailure && sampleOutcomes.stream().noneMatch(o -> "REJECTED".equals(o.action()) || "ERROR".equals(o.action()))) {
                        sampleOutcomes.set(MAX_SAMPLE_OUTCOMES - 1, outcome);
                    }
                }

                if (isFailure && !continueOnError) {
                    aborted = true;
                    break;
                }
            }
        } catch (Throwable t) {
            if (useLocalTx) {
                try {
                    txBranchManager.rollback(effectiveTxId);
                } catch (Exception suppressed) {
                    t.addSuppressed(suppressed);
                }
            }
            throw t;
        }

        if (useLocalTx) {
            if (aborted) {
                txBranchManager.rollback(effectiveTxId);
                rolledBack = true;
                inserted = 0;
                updated = 0;
                deleted = 0;
                warnings.add("Rolled back SQL transaction after error/rejection.");
            } else {
                try {
                    txBranchManager.commit(effectiveTxId);
                } catch (Throwable t) {
                    try {
                        txBranchManager.rollback(effectiveTxId);
                    } catch (Exception suppressed) {
                        t.addSuppressed(suppressed);
                    }
                    throw t;
                }
            }
        }

        if (cfg.operation() == UpdateConfig.UpdateOperation.DELETE && seenDeleteKeys.size() < inputRows.size()) {
            int dupCount = inputRows.size() - seenDeleteKeys.size();
            warnings.add("Deduplicated " + dupCount + " duplicate primary key row(s) in DELETE input.");
        }

        if (digest != null) {
            Map<String, Object> counts = new LinkedHashMap<>();
            counts.put("inputRowCount", inputRows.size());
            counts.put("inserted", inserted);
            counts.put("updated", updated);
            counts.put("deleted", deleted);
            counts.put("unchanged", unchanged);
            counts.put("unmatched", unmatched);
            counts.put("rejected", rejected);
            counts.put("errors", errors);
            feedDigest(digest, counts);
        }

        long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        return new UpdateExecutionResult(
                cfg.id(),
                cfg.operation().name(),
                source.canonicalDatasourceId(),
                source.canonicalTableName(),
                target.canonicalDatasourceId(),
                target.canonicalTableName(),
                dryRun,
                rolledBack,
                inputRows.size(),
                inserted,
                updated,
                deleted,
                unchanged,
                unmatched,
                rejected,
                errors,
                durationMs,
                inputCols,
                targetCols,
                targetPkCols,
                plan.matchedColumns(),
                plan.ignoredColumns(),
                resolvedParams,
                warnings,
                sampleOutcomes,
                outcomesTruncated);
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 digest unavailable", e);
        }
    }

    private static void feedOutcomeDigest(
            MessageDigest digest,
            UpdateExecutionResult.RowOutcome outcome,
            Map<String, Object> inRow,
            ValidatedTarget target,
            ColumnMappingPlan plan,
            boolean dryRun) {
        String normalizedPk = outcome.primaryKey();
        Map<String, Object> normalizedMapped = outcome.mappedValues() == null
                ? null
                : new LinkedHashMap<>(outcome.mappedValues());

        if (dryRun && "INSERT".equals(outcome.action()) && target.schema() != null) {
            Set<String> autoUuidPkColsLower = new LinkedHashSet<>();
            for (ColumnMetadata col : target.schema().columns()) {
                if (col.primaryKey() && col.datasheetType() == DatasheetType.UUID && col.autoGenerated()) {
                    autoUuidPkColsLower.add(col.name().toLowerCase(Locale.ROOT));
                }
            }
            if (!autoUuidPkColsLower.isEmpty()) {
                Map<String, Object> mappedFromInput = mapInputRow(inRow, plan.inputToTarget());
                boolean singlePkAutoNormalized = false;
                for (String autoPkLower : autoUuidPkColsLower) {
                    Object inputVal = lookupCaseInsensitive(mappedFromInput, autoPkLower);
                    if (!isNonBlankValue(inputVal)) {
                        if (normalizedMapped != null) {
                            for (String key : List.copyOf(normalizedMapped.keySet())) {
                                if (key.equalsIgnoreCase(autoPkLower)) {
                                    normalizedMapped.put(key, "<auto-uuid>");
                                }
                            }
                        }
                        if (target.schema().primaryKeyColumns().size() == 1
                                && target.schema().primaryKeyColumns().getFirst().equalsIgnoreCase(autoPkLower)) {
                            singlePkAutoNormalized = true;
                        }
                    }
                }
                if (singlePkAutoNormalized) {
                    normalizedPk = "<auto-uuid>";
                }
            }
        }

        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("rowIndex", outcome.rowIndex());
        entry.put("action", outcome.action());
        entry.put("primaryKey", normalizedPk);
        entry.put("mappedValues", normalizedMapped);
        entry.put("existingValues", outcome.existingValues());
        entry.put("message", outcome.message());
        entry.put("rejectedColumn", outcome.rejectedColumn());
        feedDigest(digest, entry);
    }

    private static Object lookupCaseInsensitive(Map<String, Object> map, String targetLower) {
        if (map == null || targetLower == null) {
            return null;
        }
        for (Map.Entry<String, Object> e : map.entrySet()) {
            if (e.getKey() != null && e.getKey().toLowerCase(Locale.ROOT).equals(targetLower)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static void feedDigest(MessageDigest digest, Object value) {
        try {
            byte[] bytes = JsonSupport.MAPPER.writeValueAsBytes(canonicalizeForDigest(value));
            digest.update(bytes);
            digest.update((byte) '\n');
        } catch (Exception e) {
            throw new IllegalStateException("Failed computing update preview digest", e);
        }
    }

    private static Object canonicalizeForDigest(Object value) {
        return switch (value) {
            case null -> null;
            case Map<?, ?> map -> {
                TreeMap<String, Object> sorted = new TreeMap<>();
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    sorted.put(String.valueOf(e.getKey()), canonicalizeForDigest(e.getValue()));
                }
                yield sorted;
            }
            case List<?> list -> {
                List<Object> out = new ArrayList<>(list.size());
                for (Object item : list) {
                    out.add(canonicalizeForDigest(item));
                }
                yield out;
            }
            default -> value;
        };
    }

    private SourceReadResult fetchAllSourceRows(
            ValidatedSource source,
            Map<String, String> queryParams) throws Exception {
        List<Map<String, Object>> collected = new ArrayList<>();
        List<String> columns = List.of();
        String cursor = null;
        int offset = 0;
        while (collected.size() < MAX_INPUT_ROWS) {
            QueryResult page = source.provider().listRows(
                    source.canonicalDatasourceId(),
                    source.canonicalTableName(),
                    queryParams,
                    INPUT_PAGE_SIZE,
                    offset,
                    cursor,
                    null,
                    null,
                    null,
                    null,
                    false);
            if (columns.isEmpty() && page.getColumns() != null && !page.getColumns().isEmpty()) {
                columns = List.copyOf(page.getColumns());
            }
            List<Map<String, Object>> rows = page.getRows();
            if (rows == null || rows.isEmpty()) {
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
        if (columns.isEmpty() && source.schema() != null && !source.schema().columns().isEmpty()) {
            columns = source.schema().columns().stream().map(ColumnMetadata::name).toList();
        }
        return new SourceReadResult(columns, collected);
    }

    private UpdateExecutionResult.RowOutcome processInsertRow(
            int rowIndex,
            Map<String, Object> inRow,
            ValidatedTarget target,
            ColumnMappingPlan plan,
            boolean dryRun,
            String effectiveTxId,
            List<String> warnings) throws Exception {
        Map<String, Object> mapped = mapInputRow(inRow, plan.inputToTarget());
        omitBlankAutoGeneratedPk(mapped, target);
        if (mapped.isEmpty()) {
            return new UpdateExecutionResult.RowOutcome(
                    rowIndex, "ERROR", null, inRow, mapped, "Mapped insert row is empty", null);
        }
        String pkDisplay = extractDisplayPrimaryKey(target.schema().primaryKeyColumns(), mapped);
        if (dryRun) {
            GuardedMutationService.DryRunResult dry = mutationService.dryRunInsertRow(
                    target.canonicalDatasourceId(), target.canonicalTableName(), mapped, effectiveTxId, false);
            if (!dry.approved()) {
                return new UpdateExecutionResult.RowOutcome(
                        rowIndex, "REJECTED", pkDisplay, inRow, mapped, dry.rejectionReason(), dry.rejectedColumn());
            }
            Map<String, Object> previewRow = dry.afterRow() != null ? dry.afterRow() : mapped;
            String previewPk = extractDisplayPrimaryKey(target.schema().primaryKeyColumns(), previewRow);
            if (previewPk == null) {
                previewPk = pkDisplay;
            }
            if (target.schema().primaryKeyColumns().size() == 1 && previewPk != null) {
                try {
                    Optional<Map<String, Object>> exists = target.provider().findByPrimaryKey(
                            target.canonicalDatasourceId(), target.canonicalTableName(), previewPk, effectiveTxId);
                    if (exists.isPresent() && warnings.size() < 20) {
                        warnings.add("Row " + (rowIndex + 1) + ": primary key '" + previewPk + "' already exists in target.");
                    }
                } catch (Exception ignored) {
                }
            }
            return new UpdateExecutionResult.RowOutcome(rowIndex, "INSERT", previewPk, inRow, previewRow, null, null);
        }
        GuardedMutationService.MutationResult res = mutationService.insertRow(
                target.canonicalDatasourceId(), target.canonicalTableName(), mapped, effectiveTxId);
        if (!res.approved()) {
            return new UpdateExecutionResult.RowOutcome(
                    rowIndex, "REJECTED", pkDisplay, inRow, mapped, res.rejectionReason(), res.rejectedColumn());
        }
        String insertedPk = res.row() != null
                ? extractDisplayPrimaryKey(target.schema().primaryKeyColumns(), res.row())
                : pkDisplay;
        return new UpdateExecutionResult.RowOutcome(rowIndex, "INSERT", insertedPk, inRow, res.row() != null ? res.row() : mapped, null, null);
    }

    private UpdateExecutionResult.RowOutcome processMergeRow(
            int rowIndex,
            Map<String, Object> inRow,
            ValidatedTarget target,
            ColumnMappingPlan plan,
            boolean dryRun,
            String effectiveTxId) throws Exception {
        List<String> targetPkCols = target.schema().primaryKeyColumns();
        Map<String, Object> pkMap = extractPrimaryKeyValues(inRow, targetPkCols, plan.targetToInputPkCols());
        boolean hasAllPkValues = pkMap.size() == targetPkCols.size()
                && pkMap.values().stream().allMatch(UpdateService::isNonBlankValue);

        Map<String, Object> mappedAll = mapInputRow(inRow, plan.inputToTarget());
        // Always include extracted key column values under canonical target PK column names
        for (Map.Entry<String, Object> e : pkMap.entrySet()) {
            if (isNonBlankValue(e.getValue())) {
                mappedAll.put(e.getKey(), e.getValue());
            }
        }

        if (!hasAllPkValues) {
            if (targetPkCols.size() == 1 && isAutoGeneratableSinglePk(target)) {
                omitBlankAutoGeneratedPk(mappedAll, target);
                if (mappedAll.isEmpty()) {
                    return new UpdateExecutionResult.RowOutcome(
                            rowIndex, "ERROR", null, inRow, mappedAll, "Mapped insert row is empty", null);
                }
                if (dryRun) {
                    GuardedMutationService.DryRunResult dry = mutationService.dryRunInsertRow(
                            target.canonicalDatasourceId(), target.canonicalTableName(), mappedAll, effectiveTxId, false);
                    if (!dry.approved()) {
                        return new UpdateExecutionResult.RowOutcome(
                                rowIndex, "REJECTED", null, inRow, mappedAll, dry.rejectionReason(), dry.rejectedColumn());
                    }
                    Map<String, Object> previewRow = dry.afterRow() != null ? dry.afterRow() : mappedAll;
                    String previewPk = extractDisplayPrimaryKey(targetPkCols, previewRow);
                    return new UpdateExecutionResult.RowOutcome(rowIndex, "INSERT", previewPk, inRow, previewRow, "New auto-generated primary key", null);
                }
                GuardedMutationService.MutationResult res = mutationService.insertRow(
                        target.canonicalDatasourceId(), target.canonicalTableName(), mappedAll, effectiveTxId);
                if (!res.approved()) {
                    return new UpdateExecutionResult.RowOutcome(
                            rowIndex, "REJECTED", null, inRow, mappedAll, res.rejectionReason(), res.rejectedColumn());
                }
                String insertedPk = res.row() != null
                        ? extractDisplayPrimaryKey(targetPkCols, res.row())
                        : null;
                return new UpdateExecutionResult.RowOutcome(rowIndex, "INSERT", insertedPk, inRow, res.row() != null ? res.row() : mappedAll, null, null);
            }
            return new UpdateExecutionResult.RowOutcome(
                    rowIndex, "ERROR", null, inRow, mappedAll, "Missing primary key value for MERGE", null);
        }

        String pkDisplay = formatKeyDisplay(targetPkCols, pkMap);
        Optional<Map<String, Object>> existingOpt = findExistingByKey(target, pkMap, effectiveTxId);
        if (existingOpt.isEmpty()) {
            if (dryRun) {
                GuardedMutationService.DryRunResult dry = mutationService.dryRunInsertRow(
                        target.canonicalDatasourceId(), target.canonicalTableName(), mappedAll, effectiveTxId, false);
                if (!dry.approved()) {
                    return new UpdateExecutionResult.RowOutcome(
                            rowIndex, "REJECTED", pkDisplay, inRow, mappedAll, dry.rejectionReason(), dry.rejectedColumn());
                }
                return new UpdateExecutionResult.RowOutcome(
                        rowIndex, "INSERT", pkDisplay, inRow, dry.afterRow() != null ? dry.afterRow() : mappedAll, null, null);
            }
            GuardedMutationService.MutationResult res = mutationService.insertRow(
                    target.canonicalDatasourceId(), target.canonicalTableName(), mappedAll, effectiveTxId);
            if (!res.approved()) {
                return new UpdateExecutionResult.RowOutcome(
                        rowIndex, "REJECTED", pkDisplay, inRow, mappedAll, res.rejectionReason(), res.rejectedColumn());
            }
            return new UpdateExecutionResult.RowOutcome(rowIndex, "INSERT", pkDisplay, inRow, res.row() != null ? res.row() : mappedAll, null, null);
        }

        // Row exists: strip PK columns from update payload
        Map<String, Object> existingRow = existingOpt.get();
        Map<String, Object> updates = new LinkedHashMap<>();
        Set<String> pkLower = new LinkedHashSet<>();
        targetPkCols.forEach(c -> pkLower.add(c.toLowerCase(Locale.ROOT)));
        for (Map.Entry<String, Object> entry : mappedAll.entrySet()) {
            if (!pkLower.contains(entry.getKey().toLowerCase(Locale.ROOT))) {
                updates.put(entry.getKey(), entry.getValue());
            }
        }
        if (updates.isEmpty()) {
            return new UpdateExecutionResult.RowOutcome(
                    rowIndex, "UNCHANGED", pkDisplay, inRow, updates, "No non-key columns to update", null);
        }
        Map<String, Object> existingValues = extractMatchingValues(existingRow, updates.keySet());
        if (dryRun) {
            GuardedMutationService.DryRunResult dry = targetPkCols.size() == 1
                    ? mutationService.dryRunUpdateRow(
                            target.canonicalDatasourceId(), target.canonicalTableName(),
                            String.valueOf(pkMap.get(targetPkCols.getFirst())), updates, effectiveTxId, null, false)
                    : mutationService.dryRunUpdateRowByCompositeKey(
                            target.canonicalDatasourceId(), target.canonicalTableName(), pkMap, updates, effectiveTxId, false);
            if (!dry.approved()) {
                return new UpdateExecutionResult.RowOutcome(
                        rowIndex,
                        dry.notFound() ? "UNMATCHED" : "REJECTED",
                        pkDisplay, inRow, updates, existingValues, dry.rejectionReason(), dry.rejectedColumn());
            }
            Map<String, Object> previewUpdates = (dry.effectiveUpdates() != null && !dry.effectiveUpdates().isEmpty())
                    ? dry.effectiveUpdates() : updates;
            return new UpdateExecutionResult.RowOutcome(rowIndex, "UPDATE", pkDisplay, inRow, previewUpdates, existingValues, null, null);
        }

        GuardedMutationService.MutationResult res;
        if (targetPkCols.size() == 1) {
            String singlePk = String.valueOf(pkMap.get(targetPkCols.getFirst()));
            res = mutationService.updateRow(
                    target.canonicalDatasourceId(), target.canonicalTableName(), singlePk, updates, null, effectiveTxId);
        } else {
            res = mutationService.updateRowByCompositeKey(
                    target.canonicalDatasourceId(), target.canonicalTableName(), pkMap, updates, effectiveTxId);
        }
        if (!res.approved()) {
            return new UpdateExecutionResult.RowOutcome(
                    rowIndex,
                    res.notFound() ? "UNMATCHED" : "REJECTED",
                    pkDisplay,
                    inRow,
                    updates,
                    existingValues,
                    res.rejectionReason(),
                    res.rejectedColumn());
        }
        return new UpdateExecutionResult.RowOutcome(rowIndex, "UPDATE", pkDisplay, inRow, res.row() != null ? res.row() : updates, existingValues, null, null);
    }

    private UpdateExecutionResult.RowOutcome processDeleteRow(
            int rowIndex,
            Map<String, Object> inRow,
            ValidatedTarget target,
            ColumnMappingPlan plan,
            boolean dryRun,
            String effectiveTxId,
            Set<String> seenDeleteKeys) throws Exception {
        List<String> targetPkCols = target.schema().primaryKeyColumns();
        Map<String, Object> pkMap = extractPrimaryKeyValues(inRow, targetPkCols, plan.targetToInputPkCols());
        if (pkMap.size() != targetPkCols.size() || !pkMap.values().stream().allMatch(UpdateService::isNonBlankValue)) {
            return new UpdateExecutionResult.RowOutcome(
                    rowIndex, "ERROR", null, inRow, pkMap, "Missing primary key value for DELETE", null);
        }
        String pkDisplay = formatKeyDisplay(targetPkCols, pkMap);
        String dedupKey = formatDedupKey(targetPkCols, pkMap);
        if (!seenDeleteKeys.add(dedupKey)) {
            return null;
        }
        if (dryRun) {
            Optional<Map<String, Object>> existingOpt = findExistingByKey(target, pkMap, effectiveTxId);
            if (existingOpt.isEmpty()) {
                return new UpdateExecutionResult.RowOutcome(
                        rowIndex, "UNMATCHED", pkDisplay, inRow, pkMap, "No matching row in target", null);
            }
            GuardedMutationService.DryRunResult dry = targetPkCols.size() == 1
                    ? mutationService.dryRunDeleteRow(
                            target.canonicalDatasourceId(), target.canonicalTableName(),
                            String.valueOf(pkMap.get(targetPkCols.getFirst())), effectiveTxId, null, false)
                    : mutationService.dryRunDeleteRowByCompositeKey(
                            target.canonicalDatasourceId(), target.canonicalTableName(), pkMap, effectiveTxId, false);
            if (!dry.approved()) {
                return new UpdateExecutionResult.RowOutcome(
                        rowIndex,
                        dry.notFound() ? "UNMATCHED" : "REJECTED",
                        pkDisplay, inRow, pkMap, dry.rejectionReason(), dry.rejectedColumn());
            }
            return new UpdateExecutionResult.RowOutcome(rowIndex, "DELETE", pkDisplay, inRow, existingOpt.get(), null, null);
        }
        GuardedMutationService.MutationResult res;
        if (targetPkCols.size() == 1) {
            String singlePk = String.valueOf(pkMap.get(targetPkCols.getFirst()));
            res = mutationService.deleteRow(
                    target.canonicalDatasourceId(), target.canonicalTableName(), singlePk, effectiveTxId);
        } else {
            res = mutationService.deleteRowByCompositeKey(
                    target.canonicalDatasourceId(), target.canonicalTableName(), pkMap, effectiveTxId);
        }
        if (res.notFound()) {
            return new UpdateExecutionResult.RowOutcome(
                    rowIndex, "UNMATCHED", pkDisplay, inRow, pkMap, "No matching row in target", null);
        }
        if (!res.approved()) {
            return new UpdateExecutionResult.RowOutcome(
                    rowIndex, "REJECTED", pkDisplay, inRow, pkMap, res.rejectionReason(), res.rejectedColumn());
        }
        return new UpdateExecutionResult.RowOutcome(
                rowIndex, "DELETE", pkDisplay, inRow, res.row() != null ? res.row() : pkMap, null, null);
    }

    private Optional<Map<String, Object>> findExistingByKey(
            ValidatedTarget target,
            Map<String, Object> pkMap,
            String effectiveTxId) throws Exception {
        List<String> targetPkCols = target.schema().primaryKeyColumns();
        if (targetPkCols.size() == 1) {
            String singlePk = String.valueOf(pkMap.get(targetPkCols.getFirst()));
            return target.provider().findByPrimaryKey(
                    target.canonicalDatasourceId(), target.canonicalTableName(), singlePk, effectiveTxId);
        }
        return jdbcDataService.findByPrimaryKeyMap(
                target.canonicalDatasourceId(), target.canonicalTableName(), pkMap, effectiveTxId);
    }

    private ColumnMappingPlan buildMappingPlan(
            UpdateConfig cfg,
            List<String> inputCols,
            ValidatedTarget target) {
        TableMetadata meta = target.schema();
        List<String> targetCols = meta.columns().stream().map(ColumnMetadata::name).toList();
        List<String> targetPkCols = meta.primaryKeyColumns();
        List<String> warnings = new ArrayList<>();

        Map<String, String> inputToTarget = new LinkedHashMap<>();
        List<String> matched = new ArrayList<>();
        List<String> ignored = new ArrayList<>();

        if (cfg.operation() != UpdateConfig.UpdateOperation.DELETE) {
            if (targetCols.isEmpty()) {
                for (String inCol : inputCols) {
                    inputToTarget.put(inCol, inCol);
                    matched.add(inCol);
                }
            } else if (!cfg.columnMappings().isEmpty()) {
                for (Map.Entry<String, String> entry : cfg.columnMappings().entrySet()) {
                    String mappedIn = findCaseInsensitive(inputCols, entry.getKey());
                    if (mappedIn == null) {
                        throw new IllegalArgumentException(
                                "Mapped input column '" + entry.getKey() + "' was not produced by source '"
                                        + cfg.sourceDatasourceId() + "/" + cfg.sourceTableName() + "' " + inputCols);
                    }
                    String canonicalTgt = meta.findColumn(entry.getValue())
                            .map(ColumnMetadata::name)
                            .orElseThrow(() -> new IllegalArgumentException(
                                    "Mapped target column '" + entry.getValue() + "' does not exist in target '"
                                            + target.canonicalDatasourceId() + "/" + target.canonicalTableName() + "'"));
                    inputToTarget.put(mappedIn, canonicalTgt);
                    matched.add(canonicalTgt);
                }
                for (String inCol : inputCols) {
                    if (!inputToTarget.containsKey(inCol)) {
                        ignored.add(inCol);
                    }
                }
            } else {
                for (String inCol : inputCols) {
                    Optional<ColumnMetadata> tgtMatch = meta.findColumn(inCol);
                    if (tgtMatch.isPresent()) {
                        inputToTarget.put(inCol, tgtMatch.get().name());
                        matched.add(tgtMatch.get().name());
                    } else {
                        ignored.add(inCol);
                    }
                }
                if (!ignored.isEmpty()) {
                    warnings.add("Ignoring unmapped input column(s): " + String.join(", ", ignored));
                }
                if (matched.isEmpty()) {
                    throw new IllegalArgumentException(
                            "No input columns " + inputCols + " match target columns " + targetCols
                                    + " for '" + target.canonicalDatasourceId() + "/" + target.canonicalTableName() + "'");
                }
            }
        }

        List<String> targetToInputPkCols = new ArrayList<>();
        if (cfg.operation() == UpdateConfig.UpdateOperation.MERGE
                || cfg.operation() == UpdateConfig.UpdateOperation.DELETE) {
            if (!cfg.keyColumns().isEmpty()) {
                if (cfg.keyColumns().size() != targetPkCols.size()) {
                    throw new IllegalArgumentException(
                            "keyColumns " + cfg.keyColumns() + " must match target primary key count ("
                                    + targetPkCols.size() + ": " + targetPkCols + ")");
                }
                for (int i = 0; i < targetPkCols.size(); i++) {
                    String inCol = findCaseInsensitive(inputCols, cfg.keyColumns().get(i));
                    if (inCol == null) {
                        throw new IllegalArgumentException(
                                "Key column '" + cfg.keyColumns().get(i) + "' was not produced by source '"
                                        + cfg.sourceDatasourceId() + "/" + cfg.sourceTableName() + "' " + inputCols);
                    }
                    targetToInputPkCols.add(inCol);
                }
            } else if (cfg.operation() == UpdateConfig.UpdateOperation.DELETE
                    && targetPkCols.size() == 1
                    && inputCols.size() == 1) {
                targetToInputPkCols.add(inputCols.getFirst());
            } else {
                for (String tgtPk : targetPkCols) {
                    String viaMapping = null;
                    for (Map.Entry<String, String> entry : cfg.columnMappings().entrySet()) {
                        if (entry.getValue().equalsIgnoreCase(tgtPk)) {
                            viaMapping = findCaseInsensitive(inputCols, entry.getKey());
                            break;
                        }
                    }
                    String matchedIn = viaMapping != null ? viaMapping : findCaseInsensitive(inputCols, tgtPk);
                    if (matchedIn == null) {
                        throw new IllegalArgumentException(
                                cfg.operation() + " requires input column matching target primary key '" + tgtPk
                                        + "' (source produced " + inputCols + "). Specify keyColumns or columnMappings.");
                    }
                    targetToInputPkCols.add(matchedIn);
                }
            }
            if (cfg.operation() == UpdateConfig.UpdateOperation.DELETE) {
                matched.addAll(targetPkCols);
                for (String inCol : inputCols) {
                    if (targetToInputPkCols.stream().noneMatch(k -> k.equalsIgnoreCase(inCol))) {
                        ignored.add(inCol);
                    }
                }
                if (!ignored.isEmpty()) {
                    warnings.add("Ignoring non-key input column(s) for DELETE: " + String.join(", ", ignored));
                }
            }
        }

        return new ColumnMappingPlan(
                inputCols, targetCols, inputToTarget, matched, ignored, targetToInputPkCols, warnings);
    }

    private boolean canUseImplicitLocalTransaction(String datasourceId) {
        if (sqlCatalog == null || !sqlCatalog.exists(datasourceId)) {
            return false;
        }
        DatasourceConfig sqlCfg = sqlCatalog.getConfig(datasourceId);
        if (sqlCfg.maxPoolSize() != null && sqlCfg.maxPoolSize() < 2) {
            return false;
        }
        String resolvedUrl;
        try {
            resolvedUrl = EnvPlaceholderResolver.resolveForDatasource(datasourceId, sqlCfg.jdbcUrl());
        } catch (Exception e) {
            resolvedUrl = sqlCfg.jdbcUrl();
        }
        if (resolvedUrl == null) {
            return true;
        }
        String lower = resolvedUrl.toLowerCase(Locale.ROOT);
        return !(lower.startsWith("jdbc:sqlite:") && (lower.contains(":memory:") || lower.contains("mode=memory")));
    }

    private static void putNormalizedParam(Map<String, Object> target, String rawKey, Object val) {
        if (rawKey == null || rawKey.isBlank()) {
            return;
        }
        String key = rawKey.trim();
        if (key.startsWith("param.") && key.length() > "param.".length()) {
            key = key.substring("param.".length()).trim();
        }
        if (key.isEmpty()) {
            return;
        }
        String existing = findKeyCaseInsensitive(target, key);
        if (existing != null) {
            target.remove(existing);
        }
        target.put(key, val);
    }

    private static Object lookupObjectValue(Map<String, ?> map, String name) {
        if (map == null || map.isEmpty() || name == null) {
            return null;
        }
        if (map.containsKey(name)) {
            return map.get(name);
        }
        for (Map.Entry<String, ?> entry : map.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static String lookupStringValue(Map<String, String> map, String rawName) {
        if (map == null || map.isEmpty() || rawName == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : map.entrySet()) {
            String k = entry.getKey();
            if (k == null) {
                continue;
            }
            String clean = k.trim();
            if (clean.startsWith("param.") && clean.length() > "param.".length()) {
                clean = clean.substring("param.".length()).trim();
            }
            if (clean.equalsIgnoreCase(rawName)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static void removeParamCaseInsensitive(Map<String, String> map, String name) {
        map.keySet().removeIf(k -> k != null && k.equalsIgnoreCase(name));
    }

    private static Map<String, Object> mapInputRow(
            Map<String, Object> inRow,
            Map<String, String> inputToTarget) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : inputToTarget.entrySet()) {
            Object val = findValueCaseInsensitive(inRow, entry.getKey());
            out.put(entry.getValue(), val);
        }
        return out;
    }

    private static Map<String, Object> extractPrimaryKeyValues(
            Map<String, Object> inRow,
            List<String> targetPkCols,
            List<String> targetToInputPkCols) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < targetPkCols.size() && i < targetToInputPkCols.size(); i++) {
            Object val = findValueCaseInsensitive(inRow, targetToInputPkCols.get(i));
            if (val != null) {
                out.put(targetPkCols.get(i), val);
            }
        }
        return out;
    }

    private static void omitBlankAutoGeneratedPk(
            Map<String, Object> mapped,
            ValidatedTarget target) {
        if (!isAutoGeneratableSinglePk(target)) {
            return;
        }
        String pkCol = target.schema().primaryKeyColumns().getFirst();
        ColumnMetadata meta = target.schema().findColumn(pkCol).orElse(null);
        if (meta == null) {
            return;
        }
        String key = findKeyCaseInsensitive(mapped, meta.name());
        if (key != null && !isNonBlankValue(mapped.get(key))) {
            mapped.remove(key);
        }
    }

    private static boolean isAutoGeneratableSinglePk(ValidatedTarget target) {
        List<String> pkCols = target.schema().primaryKeyColumns();
        if (pkCols.size() != 1) {
            return false;
        }
        ColumnMetadata meta = target.schema().findColumn(pkCols.getFirst()).orElse(null);
        if (meta == null) {
            return false;
        }
        return meta.autoGenerated()
                || ("SQL".equalsIgnoreCase(target.provider().sourceKind())
                && meta.datasheetType() == DatasheetType.INTEGER);
    }

    private static String extractDisplayPrimaryKey(List<String> pkCols, Map<String, Object> row) {
        if (pkCols == null || pkCols.isEmpty() || row == null) {
            return null;
        }
        if (pkCols.size() == 1) {
            Object v = findValueCaseInsensitive(row, pkCols.getFirst());
            return isNonBlankValue(v) ? String.valueOf(v) : null;
        }
        List<String> parts = new ArrayList<>(pkCols.size());
        for (String pk : pkCols) {
            Object v = findValueCaseInsensitive(row, pk);
            if (!isNonBlankValue(v)) {
                return null;
            }
            parts.add(pk + "=" + v);
        }
        return String.join("|", parts);
    }

    private static String formatKeyDisplay(List<String> pkCols, Map<String, Object> pkMap) {
        if (pkCols.size() == 1) {
            Object v = pkMap.get(pkCols.getFirst());
            return v == null ? null : String.valueOf(v);
        }
        List<String> parts = new ArrayList<>(pkCols.size());
        for (String pk : pkCols) {
            parts.add(pk + "=" + pkMap.get(pk));
        }
        return String.join("|", parts);
    }

    private static String formatDedupKey(List<String> pkCols, Map<String, Object> pkMap) {
        List<String> parts = new ArrayList<>(pkCols.size());
        for (String pk : pkCols) {
            Object v = pkMap.get(pk);
            String s = v == null ? "" : String.valueOf(v);
            parts.add(pk.toLowerCase(Locale.ROOT) + "=" + s.length() + ":" + s);
        }
        return String.join("|", parts);
    }

    private static boolean isNonBlankValue(Object val) {
        if (val == null) {
            return false;
        }
        if (val instanceof String s) {
            return !s.isBlank();
        }
        return true;
    }

    private static String firstFailureMessage(UpdateExecutionResult result) {
        return result.sampleOutcomes().stream()
                .filter(o -> "REJECTED".equals(o.action()) || "ERROR".equals(o.action()))
                .map(UpdateExecutionResult.RowOutcome::message)
                .filter(m -> m != null && !m.isBlank())
                .findFirst()
                .orElse(null);
    }

    private static String findCaseInsensitive(List<String> cols, String target) {
        if (target == null) {
            return null;
        }
        for (String c : cols) {
            if (c != null && c.equalsIgnoreCase(target)) {
                return c;
            }
        }
        return null;
    }

    private static String findKeyCaseInsensitive(Map<String, ?> map, String key) {
        if (map.containsKey(key)) {
            return key;
        }
        for (String k : map.keySet()) {
            if (k != null && k.equalsIgnoreCase(key)) {
                return k;
            }
        }
        return null;
    }

    private static Map<String, Object> extractMatchingValues(Map<String, Object> existingRow, Set<String> columns) {
        if (existingRow == null || columns == null || columns.isEmpty()) {
            return null;
        }
        Map<String, Object> matched = new LinkedHashMap<>();
        for (String col : columns) {
            String actualKey = findKeyCaseInsensitive(existingRow, col);
            matched.put(col, actualKey != null ? existingRow.get(actualKey) : null);
        }
        return matched;
    }

    private static Object findValueCaseInsensitive(Map<String, Object> map, String key) {
        String actualKey = findKeyCaseInsensitive(map, key);
        return actualKey == null ? null : map.get(actualKey);
    }
}
