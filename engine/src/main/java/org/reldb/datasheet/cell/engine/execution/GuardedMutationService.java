package org.reldb.datasheet.cell.engine.execution;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.peer.PeerCellClient;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.engine.resource.ExternalDsDataService;
import org.reldb.datasheet.cell.engine.resource.RemoteRejectionException;
import org.reldb.datasheet.cell.engine.stream.GridEventBus;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.TableMetadata;
import org.reldb.datasheet.cell.sdk.TriggerEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Single hook-enforced mutation gate shared across Grid UI REST calls,
 * {@link CellContext} plugin mutations, hosted {@code TABLE_RESOURCE} endpoints,
 * external REST datasources, and linked external {@code ds://} resources.
 */
@RequiredArgsConstructor
public class GuardedMutationService {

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

    private final String cellId;
    private final DataProviderRegistry providerRegistry;
    private final JdbcDataService jdbcDataService;
    private final HookRegistry hookRegistry;
    private final LogicExecutor logicExecutor;
    private final PeerCellClient peerClient;
    private final ExternalDsDataService externalDsDataService;
    @Setter
    private volatile GridEventBus eventBus;
    @Setter
    private volatile DatasheetTypeService typeService;

    public CellContext createContext(String defaultDatasourceId, String txId) {
        LocalCellContext ctx = new LocalCellContext(
                cellId, defaultDatasourceId, jdbcDataService, externalDsDataService, providerRegistry, this, peerClient);
        if (txId != null && !txId.isBlank()) {
            ctx.joinTransaction(txId);
        }
        return ctx;
    }

    public MutationResult insertRow(
            String datasourceId,
            String tableName,
            Map<String, Object> values,
            String txId) throws Exception {
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("Insert payload must contain at least one column");
        }
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        Map<String, Object> effective = new LinkedHashMap<>(values);

        if (typeService != null) {
            TableMetadata schema = safeInspectSchema(provider, datasourceId, tableName);
            DatasheetTypeService.ValidationOutcome typeOutcome =
                    typeService.validateAndNormalizeRow(schema, datasourceId, tableName, effective, effective);
            if (!typeOutcome.valid()) {
                return MutationResult.rejected(typeOutcome.rejectedColumn(), typeOutcome.reason());
            }
            effective = new LinkedHashMap<>(typeOutcome.normalizedValues());
        }

        for (Map.Entry<String, Object> entry : List.copyOf(effective.entrySet())) {
            ActionResponse verdict = runHooks(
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
        if (updates == null || updates.isEmpty()) {
            throw new IllegalArgumentException("Update body must include at least one column update");
        }
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        Optional<Map<String, Object>> existingOpt = provider.findByPrimaryKey(datasourceId, tableName, pk, txId);
        if (existingOpt.isEmpty()) {
            return MutationResult.notFound("Row not found for primary key: " + pk);
        }

        Map<String, Object> existingRow = existingOpt.get();
        Map<String, Object> candidateUpdates = new LinkedHashMap<>(updates);
        if (typeService != null) {
            TableMetadata schema = safeInspectSchema(provider, datasourceId, tableName);
            Map<String, Object> mergedContext = mergeRow(existingRow, candidateUpdates);
            DatasheetTypeService.ValidationOutcome typeOutcome =
                    typeService.validateAndNormalizeRow(schema, datasourceId, tableName, candidateUpdates, mergedContext);
            if (!typeOutcome.valid()) {
                return MutationResult.rejected(typeOutcome.rejectedColumn(), typeOutcome.reason());
            }
            candidateUpdates = new LinkedHashMap<>(typeOutcome.normalizedValues());
        }
        Map<String, Object> approvedUpdates = new LinkedHashMap<>();

        for (Map.Entry<String, Object> entry : candidateUpdates.entrySet()) {
            String col = entry.getKey();
            Object oldVal = findCaseInsensitive(existingRow, col);
            Object newVal = entry.getValue();

            ActionResponse verdict = runHooks(
                    TriggerEvent.EventType.UPDATE, datasourceId, tableName, pk,
                    col, oldVal, newVal, existingRow, txId);
            if (verdict.isRejected()) {
                return MutationResult.rejected(col, verdict.getReason());
            }
            approvedUpdates.put(col, verdict.isModified() ? verdict.getModifiedValue() : newVal);
        }

        try {
            int affected = provider.updateRow(datasourceId, tableName, pk, approvedUpdates, methodOverride, txId);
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
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        Optional<Map<String, Object>> existingOpt = provider.findByPrimaryKey(datasourceId, tableName, pk, txId);
        if (existingOpt.isEmpty()) {
            return MutationResult.notFound("Row not found for primary key: " + pk);
        }
        ActionResponse verdict = runHooks(
                TriggerEvent.EventType.DELETE, datasourceId, tableName, pk,
                null, null, null, existingOpt.get(), txId);
        if (verdict.isRejected()) {
            return MutationResult.rejected(null, verdict.getReason());
        }
        try {
            int deleted = provider.deleteRow(datasourceId, tableName, pk, txId);
            if (eventBus != null && (txId == null || txId.isBlank())) {
                eventBus.publish("ROW_DELETED", datasourceId, tableName, pk, existingOpt.get(), null);
            }
            return MutationResult.approved(deleted, existingOpt.get());
        } catch (RemoteRejectionException ex) {
            return MutationResult.rejected(ex.getRejectedColumn(), ex.getReason());
        }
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
        List<PluginHook> matching = findMatchingHooks(datasourceId, tableName, columnName);
        if (matching.isEmpty()) {
            return ActionResponse.approve();
        }
        Object currentValue = newValue;
        boolean modified = false;
        CellContext cellContext = createContext(datasourceId, txId);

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
            ActionResponse response = logicExecutor.executeHook(hook, event, cellContext);
            if (response.isRejected()) {
                return response;
            }
            if (response.isModified()) {
                currentValue = response.getModifiedValue();
                modified = true;
            }
        }
        return modified ? ActionResponse.modify(currentValue) : ActionResponse.approve();
    }

    private List<PluginHook> findMatchingHooks(String datasourceId, String tableName, String columnName) {
        List<PluginHook> matching = new ArrayList<>(hookRegistry.findMatching(datasourceId, tableName, columnName));
        // For external REST, external ds://, or programmatic datasources, match hooks registered either with prefix or bare id
        String bare = null;
        if (datasourceId != null && datasourceId.toLowerCase().startsWith("rest:")) {
            bare = datasourceId.substring("rest:".length());
        } else if (datasourceId != null && datasourceId.toLowerCase().startsWith("ds:")) {
            bare = datasourceId.substring("ds:".length());
        } else if (datasourceId != null && datasourceId.toLowerCase().startsWith("prog:")) {
            bare = datasourceId.substring("prog:".length());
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
