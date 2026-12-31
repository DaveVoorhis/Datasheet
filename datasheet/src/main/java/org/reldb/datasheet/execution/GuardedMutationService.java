package org.reldb.datasheet.execution;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.PreconditionFailedException;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.peer.PeerSiteClient;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.resource.ExternalDsDataService;
import org.reldb.datasheet.resource.RemoteRejectionException;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.stream.RowEditingRegistry;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.sdk.TriggerEvent;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Single hook-enforced mutation gate shared across Grid UI REST calls,
 * {@link SiteContext} plugin mutations, hosted {@code TABLE_RESOURCE} endpoints,
 * external REST datasources, and linked external {@code ds://} resources.
 */
@RequiredArgsConstructor
public class GuardedMutationService {

    private static final int MAX_HOOK_DEPTH = 8;
    private static final ThreadLocal<Integer> HOOK_DEPTH = ThreadLocal.withInitial(() -> 0);

    public record MutationResult(
            boolean approved,
            boolean notFound,
            int affected,
            String rejectedColumn,
            String rejectionReason,
            Map<String, Object> row) {

        public static MutationResult approved(int affected, Map<String, Object> row) {
            return new MutationResult(true, false, affected, null, null, row);
        }

        public static MutationResult rejected(String column, String reason) {
            return new MutationResult(false, false, 0, column, reason, null);
        }

        public static MutationResult notFound(String reason) {
            return new MutationResult(false, true, 0, null, reason, null);
        }
    }

    public record DryRunResult(
            boolean approved,
            boolean notFound,
            String rejectedColumn,
            String rejectionReason,
            Map<String, Object> beforeRow,
            Map<String, Object> afterRow,
            Map<String, Object> effectiveUpdates,
            String currentEtag,
            boolean hooksExecuted) {

        public static DryRunResult approved(
                Map<String, Object> beforeRow,
                Map<String, Object> afterRow,
                Map<String, Object> effectiveUpdates,
                String currentEtag,
                boolean hooksExecuted) {
            return new DryRunResult(true, false, null, null, beforeRow, afterRow, effectiveUpdates, currentEtag, hooksExecuted);
        }

        public static DryRunResult rejected(
                String column,
                String reason,
                Map<String, Object> beforeRow,
                String currentEtag,
                boolean hooksExecuted) {
            return new DryRunResult(false, false, column, reason, beforeRow, null, null, currentEtag, hooksExecuted);
        }

        public static DryRunResult notFound(String reason) {
            return new DryRunResult(false, true, null, reason, null, null, null, null, false);
        }
    }

    private final String siteId;
    private final DataProviderRegistry providerRegistry;
    private final JdbcDataService jdbcDataService;
    private final HookRegistry hookRegistry;
    private final LogicExecutor logicExecutor;
    private final PeerSiteClient peerClient;
    private final ExternalDsDataService externalDsDataService;
    @Setter
    private volatile GridEventBus eventBus;
    @Setter
    private volatile DatasheetTypeService typeService;
    @Setter
    private volatile RowEditingRegistry rowEditingRegistry;
    @Setter
    private volatile Supplier<String> activeDatasheetIdSupplier;
    @Setter
    private volatile IamService iamService;

    private void requireTableWritePermission(String datasourceId, String tableName, String action) {
        IamService iam = this.iamService;
        if (iam != null && iam.isAuthEnabled() && !IamService.isSystemControlPlaneDatasource(datasourceId)) {
            iam.requireTablePermission(datasourceId, tableName, action);
        }
    }

    public SiteContext createContext(String defaultDatasourceId, String txId) {
        return createContext(defaultDatasourceId, txId, false);
    }

    public SiteContext createContext(String defaultDatasourceId, String txId, boolean dryRun) {
        LocalSiteContext ctx = new LocalSiteContext(
                siteId, defaultDatasourceId, jdbcDataService, externalDsDataService, providerRegistry,
                this, peerClient, dryRun);
        if (txId != null && !txId.isBlank()) {
            ctx.joinTransaction(txId);
        }
        return ctx;
    }

    public DryRunResult dryRunInsertRow(
            String datasourceId,
            String tableName,
            Map<String, Object> values,
            String txId,
            boolean enforceWriteRbac) {
        if (enforceWriteRbac) {
            requireTableWritePermission(datasourceId, tableName, "insert");
        }
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        Map<String, Object> effective = values == null ? new LinkedHashMap<>() : new LinkedHashMap<>(values);
        TableMetadata rawSchema = safeInspectSchema(provider, datasourceId, tableName);
        TableMetadata schema = (typeService != null && rawSchema != null)
                ? typeService.enrichSchema(rawSchema)
                : rawSchema;
        if (schema != null) {
            for (ColumnMetadata col : schema.columns()) {
                if (col.primaryKey() && col.datasheetType() == DatasheetType.UUID && col.autoGenerated()) {
                    String existingKey = findKeyCaseInsensitive(effective, col.name());
                    Object existingVal = existingKey == null ? null : effective.get(existingKey);
                    boolean missingOrBlank = existingVal == null
                            || (existingVal instanceof String s && s.isBlank());
                    if (missingOrBlank) {
                        if (existingKey != null && !existingKey.equals(col.name())) {
                            effective.remove(existingKey);
                        }
                        effective.put(col.name(), UUID.randomUUID().toString());
                    }
                }
            }
        }
        if (effective.isEmpty()) {
            throw new IllegalArgumentException("Insert payload must contain at least one column");
        }
        if (typeService != null) {
            DatasheetTypeService.ValidationOutcome typeOutcome =
                    typeService.validateAndNormalizeRow(schema, datasourceId, tableName, effective, effective);
            if (!typeOutcome.valid()) {
                return DryRunResult.rejected(typeOutcome.rejectedColumn(), typeOutcome.reason(), null, null, false);
            }
            effective = new LinkedHashMap<>(typeOutcome.normalizedValues());
        }
        List<PluginHook> tableHooks = findTableLevelHooks(datasourceId, tableName);
        boolean ranHooks = !tableHooks.isEmpty();
        ActionResponse tableVerdict = executeHookList(
                tableHooks, TriggerEvent.EventType.INSERT, datasourceId, tableName, null, null, null, null, effective, txId, true);
        if (tableVerdict.isRejected()) {
            return DryRunResult.rejected(null, tableVerdict.getReason(), null, null, true);
        }
        for (Map.Entry<String, Object> entry : List.copyOf(effective.entrySet())) {
            List<PluginHook> colHooks = findColumnOnlyHooks(datasourceId, tableName, entry.getKey());
            if (!colHooks.isEmpty()) {
                ranHooks = true;
            }
            ActionResponse verdict = executeHookList(
                    colHooks, TriggerEvent.EventType.INSERT, datasourceId, tableName, null,
                    entry.getKey(), null, entry.getValue(), effective, txId, true);
            if (verdict.isRejected()) {
                return DryRunResult.rejected(entry.getKey(), verdict.getReason(), null, null, true);
            }
            if (verdict.isModified()) {
                effective.put(entry.getKey(), verdict.getModifiedValue());
            }
        }
        return DryRunResult.approved(null, effective, effective, null, ranHooks);
    }

    public DryRunResult dryRunUpdateRow(
            String datasourceId,
            String tableName,
            String pk,
            Map<String, Object> updates,
            String txId,
            RowPrecondition precondition,
            boolean enforceWriteRbac) throws Exception {
        if (updates == null || updates.isEmpty()) {
            throw new IllegalArgumentException("Update body must include at least one column update");
        }
        if (enforceWriteRbac) {
            requireTableWritePermission(datasourceId, tableName, "update");
        }
        RowPrecondition effPre = precondition == null ? RowPrecondition.NONE : precondition;
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        Optional<Map<String, Object>> existingOpt = provider.findByPrimaryKey(datasourceId, tableName, pk, txId);
        if (existingOpt.isEmpty()) {
            if (!effPre.isEmpty()) {
                throw new PreconditionFailedException(
                        412, null, "Row '" + pk + "' no longer exists (deleted concurrently)",
                        buildPreconditionDetails(datasourceId, tableName, pk, null, effPre.ifMatch(), true, List.of()));
            }
            return DryRunResult.notFound("Row not found for primary key: " + pk);
        }
        Map<String, Object> existingRow = existingOpt.get();
        TableMetadata schema = safeInspectSchema(provider, datasourceId, tableName);
        String currentEtag = HttpEtagSupport.strongEtagForRow(existingRow);
        verifyPrecondition(effPre, datasourceId, tableName, pk, schema, existingRow, currentEtag);

        Map<String, Object> candidateUpdates = new LinkedHashMap<>(updates);
        if (typeService != null) {
            Map<String, Object> mergedContext = mergeRow(existingRow, candidateUpdates);
            DatasheetTypeService.ValidationOutcome typeOutcome =
                    typeService.validateAndNormalizeRow(schema, datasourceId, tableName, candidateUpdates, mergedContext);
            if (!typeOutcome.valid()) {
                return DryRunResult.rejected(typeOutcome.rejectedColumn(), typeOutcome.reason(), existingRow, currentEtag, false);
            }
            candidateUpdates = new LinkedHashMap<>(typeOutcome.normalizedValues());
        }
        Map<String, Object> approvedUpdates = new LinkedHashMap<>();
        List<PluginHook> tableHooks = findTableLevelHooks(datasourceId, tableName);
        boolean ranHooks = !tableHooks.isEmpty();
        ActionResponse tableVerdict = executeHookList(
                tableHooks, TriggerEvent.EventType.UPDATE, datasourceId, tableName, pk, null, null, null, existingRow, txId, true);
        if (tableVerdict.isRejected()) {
            return DryRunResult.rejected(null, tableVerdict.getReason(), existingRow, currentEtag, true);
        }
        for (Map.Entry<String, Object> entry : candidateUpdates.entrySet()) {
            String col = entry.getKey();
            Object oldVal = findCaseInsensitive(existingRow, col);
            Object newVal = entry.getValue();
            List<PluginHook> colHooks = findColumnOnlyHooks(datasourceId, tableName, col);
            if (!colHooks.isEmpty()) {
                ranHooks = true;
            }
            ActionResponse verdict = executeHookList(
                    colHooks, TriggerEvent.EventType.UPDATE, datasourceId, tableName, pk, col, oldVal, newVal, existingRow, txId, true);
            if (verdict.isRejected()) {
                return DryRunResult.rejected(col, verdict.getReason(), existingRow, currentEtag, true);
            }
            approvedUpdates.put(col, verdict.isModified() ? verdict.getModifiedValue() : newVal);
        }
        return DryRunResult.approved(existingRow, mergeRow(existingRow, approvedUpdates), approvedUpdates, currentEtag, ranHooks);
    }

    public DryRunResult dryRunDeleteRow(
            String datasourceId,
            String tableName,
            String pk,
            String txId,
            RowPrecondition precondition,
            boolean enforceWriteRbac) throws Exception {
        if (enforceWriteRbac) {
            requireTableWritePermission(datasourceId, tableName, "delete");
        }
        RowPrecondition effPre = precondition == null ? RowPrecondition.NONE : precondition;
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        Optional<Map<String, Object>> existingOpt = provider.findByPrimaryKey(datasourceId, tableName, pk, txId);
        if (existingOpt.isEmpty()) {
            if (!effPre.isEmpty()) {
                throw new PreconditionFailedException(
                        412, null, "Row '" + pk + "' no longer exists (deleted concurrently)",
                        buildPreconditionDetails(datasourceId, tableName, pk, null, effPre.ifMatch(), true, List.of()));
            }
            return DryRunResult.notFound("Row not found for primary key: " + pk);
        }
        Map<String, Object> existingRow = existingOpt.get();
        TableMetadata schema = safeInspectSchema(provider, datasourceId, tableName);
        String currentEtag = HttpEtagSupport.strongEtagForRow(existingRow);
        verifyPrecondition(effPre, datasourceId, tableName, pk, schema, existingRow, currentEtag);

        List<PluginHook> deleteHooks = findMatchingHooks(datasourceId, tableName, null);
        boolean ranHooks = !deleteHooks.isEmpty();
        ActionResponse verdict = executeHookList(
                deleteHooks, TriggerEvent.EventType.DELETE, datasourceId, tableName, pk, null, null, null, existingRow, txId, true);
        if (verdict.isRejected()) {
            return DryRunResult.rejected(null, verdict.getReason(), existingRow, currentEtag, true);
        }
        return DryRunResult.approved(existingRow, null, Map.of(), currentEtag, ranHooks);
    }

    public DryRunResult dryRunUpdateRowByCompositeKey(
            String datasourceId,
            String tableName,
            Map<String, Object> pkValues,
            Map<String, Object> updates,
            String txId,
            boolean enforceWriteRbac) throws Exception {
        if (updates == null || updates.isEmpty()) {
            throw new IllegalArgumentException("Update body must include at least one column update");
        }
        if (enforceWriteRbac) {
            requireTableWritePermission(datasourceId, tableName, "update");
        }
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        TableMetadata schema = safeInspectSchema(provider, datasourceId, tableName);
        String compositeKey = formatCompositeRowKey(schema, pkValues);
        Optional<Map<String, Object>> existingOpt = jdbcDataService.findByPrimaryKeyMap(datasourceId, tableName, pkValues, txId);
        if (existingOpt.isEmpty()) {
            return DryRunResult.notFound("Row not found for primary key: " + compositeKey);
        }
        Map<String, Object> existingRow = existingOpt.get();
        String currentEtag = HttpEtagSupport.strongEtagForRow(existingRow);
        Map<String, Object> candidateUpdates = new LinkedHashMap<>(updates);
        if (typeService != null) {
            Map<String, Object> mergedContext = mergeRow(existingRow, candidateUpdates);
            DatasheetTypeService.ValidationOutcome typeOutcome =
                    typeService.validateAndNormalizeRow(schema, datasourceId, tableName, candidateUpdates, mergedContext);
            if (!typeOutcome.valid()) {
                return DryRunResult.rejected(typeOutcome.rejectedColumn(), typeOutcome.reason(), existingRow, currentEtag, false);
            }
            candidateUpdates = new LinkedHashMap<>(typeOutcome.normalizedValues());
        }
        Map<String, Object> approvedUpdates = new LinkedHashMap<>();
        List<PluginHook> tableHooks = findTableLevelHooks(datasourceId, tableName);
        boolean ranHooks = !tableHooks.isEmpty();
        ActionResponse tableVerdict = executeHookList(
                tableHooks, TriggerEvent.EventType.UPDATE, datasourceId, tableName, compositeKey, null, null, null, existingRow, txId, true);
        if (tableVerdict.isRejected()) {
            return DryRunResult.rejected(null, tableVerdict.getReason(), existingRow, currentEtag, true);
        }
        for (Map.Entry<String, Object> entry : candidateUpdates.entrySet()) {
            String col = entry.getKey();
            Object oldVal = findCaseInsensitive(existingRow, col);
            Object newVal = entry.getValue();
            List<PluginHook> colHooks = findColumnOnlyHooks(datasourceId, tableName, col);
            if (!colHooks.isEmpty()) {
                ranHooks = true;
            }
            ActionResponse verdict = executeHookList(
                    colHooks, TriggerEvent.EventType.UPDATE, datasourceId, tableName, compositeKey, col, oldVal, newVal, existingRow, txId, true);
            if (verdict.isRejected()) {
                return DryRunResult.rejected(col, verdict.getReason(), existingRow, currentEtag, true);
            }
            approvedUpdates.put(col, verdict.isModified() ? verdict.getModifiedValue() : newVal);
        }
        return DryRunResult.approved(existingRow, mergeRow(existingRow, approvedUpdates), approvedUpdates, currentEtag, ranHooks);
    }

    public DryRunResult dryRunDeleteRowByCompositeKey(
            String datasourceId,
            String tableName,
            Map<String, Object> pkValues,
            String txId,
            boolean enforceWriteRbac) throws Exception {
        if (enforceWriteRbac) {
            requireTableWritePermission(datasourceId, tableName, "delete");
        }
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        TableMetadata schema = safeInspectSchema(provider, datasourceId, tableName);
        String compositeKey = formatCompositeRowKey(schema, pkValues);
        Optional<Map<String, Object>> existingOpt = jdbcDataService.findByPrimaryKeyMap(datasourceId, tableName, pkValues, txId);
        if (existingOpt.isEmpty()) {
            return DryRunResult.notFound("Row not found for primary key: " + compositeKey);
        }
        Map<String, Object> existingRow = existingOpt.get();
        String currentEtag = HttpEtagSupport.strongEtagForRow(existingRow);
        List<PluginHook> deleteHooks = findMatchingHooks(datasourceId, tableName, null);
        boolean ranHooks = !deleteHooks.isEmpty();
        ActionResponse verdict = executeHookList(
                deleteHooks, TriggerEvent.EventType.DELETE, datasourceId, tableName, compositeKey, null, null, null, existingRow, txId, true);
        if (verdict.isRejected()) {
            return DryRunResult.rejected(null, verdict.getReason(), existingRow, currentEtag, true);
        }
        return DryRunResult.approved(existingRow, null, Map.of(), currentEtag, ranHooks);
    }

    public MutationResult insertRow(
            String datasourceId,
            String tableName,
            Map<String, Object> values,
            String txId) throws Exception {
        requireTableWritePermission(datasourceId, tableName, "insert");
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        Map<String, Object> effective = values == null ? new LinkedHashMap<>() : new LinkedHashMap<>(values);

        TableMetadata rawSchema = safeInspectSchema(provider, datasourceId, tableName);
        TableMetadata schema = (typeService != null && rawSchema != null)
                ? typeService.enrichSchema(rawSchema)
                : rawSchema;

        if (schema != null) {
            for (ColumnMetadata col : schema.columns()) {
                if (col.primaryKey() && col.datasheetType() == DatasheetType.UUID && col.autoGenerated()) {
                    String existingKey = findKeyCaseInsensitive(effective, col.name());
                    Object existingVal = existingKey == null ? null : effective.get(existingKey);
                    boolean missingOrBlank = existingVal == null
                            || (existingVal instanceof String s && s.isBlank());
                    if (missingOrBlank) {
                        if (existingKey != null && !existingKey.equals(col.name())) {
                            effective.remove(existingKey);
                        }
                        effective.put(col.name(), UUID.randomUUID().toString());
                    }
                }
            }
        }

        if (effective.isEmpty()) {
            throw new IllegalArgumentException("Insert payload must contain at least one column");
        }

        if (typeService != null) {
            DatasheetTypeService.ValidationOutcome typeOutcome =
                    typeService.validateAndNormalizeRow(schema, datasourceId, tableName, effective, effective);
            if (!typeOutcome.valid()) {
                return MutationResult.rejected(typeOutcome.rejectedColumn(), typeOutcome.reason());
            }
            effective = new LinkedHashMap<>(typeOutcome.normalizedValues());
        }

        // Run table-level hooks (columnName == null) once per row mutation.
        ActionResponse tableVerdict = runTableLevelHooks(
                TriggerEvent.EventType.INSERT, datasourceId, tableName, null, effective, txId);
        if (tableVerdict.isRejected()) {
            return MutationResult.rejected(null, tableVerdict.getReason());
        }
        for (Map.Entry<String, Object> entry : List.copyOf(effective.entrySet())) {
            ActionResponse verdict = runColumnOnlyHooks(
                    TriggerEvent.EventType.INSERT, datasourceId, tableName, null,
                    entry.getKey(), null, entry.getValue(), effective, txId);
            if (verdict.isRejected()) {
                return MutationResult.rejected(entry.getKey(), verdict.getReason());
            }
            if (verdict.isModified()) {
                effective.put(entry.getKey(), verdict.getModifiedValue());
            }
        }

        try {
            Map<String, Object> inserted = provider.insertRow(datasourceId, tableName, effective, txId);
            if ((txId == null || txId.isBlank()) && schema != null && schema.primaryKeyColumns().size() == 1) {
                String pkCol = schema.primaryKeyColumns().getFirst();
                Object pkVal = findCaseInsensitive(inserted, pkCol);
                if (pkVal != null) {
                    try {
                        inserted = provider.findByPrimaryKey(datasourceId, tableName, String.valueOf(pkVal))
                                .orElse(inserted);
                    } catch (Exception ignored) {
                        // Fall back to raw inserted map when read-back is unsupported by a provider
                    }
                }
            }
            if (eventBus != null && (txId == null || txId.isBlank())) {
                eventBus.publish("ROW_INSERTED", datasourceId, tableName, null, inserted, null);
            }
            return MutationResult.approved(1, inserted);
        } catch (RemoteRejectionException ex) {
            return MutationResult.rejected(ex.getRejectedColumn(), ex.getReason());
        }
    }

    public MutationResult updateRow(
            String datasourceId,
            String tableName,
            String pk,
            Map<String, Object> updates,
            String methodOverride,
            String txId) throws Exception {
        return updateRow(datasourceId, tableName, pk, updates, methodOverride, txId, RowPrecondition.NONE);
    }

    public MutationResult updateRow(
            String datasourceId,
            String tableName,
            String pk,
            Map<String, Object> updates,
            String methodOverride,
            String txId,
            RowPrecondition precondition) throws Exception {
        if (updates == null || updates.isEmpty()) {
            throw new IllegalArgumentException("Update body must include at least one column update");
        }
        requireTableWritePermission(datasourceId, tableName, "update");
        RowPrecondition effPre = precondition == null ? RowPrecondition.NONE : precondition;
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        Optional<Map<String, Object>> existingOpt = provider.findByPrimaryKey(datasourceId, tableName, pk, txId);
        if (existingOpt.isEmpty()) {
            if (!effPre.isEmpty()) {
                throw new PreconditionFailedException(
                        412,
                        null,
                        "Row '" + pk + "' no longer exists (deleted concurrently)",
                        buildPreconditionDetails(datasourceId, tableName, pk, null, effPre.ifMatch(), true, List.of()));
            }
            return MutationResult.notFound("Row not found for primary key: " + pk);
        }

        Map<String, Object> existingRow = existingOpt.get();
        TableMetadata schema = safeInspectSchema(provider, datasourceId, tableName);
        String currentEtag = HttpEtagSupport.strongEtagForRow(existingRow);
        verifyPrecondition(effPre, datasourceId, tableName, pk, schema, existingRow, currentEtag);

        Map<String, Object> candidateUpdates = new LinkedHashMap<>(updates);
        if (typeService != null) {
            Map<String, Object> mergedContext = mergeRow(existingRow, candidateUpdates);
            DatasheetTypeService.ValidationOutcome typeOutcome =
                    typeService.validateAndNormalizeRow(schema, datasourceId, tableName, candidateUpdates, mergedContext);
            if (!typeOutcome.valid()) {
                return MutationResult.rejected(typeOutcome.rejectedColumn(), typeOutcome.reason());
            }
            candidateUpdates = new LinkedHashMap<>(typeOutcome.normalizedValues());
        }
        Map<String, Object> approvedUpdates = new LinkedHashMap<>();

        List<PluginHook> tableHooks = findTableLevelHooks(datasourceId, tableName);
        boolean ranHooks = !tableHooks.isEmpty();
        ActionResponse tableVerdict = executeHookList(
                tableHooks, TriggerEvent.EventType.UPDATE, datasourceId, tableName, pk, null, null, null, existingRow, txId);
        if (tableVerdict.isRejected()) {
            return MutationResult.rejected(null, tableVerdict.getReason());
        }
        for (Map.Entry<String, Object> entry : candidateUpdates.entrySet()) {
            String col = entry.getKey();
            Object oldVal = findCaseInsensitive(existingRow, col);
            Object newVal = entry.getValue();

            List<PluginHook> colHooks = findColumnOnlyHooks(datasourceId, tableName, col);
            if (!colHooks.isEmpty()) {
                ranHooks = true;
            }
            ActionResponse verdict = executeHookList(
                    colHooks, TriggerEvent.EventType.UPDATE, datasourceId, tableName, pk, col, oldVal, newVal, existingRow, txId);
            if (verdict.isRejected()) {
                return MutationResult.rejected(col, verdict.getReason());
            }
            approvedUpdates.put(col, verdict.isModified() ? verdict.getModifiedValue() : newVal);
        }

        boolean useCas = !effPre.isEmpty() || ranHooks;
        try {
            int affected = useCas
                    ? provider.updateRowIfMatches(datasourceId, tableName, pk, approvedUpdates, existingRow, methodOverride, txId)
                    : provider.updateRow(datasourceId, tableName, pk, approvedUpdates, methodOverride, txId);
            if (affected == 0) {
                if (useCas) {
                    throw buildConcurrentModificationException(
                            provider, datasourceId, tableName, pk, schema, existingRow, effPre, txId);
                }
                return MutationResult.notFound("Row not found for primary key: " + pk);
            }
            Map<String, Object> updatedRow = (txId != null && !txId.isBlank())
                    ? mergeRow(existingRow, approvedUpdates)
                    : provider.findByPrimaryKey(datasourceId, tableName, pk)
                            .orElseGet(() -> mergeRow(existingRow, approvedUpdates));
            if (eventBus != null && (txId == null || txId.isBlank())) {
                eventBus.publish("ROW_UPDATED", datasourceId, tableName, pk, updatedRow, null);
            }
            return MutationResult.approved(affected, updatedRow);
        } catch (RemoteRejectionException ex) {
            return MutationResult.rejected(ex.getRejectedColumn(), ex.getReason());
        }
    }

    private static Map<String, Object> mergeRow(Map<String, Object> base, Map<String, Object> updates) {
        Map<String, Object> merged = new LinkedHashMap<>(base);
        merged.putAll(updates);
        return merged;
    }

    public MutationResult deleteRow(
            String datasourceId,
            String tableName,
            String pk,
            String txId) throws Exception {
        return deleteRow(datasourceId, tableName, pk, txId, RowPrecondition.NONE);
    }

    public MutationResult deleteRow(
            String datasourceId,
            String tableName,
            String pk,
            String txId,
            RowPrecondition precondition) throws Exception {
        requireTableWritePermission(datasourceId, tableName, "delete");
        RowPrecondition effPre = precondition == null ? RowPrecondition.NONE : precondition;
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        Optional<Map<String, Object>> existingOpt = provider.findByPrimaryKey(datasourceId, tableName, pk, txId);
        if (existingOpt.isEmpty()) {
            if (!effPre.isEmpty()) {
                throw new PreconditionFailedException(
                        412,
                        null,
                        "Row '" + pk + "' no longer exists (deleted concurrently)",
                        buildPreconditionDetails(datasourceId, tableName, pk, null, effPre.ifMatch(), true, List.of()));
            }
            return MutationResult.notFound("Row not found for primary key: " + pk);
        }
        Map<String, Object> existingRow = existingOpt.get();
        TableMetadata schema = safeInspectSchema(provider, datasourceId, tableName);
        String currentEtag = HttpEtagSupport.strongEtagForRow(existingRow);
        verifyPrecondition(effPre, datasourceId, tableName, pk, schema, existingRow, currentEtag);

        List<PluginHook> deleteHooks = findMatchingHooks(datasourceId, tableName, null);
        boolean ranHooks = !deleteHooks.isEmpty();
        ActionResponse verdict = executeHookList(
                deleteHooks, TriggerEvent.EventType.DELETE, datasourceId, tableName, pk, null, null, null, existingRow, txId);
        if (verdict.isRejected()) {
            return MutationResult.rejected(null, verdict.getReason());
        }
        boolean useCas = !effPre.isEmpty() || ranHooks;
        try {
            int deleted = useCas
                    ? provider.deleteRowIfMatches(datasourceId, tableName, pk, existingRow, txId)
                    : provider.deleteRow(datasourceId, tableName, pk, txId);
            if (deleted == 0) {
                if (useCas) {
                    throw buildConcurrentModificationException(
                            provider, datasourceId, tableName, pk, schema, existingRow, effPre, txId);
                }
                return MutationResult.notFound("Row not found for primary key: " + pk);
            }
            if (txId == null || txId.isBlank()) {
                if (eventBus != null) {
                    eventBus.publish("ROW_DELETED", datasourceId, tableName, pk, existingRow, null);
                }
                if (rowEditingRegistry != null) {
                    String dsScope = activeDatasheetIdSupplier != null ? activeDatasheetIdSupplier.get() : null;
                    rowEditingRegistry.clearRow(dsScope, datasourceId, tableName, pk);
                }
            }
            return MutationResult.approved(deleted, existingRow);
        } catch (RemoteRejectionException ex) {
            return MutationResult.rejected(ex.getRejectedColumn(), ex.getReason());
        }
    }

    public MutationResult updateRowByCompositeKey(
            String datasourceId,
            String tableName,
            Map<String, Object> pkValues,
            Map<String, Object> updates,
            String txId) throws Exception {
        if (updates == null || updates.isEmpty()) {
            throw new IllegalArgumentException("Update body must include at least one column update");
        }
        requireTableWritePermission(datasourceId, tableName, "update");
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        TableMetadata schema = safeInspectSchema(provider, datasourceId, tableName);
        String compositeKey = formatCompositeRowKey(schema, pkValues);
        Optional<Map<String, Object>> existingOpt = jdbcDataService.findByPrimaryKeyMap(datasourceId, tableName, pkValues, txId);
        if (existingOpt.isEmpty()) {
            return MutationResult.notFound("Row not found for primary key: " + compositeKey);
        }

        Map<String, Object> existingRow = existingOpt.get();
        Map<String, Object> candidateUpdates = new LinkedHashMap<>(updates);
        if (typeService != null) {
            Map<String, Object> mergedContext = mergeRow(existingRow, candidateUpdates);
            DatasheetTypeService.ValidationOutcome typeOutcome =
                    typeService.validateAndNormalizeRow(schema, datasourceId, tableName, candidateUpdates, mergedContext);
            if (!typeOutcome.valid()) {
                return MutationResult.rejected(typeOutcome.rejectedColumn(), typeOutcome.reason());
            }
            candidateUpdates = new LinkedHashMap<>(typeOutcome.normalizedValues());
        }
        Map<String, Object> approvedUpdates = new LinkedHashMap<>();

        ActionResponse tableVerdict = runTableLevelHooks(
                TriggerEvent.EventType.UPDATE, datasourceId, tableName, compositeKey, existingRow, txId);
        if (tableVerdict.isRejected()) {
            return MutationResult.rejected(null, tableVerdict.getReason());
        }
        for (Map.Entry<String, Object> entry : candidateUpdates.entrySet()) {
            String col = entry.getKey();
            Object oldVal = findCaseInsensitive(existingRow, col);
            Object newVal = entry.getValue();

            ActionResponse verdict = runColumnOnlyHooks(
                    TriggerEvent.EventType.UPDATE, datasourceId, tableName, compositeKey,
                    col, oldVal, newVal, existingRow, txId);
            if (verdict.isRejected()) {
                return MutationResult.rejected(col, verdict.getReason());
            }
            approvedUpdates.put(col, verdict.isModified() ? verdict.getModifiedValue() : newVal);
        }

        try {
            int affected = jdbcDataService.updateRowByPrimaryKeyMap(datasourceId, tableName, pkValues, approvedUpdates, txId);
            if (affected == 0) {
                return MutationResult.notFound("Row not found for primary key: " + compositeKey);
            }
            Map<String, Object> updatedRow = (txId != null && !txId.isBlank())
                    ? mergeRow(existingRow, approvedUpdates)
                    : jdbcDataService.findByPrimaryKeyMap(datasourceId, tableName, pkValues, null)
                            .orElseGet(() -> mergeRow(existingRow, approvedUpdates));
            if (eventBus != null && (txId == null || txId.isBlank())) {
                eventBus.publish("ROW_UPDATED", datasourceId, tableName, compositeKey, updatedRow, null);
            }
            return MutationResult.approved(affected, updatedRow);
        } catch (RemoteRejectionException ex) {
            return MutationResult.rejected(ex.getRejectedColumn(), ex.getReason());
        }
    }

    public MutationResult deleteRowByCompositeKey(
            String datasourceId,
            String tableName,
            Map<String, Object> pkValues,
            String txId) throws Exception {
        requireTableWritePermission(datasourceId, tableName, "delete");
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        TableMetadata schema = safeInspectSchema(provider, datasourceId, tableName);
        String compositeKey = formatCompositeRowKey(schema, pkValues);
        Optional<Map<String, Object>> existingOpt = jdbcDataService.findByPrimaryKeyMap(datasourceId, tableName, pkValues, txId);
        if (existingOpt.isEmpty()) {
            return MutationResult.notFound("Row not found for primary key: " + compositeKey);
        }
        ActionResponse verdict = runHooks(
                TriggerEvent.EventType.DELETE, datasourceId, tableName, compositeKey,
                null, null, null, existingOpt.get(), txId);
        if (verdict.isRejected()) {
            return MutationResult.rejected(null, verdict.getReason());
        }
        try {
            int deleted = jdbcDataService.deleteRowByPrimaryKeyMap(datasourceId, tableName, pkValues, txId);
            if (deleted == 0) {
                return MutationResult.notFound("Row not found for primary key: " + compositeKey);
            }
            if (eventBus != null && (txId == null || txId.isBlank())) {
                eventBus.publish("ROW_DELETED", datasourceId, tableName, compositeKey, existingOpt.get(), null);
            }
            return MutationResult.approved(deleted, existingOpt.get());
        } catch (RemoteRejectionException ex) {
            return MutationResult.rejected(ex.getRejectedColumn(), ex.getReason());
        }
    }

    private static String formatCompositeRowKey(TableMetadata schema, Map<String, Object> pkValues) {
        if (pkValues == null || pkValues.isEmpty()) {
            return "";
        }
        List<String> cols = (schema != null && !schema.primaryKeyColumns().isEmpty())
                ? schema.primaryKeyColumns()
                : new ArrayList<>(pkValues.keySet());
        List<String> parts = new ArrayList<>(cols.size());
        for (String col : cols) {
            Object val = findCaseInsensitive(pkValues, col);
            parts.add(col + "=" + (val == null ? "null" : val));
        }
        return String.join("|", parts);
    }

    private List<PluginHook> findTableLevelHooks(String datasourceId, String tableName) {
        return findMatchingHooks(datasourceId, tableName, null).stream()
                .filter(h -> h.columnName() == null || h.columnName().isBlank())
                .toList();
    }

    private List<PluginHook> findColumnOnlyHooks(String datasourceId, String tableName, String columnName) {
        return findMatchingHooks(datasourceId, tableName, columnName).stream()
                .filter(h -> h.columnName() != null && !h.columnName().isBlank())
                .toList();
    }

    private ActionResponse runTableLevelHooks(
            TriggerEvent.EventType type,
            String datasourceId,
            String tableName,
            String rowKey,
            Map<String, Object> row,
            String txId) {
        return executeHookList(
                findTableLevelHooks(datasourceId, tableName),
                type, datasourceId, tableName, rowKey, null, null, null, row, txId);
    }

    private ActionResponse runColumnOnlyHooks(
            TriggerEvent.EventType type,
            String datasourceId,
            String tableName,
            String rowKey,
            String columnName,
            Object oldValue,
            Object newValue,
            Map<String, Object> row,
            String txId) {
        return executeHookList(
                findColumnOnlyHooks(datasourceId, tableName, columnName),
                type, datasourceId, tableName, rowKey, columnName, oldValue, newValue, row, txId);
    }

    private void verifyPrecondition(
            RowPrecondition effPre,
            String datasourceId,
            String tableName,
            String pk,
            TableMetadata schema,
            Map<String, Object> existingRow,
            String currentEtag) {
        if (effPre.hasIfMatch()) {
            if (!HttpEtagSupport.matchesIfMatch(List.of(effPre.ifMatch()), currentEtag)) {
                List<Map<String, Object>> conflicts = effPre.hasExpectedValues()
                        ? computeColumnConflicts(schema, existingRow, effPre.expectedValues())
                        : List.of();
                throw new PreconditionFailedException(
                        412,
                        currentEtag,
                        "Row '" + pk + "' was modified concurrently (If-Match ETag mismatch)",
                        buildPreconditionDetails(datasourceId, tableName, pk, existingRow, effPre.ifMatch(), false, conflicts));
            }
        }
        if (effPre.hasExpectedValues()) {
            List<Map<String, Object>> conflicts = computeColumnConflicts(schema, existingRow, effPre.expectedValues());
            if (!conflicts.isEmpty()) {
                String colNames = String.join(", ", conflicts.stream()
                        .map(c -> String.valueOf(c.get("column")))
                        .toList());
                throw new PreconditionFailedException(
                        412,
                        currentEtag,
                        "Row '" + pk + "' changed concurrently on column(s): " + colNames,
                        buildPreconditionDetails(datasourceId, tableName, pk, existingRow, effPre.ifMatch(), false, conflicts));
            }
        }
    }

    private PreconditionFailedException buildConcurrentModificationException(
            GridDataProvider provider,
            String datasourceId,
            String tableName,
            String pk,
            TableMetadata schema,
            Map<String, Object> existingRow,
            RowPrecondition effPre,
            String txId) throws Exception {
        Optional<Map<String, Object>> latestOpt = provider.findByPrimaryKey(datasourceId, tableName, pk, txId);
        if (latestOpt.isPresent()) {
            Map<String, Object> latestRow = latestOpt.get();
            String latestEtag = HttpEtagSupport.strongEtagForRow(latestRow);
            List<Map<String, Object>> conflicts = computeColumnConflicts(schema, latestRow, existingRow);
            return new PreconditionFailedException(
                    412,
                    latestEtag,
                    "Concurrent modification detected while saving row '" + pk + "'",
                    buildPreconditionDetails(datasourceId, tableName, pk, latestRow, effPre.ifMatch(), false, conflicts));
        }
        return new PreconditionFailedException(
                412,
                null,
                "Row '" + pk + "' was deleted concurrently",
                buildPreconditionDetails(datasourceId, tableName, pk, null, effPre.ifMatch(), true, List.of()));
    }

    private static Map<String, Object> buildPreconditionDetails(
            String datasourceId,
            String tableName,
            String pk,
            Map<String, Object> currentRow,
            String expectedEtag,
            boolean rowDeleted,
            List<Map<String, Object>> conflicts) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("datasourceId", datasourceId);
        details.put("tableName", tableName);
        details.put("primaryKey", pk);
        details.put("rowDeleted", rowDeleted);
        if (expectedEtag != null && !expectedEtag.isBlank()) {
            details.put("expectedEtag", expectedEtag);
        }
        if (currentRow != null) {
            details.put("currentRow", currentRow);
        }
        if (conflicts != null && !conflicts.isEmpty()) {
            details.put("conflicts", conflicts);
        }
        return details;
    }

    private static List<Map<String, Object>> computeColumnConflicts(
            TableMetadata schema,
            Map<String, Object> actualRow,
            Map<String, Object> expectedValues) {
        List<Map<String, Object>> conflicts = new ArrayList<>();
        if (expectedValues == null || expectedValues.isEmpty()) {
            return conflicts;
        }
        for (Map.Entry<String, Object> entry : expectedValues.entrySet()) {
            String colName = entry.getKey();
            if (colName == null || colName.isBlank()) {
                continue;
            }
            ColumnMetadata col = schema == null ? null : schema.findColumn(colName).orElse(null);
            Object expected = entry.getValue();
            Object actual = findCaseInsensitive(actualRow, col != null ? col.name() : colName);
            if (!valuesEquivalent(expected, actual, col)) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("column", col != null ? col.name() : colName);
                item.put("expected", expected);
                item.put("actual", actual);
                conflicts.add(item);
            }
        }
        return conflicts;
    }

    private static boolean valuesEquivalent(Object expected, Object actual, ColumnMetadata col) {
        if (expected == null || actual == null) {
            return expected == null && actual == null;
        }
        if (expected.equals(actual)) {
            return true;
        }
        if (isNumericLike(expected) && isNumericLike(actual)) {
            BigDecimal bdA = toBigDecimalOrNull(expected);
            BigDecimal bdB = toBigDecimalOrNull(actual);
            if (bdA != null && bdB != null) {
                return bdA.compareTo(bdB) == 0;
            }
        }
        if ((col != null && col.datasheetType() == DatasheetType.BOOLEAN)
                || expected instanceof Boolean || actual instanceof Boolean) {
            Boolean bA = toBooleanOrNull(expected);
            Boolean bB = toBooleanOrNull(actual);
            if (bA != null && bB != null) {
                return bA.equals(bB);
            }
        }
        if (col != null && col.datasheetType() == DatasheetType.UUID) {
            return String.valueOf(expected).trim().equalsIgnoreCase(String.valueOf(actual).trim());
        }
        return Objects.equals(String.valueOf(expected), String.valueOf(actual));
    }

    private static boolean isNumericLike(Object val) {
        return val instanceof Number || val instanceof String;
    }

    private static BigDecimal toBigDecimalOrNull(Object val) {
        if (val instanceof BigDecimal bd) {
            return bd;
        }
        if (val instanceof Number n) {
            double d = n.doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                return null;
            }
            return new BigDecimal(n.toString());
        }
        if (val instanceof String s) {
            String trimmed = s.trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            try {
                return new BigDecimal(trimmed);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Boolean toBooleanOrNull(Object val) {
        if (val instanceof Boolean b) {
            return b;
        }
        if (val instanceof Number n) {
            if (n.intValue() == 1 && n.doubleValue() == 1.0) return Boolean.TRUE;
            if (n.intValue() == 0 && n.doubleValue() == 0.0) return Boolean.FALSE;
            return null;
        }
        if (val instanceof String s) {
            String trimmed = s.trim().toLowerCase(Locale.ROOT);
            if ("true".equals(trimmed) || "1".equals(trimmed)) return Boolean.TRUE;
            if ("false".equals(trimmed) || "0".equals(trimmed)) return Boolean.FALSE;
        }
        return null;
    }

    public ActionResponse runHooks(
            TriggerEvent.EventType type,
            String datasourceId,
            String tableName,
            String rowKey,
            String columnName,
            Object oldValue,
            Object newValue,
            Map<String, Object> row,
            String txId) {
        return executeHookList(
                findMatchingHooks(datasourceId, tableName, columnName),
                type, datasourceId, tableName, rowKey, columnName, oldValue, newValue, row, txId);
    }

    private ActionResponse executeHookList(
            List<PluginHook> matching,
            TriggerEvent.EventType type,
            String datasourceId,
            String tableName,
            String rowKey,
            String columnName,
            Object oldValue,
            Object newValue,
            Map<String, Object> row,
            String txId) {
        return executeHookList(matching, type, datasourceId, tableName, rowKey, columnName, oldValue, newValue, row, txId, false);
    }

    private ActionResponse executeHookList(
            List<PluginHook> matching,
            TriggerEvent.EventType type,
            String datasourceId,
            String tableName,
            String rowKey,
            String columnName,
            Object oldValue,
            Object newValue,
            Map<String, Object> row,
            String txId,
            boolean dryRun) {
        if (matching.isEmpty()) {
            return ActionResponse.approve();
        }
        int depth = HOOK_DEPTH.get();
        if (depth >= MAX_HOOK_DEPTH) {
            return ActionResponse.reject("Maximum plugin hook recursion depth (" + MAX_HOOK_DEPTH + ") exceeded");
        }
        HOOK_DEPTH.set(depth + 1);
        try {
            Object currentValue = newValue;
            boolean modified = false;
            SiteContext siteContext = createContext(datasourceId, txId, dryRun);

            for (PluginHook hook : matching) {
                TriggerEvent event = TriggerEvent.builder()
                        .eventType(type)
                        .datasourceId(datasourceId)
                        .tableName(tableName)
                        .rowKey(rowKey)
                        .columnName(columnName)
                        .oldValue(oldValue)
                        .newValue(currentValue)
                        .row(row)
                        .transactionId(txId)
                        .build();
                ActionResponse response = logicExecutor.executeHook(hook, event, siteContext);
                if (response == null) {
                    continue;
                }
                if (response.isRejected()) {
                    return response;
                }
                if (response.isModified()) {
                    currentValue = response.getModifiedValue();
                    modified = true;
                }
            }
            return modified ? ActionResponse.modify(currentValue) : ActionResponse.approve();
        } finally {
            if (depth == 0) {
                HOOK_DEPTH.remove();
            } else {
                HOOK_DEPTH.set(depth);
            }
        }
    }

    private List<PluginHook> findMatchingHooks(String datasourceId, String tableName, String columnName) {
        List<PluginHook> matching = new ArrayList<>(hookRegistry.findMatching(datasourceId, tableName, columnName));
        // For external REST, external ds://, or programmatic datasources, match hooks registered either with prefix or bare id
        String bare = null;
        if (datasourceId != null) {
            String lower = datasourceId.toLowerCase(Locale.ROOT);
            if (lower.startsWith("rest:")) {
                bare = datasourceId.substring("rest:".length());
            } else if (lower.startsWith("ds:")) {
                bare = datasourceId.substring("ds:".length());
            } else if (lower.startsWith("prog:")) {
                bare = datasourceId.substring("prog:".length());
            }
        }
        if (bare != null && !bare.isBlank()) {
            for (PluginHook hook : hookRegistry.findMatching(bare, tableName, columnName)) {
                if (matching.stream().noneMatch(existing -> existing.hookId().equals(hook.hookId()))) {
                    matching.add(hook);
                }
            }
        }
        return matching;
    }

    private static TableMetadata safeInspectSchema(GridDataProvider provider, String datasourceId, String tableName) {
        try {
            return provider.inspectTable(datasourceId, tableName);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String findKeyCaseInsensitive(Map<String, Object> map, String key) {
        if (map.containsKey(key)) {
            return key;
        }
        for (String candidate : map.keySet()) {
            if (candidate != null && candidate.equalsIgnoreCase(key)) {
                return candidate;
            }
        }
        return null;
    }

    private static Object findCaseInsensitive(Map<String, Object> map, String key) {
        if (map.containsKey(key)) {
            return map.get(key);
        }
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }
}
