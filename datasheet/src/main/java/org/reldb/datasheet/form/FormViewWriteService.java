package org.reldb.datasheet.form;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.derived.DerivedDataService;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.derived.DerivedSqlParser;
import org.reldb.datasheet.execution.GuardedMutationService;
import org.reldb.datasheet.execution.RowPrecondition;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.lookup.LookupService;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.sdk.ColumnLookupMetadata;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.FormEventRequest;
import org.reldb.datasheet.sdk.FormEventResponse;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Resolves effective schemas/lookups, auto-detects mutable datasource write targets for Views
 * (including parametric Views), and executes hook-guarded + code-behind-aware record save/delete
 * workflows for Datasheet forms.
 */
@Slf4j
@RequiredArgsConstructor
public class FormViewWriteService {

    private final FormService formService;
    private final FormCodeBehindService codeBehindService;
    private final DerivedDatasourceCatalog derivedCatalog;
    private final DerivedDataService derivedDataService;
    private final DataProviderRegistry providerRegistry;
    private final GuardedMutationService mutationService;
    private final LookupService lookupService;
    private final IamService iamService;

    public Map<String, Object> suggestWriteTargetsForView(String viewId) throws Exception {
        String normalized = DerivedDatasourceConfig.normalizeId(viewId);
        DerivedDatasourceConfig cfg = derivedCatalog.get(normalized);
        TableMetadata viewSchema = derivedDataService.inspectTable(cfg.id(), Map.of());
        List<String> outputCols = viewSchema.columns().stream().map(ColumnMetadata::name).toList();

        List<FormWriteTarget> targets = new ArrayList<>();
        Set<String> claimedPkOutputCols = new HashSet<>();

        if (cfg.kind() == DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL) {
            for (DerivedDatasourceConfig.DerivedInput input : cfg.inputs()) {
                FormWriteTarget wt = buildSuggestedTarget(
                        input.datasourceId(), input.tableName(), input.alias(),
                        outputCols, claimedPkOutputCols, targets.isEmpty());
                if (wt != null) {
                    targets.add(wt);
                }
            }
        } else if (isNonBlank(cfg.sourceDatasourceId())) {
            GridDataProvider provider = providerRegistry.resolve(cfg.sourceDatasourceId());
            String canonicalDs = provider.canonicalizeDatasourceId(cfg.sourceDatasourceId());
            List<String> allTables = provider.listTables(canonicalDs);
            List<TableRefMatch> refs = extractSqlTableRefs(cfg.sql(), allTables);
            Set<String> seenTables = new HashSet<>();
            for (TableRefMatch ref : refs) {
                String canonicalTable = findMatchIgnoreCase(allTables, ref.tableName());
                if (canonicalTable == null || !seenTables.add(canonicalTable.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                FormWriteTarget wt = buildSuggestedTarget(
                        canonicalDs, canonicalTable, ref.alias(),
                        outputCols, claimedPkOutputCols, targets.isEmpty());
                if (wt != null) {
                    targets.add(wt);
                }
            }
        }

        if (targets.isEmpty() && !cfg.effectiveReadOnly()) {
            String pkCol = viewSchema.primaryKeyColumns().isEmpty()
                    ? null
                    : viewSchema.primaryKeyColumns().getFirst();
            Map<String, String> identity = new LinkedHashMap<>();
            for (String col : outputCols) {
                identity.put(col, col);
            }
            targets.add(new FormWriteTarget(
                    "views." + cfg.id(),
                    DerivedDatasourceConfig.DATASOURCE_ID,
                    cfg.id(),
                    pkCol,
                    pkCol,
                    identity,
                    true,
                    true,
                    true,
                    true));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("viewId", cfg.id());
        out.put("kind", cfg.kind().name());
        out.put("materialized", cfg.materialized());
        out.put("editable", cfg.editable());
        out.put("parameterized", cfg.isParameterized());
        out.put("parameters", cfg.effectiveParameters());
        out.put("outputColumns", outputCols);
        out.put("targets", targets);
        return out;
    }

    public TableMetadata resolveEffectiveFormSchema(String formId, Map<String, ?> viewParams) throws Exception {
        FormDefinition form = formService.getForm(formId);
        if (!isNonBlank(form.datasourceId()) || !isNonBlank(form.tableName())) {
            return null;
        }
        GridDataProvider baseProvider = providerRegistry.resolve(form.datasourceId());
        String canonicalBaseDs = baseProvider.canonicalizeDatasourceId(form.datasourceId());
        Map<String, ?> effectiveParams = viewParams == null ? Map.of() : viewParams;

        TableMetadata baseRaw = DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(canonicalBaseDs)
                ? derivedDataService.inspectTable(form.tableName(), effectiveParams)
                : baseProvider.inspectTable(canonicalBaseDs, form.tableName());
        TableMetadata baseEnriched = lookupService != null ? lookupService.enrichSchema(baseRaw) : baseRaw;
        return mergeWriteTargetMetadata(baseEnriched, form.writeTargets(), form.isReadOnly());
    }

    public TableMetadata mergeWriteTargetMetadata(
            TableMetadata baseSchema,
            List<FormWriteTarget> writeTargets,
            boolean formReadOnly) {
        if (baseSchema == null) {
            return null;
        }
        TableMetadata baseEnriched = lookupService != null ? lookupService.enrichSchema(baseSchema) : baseSchema;

        Map<String, ColumnLookupMetadata> mergedLookups = new LinkedHashMap<>();
        for (ColumnLookupMetadata lkp : baseEnriched.lookups()) {
            if (lkp.columnName() != null) {
                mergedLookups.put(lkp.columnName().toLowerCase(Locale.ROOT), lkp);
            }
        }

        Set<String> writableCols = new HashSet<>();
        if (!formReadOnly) {
            for (ColumnMetadata c : baseEnriched.columns()) {
                if (c.editable()) {
                    writableCols.add(c.name().toLowerCase(Locale.ROOT));
                }
            }
        }

        List<String> effectivePks = new ArrayList<>(baseEnriched.primaryKeyColumns());
        for (FormWriteTarget wt : writeTargets == null ? List.<FormWriteTarget>of() : writeTargets) {
            if (!wt.isEnabled()) {
                continue;
            }
            try {
                GridDataProvider wtProvider = providerRegistry.resolve(wt.datasourceId());
                String wtCanonicalDs = wtProvider.canonicalizeDatasourceId(wt.datasourceId());
                TableMetadata wtRaw = wtProvider.inspectTable(wtCanonicalDs, wt.tableName());
                TableMetadata wtEnriched = lookupService != null ? lookupService.enrichSchema(wtRaw) : wtRaw;

                Map<String, List<String>> targetColToFormFields = new LinkedHashMap<>();
                if (!wt.fieldMappings().isEmpty()) {
                    for (Map.Entry<String, String> e : wt.fieldMappings().entrySet()) {
                        if (isNonBlank(e.getKey()) && isNonBlank(e.getValue())) {
                            targetColToFormFields
                                    .computeIfAbsent(e.getValue().trim().toLowerCase(Locale.ROOT), _ -> new ArrayList<>())
                                    .add(e.getKey().trim());
                        }
                    }
                } else {
                    for (ColumnMetadata baseCol : baseEnriched.columns()) {
                        wtEnriched.findColumn(baseCol.name()).ifPresent(matched ->
                                targetColToFormFields
                                        .computeIfAbsent(matched.name().toLowerCase(Locale.ROOT), _ -> new ArrayList<>())
                                        .add(baseCol.name()));
                    }
                }
                String resolvedTargetPk = resolveTargetPkColumn(wt, wtEnriched);
                String resolvedPkField = resolveFormPkField(wt, resolvedTargetPk);
                if (resolvedTargetPk != null && resolvedPkField != null) {
                    targetColToFormFields
                            .computeIfAbsent(resolvedTargetPk.toLowerCase(Locale.ROOT), _ -> new ArrayList<>())
                            .add(resolvedPkField);
                    if (effectivePks.isEmpty()) {
                        baseEnriched.findColumn(resolvedPkField)
                                .map(ColumnMetadata::name)
                                .ifPresent(effectivePks::add);
                    }
                }

                for (ColumnLookupMetadata lkp : wtEnriched.lookups()) {
                    if (lkp.columnName() == null) continue;
                    List<String> mappedFields = targetColToFormFields.get(lkp.columnName().toLowerCase(Locale.ROOT));
                    if (mappedFields == null) continue;
                    for (String formField : mappedFields) {
                        String key = formField.toLowerCase(Locale.ROOT);
                        if (!mergedLookups.containsKey(key)) {
                            String lkpTargetDs = isNonBlank(lkp.targetDatasourceId())
                                    ? lkp.targetDatasourceId()
                                    : wtCanonicalDs;
                            mergedLookups.put(key, new ColumnLookupMetadata(
                                    lkp.id() + ":" + formField,
                                    formField,
                                    lkp.sourceType(),
                                    lkp.automatic(),
                                    lkp.allowCustomValue(),
                                    lkp.foreignKeyName(),
                                    lkpTargetDs,
                                    lkp.targetTable(),
                                    lkp.valueColumn(),
                                    lkp.displayColumns(),
                                    lkp.columnMappings(),
                                    lkp.pluginName(),
                                    lkp.runtime(),
                                    lkp.gitRepo(),
                                    lkp.gitCommitHash(),
                                    lkp.staticOptions()));
                        }
                    }
                }

                if (!formReadOnly && (wt.isInsertAllowed() || wt.isUpdateAllowed())
                        && !wtProvider.isTableReadOnly(wtCanonicalDs, wt.tableName())) {
                    for (ColumnMetadata wtCol : wtEnriched.columns()) {
                        if (!wtCol.editable()) continue;
                        List<String> mappedFields = targetColToFormFields.get(wtCol.name().toLowerCase(Locale.ROOT));
                        if (mappedFields == null) continue;
                        for (String formField : mappedFields) {
                            writableCols.add(formField.toLowerCase(Locale.ROOT));
                        }
                    }
                }
            } catch (Exception e) {
                log.debug("Could not inspect write target {}/{}: {}",
                        wt.datasourceId(), wt.tableName(), e.getMessage());
            }
        }

        List<ColumnMetadata> updatedColumns = new ArrayList<>(baseEnriched.columns().size());
        for (ColumnMetadata c : baseEnriched.columns()) {
            boolean editable = !formReadOnly && writableCols.contains(c.name().toLowerCase(Locale.ROOT));
            updatedColumns.add(new ColumnMetadata(
                    c.name(), c.nativeType(), c.datasheetType(), c.nullable(), c.primaryKey(),
                    editable, c.maxLength(), c.defaultValue(), c.customType(), c.autoGenerated()));
        }

        return new TableMetadata(
                baseEnriched.datasourceId(),
                baseEnriched.tableName(),
                baseEnriched.tableType(),
                List.copyOf(effectivePks),
                List.copyOf(updatedColumns),
                baseEnriched.attachedPlugins(),
                baseEnriched.canAddColumns(),
                baseEnriched.foreignKeys(),
                List.copyOf(mergedLookups.values()));
    }

    public Map<String, Object> saveRecord(
            String formId,
            boolean isNewRecord,
            Map<String, Object> rawValues,
            Map<String, Object> rawOriginalValues,
            String primaryKey,
            Map<String, Object> rawViewParams,
            Map<String, List<Map<String, Object>>> subforms,
            String transactionId) throws Exception {
        return saveRecord(formId, isNewRecord, rawValues, rawOriginalValues, primaryKey, rawViewParams, subforms,
                transactionId, null, Map.of(), false);
    }

    public Map<String, Object> saveRecord(
            String formId,
            boolean isNewRecord,
            Map<String, Object> rawValues,
            Map<String, Object> rawOriginalValues,
            String primaryKey,
            Map<String, Object> rawViewParams,
            Map<String, List<Map<String, Object>>> subforms,
            String transactionId,
            String ifMatch,
            Map<String, Object> expectedValues,
            boolean optimisticLock) throws Exception {
        FormDefinition form = formService.getForm(formId);
        if (form.isReadOnly()) {
            throw new SecurityException("Form '" + form.id() + "' is read-only");
        }

        Map<String, Object> values = rawValues == null ? new LinkedHashMap<>() : new LinkedHashMap<>(rawValues);
        Map<String, Object> originalValues = rawOriginalValues == null ? Map.of() : rawOriginalValues;
        Map<String, Object> viewParams = rawViewParams == null ? Map.of() : rawViewParams;
        boolean hasCodeBehind = form.codeBehind() != null && form.codeBehind().isActive();
        String formCanonicalDs = isNonBlank(form.datasourceId())
                ? providerRegistry.resolve(form.datasourceId()).canonicalizeDatasourceId(form.datasourceId())
                : null;
        boolean isFormView = DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(form.datasourceId());

        List<FormWriteTarget> targets = resolveActiveWriteTargets(form);
        // Check IAM permissions upfront before executing any mutation
        for (FormWriteTarget wt : targets) {
            if (isNewRecord && !wt.isInsertAllowed()) continue;
            if (!isNewRecord && !wt.isUpdateAllowed()) continue;
            if (iamService != null) {
                String canonicalDs = providerRegistry.resolve(wt.datasourceId()).canonicalizeDatasourceId(wt.datasourceId());
                iamService.requireTablePermission(canonicalDs, wt.tableName(), isNewRecord ? "insert" : "update");
            }
        }

        if (hasCodeBehind) {
            FormEventRequest beforeReq = FormEventRequest.builder()
                    .eventType(FormEventRequest.EventType.BEFORE_SAVE)
                    .formId(form.id())
                    .datasourceId(form.datasourceId())
                    .tableName(form.tableName())
                    .values(values)
                    .originalValues(originalValues)
                    .viewParams(viewParams)
                    .subforms(subforms)
                    .newRecord(isNewRecord)
                    .primaryKey(primaryKey)
                    .transactionId(transactionId)
                    .build();
            FormEventResponse beforeResp = codeBehindService.dispatchEvent(form, beforeReq);
            if (beforeResp.isCancel() || !beforeResp.isSuccess()) {
                return buildCancelledResult(beforeResp);
            }
            if (beforeResp.getSetValues() != null && !beforeResp.getSetValues().isEmpty()) {
                values.putAll(beforeResp.getSetValues());
            }
            if (beforeResp.isHandled()) {
                refreshMaterializedViewIfNeeded(form, viewParams, true);
                FormEventResponse afterResp = dispatchAfterEvent(
                        form, FormEventRequest.EventType.AFTER_SAVE, isNewRecord, values, originalValues,
                        primaryKey, viewParams, subforms, transactionId, List.of());
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "saved");
                out.put("handled", true);
                out.put("values", values);
                out.put("targetResults", List.of());
                out.put("codeBehind", afterResp);
                return out;
            }
        }

        Map<String, String> validationErrors = validateFormWidgets(form, values, originalValues, isNewRecord);
        if (!validationErrors.isEmpty()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "rejected");
            out.put("httpStatus", 422);
            out.put("error", "Validation failed: " + String.join("; ", validationErrors.values()));
            out.put("reason", out.get("error"));
            out.put("fieldErrors", validationErrors);
            return out;
        }

        if (targets.isEmpty() && !hasCodeBehind) {
            throw new IllegalStateException("Form '" + form.id() + "' has no writable datasource targets configured.");
        }

        List<Map<String, Object>> targetResults = new ArrayList<>();
        boolean mutatedNonViewDatasource = false;
        int eligibleTargets = 0;
        String directEtag = null;

        for (FormWriteTarget wt : targets) {
            if (isNewRecord && !wt.isInsertAllowed()) {
                continue;
            }
            if (!isNewRecord && !wt.isUpdateAllowed()) {
                continue;
            }
            eligibleTargets++;

            GridDataProvider provider = providerRegistry.resolve(wt.datasourceId());
            String canonicalDs = provider.canonicalizeDatasourceId(wt.datasourceId());
            if (provider.isTableReadOnly(canonicalDs, wt.tableName())) {
                throw new SecurityException("Target '" + canonicalDs + " / " + wt.tableName() + "' is read-only");
            }
            TableMetadata targetSchema = provider.inspectTable(canonicalDs, wt.tableName());
            Map<String, String> mappings = resolveEffectiveFieldMappings(wt, values, targetSchema);

            if (isNewRecord) {
                Map<String, Object> insertPayload = new LinkedHashMap<>();
                for (Map.Entry<String, String> e : mappings.entrySet()) {
                    String formField = e.getKey();
                    String targetCol = e.getValue();
                    ColumnMetadata colMeta = targetSchema.findColumn(targetCol).orElse(null);
                    if (colMeta != null && !colMeta.editable() && !colMeta.primaryKey()) {
                        continue;
                    }
                    Object val = findValueCaseInsensitive(values, formField);
                    if (colMeta != null && colMeta.primaryKey() && colMeta.autoGenerated()
                            && (val == null || String.valueOf(val).isBlank())) {
                        continue;
                    }
                    if (hasKeyCaseInsensitive(values, formField)) {
                        insertPayload.put(colMeta != null ? colMeta.name() : targetCol, val);
                    }
                }
                if (insertPayload.isEmpty()) {
                    continue;
                }
                GuardedMutationService.MutationResult mr = mutationService.insertRow(
                        canonicalDs, wt.tableName(), insertPayload, transactionId);
                if (!mr.approved()) {
                    return buildRejectedMutationResult(mr, canonicalDs, wt.tableName());
                }
                if (!DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(canonicalDs)) {
                    mutatedNonViewDatasource = true;
                }
                if (mr.row() != null) {
                    applyReturnedRowToValues(wt, targetSchema, mappings, mr.row(), values);
                }
                Map<String, Object> tr = new LinkedHashMap<>();
                tr.put("datasourceId", canonicalDs);
                tr.put("tableName", wt.tableName());
                tr.put("operation", "INSERT");
                tr.put("affected", mr.affected());
                tr.put("row", mr.row());
                targetResults.add(tr);
            } else {
                Map<String, Object> updatePayload = new LinkedHashMap<>();
                for (Map.Entry<String, String> e : mappings.entrySet()) {
                    String formField = e.getKey();
                    String targetCol = e.getValue();
                    ColumnMetadata colMeta = targetSchema.findColumn(targetCol).orElse(null);
                    if (colMeta != null && colMeta.primaryKey()) {
                        continue;
                    }
                    if (colMeta != null && !colMeta.editable()) {
                        continue;
                    }
                    if (!hasKeyCaseInsensitive(values, formField)) {
                        continue;
                    }
                    Object newVal = findValueCaseInsensitive(values, formField);
                    if ((targets.size() > 1 || optimisticLock) && hasKeyCaseInsensitive(originalValues, formField)) {
                        Object oldVal = findValueCaseInsensitive(originalValues, formField);
                        if (valuesEquivalent(oldVal, newVal)) {
                            continue;
                        }
                    }
                    updatePayload.put(colMeta != null ? colMeta.name() : targetCol, newVal);
                }
                if (updatePayload.isEmpty()) {
                    continue;
                }
                String resolvedPkCol = resolveTargetPkColumn(wt, targetSchema);
                if (resolvedPkCol == null) {
                    throw new IllegalStateException("Cannot update target '" + canonicalDs + " / " + wt.tableName()
                            + "': no primary key column found.");
                }
                String pkField = resolveFormPkField(wt, resolvedPkCol);
                Object pkObj = findValueCaseInsensitive(originalValues, pkField);
                if (pkObj == null) {
                    pkObj = findValueCaseInsensitive(values, pkField);
                }
                if (pkObj == null && targets.size() == 1) {
                    pkObj = primaryKey;
                }
                if (pkObj == null || String.valueOf(pkObj).isBlank()) {
                    throw new IllegalArgumentException("Missing primary key value for field '" + pkField
                            + "' when updating target '" + canonicalDs + " / " + wt.tableName() + "'.");
                }
                String pkStr = String.valueOf(pkObj);
                boolean directSameTable = !isFormView
                        && targets.size() == 1
                        && canonicalDs.equalsIgnoreCase(formCanonicalDs)
                        && wt.tableName().equalsIgnoreCase(form.tableName());
                RowPrecondition targetPre = buildTargetPrecondition(
                        directSameTable, ifMatch, expectedValues, optimisticLock, originalValues, mappings, targetSchema);
                GuardedMutationService.MutationResult mr = mutationService.updateRow(
                        canonicalDs, wt.tableName(), pkStr, updatePayload, null, transactionId, targetPre);
                if (mr.notFound()) {
                    throw new IllegalArgumentException(mr.rejectionReason());
                }
                if (!mr.approved()) {
                    return buildRejectedMutationResult(mr, canonicalDs, wt.tableName());
                }
                if (!DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(canonicalDs)) {
                    mutatedNonViewDatasource = true;
                }
                if (mr.row() != null) {
                    applyReturnedRowToValues(wt, targetSchema, mappings, mr.row(), values);
                }
                String rowEtag = HttpEtagSupport.strongEtagForRow(mr.row());
                if (directSameTable && rowEtag != null) {
                    directEtag = rowEtag;
                }
                Map<String, Object> tr = new LinkedHashMap<>();
                tr.put("datasourceId", canonicalDs);
                tr.put("tableName", wt.tableName());
                tr.put("operation", "UPDATE");
                tr.put("primaryKey", pkStr);
                tr.put("affected", mr.affected());
                tr.put("row", mr.row());
                if (rowEtag != null) {
                    tr.put("etag", rowEtag);
                }
                targetResults.add(tr);
            }
        }

        if (!targets.isEmpty() && eligibleTargets == 0) {
            throw new IllegalStateException("No enabled write targets permit " + (isNewRecord ? "INSERT" : "UPDATE"));
        }

        if (mutatedNonViewDatasource) {
            refreshMaterializedViewIfNeeded(form, viewParams, false);
        }

        FormEventResponse afterResp = hasCodeBehind
                ? dispatchAfterEvent(form, FormEventRequest.EventType.AFTER_SAVE, isNewRecord, values, originalValues,
                primaryKey, viewParams, subforms, transactionId, targetResults)
                : null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "saved");
        out.put("values", values);
        out.put("targetResults", targetResults);
        if (directEtag != null) {
            out.put("etag", directEtag);
        }
        if (afterResp != null) {
            out.put("codeBehind", afterResp);
        }
        return out;
    }

    public Map<String, Object> deleteRecord(
            String formId,
            Map<String, Object> rawValues,
            Map<String, Object> rawOriginalValues,
            String primaryKey,
            Map<String, Object> rawViewParams,
            Map<String, List<Map<String, Object>>> subforms,
            String transactionId) throws Exception {
        return deleteRecord(formId, rawValues, rawOriginalValues, primaryKey, rawViewParams, subforms,
                transactionId, null, Map.of(), false);
    }

    public Map<String, Object> deleteRecord(
            String formId,
            Map<String, Object> rawValues,
            Map<String, Object> rawOriginalValues,
            String primaryKey,
            Map<String, Object> rawViewParams,
            Map<String, List<Map<String, Object>>> subforms,
            String transactionId,
            String ifMatch,
            Map<String, Object> expectedValues,
            boolean optimisticLock) throws Exception {
        FormDefinition form = formService.getForm(formId);
        if (form.isReadOnly()) {
            throw new SecurityException("Form '" + form.id() + "' is read-only");
        }

        Map<String, Object> values = rawValues == null ? Map.of() : rawValues;
        Map<String, Object> originalValues = rawOriginalValues == null ? Map.of() : rawOriginalValues;
        Map<String, Object> viewParams = rawViewParams == null ? Map.of() : rawViewParams;
        boolean hasCodeBehind = form.codeBehind() != null && form.codeBehind().isActive();
        String formCanonicalDs = isNonBlank(form.datasourceId())
                ? providerRegistry.resolve(form.datasourceId()).canonicalizeDatasourceId(form.datasourceId())
                : null;
        boolean isFormView = DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(form.datasourceId());

        List<FormWriteTarget> targets = resolveActiveWriteTargets(form);
        for (FormWriteTarget wt : targets) {
            if (!wt.isDeleteAllowed()) continue;
            if (iamService != null) {
                String canonicalDs = providerRegistry.resolve(wt.datasourceId()).canonicalizeDatasourceId(wt.datasourceId());
                iamService.requireTablePermission(canonicalDs, wt.tableName(), "delete");
            }
        }

        if (hasCodeBehind) {
            FormEventRequest beforeReq = FormEventRequest.builder()
                    .eventType(FormEventRequest.EventType.BEFORE_DELETE)
                    .formId(form.id())
                    .datasourceId(form.datasourceId())
                    .tableName(form.tableName())
                    .values(values)
                    .originalValues(originalValues)
                    .viewParams(viewParams)
                    .subforms(subforms)
                    .newRecord(false)
                    .primaryKey(primaryKey)
                    .transactionId(transactionId)
                    .build();
            FormEventResponse beforeResp = codeBehindService.dispatchEvent(form, beforeReq);
            if (beforeResp.isCancel() || !beforeResp.isSuccess()) {
                return buildCancelledResult(beforeResp);
            }
            if (beforeResp.isHandled()) {
                refreshMaterializedViewIfNeeded(form, viewParams, true);
                FormEventResponse afterResp = dispatchAfterEvent(
                        form, FormEventRequest.EventType.AFTER_DELETE, false, values, originalValues,
                        primaryKey, viewParams, subforms, transactionId, List.of());
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "deleted");
                out.put("handled", true);
                out.put("targetResults", List.of());
                out.put("codeBehind", afterResp);
                return out;
            }
        }

        if (targets.isEmpty() && !hasCodeBehind) {
            throw new IllegalStateException("Form '" + form.id() + "' has no writable datasource targets configured.");
        }

        List<Map<String, Object>> targetResults = new ArrayList<>();
        boolean mutatedNonViewDatasource = false;
        int eligibleDeletes = 0;

        for (FormWriteTarget wt : targets) {
            if (!wt.isDeleteAllowed()) {
                continue;
            }
            eligibleDeletes++;
            GridDataProvider provider = providerRegistry.resolve(wt.datasourceId());
            String canonicalDs = provider.canonicalizeDatasourceId(wt.datasourceId());
            if (provider.isTableReadOnly(canonicalDs, wt.tableName())) {
                throw new SecurityException("Target '" + canonicalDs + " / " + wt.tableName() + "' is read-only");
            }
            TableMetadata targetSchema = provider.inspectTable(canonicalDs, wt.tableName());
            String resolvedPkCol = resolveTargetPkColumn(wt, targetSchema);
            if (resolvedPkCol == null) {
                throw new IllegalStateException("Cannot delete from target '" + canonicalDs + " / " + wt.tableName()
                        + "': no primary key column found.");
            }
            String pkField = resolveFormPkField(wt, resolvedPkCol);
            Object pkObj = findValueCaseInsensitive(originalValues, pkField);
            if (pkObj == null) {
                pkObj = findValueCaseInsensitive(values, pkField);
            }
            if (pkObj == null && targets.size() == 1) {
                pkObj = primaryKey;
            }
            if (pkObj == null || String.valueOf(pkObj).isBlank()) {
                throw new IllegalArgumentException("Missing primary key value for field '" + pkField + "'");
            }
            String pkStr = String.valueOf(pkObj);
            Map<String, String> mappings = resolveEffectiveFieldMappings(
                    wt, originalValues.isEmpty() ? values : originalValues, targetSchema);
            boolean directSameTable = !isFormView
                    && targets.size() == 1
                    && canonicalDs.equalsIgnoreCase(formCanonicalDs)
                    && wt.tableName().equalsIgnoreCase(form.tableName());
            RowPrecondition targetPre = buildTargetPrecondition(
                    directSameTable, ifMatch, expectedValues, optimisticLock, originalValues, mappings, targetSchema);
            GuardedMutationService.MutationResult mr = mutationService.deleteRow(
                    canonicalDs, wt.tableName(), pkStr, transactionId, targetPre);
            if (mr.notFound()) {
                throw new IllegalArgumentException(mr.rejectionReason());
            }
            if (!mr.approved()) {
                return buildRejectedMutationResult(mr, canonicalDs, wt.tableName());
            }
            if (!DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(canonicalDs)) {
                mutatedNonViewDatasource = true;
            }
            Map<String, Object> tr = new LinkedHashMap<>();
            tr.put("datasourceId", canonicalDs);
            tr.put("tableName", wt.tableName());
            tr.put("operation", "DELETE");
            tr.put("primaryKey", pkStr);
            tr.put("affected", mr.affected());
            targetResults.add(tr);
        }

        if (!targets.isEmpty() && eligibleDeletes == 0) {
            throw new IllegalStateException("No enabled write targets permit DELETE");
        }

        if (mutatedNonViewDatasource) {
            refreshMaterializedViewIfNeeded(form, viewParams, false);
        }

        FormEventResponse afterResp = hasCodeBehind
                ? dispatchAfterEvent(form, FormEventRequest.EventType.AFTER_DELETE, false, values, originalValues,
                primaryKey, viewParams, subforms, transactionId, targetResults)
                : null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "deleted");
        out.put("targetResults", targetResults);
        if (afterResp != null) {
            out.put("codeBehind", afterResp);
        }
        return out;
    }

    private RowPrecondition buildTargetPrecondition(
            boolean directSameTable,
            String ifMatch,
            Map<String, Object> expectedValues,
            boolean optimisticLock,
            Map<String, Object> originalValues,
            Map<String, String> mappings,
            TableMetadata targetSchema) {
        String effectiveIfMatch = (directSameTable && isNonBlank(ifMatch)) ? ifMatch.trim() : null;
        Map<String, Object> mappedExpected = new LinkedHashMap<>();
        if (expectedValues != null && !expectedValues.isEmpty()) {
            for (Map.Entry<String, String> e : mappings.entrySet()) {
                String formField = e.getKey();
                String targetCol = e.getValue();
                ColumnMetadata colMeta = targetSchema.findColumn(targetCol).orElse(null);
                if (colMeta == null || colMeta.primaryKey()) {
                    continue;
                }
                if (hasKeyCaseInsensitive(expectedValues, formField)) {
                    mappedExpected.put(colMeta.name(), findValueCaseInsensitive(expectedValues, formField));
                }
            }
        } else if (optimisticLock && effectiveIfMatch == null && originalValues != null && !originalValues.isEmpty()) {
            for (Map.Entry<String, String> e : mappings.entrySet()) {
                String formField = e.getKey();
                String targetCol = e.getValue();
                ColumnMetadata colMeta = targetSchema.findColumn(targetCol).orElse(null);
                if (colMeta == null || colMeta.primaryKey()) {
                    continue;
                }
                if (hasKeyCaseInsensitive(originalValues, formField)) {
                    mappedExpected.put(colMeta.name(), findValueCaseInsensitive(originalValues, formField));
                }
            }
        }
        return RowPrecondition.of(effectiveIfMatch, mappedExpected);
    }

    private List<FormWriteTarget> resolveActiveWriteTargets(FormDefinition form) {
        if (!form.writeTargets().isEmpty()) {
            List<FormWriteTarget> enabled = form.writeTargets().stream()
                    .filter(FormWriteTarget::isEnabled)
                    .toList();
            if (enabled.isEmpty() && DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(form.datasourceId())) {
                throw new IllegalStateException("Form has writeTargets configured, but none are enabled.");
            }
            return enabled;
        }
        if (isNonBlank(form.datasourceId()) && isNonBlank(form.tableName())) {
            return List.of(new FormWriteTarget(
                    form.datasourceId() + "." + form.tableName(),
                    form.datasourceId(),
                    form.tableName(),
                    null,
                    null,
                    Map.of(),
                    true,
                    true,
                    true,
                    true));
        }
        return List.of();
    }

    private FormWriteTarget buildSuggestedTarget(
            String datasourceId,
            String tableName,
            String alias,
            List<String> outputCols,
            Set<String> claimedPkOutputCols,
            boolean allowDelete) {
        try {
            GridDataProvider provider = providerRegistry.resolve(datasourceId);
            String canonicalDs = provider.canonicalizeDatasourceId(datasourceId);
            if (provider.isTableReadOnly(canonicalDs, tableName)) {
                return null;
            }
            TableMetadata targetMeta = provider.inspectTable(canonicalDs, tableName);
            if (targetMeta.columns().stream().noneMatch(ColumnMetadata::editable)) {
                return null;
            }
            String targetPk = targetMeta.primaryKeyColumns().isEmpty()
                    ? null
                    : targetMeta.primaryKeyColumns().getFirst();
            String pkField = targetPk == null
                    ? null
                    : matchOutputColumn(outputCols, targetPk, alias, tableName, claimedPkOutputCols);
            if (pkField != null) {
                claimedPkOutputCols.add(pkField.toLowerCase(Locale.ROOT));
            }

            Map<String, String> fieldMappings = new LinkedHashMap<>();
            for (ColumnMetadata col : targetMeta.columns()) {
                if (!col.editable() && !col.primaryKey()) {
                    continue;
                }
                String matchedOut = col.primaryKey() && Objects.equals(col.name(), targetPk)
                        ? pkField
                        : matchOutputColumn(outputCols, col.name(), alias, tableName, Set.of());
                if (matchedOut != null) {
                    fieldMappings.put(matchedOut, col.name());
                }
            }
            if (pkField == null && fieldMappings.isEmpty()) {
                return null;
            }
            String id = (isNonBlank(alias) && !alias.equalsIgnoreCase(tableName))
                    ? canonicalDs + "." + tableName + "(" + alias + ")"
                    : canonicalDs + "." + tableName;
            return new FormWriteTarget(
                    id,
                    canonicalDs,
                    targetMeta.tableName(),
                    pkField,
                    targetPk,
                    fieldMappings,
                    !fieldMappings.isEmpty(),
                    pkField != null && !fieldMappings.isEmpty(),
                    pkField != null && allowDelete,
                    true);
        } catch (Exception e) {
            log.debug("Skipping write target suggestion for {}/{}: {}", datasourceId, tableName, e.getMessage());
            return null;
        }
    }

    private static String matchOutputColumn(
            List<String> outputCols,
            String targetCol,
            String alias,
            String tableName,
            Set<String> avoidLower) {
        List<String> candidates = new ArrayList<>();
        if (isNonBlank(alias)) {
            candidates.add(alias.trim() + "_" + targetCol);
        }
        if (isNonBlank(tableName)) {
            candidates.add(tableName.trim() + "_" + targetCol);
        }
        candidates.add(targetCol);
        for (String cand : candidates) {
            String found = findMatchIgnoreCase(outputCols, cand);
            if (found != null && !avoidLower.contains(found.toLowerCase(Locale.ROOT))) {
                return found;
            }
        }
        return null;
    }

    private record TableRefMatch(String tableName, String alias) {}

    private static List<TableRefMatch> extractSqlTableRefs(String sql, List<String> availableTables) {
        List<TableRefMatch> out = new ArrayList<>();
        try {
            DerivedSqlParser.QueryNode node = DerivedSqlParser.parse(sql);
            collectTableRefs(node, out);
            if (!out.isEmpty()) {
                return out;
            }
        } catch (Exception ignored) {
            // Fallback for vendor SQL dialects not handled by DerivedSqlParser
        }
        if (sql != null && availableTables != null) {
            for (String tbl : availableTables) {
                Pattern p = Pattern.compile("(?i)(?:^|[^A-Za-z0-9_])" + Pattern.quote(tbl) + "(?:$|[^A-Za-z0-9_])");
                if (p.matcher(sql).find()) {
                    out.add(new TableRefMatch(tbl, null));
                }
            }
        }
        return out;
    }

    private static void collectTableRefs(DerivedSqlParser.QueryNode node, List<TableRefMatch> out) {
        switch (node) {
            case null -> { }
            case DerivedSqlParser.WithQuery w -> collectTableRefs(w.body(), out);
            case DerivedSqlParser.SetOpQuery s -> {
                collectTableRefs(s.left(), out);
                collectTableRefs(s.right(), out);
            }
            case DerivedSqlParser.SelectQuery q -> {
                for (DerivedSqlParser.TableRef ref : q.from()) {
                    if (ref.subquery() != null) {
                        collectTableRefs(ref.subquery(), out);
                    } else if (isNonBlank(ref.tableName())) {
                        out.add(new TableRefMatch(ref.tableName(), ref.alias()));
                    }
                }
                for (DerivedSqlParser.JoinRef j : q.joins()) {
                    if (j.table() != null) {
                        if (j.table().subquery() != null) {
                            collectTableRefs(j.table().subquery(), out);
                        } else if (isNonBlank(j.table().tableName())) {
                            out.add(new TableRefMatch(j.table().tableName(), j.table().alias()));
                        }
                    }
                }
            }
        }
    }

    private FormEventResponse dispatchAfterEvent(
            FormDefinition form,
            FormEventRequest.EventType eventType,
            boolean isNewRecord,
            Map<String, Object> values,
            Map<String, Object> originalValues,
            String primaryKey,
            Map<String, Object> viewParams,
            Map<String, List<Map<String, Object>>> subforms,
            String transactionId,
            List<Map<String, Object>> targetResults) {
        FormEventRequest req = FormEventRequest.builder()
                .eventType(eventType)
                .formId(form.id())
                .datasourceId(form.datasourceId())
                .tableName(form.tableName())
                .values(values)
                .originalValues(originalValues)
                .viewParams(viewParams)
                .subforms(subforms)
                .newRecord(isNewRecord)
                .primaryKey(primaryKey)
                .payload(Map.of("targetResults", targetResults))
                .transactionId(transactionId)
                .build();
        return codeBehindService.dispatchEvent(form, req);
    }

    private void refreshMaterializedViewIfNeeded(
            FormDefinition form,
            Map<String, Object> viewParams,
            boolean handledByCodeBehind) {
        if (!DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(form.datasourceId())
                || !isNonBlank(form.tableName())) {
            return;
        }
        try {
            DerivedDatasourceConfig cfg = derivedCatalog.get(form.tableName());
            if (cfg.materialized() && (handledByCodeBehind || !form.writeTargets().isEmpty())) {
                derivedDataService.refresh(cfg.id(), viewParams == null ? Map.of() : viewParams);
            }
        } catch (Exception e) {
            log.debug("Could not refresh materialized view '{}' after form write: {}", form.tableName(), e.getMessage());
        }
    }

    private static Map<String, Object> buildCancelledResult(FormEventResponse resp) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "cancelled");
        out.put("httpStatus", resp.isSuccess() ? 422 : resp.getStatusCode());
        out.put("cancel", true);
        String msg = isNonBlank(resp.getError()) ? resp.getError()
                : (isNonBlank(resp.getMessage()) ? resp.getMessage() : "Operation cancelled by form code-behind.");
        out.put("error", msg);
        out.put("reason", msg);
        out.put("codeBehind", resp);
        return out;
    }

    private static Map<String, Object> buildRejectedMutationResult(
            GuardedMutationService.MutationResult mr,
            String dsId,
            String tableName) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "rejected");
        out.put("httpStatus", 422);
        out.put("datasourceId", dsId);
        out.put("tableName", tableName);
        out.put("rejectedColumn", mr.rejectedColumn());
        out.put("reason", mr.rejectionReason());
        out.put("error", mr.rejectionReason());
        return out;
    }

    private static Map<String, String> resolveEffectiveFieldMappings(
            FormWriteTarget wt,
            Map<String, Object> values,
            TableMetadata targetSchema) {
        if (!wt.fieldMappings().isEmpty()) {
            return wt.fieldMappings();
        }
        Map<String, String> auto = new LinkedHashMap<>();
        for (ColumnMetadata col : targetSchema.columns()) {
            if (hasKeyCaseInsensitive(values, col.name())) {
                auto.put(col.name(), col.name());
            }
        }
        return auto;
    }

    private static void applyReturnedRowToValues(
            FormWriteTarget wt,
            TableMetadata targetSchema,
            Map<String, String> mappings,
            Map<String, Object> returnedRow,
            Map<String, Object> values) {
        for (Map.Entry<String, String> e : mappings.entrySet()) {
            if (hasKeyCaseInsensitive(returnedRow, e.getValue())) {
                values.put(e.getKey(), findValueCaseInsensitive(returnedRow, e.getValue()));
            }
        }
        String targetPkCol = resolveTargetPkColumn(wt, targetSchema);
        if (targetPkCol != null && hasKeyCaseInsensitive(returnedRow, targetPkCol)) {
            String formPkField = resolveFormPkField(wt, targetPkCol);
            if (!hasKeyCaseInsensitive(values, formPkField) || findValueCaseInsensitive(values, formPkField) == null) {
                values.put(formPkField, findValueCaseInsensitive(returnedRow, targetPkCol));
            }
        }
        if (wt.fieldMappings().isEmpty()) {
            for (ColumnMetadata col : targetSchema.columns()) {
                if (hasKeyCaseInsensitive(returnedRow, col.name()) && !hasKeyCaseInsensitive(values, col.name())) {
                    values.put(col.name(), findValueCaseInsensitive(returnedRow, col.name()));
                }
            }
        }
    }

    private static String resolveTargetPkColumn(FormWriteTarget wt, TableMetadata targetSchema) {
        if (isNonBlank(wt.primaryKeyColumn())) {
            return targetSchema.findColumn(wt.primaryKeyColumn())
                    .map(ColumnMetadata::name)
                    .orElse(wt.primaryKeyColumn());
        }
        return targetSchema.primaryKeyColumns().isEmpty() ? null : targetSchema.primaryKeyColumns().getFirst();
    }

    private static String resolveFormPkField(FormWriteTarget wt, String targetPkColumn) {
        if (isNonBlank(wt.primaryKeyField())) {
            return wt.primaryKeyField();
        }
        if (targetPkColumn != null) {
            for (Map.Entry<String, String> e : wt.fieldMappings().entrySet()) {
                if (targetPkColumn.equalsIgnoreCase(e.getValue())) {
                    return e.getKey();
                }
            }
        }
        return targetPkColumn;
    }

    private static boolean hasKeyCaseInsensitive(Map<String, Object> map, String key) {
        if (map == null || key == null) return false;
        if (map.containsKey(key)) return true;
        for (String k : map.keySet()) {
            if (k != null && k.equalsIgnoreCase(key)) return true;
        }
        return false;
    }

    private static Object findValueCaseInsensitive(Map<String, Object> map, String key) {
        if (map == null || key == null) return null;
        if (map.containsKey(key)) return map.get(key);
        for (Map.Entry<String, Object> e : map.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static boolean valuesEquivalent(Object a, Object b) {
        if (Objects.equals(a, b)) return true;
        if (a == null || b == null) return false;
        return String.valueOf(a).equals(String.valueOf(b));
    }

    private static String findMatchIgnoreCase(List<String> candidates, String wanted) {
        if (candidates == null || wanted == null) return null;
        for (String c : candidates) {
            if (c != null && c.equalsIgnoreCase(wanted)) {
                return c;
            }
        }
        return null;
    }

    private static Map<String, String> validateFormWidgets(
            FormDefinition form,
            Map<String, Object> values,
            Map<String, Object> originalValues,
            boolean isNewRecord) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (FormCell cell : form.cells()) {
            if (cell.contentKind() != FormCellContentKind.WIDGET || cell.widget() == null) {
                continue;
            }
            FormWidget w = cell.widget();
            if (!isNonBlank(w.fieldName()) || !w.isVisible()) {
                continue;
            }
            String field = w.fieldName().trim();
            boolean present = hasKeyCaseInsensitive(values, field);
            Object val = present ? findValueCaseInsensitive(values, field) : null;
            boolean blank = val == null || (val instanceof String s && s.isBlank());
            String label = isNonBlank(w.label()) ? w.label() : field;
            if (!isNewRecord && w.isReadOnly() && present && hasKeyCaseInsensitive(originalValues, field)) {
                Object orig = findValueCaseInsensitive(originalValues, field);
                if (!valuesEquivalent(orig, val)) {
                    errors.put(field, label + " is read-only");
                    continue;
                }
            }
            if (w.isRequired() && blank && (isNewRecord || present)) {
                errors.put(field, label + " is required");
                continue;
            }
            FormWidgetValidation v = w.validation();
            if (v == null || blank) {
                continue;
            }
            String msg = v.message();
            String str = String.valueOf(val);
            if (v.minLength() != null && str.length() < v.minLength()) {
                errors.put(field, msg != null ? msg : label + " must be at least " + v.minLength() + " character(s)");
            } else if (v.maxLength() != null && str.length() > v.maxLength()) {
                errors.put(field, msg != null ? msg : label + " must be at most " + v.maxLength() + " character(s)");
            } else if (v.pattern() != null && !Pattern.compile(v.pattern()).matcher(str).find()) {
                errors.put(field, msg != null ? msg : label + " does not match required format");
            } else if (v.min() != null || v.max() != null) {
                try {
                    double d = (val instanceof Number n) ? n.doubleValue() : Double.parseDouble(str.trim());
                    if (v.min() != null && d < v.min()) {
                        errors.put(field, msg != null ? msg : label + " must be >= " + v.min());
                    } else if (v.max() != null && d > v.max()) {
                        errors.put(field, msg != null ? msg : label + " must be <= " + v.max());
                    }
                } catch (NumberFormatException ignored) {
                    errors.put(field, msg != null ? msg : label + " must be a valid number");
                }
            }
        }
        return errors;
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }
}
