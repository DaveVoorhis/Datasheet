package org.reldb.datasheet.cell.engine.form;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
import org.reldb.datasheet.cell.engine.derived.DerivedDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.cell.engine.derived.MissingViewParametersException;
import org.reldb.datasheet.cell.engine.derived.ViewParameterSupport;
import org.reldb.datasheet.cell.engine.iam.IamService;
import org.reldb.datasheet.cell.engine.lookup.LookupService;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Discovers foreign-key relationships (inbound, outbound, and self-referencing) and evaluates
 * master-detail subform queries across all three restriction modes:
 * {@code FOREIGN_KEY}, {@code FIELD_MAPPING}, and {@code PREDICATE} (as well as {@code NONE}).
 */
@RequiredArgsConstructor
public class SubformQueryService {

    private static final int MAX_SCAN_ROWS = 20_000;
    private static final int SCAN_CHUNK_SIZE = 1000;

    private final FormService formService;
    private final FormViewWriteService formViewWriteService;
    private final DerivedDatasourceCatalog derivedCatalog;
    private final DerivedDataService derivedDataService;
    private final DataProviderRegistry providerRegistry;
    private final LookupService lookupService;
    private final IamService iamService;

    @Setter
    private volatile DatasheetTypeService typeService;

    public record QuerySubformRequest(
            String parentFormId,
            String parentDatasourceId,
            String parentTableName,
            SubformRef subform,
            String subformFormId,
            Integer rowIndex,
            Integer columnIndex,
            Map<String, Object> parentValues,
            boolean isNewParent,
            int limit,
            int offset) {
    }

    // ==================== Relationship Discovery ====================

    public Map<String, Object> discoverRelationships(
            String parentDsId,
            String parentTable,
            String filterChildDsId,
            String filterChildTable) throws Exception {
        if (!isNonBlank(parentDsId) || !isNonBlank(parentTable)) {
            throw new IllegalArgumentException("Parameters 'datasourceId' and 'tableName' are required");
        }
        if (iamService != null) {
            iamService.requireTablePermission(parentDsId, parentTable, "read");
        }

        GridDataProvider parentProvider = providerRegistry.resolve(parentDsId);
        String canonicalParentDs = parentProvider.canonicalizeDatasourceId(parentDsId);

        String canonicalFilterChildDs = canonicalizeOptionalDs(filterChildDsId);
        String trimmedFilterChildTable = isNonBlank(filterChildTable) ? filterChildTable.trim() : null;

        List<Map<String, Object>> related = new ArrayList<>();
        List<Map<String, Object>> referenced = new ArrayList<>();

        if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(canonicalParentDs)) {
            discoverViewRelationships(parentTable.trim(), related, referenced);
        } else {
            discoverProviderRelationships(canonicalParentDs, parentTable.trim(), parentProvider,
                    trimmedFilterChildTable, related, referenced);
        }

        if (canonicalFilterChildDs != null || trimmedFilterChildTable != null) {
            related = related.stream()
                    .filter(item -> matchesChildFilter(item, canonicalFilterChildDs, trimmedFilterChildTable))
                    .toList();
            referenced = referenced.stream()
                    .filter(item -> matchesChildFilter(item, canonicalFilterChildDs, trimmedFilterChildTable))
                    .toList();
        }

        List<Map<String, Object>> all = new ArrayList<>(related.size() + referenced.size());
        all.addAll(related);
        all.addAll(referenced);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("relatedTables", related);
        out.put("referencedTables", referenced);
        out.put("relationships", all);
        return out;
    }

    private void discoverViewRelationships(
            String viewName,
            List<Map<String, Object>> relatedOut,
            List<Map<String, Object>> referencedOut) {
        if (formViewWriteService == null) {
            return;
        }
        try {
            Map<String, Object> suggested = formViewWriteService.suggestWriteTargetsForView(viewName);
            Object rawTargets = suggested.get("targets");
            if (!(rawTargets instanceof List<?> targetList)) {
                return;
            }
            Set<String> seenKeys = new LinkedHashSet<>();
            for (Object obj : targetList) {
                if (!(obj instanceof FormWriteTarget wt) || !wt.isEnabled()) {
                    continue;
                }
                if (!isNonBlank(wt.datasourceId()) || !isNonBlank(wt.tableName())) {
                    continue;
                }
                try {
                    GridDataProvider targetProvider = providerRegistry.resolve(wt.datasourceId());
                    String canonicalTargetDs = targetProvider.canonicalizeDatasourceId(wt.datasourceId());
                    if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(canonicalTargetDs)) {
                        continue;
                    }
                    if (iamService != null) {
                        iamService.requireTablePermission(canonicalTargetDs, wt.tableName(), "read");
                    }
                    List<Map<String, Object>> wtRelated = new ArrayList<>();
                    List<Map<String, Object>> wtReferenced = new ArrayList<>();
                    discoverProviderRelationships(canonicalTargetDs, wt.tableName(), targetProvider,
                            null, wtRelated, wtReferenced);

                    Map<String, String> baseColToViewField = buildBaseColToViewFieldMap(wt);
                    for (Map<String, Object> rel : wtRelated) {
                        Map<String, Object> remapped = remapRelationshipParentColumns(rel, baseColToViewField);
                        String dedupKey = relationshipDedupKey(remapped);
                        if (seenKeys.add(dedupKey)) {
                            relatedOut.add(remapped);
                        }
                    }
                    for (Map<String, Object> rel : wtReferenced) {
                        Map<String, Object> remapped = remapRelationshipParentColumns(rel, baseColToViewField);
                        String dedupKey = relationshipDedupKey(remapped);
                        if (seenKeys.add(dedupKey)) {
                            referencedOut.add(remapped);
                        }
                    }
                } catch (Exception ignored) {
                    // Skip unreadable write targets
                }
            }
        } catch (Exception ignored) {
            // Skip views whose write targets cannot be resolved
        }
    }

    private void discoverProviderRelationships(
            String canonicalDs,
            String tableName,
            GridDataProvider provider,
            String onlyChildTable,
            List<Map<String, Object>> relatedOut,
            List<Map<String, Object>> referencedOut) throws Exception {
        TableMetadata parentSchema = enrichSchema(provider.inspectTable(canonicalDs, tableName));
        String canonicalParentTable = isNonBlank(parentSchema.tableName()) ? parentSchema.tableName() : tableName;
        List<String> allTables = provider.listTables(canonicalDs);

        // 1. Outbound foreign keys from parent table -> referenced parent/lookup tables
        for (ForeignKeyMetadata fk : parentSchema.foreignKeys()) {
            if (!isNonBlank(fk.referencedTable()) || fk.columns().isEmpty() || fk.referencedColumns().isEmpty()) {
                continue;
            }
            String targetTable = findMatchIgnoreCase(allTables, fk.referencedTable());
            if (targetTable == null) {
                targetTable = fk.referencedTable();
            }
            if (iamService != null) {
                try {
                    iamService.requireTablePermission(canonicalDs, targetTable, "read");
                } catch (SecurityException denied) {
                    continue;
                }
            }
            int pairCount = Math.min(fk.columns().size(), fk.referencedColumns().size());
            Map<String, String> fieldMappings = new LinkedHashMap<>();
            List<String> parentCols = new ArrayList<>(pairCount);
            List<String> childCols = new ArrayList<>(pairCount);
            for (int i = 0; i < pairCount; i++) {
                String pCol = fk.columns().get(i);
                String cCol = fk.referencedColumns().get(i);
                parentCols.add(pCol);
                childCols.add(cCol);
                fieldMappings.put(pCol, cCol);
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("datasourceId", canonicalDs);
            item.put("tableName", targetTable);
            item.put("foreignKeyName", fk.name());
            item.put("direction", "PARENT_REFERENCES_CHILD");
            item.put("parentColumn", parentCols.getFirst());
            item.put("childColumn", childCols.getFirst());
            item.put("parentColumns", List.copyOf(parentCols));
            item.put("childColumns", List.copyOf(childCols));
            item.put("fieldMappings", fieldMappings);
            item.put("recommendedDisplayMode", "SINGLE");
            referencedOut.add(item);
        }

        // 2. Inbound & self-referencing foreign keys from candidate child tables -> parent table
        List<String> candidateTables = onlyChildTable != null
                ? allTables.stream().filter(t -> t.equalsIgnoreCase(onlyChildTable)).toList()
                : allTables;
        for (String candidate : candidateTables) {
            try {
                if (iamService != null) {
                    iamService.requireTablePermission(canonicalDs, candidate, "read");
                }
                TableMetadata childSchema = enrichSchema(provider.inspectTable(canonicalDs, candidate));
                for (ForeignKeyMetadata fk : childSchema.foreignKeys()) {
                    if (!isNonBlank(fk.referencedTable())
                            || !fk.referencedTable().equalsIgnoreCase(canonicalParentTable)
                            || fk.columns().isEmpty()
                            || fk.referencedColumns().isEmpty()) {
                        continue;
                    }
                    int pairCount = Math.min(fk.columns().size(), fk.referencedColumns().size());
                    Map<String, String> fieldMappings = new LinkedHashMap<>();
                    List<String> parentCols = new ArrayList<>(pairCount);
                    List<String> childCols = new ArrayList<>(pairCount);
                    for (int i = 0; i < pairCount; i++) {
                        String pCol = fk.referencedColumns().get(i);
                        String cCol = fk.columns().get(i);
                        parentCols.add(pCol);
                        childCols.add(cCol);
                        fieldMappings.put(pCol, cCol);
                    }
                    boolean isSelf = childSchema.tableName().equalsIgnoreCase(canonicalParentTable);
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("datasourceId", canonicalDs);
                    item.put("tableName", childSchema.tableName());
                    item.put("foreignKeyName", fk.name());
                    item.put("direction", isSelf ? "SELF_REFERENCE" : "CHILD_REFERENCES_PARENT");
                    item.put("parentColumn", parentCols.getFirst());
                    item.put("childColumn", childCols.getFirst());
                    item.put("parentColumns", List.copyOf(parentCols));
                    item.put("childColumns", List.copyOf(childCols));
                    item.put("fieldMappings", fieldMappings);
                    item.put("recommendedDisplayMode", "TABULAR");
                    relatedOut.add(item);
                }
            } catch (Exception ignored) {
                // Skip tables that cannot be inspected (e.g., restricted or parameterized)
            }
        }
    }

    // ==================== Subform Querying ====================

    public Map<String, Object> querySubformRows(QuerySubformRequest req) throws Exception {
        if (req == null) {
            throw new IllegalArgumentException("Subform query request must not be null");
        }

        FormDefinition parentForm = null;
        if (isNonBlank(req.parentFormId())) {
            parentForm = req.subform() != null
                    ? formService.findForm(req.parentFormId()).orElse(null)
                    : formService.getForm(req.parentFormId());
        }

        SubformRef subform = resolveSubformRef(req, parentForm);
        FormDefinition targetForm = formService.getForm(subform.formId());

        String parentDsId = isNonBlank(req.parentDatasourceId())
                ? req.parentDatasourceId().trim()
                : (parentForm != null ? parentForm.datasourceId() : null);
        String parentTable = isNonBlank(req.parentTableName())
                ? req.parentTableName().trim()
                : (parentForm != null ? parentForm.tableName() : null);

        String subDsId = isNonBlank(subform.datasourceId()) ? subform.datasourceId() : targetForm.datasourceId();
        String subTable = isNonBlank(subform.tableName()) ? subform.tableName() : targetForm.tableName();
        Map<String, Object> parentValues = req.parentValues() == null ? Map.of() : req.parentValues();

        if (!isNonBlank(subDsId) || !isNonBlank(subTable)) {
            return buildUnboundSubformResult(subform, targetForm, parentValues);
        }

        if (iamService != null) {
            iamService.requireTablePermission(subDsId, subTable, "read");
        }

        GridDataProvider subProvider = providerRegistry.resolve(subDsId);
        String canonicalSubDs = subProvider.canonicalizeDatasourceId(subDsId);
        boolean isSubView = DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(canonicalSubDs);
        DerivedDatasourceConfig subViewCfg = (isSubView && derivedCatalog != null)
                ? derivedCatalog.findEntry(subTable).map(DerivedDatasourceCatalog.Entry::config).orElse(null)
                : null;
        String canonicalSubTable = subViewCfg != null ? subViewCfg.id() : subTable.trim();

        String linkMode = subform.linkMode();
        Map<String, String> resolvedFieldMappings = new LinkedHashMap<>();
        String resolvedFkName = subform.foreignKeyName();
        String resolvedDirection = null;

        if ("FOREIGN_KEY".equals(linkMode)) {
            Map<String, Object> matchedRel = resolveForeignKeyRelationship(
                    parentDsId, parentTable, canonicalSubDs, canonicalSubTable,
                    resolvedFkName, subform.fieldMappings());
            if (matchedRel != null) {
                resolvedFkName = optString(matchedRel.get("foreignKeyName"));
                resolvedDirection = optString(matchedRel.get("direction"));
                if (!subform.fieldMappings().isEmpty()) {
                    resolvedFieldMappings.putAll(subform.fieldMappings());
                } else {
                    resolvedFieldMappings.putAll(extractStringMap(matchedRel.get("fieldMappings")));
                }
            } else if (!isNonBlank(resolvedFkName) && !subform.fieldMappings().isEmpty()) {
                resolvedFieldMappings.putAll(subform.fieldMappings());
            } else {
                String scope = (isNonBlank(parentDsId) && isNonBlank(parentTable))
                        ? (parentDsId + "/" + parentTable + " and " + canonicalSubDs + "/" + canonicalSubTable)
                        : (canonicalSubDs + "/" + canonicalSubTable);
                throw new IllegalArgumentException(
                        "No matching foreign key relationship found between " + scope
                                + "; configure an Attribute Value Mapping or Predicate Expression instead");
            }
        } else if ("FIELD_MAPPING".equals(linkMode)) {
            resolvedFieldMappings.putAll(subform.fieldMappings());
        } else if ("PREDICATE".equals(linkMode)) {
            if (!isNonBlank(subform.predicate())) {
                throw new IllegalArgumentException("Subform linkMode PREDICATE requires a non-blank predicate expression");
            }
            for (Map.Entry<String, String> entry : subform.fieldMappings().entrySet()) {
                if (isNonBlank(entry.getKey()) && isNonBlank(entry.getValue())
                        && entry.getValue().trim().toLowerCase(Locale.ROOT).startsWith("param.")) {
                    resolvedFieldMappings.put(entry.getKey().trim(), entry.getValue().trim());
                }
            }
        }

        FormPredicateEvaluator.CompiledPredicate compiledPredicate = isNonBlank(subform.predicate())
                ? FormPredicateEvaluator.parse(subform.predicate())
                : null;

        Set<String> referencedParentFields = new LinkedHashSet<>(resolvedFieldMappings.keySet());
        if (compiledPredicate != null) {
            referencedParentFields.addAll(compiledPredicate.referencedParentFields());
        }

        Map<String, Object> resolvedViewParams = new LinkedHashMap<>();
        if (isSubView && !targetForm.viewParameters().isEmpty()) {
            for (Map.Entry<String, String> e : targetForm.viewParameters().entrySet()) {
                if (isNonBlank(e.getKey()) && isNonBlank(e.getValue())) {
                    resolvedViewParams.put(e.getKey().trim(), e.getValue().trim());
                }
            }
        }

        Map<String, String> subViewParamByLower = new LinkedHashMap<>();
        if (subViewCfg != null) {
            for (DerivedDatasourceConfig.ViewParameter vp : subViewCfg.effectiveParameters()) {
                subViewParamByLower.put(vp.name().toLowerCase(Locale.ROOT), vp.name());
            }
        }

        Map<String, Object> columnFilters = new LinkedHashMap<>();
        List<String> missingParentFields = new ArrayList<>();
        for (Map.Entry<String, String> entry : resolvedFieldMappings.entrySet()) {
            String parentField = entry.getKey();
            String childTarget = entry.getValue();
            if (!isNonBlank(parentField) || !isNonBlank(childTarget)) {
                continue;
            }
            Object parentVal = lookupIgnoreCase(parentValues, parentField.trim());
            String trimmedChildTarget = childTarget.trim();
            boolean isViewParamTarget = isSubView && (
                    trimmedChildTarget.toLowerCase(Locale.ROOT).startsWith("param.")
                            || subViewParamByLower.containsKey(trimmedChildTarget.toLowerCase(Locale.ROOT)));

            if (isViewParamTarget) {
                String paramName = trimmedChildTarget.toLowerCase(Locale.ROOT).startsWith("param.")
                        ? trimmedChildTarget.substring("param.".length()).trim()
                        : subViewParamByLower.get(trimmedChildTarget.toLowerCase(Locale.ROOT));
                if (isBlankValue(parentVal)) {
                    missingParentFields.add(parentField.trim());
                } else {
                    resolvedViewParams.put(paramName, parentVal);
                }
            } else {
                if (isBlankValue(parentVal)) {
                    missingParentFields.add(parentField.trim());
                } else {
                    columnFilters.put(trimmedChildTarget, parentVal);
                }
            }
        }

        TableMetadata childSchema = inspectChildSchema(subform, targetForm, subProvider, canonicalSubDs, canonicalSubTable, isSubView, resolvedViewParams);
        Map<String, Object> childColumnDefaults = buildChildColumnDefaults(columnFilters, childSchema);

        boolean waitingForParent = false;
        String waitingReason = null;

        if ("FOREIGN_KEY".equals(linkMode)) {
            if (req.isNewParent() && !"PARENT_REFERENCES_CHILD".equals(resolvedDirection)) {
                waitingForParent = true;
                waitingReason = "Save parent record first to manage linked " + canonicalSubTable + " records.";
            } else if (!missingParentFields.isEmpty()) {
                waitingForParent = true;
                waitingReason = req.isNewParent()
                        ? "Enter " + String.join(", ", missingParentFields) + " to load linked " + canonicalSubTable + " record."
                        : "Waiting for parent value(s): " + String.join(", ", missingParentFields) + ".";
            }
        } else if ("FIELD_MAPPING".equals(linkMode) && !missingParentFields.isEmpty()) {
            waitingForParent = true;
            waitingReason = "Enter parent field(s) (" + String.join(", ", missingParentFields)
                    + ") to load matching " + canonicalSubTable + " records.";
        } else if ("PREDICATE".equals(linkMode) && !missingParentFields.isEmpty()) {
            waitingForParent = true;
            waitingReason = "Enter parent field(s) (" + String.join(", ", missingParentFields)
                    + ") to load " + canonicalSubTable + " records.";
        }

        if (!waitingForParent && isSubView && subViewCfg != null
                && !ViewParameterSupport.hasAllRequiredValues(subViewCfg, resolvedViewParams)) {
            waitingForParent = true;
            waitingReason = "Waiting for required View parameter(s) for " + canonicalSubTable + ".";
        }

        int boundedLimit = Math.clamp(req.limit() <= 0 ? 200 : req.limit(), 1, 1000);
        int boundedOffset = Math.max(0, req.offset());

        List<Map<String, Object>> pageRows = List.of();
        long totalCount = 0L;
        boolean hasMore = false;
        boolean truncated = false;

        if (!waitingForParent) {
            try {
                ScanResult scan = fetchAndFilterRows(
                        subProvider, canonicalSubDs, canonicalSubTable, isSubView,
                        resolvedViewParams, columnFilters, compiledPredicate, parentValues);
                List<Map<String, Object>> matched = scan.rows();
                truncated = scan.truncated();
                totalCount = matched.size();
                if (boundedOffset < matched.size()) {
                    int end = Math.min(matched.size(), boundedOffset + boundedLimit);
                    pageRows = List.copyOf(matched.subList(boundedOffset, end));
                    hasMore = end < matched.size();
                }
            } catch (MissingViewParametersException mvpe) {
                waitingForParent = true;
                waitingReason = mvpe.getMessage();
            }
        }

        List<String> columnNames = childSchema != null
                ? childSchema.columns().stream().map(ColumnMetadata::name).toList()
                : List.of();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("subformId", targetForm.id());
        result.put("datasourceId", canonicalSubDs);
        result.put("tableName", canonicalSubTable);
        result.put("linkMode", linkMode);
        result.put("foreignKeyName", resolvedFkName);
        result.put("direction", resolvedDirection);
        result.put("resolvedFieldMappings", resolvedFieldMappings);
        result.put("childColumnDefaults", childColumnDefaults);
        result.put("resolvedViewParams", resolvedViewParams);
        result.put("predicate", subform.predicate());
        result.put("referencedParentFields", List.copyOf(referencedParentFields));
        result.put("waitingForParent", waitingForParent);
        result.put("waitingReason", waitingReason);
        result.put("missingParentFields", List.copyOf(missingParentFields));
        result.put("schema", childSchema);
        result.put("columns", columnNames);
        result.put("rows", pageRows);
        result.put("totalCount", totalCount);
        result.put("hasMore", hasMore);
        result.put("truncated", truncated);
        return result;
    }

    private SubformRef resolveSubformRef(QuerySubformRequest req, FormDefinition parentForm) {
        if (req.subform() != null) {
            return req.subform();
        }
        if (parentForm == null) {
            throw new IllegalArgumentException("Either 'subform' definition or 'parentFormId' is required");
        }
        if (req.rowIndex() != null && req.columnIndex() != null) {
            FormCell cell = parentForm.getCell(req.rowIndex(), req.columnIndex());
            if (cell.contentKind() != FormCellContentKind.SUBFORM || cell.subform() == null) {
                throw new IllegalArgumentException(
                        "Cell (" + req.rowIndex() + "," + req.columnIndex() + ") in form '"
                                + parentForm.id() + "' is not a SUBFORM cell");
            }
            return cell.subform();
        }
        if (isNonBlank(req.subformFormId())) {
            String normalizedTarget = FormDefinition.normalizeId(req.subformFormId());
            return parentForm.cells().stream()
                    .filter(c -> c.contentKind() == FormCellContentKind.SUBFORM
                            && c.subform() != null
                            && c.subform().formId().equalsIgnoreCase(normalizedTarget))
                    .map(FormCell::subform)
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Subform '" + normalizedTarget + "' not found in form '" + parentForm.id() + "'"));
        }
        throw new IllegalArgumentException(
                "Provide either 'subform', ('rowIndex','columnIndex'), or 'subformFormId'");
    }

    private Map<String, Object> resolveForeignKeyRelationship(
            String parentDsId,
            String parentTable,
            String childDsId,
            String childTable,
            String requestedFkName,
            Map<String, String> existingMappings) throws Exception {
        if (!isNonBlank(parentDsId) || !isNonBlank(parentTable)) {
            return null;
        }
        Map<String, Object> discovered = discoverRelationships(parentDsId, parentTable, childDsId, childTable);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> candidates = (List<Map<String, Object>>) discovered.get("relationships");
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        if (isNonBlank(requestedFkName)) {
            for (Map<String, Object> rel : candidates) {
                if (requestedFkName.trim().equalsIgnoreCase(optString(rel.get("foreignKeyName")))) {
                    return rel;
                }
            }
            return null;
        }
        if (existingMappings != null && !existingMappings.isEmpty()) {
            for (Map<String, Object> rel : candidates) {
                Map<String, String> relMappings = extractStringMap(rel.get("fieldMappings"));
                if (mapsEqualIgnoreCase(relMappings, existingMappings)) {
                    return rel;
                }
            }
        }
        return candidates.getFirst();
    }

    private TableMetadata inspectChildSchema(
            SubformRef subform,
            FormDefinition targetForm,
            GridDataProvider subProvider,
            String canonicalSubDs,
            String canonicalSubTable,
            boolean isSubView,
            Map<String, Object> resolvedViewParams) throws Exception {
        if (formViewWriteService != null
                && !isNonBlank(subform.datasourceId())
                && !isNonBlank(subform.tableName())) {
            TableMetadata resolved = formViewWriteService.resolveEffectiveFormSchema(targetForm.id(), resolvedViewParams);
            return resolved != null ? enrichSchema(resolved) : null;
        }
        TableMetadata raw = isSubView
                ? derivedDataService.inspectTable(canonicalSubTable, resolvedViewParams)
                : subProvider.inspectTable(canonicalSubDs, canonicalSubTable);
        TableMetadata enriched = enrichSchema(raw);
        if (formViewWriteService != null
                && !targetForm.writeTargets().isEmpty()
                && canonicalSubDs.equalsIgnoreCase(String.valueOf(targetForm.datasourceId()))
                && canonicalSubTable.equalsIgnoreCase(String.valueOf(targetForm.tableName()))) {
            enriched = formViewWriteService.mergeWriteTargetMetadata(enriched, targetForm.writeTargets(), targetForm.isReadOnly());
        }
        return enriched;
    }

    private record ScanResult(List<Map<String, Object>> rows, boolean truncated) {
    }

    private ScanResult fetchAndFilterRows(
            GridDataProvider subProvider,
            String canonicalSubDs,
            String canonicalSubTable,
            boolean isSubView,
            Map<String, Object> resolvedViewParams,
            Map<String, Object> columnFilters,
            FormPredicateEvaluator.CompiledPredicate compiledPredicate,
            Map<String, Object> parentValues) throws Exception {
        String hintCol = null;
        String hintVal = null;
        if (!isSubView && columnFilters.size() == 1 && compiledPredicate == null) {
            Map.Entry<String, Object> only = columnFilters.entrySet().iterator().next();
            String formattedHint = formatServerFilterHint(only.getValue());
            if (formattedHint != null) {
                hintCol = only.getKey();
                hintVal = formattedHint;
            }
        }

        List<Map<String, Object>> matched = new ArrayList<>();
        int scanOffset = 0;
        String cursor = null;
        boolean truncated = false;

        while (true) {
            QueryResult page;
            if (isSubView) {
                page = derivedDataService.listRows(
                        canonicalSubTable, resolvedViewParams, SCAN_CHUNK_SIZE, scanOffset,
                        null, null, null, null, null, false);
            } else {
                page = subProvider.listRows(
                        canonicalSubDs, canonicalSubTable, Map.of(), SCAN_CHUNK_SIZE, scanOffset,
                        cursor, null, null, hintVal, hintCol, false);
            }
            List<Map<String, Object>> rows = page.getRows();
            if (rows == null || rows.isEmpty()) {
                break;
            }
            for (Map<String, Object> row : rows) {
                if (matchesAllColumnFilters(row, columnFilters)
                        && (compiledPredicate == null || compiledPredicate.test(row, parentValues))) {
                    matched.add(row);
                }
            }
            scanOffset += rows.size();
            boolean hasMore = page.getPageInfo() != null && page.getPageInfo().hasMore();
            if (!hasMore) {
                break;
            }
            if (scanOffset >= MAX_SCAN_ROWS) {
                truncated = true;
                break;
            }
            String nextCursor = page.getPageInfo().nextCursor();
            if (!isSubView && nextCursor != null && !nextCursor.equals(cursor)) {
                cursor = nextCursor;
            } else {
                cursor = null;
            }
        }
        return new ScanResult(matched, truncated);
    }

    private static boolean matchesAllColumnFilters(Map<String, Object> row, Map<String, Object> columnFilters) {
        if (columnFilters.isEmpty()) {
            return true;
        }
        for (Map.Entry<String, Object> entry : columnFilters.entrySet()) {
            Object actual = lookupIgnoreCase(row, entry.getKey());
            if (!FormPredicateEvaluator.valuesEqual(actual, entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Object> buildChildColumnDefaults(
            Map<String, Object> columnFilters,
            TableMetadata childSchema) {
        Map<String, Object> defaults = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : columnFilters.entrySet()) {
            String colName = entry.getKey();
            if (childSchema != null) {
                Optional<ColumnMetadata> matched = childSchema.findColumn(colName);
                if (matched.isPresent()) {
                    colName = matched.get().name();
                }
            }
            defaults.put(colName, entry.getValue());
        }
        return defaults;
    }

    private Map<String, Object> buildUnboundSubformResult(
            SubformRef subform,
            FormDefinition targetForm,
            Map<String, Object> parentValues) {
        Map<String, Object> childValues = new LinkedHashMap<>();
        for (FormCell cell : targetForm.cells()) {
            if (cell.contentKind() == FormCellContentKind.WIDGET && cell.widget() != null
                    && cell.widget().fieldName() != null && cell.widget().defaultValue() != null) {
                childValues.put(cell.widget().fieldName(), cell.widget().defaultValue());
            }
        }
        for (Map.Entry<String, String> entry : subform.fieldMappings().entrySet()) {
            Object pv = lookupIgnoreCase(parentValues, entry.getKey());
            if (pv != null) {
                childValues.put(entry.getValue(), pv);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subformId", targetForm.id());
        out.put("unbound", true);
        out.put("linkMode", subform.linkMode());
        out.put("foreignKeyName", subform.foreignKeyName());
        out.put("resolvedFieldMappings", subform.fieldMappings());
        out.put("childColumnDefaults", childValues);
        out.put("resolvedViewParams", Map.of());
        out.put("predicate", subform.predicate());
        out.put("referencedParentFields", List.copyOf(subform.fieldMappings().keySet()));
        out.put("waitingForParent", false);
        out.put("waitingReason", null);
        out.put("missingParentFields", List.of());
        out.put("schema", null);
        out.put("columns", List.of());
        out.put("rows", List.of(childValues));
        out.put("totalCount", 1L);
        out.put("hasMore", false);
        return out;
    }

    // ==================== Helpers ====================

    private TableMetadata enrichSchema(TableMetadata meta) {
        if (meta == null) {
            return null;
        }
        TableMetadata enriched = lookupService != null ? lookupService.enrichSchema(meta) : meta;
        return typeService != null ? typeService.enrichSchema(enriched) : enriched;
    }

    private String canonicalizeOptionalDs(String dsId) {
        if (!isNonBlank(dsId)) {
            return null;
        }
        try {
            return providerRegistry.resolve(dsId).canonicalizeDatasourceId(dsId);
        } catch (Exception ignored) {
            return dsId.trim();
        }
    }

    private static boolean matchesChildFilter(
            Map<String, Object> rel,
            String filterChildDsId,
            String filterChildTable) {
        if (filterChildDsId != null) {
            String ds = optString(rel.get("datasourceId"));
            if (ds == null || !ds.equalsIgnoreCase(filterChildDsId)) {
                return false;
            }
        }
        if (filterChildTable != null) {
            String tbl = optString(rel.get("tableName"));
            return tbl != null && tbl.equalsIgnoreCase(filterChildTable);
        }
        return true;
    }

    private static Map<String, String> buildBaseColToViewFieldMap(FormWriteTarget wt) {
        Map<String, String> map = new LinkedHashMap<>();
        if (!wt.fieldMappings().isEmpty()) {
            for (Map.Entry<String, String> e : wt.fieldMappings().entrySet()) {
                if (isNonBlank(e.getKey()) && isNonBlank(e.getValue())) {
                    map.putIfAbsent(e.getValue().trim().toLowerCase(Locale.ROOT), e.getKey().trim());
                }
            }
        }
        if (isNonBlank(wt.primaryKeyColumn()) && isNonBlank(wt.primaryKeyField())) {
            map.putIfAbsent(wt.primaryKeyColumn().trim().toLowerCase(Locale.ROOT), wt.primaryKeyField().trim());
        }
        return map;
    }

    private static Map<String, Object> remapRelationshipParentColumns(
            Map<String, Object> rel,
            Map<String, String> baseColToViewField) {
        if (baseColToViewField.isEmpty()) {
            return rel;
        }
        Map<String, Object> copy = new LinkedHashMap<>(rel);
        String pCol = optString(rel.get("parentColumn"));
        if (pCol != null) {
            copy.put("parentColumn", baseColToViewField.getOrDefault(pCol.toLowerCase(Locale.ROOT), pCol));
        }
        if (rel.get("parentColumns") instanceof List<?> pCols) {
            List<String> mapped = new ArrayList<>(pCols.size());
            for (Object o : pCols) {
                String c = String.valueOf(o);
                mapped.add(baseColToViewField.getOrDefault(c.toLowerCase(Locale.ROOT), c));
            }
            copy.put("parentColumns", List.copyOf(mapped));
        }
        Map<String, String> oldMappings = extractStringMap(rel.get("fieldMappings"));
        Map<String, String> newMappings = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : oldMappings.entrySet()) {
            String mappedParent = baseColToViewField.getOrDefault(e.getKey().toLowerCase(Locale.ROOT), e.getKey());
            newMappings.put(mappedParent, e.getValue());
        }
        copy.put("fieldMappings", newMappings);
        return copy;
    }

    private static String relationshipDedupKey(Map<String, Object> rel) {
        return String.valueOf(rel.get("datasourceId")).toLowerCase(Locale.ROOT)
                + "::" + String.valueOf(rel.get("tableName")).toLowerCase(Locale.ROOT)
                + "::" + rel.get("direction")
                + "::" + rel.get("foreignKeyName");
    }

    private static String formatServerFilterHint(Object val) {
        if (val == null || val instanceof Boolean) {
            return null;
        }
        if (val instanceof BigDecimal bd) {
            BigDecimal stripped = bd.stripTrailingZeros();
            return stripped.scale() <= 0 ? stripped.toPlainString() : null;
        }
        if (val instanceof Integer || val instanceof Long || val instanceof Short || val instanceof Byte) {
            return String.valueOf(val);
        }
        if (val instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) {
                return null;
            }
            BigDecimal bd = BigDecimal.valueOf(d).stripTrailingZeros();
            return bd.scale() <= 0 ? bd.toPlainString() : null;
        }
        String text = String.valueOf(val).trim();
        if (text.isEmpty() || text.length() > 120) {
            return null;
        }
        return text;
    }

    private static Object lookupIgnoreCase(Map<?, ?> map, String key) {
        if (map == null || key == null) {
            return null;
        }
        if (map.containsKey(key)) {
            return map.get(key);
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null && String.valueOf(entry.getKey()).equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static Map<String, String> extractStringMap(Object raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> m) {
            m.forEach((k, v) -> {
                if (k != null && v != null) {
                    out.put(String.valueOf(k), String.valueOf(v));
                }
            });
        }
        return out;
    }

    private static boolean mapsEqualIgnoreCase(Map<String, String> a, Map<String, String> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (Map.Entry<String, String> e : a.entrySet()) {
            String key = e.getKey();
            String bVal = null;
            for (Map.Entry<String, String> be : b.entrySet()) {
                if (be.getKey().equalsIgnoreCase(key)) {
                    bVal = be.getValue();
                    break;
                }
            }
            if (bVal == null || !bVal.equalsIgnoreCase(e.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static String findMatchIgnoreCase(List<String> list, String target) {
        if (list == null || target == null) {
            return null;
        }
        for (String s : list) {
            if (s != null && s.equalsIgnoreCase(target)) {
                return s;
            }
        }
        return null;
    }

    private static String optString(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static boolean isBlankValue(Object v) {
        return v == null || (v instanceof String s && s.trim().isEmpty());
    }
}
