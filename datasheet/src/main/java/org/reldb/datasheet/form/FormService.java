package org.reldb.datasheet.form;

import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.util.InMemoryGridQueryEngine;
import org.reldb.datasheet.sdk.ColumnLookupMetadata;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

/**
 * Core service managing predefined {@link FormDefinition} grids, structural manipulation
 * (resizeable rows and columns, widgets, and predefined subforms with cycle detection),
 * and relational datasource projections ({@code forms} and {@code form:<id>}).
 */
@Slf4j
@RequiredArgsConstructor
public class FormService {

    private final FormCatalog catalog;
    @Setter
    private volatile BiConsumer<String, String> onFormRenamed;
    @Setter
    private volatile BiConsumer<String, Boolean> beforeFormDelete;
    @Setter
    private volatile CodeWorkspaceManager codeWorkspaceManager;

    // ==================== Form Lifecycle & Validation ====================

    public synchronized FormDefinition saveForm(FormDefinition form) {
        if (form == null) {
            throw new IllegalArgumentException("Form definition must not be null");
        }
        FormDefinition normalized = resolveAndValidateSubforms(form, Map.of());
        checkForCycles(normalized, Map.of());
        Optional<FormDefinition> previousOpt = catalog.find(normalized.id());
        normalized = repackageLiveCodeBehindIfNeeded(previousOpt.orElse(null), normalized);
        return catalog.register(normalized);
    }

    private FormDefinition repackageLiveCodeBehindIfNeeded(FormDefinition previous, FormDefinition incoming) {
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        FormCodeBehindConfig cb = incoming.codeBehind();
        if (cwm == null || cb == null || cb.pluginName() == null || cb.pluginName().isBlank()) {
            return incoming;
        }
        boolean isLiveCode = (cb.gitRepo() == null || cb.gitRepo().isBlank() || "code".equalsIgnoreCase(cb.gitRepo()))
                && (cb.gitCommitHash() == null || cb.gitCommitHash().isBlank() || "live".equalsIgnoreCase(cb.gitCommitHash()));
        if (!isLiveCode) {
            return incoming;
        }
        boolean groupChanged = previous != null && !Objects.equals(previous.group(), incoming.group());
        boolean newlyBoundWithGroup = incoming.group() != null
                && (previous == null
                        || previous.codeBehind() == null
                        || !Objects.equals(previous.codeBehind().pluginName(), cb.pluginName()));
        if (!groupChanged && !newlyBoundWithGroup) {
            return incoming;
        }
        // Guard: if another form references the exact same plugin in a different group, do not move it.
        List<FormDefinition> samePluginOthers = catalog.listForms().stream()
                .filter(other -> !other.id().equalsIgnoreCase(incoming.id()))
                .filter(other -> other.codeBehind() != null
                        && cb.pluginName().equalsIgnoreCase(other.codeBehind().pluginName())
                        && (other.codeBehind().gitRepo() == null || "code".equalsIgnoreCase(other.codeBehind().gitRepo())))
                .toList();
        boolean conflictGroup = samePluginOthers.stream()
                .anyMatch(other -> !Objects.equals(other.group(), incoming.group()));
        if (conflictGroup) {
            log.warn("Skipping automatic repackaging of shared form plugin '{}' for form '{}' (group='{}') because another form uses it in a different group",
                    cb.pluginName(), incoming.id(), incoming.group());
            return incoming;
        }
        Optional<String> movedPath = cwm.repackageComponentForGroup("FORM", cb.pluginName(), cb.sourcePath(), incoming.group());
        if (movedPath.isPresent() && !movedPath.get().equals(cb.sourcePath())) {
            String nextPath = movedPath.get();
            for (FormDefinition other : samePluginOthers) {
                catalog.register(other.withCodeBehind(other.codeBehind().withSourcePath(nextPath)));
            }
            return incoming.withCodeBehind(cb.withSourcePath(nextPath));
        }
        return incoming;
    }

    public synchronized List<FormDefinition> saveForms(List<FormDefinition> forms) {
        if (forms == null || forms.isEmpty()) {
            return List.of();
        }
        Map<String, FormDefinition> batchByKey = new LinkedHashMap<>();
        for (FormDefinition f : forms) {
            if (f == null) {
                throw new IllegalArgumentException("Form list must not contain null entries");
            }
            String key = f.id().toLowerCase(Locale.ROOT);
            if (batchByKey.containsKey(key)) {
                throw new IllegalArgumentException("Duplicate form id in batch: " + f.id());
            }
            batchByKey.put(key, f);
        }
        List<FormDefinition> validated = new ArrayList<>(forms.size());
        for (FormDefinition f : forms) {
            FormDefinition resolved = resolveAndValidateSubforms(f, batchByKey);
            checkForCycles(resolved, batchByKey);
            validated.add(resolved);
        }
        for (FormDefinition f : validated) {
            catalog.register(f);
        }
        return List.copyOf(validated);
    }

    public FormDefinition getForm(String formId) {
        return catalog.get(formId);
    }

    public Optional<FormDefinition> findForm(String formId) {
        return catalog.find(formId);
    }

    public List<FormDefinition> listForms() {
        return catalog.listForms();
    }

    public synchronized boolean deleteForm(String formId) {
        return deleteForm(formId, false);
    }

    public synchronized boolean deleteForm(String formId, boolean force) {
        Optional<FormDefinition> existingOpt = catalog.find(formId);
        if (existingOpt.isEmpty()) {
            return false;
        }
        FormDefinition target = existingOpt.get();
        List<FormDefinition> dependents = catalog.findFormsReferencing(target.id());
        if (!dependents.isEmpty()) {
            if (!force) {
                String refs = dependents.stream().map(FormDefinition::id).collect(Collectors.joining(", "));
                throw new IllegalStateException(
                        "Cannot delete form '" + target.id() + "' because it is referenced as a subform by: " + refs);
            }
        }
        if (beforeFormDelete != null) {
            beforeFormDelete.accept(target.id(), force);
        }
        for (FormDefinition dep : dependents) {
            List<FormCell> remaining = dep.cells().stream()
                    .filter(c -> c.contentKind() != FormCellContentKind.SUBFORM
                            || c.subform() == null
                            || !c.subform().formId().equalsIgnoreCase(target.id()))
                    .toList();
            catalog.register(dep.withCells(remaining));
        }
        return catalog.unregister(target.id());
    }

    public synchronized FormDefinition renameForm(String oldId, String newId) {
        FormDefinition existing = catalog.get(oldId);
        FormDefinition renamed = existing.withId(newId);
        if (existing.id().equals(renamed.id())) {
            return existing;
        }
        if (!existing.id().equalsIgnoreCase(renamed.id()) && catalog.contains(renamed.id())) {
            throw new IllegalArgumentException("Form already exists: " + renamed.id());
        }
        catalog.unregister(existing.id());
        catalog.register(renamed);

        for (FormDefinition other : catalog.listForms()) {
            if (other.id().equalsIgnoreCase(renamed.id())) {
                continue;
            }
            boolean changed = false;
            List<FormCell> updatedCells = new ArrayList<>(other.cells().size());
            for (FormCell cell : other.cells()) {
                if (cell.contentKind() == FormCellContentKind.SUBFORM
                        && cell.subform() != null
                        && cell.subform().formId().equalsIgnoreCase(existing.id())) {
                    SubformRef oldRef = cell.subform();
                    SubformRef newRef = oldRef.withFormId(renamed.id());
                    updatedCells.add(FormCell.subform(
                            cell.row(), cell.column(), cell.effectiveRowSpan(), cell.effectiveColSpan(), newRef));
                    changed = true;
                } else if (cell.contentKind() == FormCellContentKind.WIDGET
                        && cell.widget() != null
                        && cell.widget().type() == FormWidgetType.BUTTON
                        && !cell.widget().properties().isEmpty()) {
                    FormWidget w = cell.widget();
                    Map<String, Object> nextProps = null;
                    for (String refKey : List.of("targetFormId", "formId")) {
                        Object rawRef = w.properties().get(refKey);
                        if (rawRef instanceof String s && s.trim().equalsIgnoreCase(existing.id())) {
                            if (nextProps == null) nextProps = new LinkedHashMap<>(w.properties());
                            nextProps.put(refKey, renamed.id());
                        }
                    }
                    if (nextProps != null) {
                        updatedCells.add(FormCell.widget(
                                cell.row(), cell.column(), cell.effectiveRowSpan(), cell.effectiveColSpan(),
                                w.withPropertiesAndLookup(nextProps, w.lookup())));
                        changed = true;
                    } else {
                        updatedCells.add(cell);
                    }
                } else {
                    updatedCells.add(cell);
                }
            }
            if (changed) {
                catalog.register(other.withCells(updatedCells));
            }
        }
        if (onFormRenamed != null) {
            onFormRenamed.accept(existing.id(), renamed.id());
        }
        return renamed;
    }

    public synchronized FormDefinition duplicateForm(String sourceId, String newId, String newTitle) {
        FormDefinition existing = catalog.get(sourceId);
        String normalizedNewId = FormDefinition.normalizeId(newId);
        if (normalizedNewId.isBlank()) {
            throw new IllegalArgumentException("New form id must not be blank");
        }
        if (catalog.contains(normalizedNewId)) {
            throw new IllegalArgumentException("Form already exists: " + normalizedNewId);
        }
        String effectiveTitle = (newTitle == null || newTitle.isBlank())
                ? existing.title() + " (Copy)"
                : newTitle.trim();
        FormDefinition copy = new FormDefinition(
                normalizedNewId,
                effectiveTitle,
                existing.description(),
                existing.datasourceId(),
                existing.tableName(),
                existing.readOnly(),
                existing.allowFilter(),
                existing.allowSort(),
                existing.columns(),
                existing.rows(),
                existing.cells(),
                existing.properties(),
                existing.viewParameters(),
                existing.writeTargets(),
                existing.codeBehind(),
                existing.group());
        return saveForm(copy);
    }

    public synchronized int renameDatasourceReferences(String oldDsId, String newDsId) {
        if (oldDsId == null || oldDsId.isBlank() || newDsId == null || newDsId.isBlank()) {
            return 0;
        }
        return renameReferences(false, oldDsId.trim(), newDsId.trim());
    }

    public synchronized int renameGitRepoReferences(String oldRepo, String newRepo) {
        if (oldRepo == null || oldRepo.isBlank() || newRepo == null || newRepo.isBlank()) {
            return 0;
        }
        int updated = 0;
        for (FormDefinition form : catalog.listForms()) {
            boolean formChanged = false;
            FormCodeBehindConfig cb = form.codeBehind();
            FormCodeBehindConfig nextCb = cb;
            if (cb != null && cb.gitRepo() != null && cb.gitRepo().equalsIgnoreCase(oldRepo.trim())) {
                nextCb = cb.withGitRepo(newRepo.trim());
                formChanged = true;
            }
            List<FormCell> nextCells = new ArrayList<>(form.cells().size());
            for (FormCell cell : form.cells()) {
                if (cell.contentKind() == FormCellContentKind.WIDGET && cell.widget() != null
                        && cell.widget().lookup() != null
                        && cell.widget().lookup().gitRepo() != null
                        && cell.widget().lookup().gitRepo().equalsIgnoreCase(oldRepo.trim())) {
                    FormWidget w = cell.widget();
                    nextCells.add(FormCell.widget(
                            cell.row(), cell.column(), cell.effectiveRowSpan(), cell.effectiveColSpan(),
                            w.withLookup(w.lookup().withGitRepo(newRepo.trim()))));
                    formChanged = true;
                } else {
                    nextCells.add(cell);
                }
            }
            if (formChanged) {
                catalog.register(form.withCells(nextCells).withCodeBehind(nextCb));
                updated++;
            }
        }
        return updated;
    }

    public synchronized int renameViewReferences(String oldViewName, String newViewName) {
        if (oldViewName == null || oldViewName.isBlank() || newViewName == null || newViewName.isBlank()) {
            return 0;
        }
        return renameReferences(true, oldViewName.trim(), newViewName.trim());
    }

    public synchronized int renameUpdateReferences(String oldUpdateId, String newUpdateId) {
        String oldBare = stripUpdatePrefix(oldUpdateId);
        String newBare = stripUpdatePrefix(newUpdateId);
        if (oldBare.isEmpty() || newBare.isEmpty()) {
            return 0;
        }
        int updated = 0;
        for (FormDefinition form : catalog.listForms()) {
            boolean formChanged = false;
            List<FormCell> nextCells = new ArrayList<>(form.cells().size());
            for (FormCell cell : form.cells()) {
                if (cell.contentKind() == FormCellContentKind.WIDGET
                        && cell.widget() != null
                        && cell.widget().type() == FormWidgetType.BUTTON) {
                    FormWidget w = cell.widget();
                    Map<String, Object> props = w.properties();
                    String action = String.valueOf(props.getOrDefault("action", "")).trim();
                    if ("RUN_UPDATE".equalsIgnoreCase(action) && props.get("updateId") != null) {
                        String rawRef = String.valueOf(props.get("updateId")).trim();
                        boolean hasPrefix = rawRef.length() >= 8 && rawRef.regionMatches(true, 0, "updates/", 0, 8);
                        String bareRef = hasPrefix ? rawRef.substring(8).trim() : rawRef;
                        if (bareRef.equalsIgnoreCase(oldBare)) {
                            Map<String, Object> nextProps = new LinkedHashMap<>(props);
                            nextProps.put("updateId", hasPrefix ? "updates/" + newBare : newBare);
                            nextCells.add(FormCell.widget(
                                    cell.row(), cell.column(), cell.effectiveRowSpan(), cell.effectiveColSpan(),
                                    w.withPropertiesAndLookup(nextProps, w.lookup())));
                            formChanged = true;
                            continue;
                        }
                    }
                }
                nextCells.add(cell);
            }
            if (formChanged) {
                catalog.register(form.withCells(nextCells));
                updated++;
            }
        }
        return updated;
    }

    private static String stripUpdatePrefix(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 8 && trimmed.regionMatches(true, 0, "updates/", 0, 8)) {
            trimmed = trimmed.substring(8).trim();
        }
        return trimmed;
    }

    private int renameReferences(boolean isView, String oldTarget, String newTarget) {
        int updatedCount = 0;
        for (FormDefinition form : catalog.listForms()) {
            boolean formChanged = false;
            String nextDsId = form.datasourceId();
            String nextTable = form.tableName();

            if (isView) {
                if ("views".equalsIgnoreCase(nextDsId) && oldTarget.equalsIgnoreCase(nextTable)) {
                    nextTable = newTarget;
                    formChanged = true;
                }
            } else if (oldTarget.equalsIgnoreCase(nextDsId)) {
                nextDsId = newTarget;
                formChanged = true;
            }

            List<FormCell> nextCells = new ArrayList<>(form.cells().size());
            for (FormCell cell : form.cells()) {
                if (cell.contentKind() == FormCellContentKind.SUBFORM && cell.subform() != null) {
                    SubformRef sf = cell.subform();
                    String sfDs = sf.datasourceId();
                    String sfTbl = sf.tableName();
                    boolean sfChanged = false;
                    if (isView) {
                        if ("views".equalsIgnoreCase(sfDs) && oldTarget.equalsIgnoreCase(sfTbl)) {
                            sfTbl = newTarget;
                            sfChanged = true;
                        }
                    } else if (oldTarget.equalsIgnoreCase(sfDs)) {
                        sfDs = newTarget;
                        sfChanged = true;
                    }
                    if (sfChanged) {
                        formChanged = true;
                        SubformRef updatedSf = sf.withTarget(sfDs, sfTbl);
                        nextCells.add(FormCell.subform(
                                cell.row(), cell.column(), cell.effectiveRowSpan(), cell.effectiveColSpan(), updatedSf));
                        continue;
                    }
                } else if (cell.contentKind() == FormCellContentKind.WIDGET && cell.widget() != null) {
                    FormWidget w = cell.widget();
                    Map<String, Object> props = w.properties();
                    boolean wChanged = false;
                    Map<String, Object> nextProps = props;
                    if (!props.isEmpty() && props.containsKey("lookupDatasourceId")) {
                        Object rawLkpDs = props.get("lookupDatasourceId");
                        String lkpDs = rawLkpDs == null ? null : String.valueOf(rawLkpDs);
                        Object rawLkpTbl = props.get("lookupTableName");
                        String lkpTbl = rawLkpTbl == null ? null : String.valueOf(rawLkpTbl);
                        nextProps = new LinkedHashMap<>(props);
                        if (isView) {
                            if ("views".equalsIgnoreCase(lkpDs) && oldTarget.equalsIgnoreCase(lkpTbl)) {
                                nextProps.put("lookupTableName", newTarget);
                                wChanged = true;
                            }
                        } else if (oldTarget.equalsIgnoreCase(lkpDs)) {
                            nextProps.put("lookupDatasourceId", newTarget);
                            wChanged = true;
                        }
                    }
                    FormFieldLookup lkp = w.lookup();
                    FormFieldLookup nextLkp = lkp;
                    if (lkp != null && lkp.targetDatasourceId() != null) {
                        if (isView) {
                            if ("views".equalsIgnoreCase(lkp.targetDatasourceId())
                                    && oldTarget.equalsIgnoreCase(lkp.targetTable())) {
                                nextLkp = lkp.withTarget(lkp.targetDatasourceId(), newTarget);
                                wChanged = true;
                            }
                        } else if (oldTarget.equalsIgnoreCase(lkp.targetDatasourceId())) {
                            nextLkp = lkp.withTarget(newTarget, lkp.targetTable());
                            wChanged = true;
                        }
                    }
                    if (wChanged) {
                        formChanged = true;
                        FormWidget updatedW = w.withPropertiesAndLookup(nextProps, nextLkp);
                        nextCells.add(FormCell.widget(
                                cell.row(), cell.column(), cell.effectiveRowSpan(), cell.effectiveColSpan(), updatedW));
                        continue;
                    }
                }
                nextCells.add(cell);
            }

            List<FormWriteTarget> nextTargets = new ArrayList<>(form.writeTargets().size());
            for (FormWriteTarget wt : form.writeTargets()) {
                if (isView) {
                    if ("views".equalsIgnoreCase(wt.datasourceId()) && oldTarget.equalsIgnoreCase(wt.tableName())) {
                        nextTargets.add(wt.withTarget(wt.datasourceId(), newTarget));
                        formChanged = true;
                        continue;
                    }
                } else if (oldTarget.equalsIgnoreCase(wt.datasourceId())) {
                    nextTargets.add(wt.withTarget(newTarget, wt.tableName()));
                    formChanged = true;
                    continue;
                }
                nextTargets.add(wt);
            }

            Map<String, Object> nextFormProps = form.properties();
            if (!isView && oldTarget.toLowerCase(Locale.ROOT).startsWith("rest:")) {
                String oldRestBare = oldTarget.substring("rest:".length()).trim();
                String newRestBare = newTarget.toLowerCase(Locale.ROOT).startsWith("rest:")
                        ? newTarget.substring("rest:".length()).trim()
                        : newTarget.trim();
                if (nextFormProps.get("endpointBinding") instanceof Map<?, ?> bindingMap) {
                    Object rawRestId = bindingMap.get("restId");
                    if (rawRestId instanceof String s && s.trim().equalsIgnoreCase(oldRestBare)) {
                        Map<String, Object> updatedFormProps = new LinkedHashMap<>(nextFormProps);
                        Map<String, Object> updatedBinding = new LinkedHashMap<>();
                        bindingMap.forEach((k, v) -> updatedBinding.put(String.valueOf(k), v));
                        updatedBinding.put("restId", newRestBare);
                        updatedFormProps.put("endpointBinding", updatedBinding);
                        nextFormProps = updatedFormProps;
                        formChanged = true;
                    }
                }
                for (int i = 0; i < nextCells.size(); i++) {
                    FormCell cell = nextCells.get(i);
                    if (cell.contentKind() == FormCellContentKind.WIDGET && cell.widget() != null
                            && cell.widget().properties().get("endpointCall") instanceof Map<?, ?> callMap) {
                        Object rawRestId = callMap.get("restId");
                        if (rawRestId instanceof String s && s.trim().equalsIgnoreCase(oldRestBare)) {
                            Map<String, Object> updatedWidgetProps = new LinkedHashMap<>(cell.widget().properties());
                            Map<String, Object> updatedCall = new LinkedHashMap<>();
                            callMap.forEach((k, v) -> updatedCall.put(String.valueOf(k), v));
                            updatedCall.put("restId", newRestBare);
                            updatedWidgetProps.put("endpointCall", updatedCall);
                            nextCells.set(i, FormCell.widget(
                                    cell.row(), cell.column(), cell.effectiveRowSpan(), cell.effectiveColSpan(),
                                    cell.widget().withPropertiesAndLookup(updatedWidgetProps, cell.widget().lookup())));
                            formChanged = true;
                        }
                    }
                }
            }

            if (formChanged) {
                FormDefinition updated = new FormDefinition(
                        form.id(), form.title(), form.description(), nextDsId, nextTable,
                        form.readOnly(), form.allowFilter(), form.allowSort(),
                        form.columns(), form.rows(), nextCells, nextFormProps,
                        form.viewParameters(), nextTargets, form.codeBehind(), form.group());
                catalog.register(updated);
                updatedCount++;
            }
        }
        return updatedCount;
    }

    public synchronized int migrateTableReferences(
            String sourceDs,
            String targetDs,
            Map<String, String> migratedTableMapLower,
            boolean wholeDatabase) {
        if (sourceDs == null || sourceDs.isBlank() || targetDs == null || targetDs.isBlank()) {
            return 0;
        }
        String src = sourceDs.trim();
        String tgt = targetDs.trim();
        int updatedCount = 0;

        for (FormDefinition form : catalog.listForms()) {
            boolean formChanged = false;
            String nextDsId = form.datasourceId();
            String nextTable = form.tableName();

            if (nextDsId != null && nextDsId.equalsIgnoreCase(src)) {
                String mapped = nextTable == null ? null : migratedTableMapLower.get(nextTable.trim().toLowerCase(Locale.ROOT));
                if (wholeDatabase || mapped != null) {
                    nextDsId = tgt;
                    if (mapped != null) {
                        nextTable = mapped;
                    }
                    formChanged = true;
                }
            }

            List<FormCell> nextCells = new ArrayList<>(form.cells().size());
            for (FormCell cell : form.cells()) {
                if (cell.contentKind() == FormCellContentKind.SUBFORM && cell.subform() != null) {
                    SubformRef sf = cell.subform();
                    if (sf.datasourceId() != null && sf.datasourceId().equalsIgnoreCase(src)) {
                        String mapped = sf.tableName() == null ? null
                                : migratedTableMapLower.get(sf.tableName().trim().toLowerCase(Locale.ROOT));
                        if (wholeDatabase || mapped != null) {
                            formChanged = true;
                            SubformRef updatedSf = sf.withTarget(tgt, mapped != null ? mapped : sf.tableName());
                            nextCells.add(FormCell.subform(
                                    cell.row(), cell.column(), cell.effectiveRowSpan(), cell.effectiveColSpan(), updatedSf));
                            continue;
                        }
                    }
                } else if (cell.contentKind() == FormCellContentKind.WIDGET && cell.widget() != null) {
                    FormWidget w = cell.widget();
                    Map<String, Object> props = w.properties();
                    boolean wChanged = false;
                    Map<String, Object> nextProps = props;
                    if (!props.isEmpty() && props.containsKey("lookupDatasourceId")) {
                        Object rawLkpDs = props.get("lookupDatasourceId");
                        String lkpDs = rawLkpDs == null ? null : String.valueOf(rawLkpDs);
                        Object rawLkpTbl = props.get("lookupTableName");
                        String lkpTbl = rawLkpTbl == null ? null : String.valueOf(rawLkpTbl);
                        if (lkpDs != null && lkpDs.equalsIgnoreCase(src)) {
                            String mapped = lkpTbl == null ? null
                                    : migratedTableMapLower.get(lkpTbl.trim().toLowerCase(Locale.ROOT));
                            if (wholeDatabase || mapped != null) {
                                nextProps = new LinkedHashMap<>(props);
                                nextProps.put("lookupDatasourceId", tgt);
                                if (mapped != null) {
                                    nextProps.put("lookupTableName", mapped);
                                }
                                wChanged = true;
                            }
                        }
                    }
                    FormFieldLookup lkp = w.lookup();
                    FormFieldLookup nextLkp = lkp;
                    if (lkp != null && lkp.targetDatasourceId() != null && lkp.targetDatasourceId().equalsIgnoreCase(src)) {
                        String mapped = lkp.targetTable() == null ? null
                                : migratedTableMapLower.get(lkp.targetTable().trim().toLowerCase(Locale.ROOT));
                        if (wholeDatabase || mapped != null) {
                            nextLkp = lkp.withTarget(tgt, mapped != null ? mapped : lkp.targetTable());
                            wChanged = true;
                        }
                    }
                    if (wChanged) {
                        formChanged = true;
                        FormWidget updatedW = w.withPropertiesAndLookup(nextProps, nextLkp);
                        nextCells.add(FormCell.widget(
                                cell.row(), cell.column(), cell.effectiveRowSpan(), cell.effectiveColSpan(), updatedW));
                        continue;
                    }
                }
                nextCells.add(cell);
            }

            List<FormWriteTarget> nextTargets = new ArrayList<>(form.writeTargets().size());
            for (FormWriteTarget wt : form.writeTargets()) {
                if (wt.datasourceId() != null && wt.datasourceId().equalsIgnoreCase(src)) {
                    String mapped = wt.tableName() == null ? null
                            : migratedTableMapLower.get(wt.tableName().trim().toLowerCase(Locale.ROOT));
                    if (wholeDatabase || mapped != null) {
                        nextTargets.add(wt.withTarget(tgt, mapped != null ? mapped : wt.tableName()));
                        formChanged = true;
                        continue;
                    }
                }
                nextTargets.add(wt);
            }

            if (formChanged) {
                FormDefinition updated = new FormDefinition(
                        form.id(), form.title(), form.description(), nextDsId, nextTable,
                        form.readOnly(), form.allowFilter(), form.allowSort(),
                        form.columns(), form.rows(), nextCells, form.properties(),
                        form.viewParameters(), nextTargets, form.codeBehind(), form.group());
                catalog.register(updated);
                updatedCount++;
            }
        }
        return updatedCount;
    }

    public FormDefinition generateFromEndpoint(
            EndpointFormGenerator.EndpointFormDescriptor descriptor,
            String formId,
            String title,
            String layout,
            Map<String, Object> initialValues) {
        return EndpointFormGenerator.generateForm(descriptor, formId, title, layout, initialValues);
    }

    public FormDefinition generateFromTable(
            String formId,
            String title,
            String datasourceId,
            String tableName,
            TableMetadata schema,
            String layout) {
        return generateFromTable(formId, title, datasourceId, tableName, schema, layout, List.of());
    }

    public FormDefinition generateFromTable(
            String formId,
            String title,
            String datasourceId,
            String tableName,
            TableMetadata schema,
            String layout,
            List<FormWriteTarget> writeTargets) {
        if (schema == null) {
            throw new IllegalArgumentException("Table metadata must not be null");
        }
        String effectiveDs = (datasourceId == null || datasourceId.isBlank()) ? schema.datasourceId() : datasourceId.trim();
        String effectiveTable = (tableName == null || tableName.isBlank()) ? schema.tableName() : tableName.trim();
        if (effectiveTable == null || effectiveTable.isBlank()) {
            throw new IllegalArgumentException("Table name must not be blank");
        }
        String effectiveId = (formId == null || formId.isBlank())
                ? sanitizeFormId(effectiveTable) + "-form"
                : FormDefinition.normalizeId(formId);
        String effectiveTitle = (title == null || title.isBlank())
                ? humanizeName(effectiveTable) + " Form"
                : title.trim();
        String layoutMode = (layout == null || layout.isBlank()) ? "TABLE_2COL" : layout.trim().toUpperCase(Locale.ROOT);
        if (!"TABLE_2COL".equals(layoutMode) && !"COMPACT_2COL".equals(layoutMode) && !"STACKED_1COL".equals(layoutMode)) {
            throw new IllegalArgumentException(
                    "Invalid form generation layout '" + layout + "' (expected TABLE_2COL, COMPACT_2COL, or STACKED_1COL)");
        }

        Set<String> lookupColumns = new HashSet<>();
        for (ColumnLookupMetadata lkp : schema.lookups()) {
            if (lkp.columnName() != null && !lkp.columnName().isBlank()) {
                lookupColumns.add(lkp.columnName().toLowerCase());
            }
        }
        for (ForeignKeyMetadata fk : schema.foreignKeys()) {
            if (fk.columns().size() == 1) {
                lookupColumns.add(fk.columns().getFirst().toLowerCase());
            }
        }

        Set<String> writable = new HashSet<>();
        for (FormWriteTarget wt : writeTargets == null ? List.<FormWriteTarget>of() : writeTargets) {
            if (wt.isEnabled()) {
                wt.fieldMappings().keySet().forEach(k -> writable.add(k.toLowerCase()));
                if (wt.primaryKeyField() != null) {
                    writable.add(wt.primaryKeyField().toLowerCase());
                }
            }
        }

        List<ColumnMetadata> cols = schema.columns();
        List<FormColumn> gridCols;
        List<FormRow> gridRows = new ArrayList<>();
        List<FormCell> gridCells = new ArrayList<>();

        if ("TABLE_2COL".equals(layoutMode)) {
            gridCols = List.of(
                    new FormColumn("Field", 160.0, FormSizeUnit.PX, 100.0, 320.0, Boolean.TRUE),
                    new FormColumn("Value", 1.0, FormSizeUnit.FR, 160.0, null, Boolean.TRUE));
            for (int i = 0; i < cols.size(); i++) {
                ColumnMetadata col = cols.get(i);
                gridRows.add(FormRow.defaultRow());
                gridCells.add(FormCell.widget(i, 0, FormWidget.label(col.name())));
                gridCells.add(FormCell.widget(i, 1, buildGeneratedWidget(col, lookupColumns, true, false, writable)));
            }
            gridRows.add(FormRow.defaultRow());
            gridCells.add(FormCell.widget(cols.size(), 1, FormWidget.button("Save", "SUBMIT")));
        } else if ("COMPACT_2COL".equals(layoutMode)) {
            gridCols = List.of(FormColumn.fr(1), FormColumn.fr(1));
            gridRows.add(FormRow.defaultRow());
            gridCells.add(FormCell.widget(0, 0, 1, 2, new FormWidget(
                    FormWidgetType.LABEL, null, effectiveTitle, null, null, null,
                    false, false, false, true, null, List.of(), null, null,
                    Map.of("text", effectiveTitle, "style", "h2"))));
            int r = 1;
            int c = 0;
            for (ColumnMetadata col : cols) {
                FormWidget widget = buildGeneratedWidget(col, lookupColumns, false, true, writable);
                boolean wide = widget.type() == FormWidgetType.TEXT_AREA || widget.type() == FormWidgetType.JSON_EDITOR;
                if (wide) {
                    if (c != 0) {
                        r++;
                        c = 0;
                    }
                    gridRows.add(FormRow.defaultRow());
                    gridCells.add(FormCell.widget(r, 0, 1, 2, widget));
                    r++;
                } else {
                    if (c == 0) {
                        gridRows.add(FormRow.defaultRow());
                    }
                    gridCells.add(FormCell.widget(r, c, widget));
                    if (c == 0) {
                        c = 1;
                    } else {
                        c = 0;
                        r++;
                    }
                }
            }
            if (c != 0) {
                r++;
            }
            gridRows.add(FormRow.defaultRow());
            FormWidget saveBtn = new FormWidget(
                    FormWidgetType.BUTTON, null, "Save", null, null, null,
                    false, false, false, true, null, List.of(), null,
                    FormAlignment.of(FormAlignment.Horizontal.RIGHT, FormAlignment.Vertical.MIDDLE),
                    Map.of("action", "SUBMIT"));
            gridCells.add(FormCell.widget(r, 1, saveBtn));
        } else {
            gridCols = List.of(FormColumn.fr(1));
            gridRows.add(FormRow.defaultRow());
            gridCells.add(FormCell.widget(0, 0, new FormWidget(
                    FormWidgetType.LABEL, null, effectiveTitle, null, null, null,
                    false, false, false, true, null, List.of(), null, null,
                    Map.of("text", effectiveTitle, "style", "h2"))));
            for (int i = 0; i < cols.size(); i++) {
                gridRows.add(FormRow.defaultRow());
                gridCells.add(FormCell.widget(i + 1, 0, buildGeneratedWidget(cols.get(i), lookupColumns, false, true, writable)));
            }
            gridRows.add(FormRow.defaultRow());
            gridCells.add(FormCell.widget(cols.size() + 1, 0, FormWidget.button("Save", "SUBMIT")));
        }

        return new FormDefinition(
                effectiveId,
                effectiveTitle,
                "Generated from " + (effectiveDs == null ? effectiveTable : effectiveDs + " / " + effectiveTable),
                effectiveDs,
                effectiveTable,
                Boolean.FALSE,
                Boolean.TRUE,
                Boolean.TRUE,
                gridCols,
                gridRows,
                gridCells,
                Map.of("gapPx", 10),
                null,
                writeTargets,
                null,
                null);
    }

    private static FormWidget buildGeneratedWidget(
            ColumnMetadata col,
            Set<String> lookupColumns,
            boolean hideLabel,
            boolean humanizeLabel,
            Set<String> writableFields) {
        boolean isLookup = col.name() != null && lookupColumns.contains(col.name().toLowerCase());
        DatasheetType dt = col.datasheetType() == null ? DatasheetType.STRING : col.datasheetType();
        FormWidgetType widgetType = isLookup ? FormWidgetType.LOOKUP : switch (dt) {
            case TEXT -> FormWidgetType.TEXT_AREA;
            case INTEGER, DECIMAL -> FormWidgetType.NUMBER_INPUT;
            case BOOLEAN -> FormWidgetType.CHECKBOX;
            case DATE -> FormWidgetType.DATE_PICKER;
            case TIMESTAMP -> FormWidgetType.DATETIME_PICKER;
            case UUID -> FormWidgetType.UUID_INPUT;
            case JSON -> FormWidgetType.JSON_EDITOR;
            case BINARY -> FormWidgetType.FILE_INPUT;
            default -> FormWidgetType.TEXT_INPUT;
        };

        Map<String, Object> props = new LinkedHashMap<>();
        if (hideLabel) {
            props.put("hideLabel", true);
        }
        if (widgetType == FormWidgetType.LOOKUP) {
            props.put("autoLookup", true);
        }
        if (widgetType == FormWidgetType.UUID_INPUT && col.autoGenerated()) {
            props.put("autoGenerate", true);
        }

        Integer maxLen = (col.maxLength() != null && col.maxLength() > 0) ? col.maxLength() : null;
        String customType = (col.customType() != null && !col.customType().isBlank()) ? col.customType() : null;
        FormWidgetValidation validation = (maxLen != null || customType != null)
                ? new FormWidgetValidation(null, maxLen, null, null, null, null, customType, null)
                : null;

        String label = humanizeLabel ? humanizeName(col.name()) : col.name();
        boolean required = !col.nullable() && !col.primaryKey();
        boolean readOnly = !col.editable()
                && !(col.name() != null && writableFields.contains(col.name().toLowerCase()));
        return new FormWidget(
                widgetType,
                null,
                label,
                col.name(),
                null,
                col.defaultValue(),
                required,
                readOnly,
                false,
                true,
                null,
                List.of(),
                validation,
                null,
                props);
    }

    private static String sanitizeFormId(String raw) {
        String cleaned = raw == null ? "" : raw.trim().toLowerCase()
                .replaceAll("[^a-z0-9._-]+", "-")
                .replaceAll("^-+|-+$", "");
        if (cleaned.isEmpty() || !Character.isLetterOrDigit(cleaned.charAt(0))) {
            return "generated";
        }
        return cleaned;
    }

    private static String humanizeName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String spaced = raw.trim()
                .replaceAll("([a-z0-9])([A-Z])", "$1 $2")
                .replace('_', ' ')
                .replace('-', ' ')
                .replaceAll("\\s+", " ");
        String[] parts = spaced.split(" ");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            String lower = part.toLowerCase();
            if ("id".equals(lower) || "sku".equals(lower) || "uuid".equals(lower) || "url".equals(lower) || "api".equals(lower)) {
                sb.append(lower.toUpperCase());
            } else {
                sb.append(Character.toUpperCase(lower.charAt(0))).append(lower.substring(1));
            }
        }
        return sb.toString();
    }

    // ==================== Programmatic Grid Operations ====================

    /**
     * Resizes a column track at runtime, enforcing its {@code resizable} flag and {@code minWidth}/{@code maxWidth} bounds.
     */
    public synchronized FormDefinition resizeColumn(String formId, int columnIndex, Double width, FormSizeUnit unit) {
        FormDefinition form = catalog.get(formId);
        validateIndex("Column", columnIndex, form.columnCount());
        FormColumn current = form.columns().get(columnIndex);
        if (!current.isResizable()) {
            throw new IllegalStateException(
                    "Column " + columnIndex + " in form '" + form.id() + "' is not resizable");
        }
        FormColumn updated = current.withSize(width, unit);
        validateTrackBounds("Column " + columnIndex, updated.width(), updated.unit(), updated.minWidth(), updated.maxWidth());
        return replaceColumn(form, columnIndex, updated);
    }

    /**
     * Updates a column track definition (label, size, bounds, resizable flag).
     */
    public synchronized FormDefinition updateColumn(String formId, int columnIndex, FormColumn updatedColumn) {
        if (updatedColumn == null) {
            throw new IllegalArgumentException("Updated column must not be null");
        }
        FormDefinition form = catalog.get(formId);
        validateIndex("Column", columnIndex, form.columnCount());
        validateTrackBounds("Column " + columnIndex,
                updatedColumn.width(), updatedColumn.unit(), updatedColumn.minWidth(), updatedColumn.maxWidth());
        return replaceColumn(form, columnIndex, updatedColumn);
    }

    public synchronized FormDefinition appendColumn(String formId, FormColumn column) {
        FormDefinition form = catalog.get(formId);
        return insertColumn(formId, form.columnCount(), column);
    }

    public synchronized FormDefinition insertColumn(String formId, int columnIndex, FormColumn column) {
        FormDefinition form = catalog.get(formId);
        if (columnIndex < 0 || columnIndex > form.columnCount()) {
            throw new IllegalArgumentException(
                    "Column insert index " + columnIndex + " out of bounds [0, " + form.columnCount() + "]");
        }
        List<FormColumn> cols = new ArrayList<>(form.columns());
        cols.add(columnIndex, column == null ? FormColumn.defaultColumn() : column);

        List<FormCell> shifted = new ArrayList<>(form.cells().size());
        for (FormCell cell : form.cells()) {
            if (cell.column() >= columnIndex) {
                shifted.add(withPositionAndSpan(cell, cell.row(), cell.column() + 1,
                        cell.effectiveRowSpan(), cell.effectiveColSpan()));
            } else if (cell.column() + cell.effectiveColSpan() > columnIndex) {
                shifted.add(withPositionAndSpan(cell, cell.row(), cell.column(),
                        cell.effectiveRowSpan(), cell.effectiveColSpan() + 1));
            } else {
                shifted.add(cell);
            }
        }
        return catalog.register(form.withColumnsAndCells(cols, shifted));
    }

    public synchronized FormDefinition removeColumn(String formId, int columnIndex) {
        FormDefinition form = catalog.get(formId);
        validateIndex("Column", columnIndex, form.columnCount());

        for (FormCell cell : form.cells()) {
            if (!cell.isEmpty() && cell.column() == columnIndex) {
                throw new IllegalStateException(
                        "Cannot remove column " + columnIndex + " in form '" + form.id()
                                + "' because cell (" + cell.row() + "," + cell.column() + ") is not empty");
            }
        }

        List<FormColumn> cols = new ArrayList<>(form.columns());
        cols.remove(columnIndex);

        List<FormCell> shifted = new ArrayList<>(form.cells().size());
        for (FormCell cell : form.cells()) {
            if (cell.column() > columnIndex) {
                shifted.add(withPositionAndSpan(cell, cell.row(), cell.column() - 1,
                        cell.effectiveRowSpan(), cell.effectiveColSpan()));
            } else if (cell.column() < columnIndex && cell.column() + cell.effectiveColSpan() > columnIndex) {
                shifted.add(withPositionAndSpan(cell, cell.row(), cell.column(),
                        cell.effectiveRowSpan(), cell.effectiveColSpan() - 1));
            } else if (cell.column() != columnIndex) {
                shifted.add(cell);
            }
        }
        return catalog.register(form.withColumnsAndCells(cols, shifted));
    }

    /**
     * Resizes a row track at runtime, enforcing its {@code resizable} flag and {@code minHeight}/{@code maxHeight} bounds.
     */
    public synchronized FormDefinition resizeRow(String formId, int rowIndex, Double height, FormSizeUnit unit) {
        FormDefinition form = catalog.get(formId);
        validateIndex("Row", rowIndex, form.rowCount());
        FormRow current = form.rows().get(rowIndex);
        if (!current.isResizable()) {
            throw new IllegalStateException(
                    "Row " + rowIndex + " in form '" + form.id() + "' is not resizable");
        }
        FormRow updated = current.withSize(height, unit);
        validateTrackBounds("Row " + rowIndex, updated.height(), updated.unit(), updated.minHeight(), updated.maxHeight());
        return replaceRow(form, rowIndex, updated);
    }

    /**
     * Updates a row track definition (label, size, bounds, resizable flag).
     */
    public synchronized FormDefinition updateRow(String formId, int rowIndex, FormRow updatedRow) {
        if (updatedRow == null) {
            throw new IllegalArgumentException("Updated row must not be null");
        }
        FormDefinition form = catalog.get(formId);
        validateIndex("Row", rowIndex, form.rowCount());
        validateTrackBounds("Row " + rowIndex,
                updatedRow.height(), updatedRow.unit(), updatedRow.minHeight(), updatedRow.maxHeight());
        return replaceRow(form, rowIndex, updatedRow);
    }

    public synchronized FormDefinition appendRow(String formId, FormRow row) {
        FormDefinition form = catalog.get(formId);
        return insertRow(formId, form.rowCount(), row);
    }

    public synchronized FormDefinition insertRow(String formId, int rowIndex, FormRow row) {
        FormDefinition form = catalog.get(formId);
        if (rowIndex < 0 || rowIndex > form.rowCount()) {
            throw new IllegalArgumentException(
                    "Row insert index " + rowIndex + " out of bounds [0, " + form.rowCount() + "]");
        }
        List<FormRow> rows = new ArrayList<>(form.rows());
        rows.add(rowIndex, row == null ? FormRow.defaultRow() : row);

        List<FormCell> shifted = new ArrayList<>(form.cells().size());
        for (FormCell cell : form.cells()) {
            if (cell.row() >= rowIndex) {
                shifted.add(withPositionAndSpan(cell, cell.row() + 1, cell.column(),
                        cell.effectiveRowSpan(), cell.effectiveColSpan()));
            } else if (cell.row() + cell.effectiveRowSpan() > rowIndex) {
                shifted.add(withPositionAndSpan(cell, cell.row(), cell.column(),
                        cell.effectiveRowSpan() + 1, cell.effectiveColSpan()));
            } else {
                shifted.add(cell);
            }
        }
        return catalog.register(form.withRowsAndCells(rows, shifted));
    }

    public synchronized FormDefinition removeRow(String formId, int rowIndex) {
        FormDefinition form = catalog.get(formId);
        validateIndex("Row", rowIndex, form.rowCount());

        for (FormCell cell : form.cells()) {
            if (!cell.isEmpty() && cell.row() == rowIndex) {
                throw new IllegalStateException(
                        "Cannot remove row " + rowIndex + " in form '" + form.id()
                                + "' because cell (" + cell.row() + "," + cell.column() + ") is not empty");
            }
        }

        List<FormRow> rows = new ArrayList<>(form.rows());
        rows.remove(rowIndex);

        List<FormCell> shifted = new ArrayList<>(form.cells().size());
        for (FormCell cell : form.cells()) {
            if (cell.row() > rowIndex) {
                shifted.add(withPositionAndSpan(cell, cell.row() - 1, cell.column(),
                        cell.effectiveRowSpan(), cell.effectiveColSpan()));
            } else if (cell.row() < rowIndex && cell.row() + cell.effectiveRowSpan() > rowIndex) {
                shifted.add(withPositionAndSpan(cell, cell.row(), cell.column(),
                        cell.effectiveRowSpan() - 1, cell.effectiveColSpan()));
            } else if (cell.row() != rowIndex) {
                shifted.add(cell);
            }
        }
        return catalog.register(form.withRowsAndCells(rows, shifted));
    }

    private static FormDefinition buildResizedForm(FormDefinition form, int newRowCount, int newColumnCount) {
        for (FormCell cell : form.populatedCells()) {
            if (cell.row() + cell.effectiveRowSpan() > newRowCount
                    || cell.column() + cell.effectiveColSpan() > newColumnCount) {
                throw new IllegalStateException(
                        "Cannot shrink grid of form '" + form.id() + "' to " + newRowCount + "x" + newColumnCount
                                + " because cell (" + cell.row() + "," + cell.column() + ") spans outside");
            }
        }
        List<FormRow> updatedRows = new ArrayList<>(newRowCount);
        for (int r = 0; r < newRowCount; r++) {
            updatedRows.add(r < form.rowCount() ? form.rows().get(r) : FormRow.defaultRow());
        }
        List<FormColumn> updatedCols = new ArrayList<>(newColumnCount);
        for (int c = 0; c < newColumnCount; c++) {
            updatedCols.add(c < form.columnCount() ? form.columns().get(c) : FormColumn.defaultColumn());
        }
        List<FormCell> keptCells = form.populatedCells();
        return new FormDefinition(
                form.id(), form.title(), form.description(), form.datasourceId(), form.tableName(),
                form.readOnly(), form.allowFilter(), form.allowSort(), updatedCols, updatedRows, keptCells, form.properties(),
                form.viewParameters(), form.writeTargets(), form.codeBehind(), form.group());
    }

    public synchronized FormDefinition setCell(String formId, FormCell cell) {
        if (cell == null) {
            throw new IllegalArgumentException("Cell must not be null");
        }
        FormDefinition form = catalog.get(formId);
        List<FormCell> updatedCells = new ArrayList<>();
        for (FormCell existing : form.cells()) {
            if (existing.row() == cell.row() && existing.column() == cell.column()) {
                continue;
            }
            updatedCells.add(existing);
        }
        if (!cell.isEmpty()) {
            updatedCells.add(cell);
        }
        FormDefinition candidate = form.withCells(updatedCells);
        FormDefinition validated = resolveAndValidateSubforms(candidate, Map.of());
        checkForCycles(validated, Map.of());
        return catalog.register(validated);
    }

    public synchronized boolean clearCell(String formId, int rowIndex, int columnIndex) {
        FormDefinition form = catalog.get(formId);
        if (rowIndex < 0 || rowIndex >= form.rowCount() || columnIndex < 0 || columnIndex >= form.columnCount()) {
            throw new IllegalArgumentException(
                    "Cell coordinate (" + rowIndex + "," + columnIndex + ") out of bounds for form '" + form.id() + "'");
        }
        List<FormCell> remaining = new ArrayList<>(form.cells().size());
        boolean removed = false;
        for (FormCell existing : form.cells()) {
            if (existing.row() == rowIndex && existing.column() == columnIndex) {
                removed = true;
            } else {
                remaining.add(existing);
            }
        }
        if (removed) {
            catalog.register(form.withCells(remaining));
        }
        return removed;
    }

    // ==================== Datasource Operations (GridDataProvider backing) ====================

    public boolean supportsDatasource(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            return false;
        }
        String trimmed = datasourceId.trim();
        if (FormSchemas.FORMS_DATASOURCE_ID.equalsIgnoreCase(trimmed)) {
            return true;
        }
        if (trimmed.toLowerCase().startsWith(FormSchemas.FORM_PREFIX)) {
            String bare = FormDefinition.normalizeId(trimmed);
            return catalog.contains(bare);
        }
        return false;
    }

    public String canonicalizeDatasourceId(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            return "";
        }
        String trimmed = datasourceId.trim();
        if (FormSchemas.FORMS_DATASOURCE_ID.equalsIgnoreCase(trimmed)) {
            return FormSchemas.FORMS_DATASOURCE_ID;
        }
        if (trimmed.toLowerCase().startsWith(FormSchemas.FORM_PREFIX)) {
            return catalog.find(trimmed)
                    .map(FormDefinition::fullDatasourceId)
                    .orElse(FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(trimmed));
        }
        return trimmed;
    }

    public List<String> listTables(String datasourceId) {
        if (isCatalogDatasource(datasourceId)) {
            return FormSchemas.catalogTables();
        }
        catalog.get(requireFormIdFromDs(datasourceId));
        return FormSchemas.perFormTables();
    }

    public TableMetadata inspectTable(String datasourceId, String tableName) {
        if (isCatalogDatasource(datasourceId)) {
            return FormSchemas.schemaForCatalog(tableName);
        }
        FormDefinition form = catalog.get(requireFormIdFromDs(datasourceId));
        return FormSchemas.schemaForForm(form.id(), tableName);
    }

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
        TableMetadata schema = inspectTable(datasourceId, tableName);
        List<String> columns = schema.columns().stream().map(ColumnMetadata::name).toList();
        boolean includeEmpty = queryParams != null && Boolean.parseBoolean(queryParams.get("includeEmpty"));

        List<Map<String, Object>> allRows;
        if (isCatalogDatasource(datasourceId)) {
            String canonicalTable = FormSchemas.canonicalizeCatalogTable(tableName);
            allRows = switch (canonicalTable) {
                case FormSchemas.TABLE_FORMS -> catalog.listForms().stream()
                        .map(FormService::toFormHeaderRow)
                        .toList();
                case FormSchemas.TABLE_FORM_COLUMNS -> loadAllColumnRows();
                case FormSchemas.TABLE_FORM_ROWS -> loadAllRowTrackRows();
                case FormSchemas.TABLE_FORM_CELLS -> loadAllCellRows(includeEmpty);
                default -> throw new IllegalArgumentException("Unknown forms datasource table: " + tableName);
            };
        } else {
            FormDefinition form = catalog.get(requireFormIdFromDs(datasourceId));
            String canonicalTable = FormSchemas.canonicalizePerFormTable(tableName);
            allRows = switch (canonicalTable) {
                case FormSchemas.TABLE_FORM -> List.of(toFormHeaderRow(form));
                case FormSchemas.TABLE_COLUMNS -> toColumnRows(form, false);
                case FormSchemas.TABLE_ROWS -> toRowTrackRows(form, false);
                case FormSchemas.TABLE_CELLS -> toCellRows(form, false, includeEmpty);
                default -> throw new IllegalArgumentException("Unknown form datasource table: " + tableName);
            };
        }

        return paginateFilterSort(columns, allRows, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) {
        if (primaryKey == null || primaryKey.isBlank()) {
            return Optional.empty();
        }
        String pk = primaryKey.trim();
        if (isCatalogDatasource(datasourceId)) {
            String canonicalTable = FormSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonicalTable) {
                case FormSchemas.TABLE_FORMS -> catalog.find(pk).map(FormService::toFormHeaderRow);
                case FormSchemas.TABLE_FORM_COLUMNS -> {
                    try {
                        FormIndexKey parsed = parseFormIndexKey(pk, "columnKey");
                        yield catalog.find(parsed.formId())
                                .filter(f -> parsed.index() >= 0 && parsed.index() < f.columnCount())
                                .map(f -> toColumnRow(f.id(), parsed.index(), f.columns().get(parsed.index()), true));
                    } catch (IllegalArgumentException ignored) {
                        yield Optional.empty();
                    }
                }
                case FormSchemas.TABLE_FORM_ROWS -> {
                    try {
                        FormIndexKey parsed = parseFormIndexKey(pk, "rowKey");
                        yield catalog.find(parsed.formId())
                                .filter(f -> parsed.index() >= 0 && parsed.index() < f.rowCount())
                                .map(f -> toRowTrackRow(f.id(), parsed.index(), f.rows().get(parsed.index()), true));
                    } catch (IllegalArgumentException ignored) {
                        yield Optional.empty();
                    }
                }
                case FormSchemas.TABLE_FORM_CELLS -> {
                    try {
                        FormCellKey parsed = parseFormCellKey(pk);
                        yield catalog.find(parsed.formId())
                                .flatMap(f -> f.findExactCell(parsed.rowIndex(), parsed.colIndex())
                                        .map(c -> toCellRow(f.id(), c, true)));
                    } catch (IllegalArgumentException ignored) {
                        yield Optional.empty();
                    }
                }
                default -> Optional.empty();
            };
        }
        FormDefinition form = catalog.get(requireFormIdFromDs(datasourceId));
        String canonicalTable = FormSchemas.canonicalizePerFormTable(tableName);
        return switch (canonicalTable) {
            case FormSchemas.TABLE_FORM -> form.id().equalsIgnoreCase(pk)
                    ? Optional.of(toFormHeaderRow(form))
                    : Optional.empty();
            case FormSchemas.TABLE_COLUMNS -> {
                try {
                    int idx = parseIntKey(pk, "columnIndex");
                    yield (idx >= 0 && idx < form.columnCount())
                            ? Optional.of(toColumnRow(form.id(), idx, form.columns().get(idx), false))
                            : Optional.empty();
                } catch (IllegalArgumentException ignored) {
                    yield Optional.empty();
                }
            }
            case FormSchemas.TABLE_ROWS -> {
                try {
                    int idx = parseIntKey(pk, "rowIndex");
                    yield (idx >= 0 && idx < form.rowCount())
                            ? Optional.of(toRowTrackRow(form.id(), idx, form.rows().get(idx), false))
                            : Optional.empty();
                } catch (IllegalArgumentException ignored) {
                    yield Optional.empty();
                }
            }
            case FormSchemas.TABLE_CELLS -> {
                try {
                    CellCoord coord = parseCellCoord(pk);
                    yield form.findExactCell(coord.rowIndex(), coord.colIndex())
                            .map(c -> toCellRow(form.id(), c, false));
                } catch (IllegalArgumentException ignored) {
                    yield Optional.empty();
                }
            }
            default -> Optional.empty();
        };
    }

    public synchronized Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values) {
        Map<String, Object> safeValues = values == null ? Map.of() : values;
        if (isCatalogDatasource(datasourceId)) {
            String canonicalTable = FormSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonicalTable) {
                case FormSchemas.TABLE_FORMS -> insertFormRow(safeValues);
                case FormSchemas.TABLE_FORM_COLUMNS -> insertColumnRow(requireString(safeValues, "formId"), safeValues, true);
                case FormSchemas.TABLE_FORM_ROWS -> insertRowTrackRow(requireString(safeValues, "formId"), safeValues, true);
                case FormSchemas.TABLE_FORM_CELLS -> insertCellRow(requireString(safeValues, "formId"), safeValues, true);
                default -> throw new IllegalArgumentException("Unknown forms datasource table: " + tableName);
            };
        }
        FormDefinition form = catalog.get(requireFormIdFromDs(datasourceId));
        String canonicalTable = FormSchemas.canonicalizePerFormTable(tableName);
        return switch (canonicalTable) {
            case FormSchemas.TABLE_FORM -> throw new IllegalArgumentException(
                    "Cannot insert into single-form table 'Form' for '" + form.fullDatasourceId()
                            + "'; insert into 'forms / Forms' to create a new form");
            case FormSchemas.TABLE_COLUMNS -> insertColumnRow(form.id(), safeValues, false);
            case FormSchemas.TABLE_ROWS -> insertRowTrackRow(form.id(), safeValues, false);
            case FormSchemas.TABLE_CELLS -> insertCellRow(form.id(), safeValues, false);
            default -> throw new IllegalArgumentException("Unknown form datasource table: " + tableName);
        };
    }

    public synchronized int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates) {
        if (primaryKey == null || primaryKey.isBlank()) {
            throw new IllegalArgumentException("Primary key must not be blank");
        }
        Map<String, Object> safeUpdates = updates == null ? Map.of() : updates;
        if (isCatalogDatasource(datasourceId)) {
            String canonicalTable = FormSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonicalTable) {
                case FormSchemas.TABLE_FORMS -> {
                    updateFormRow(primaryKey.trim(), safeUpdates);
                    yield 1;
                }
                case FormSchemas.TABLE_FORM_COLUMNS -> {
                    FormIndexKey parsed = parseFormIndexKey(primaryKey, "columnKey");
                    yield updateColumnRow(parsed.formId(), parsed.index(), safeUpdates);
                }
                case FormSchemas.TABLE_FORM_ROWS -> {
                    FormIndexKey parsed = parseFormIndexKey(primaryKey, "rowKey");
                    yield updateRowTrackRow(parsed.formId(), parsed.index(), safeUpdates);
                }
                case FormSchemas.TABLE_FORM_CELLS -> {
                    FormCellKey parsed = parseFormCellKey(primaryKey);
                    yield updateCellRow(parsed.formId(), parsed.rowIndex(), parsed.colIndex(), safeUpdates);
                }
                default -> throw new IllegalArgumentException("Unknown forms datasource table: " + tableName);
            };
        }
        FormDefinition form = catalog.get(requireFormIdFromDs(datasourceId));
        String canonicalTable = FormSchemas.canonicalizePerFormTable(tableName);
        return switch (canonicalTable) {
            case FormSchemas.TABLE_FORM -> {
                if (!form.id().equalsIgnoreCase(primaryKey.trim())) {
                    throw new IllegalArgumentException("Unknown form primary key '" + primaryKey + "' for " + form.fullDatasourceId());
                }
                updateFormRow(form.id(), safeUpdates);
                yield 1;
            }
            case FormSchemas.TABLE_COLUMNS -> updateColumnRow(form.id(), parseIntKey(primaryKey, "columnIndex"), safeUpdates);
            case FormSchemas.TABLE_ROWS -> updateRowTrackRow(form.id(), parseIntKey(primaryKey, "rowIndex"), safeUpdates);
            case FormSchemas.TABLE_CELLS -> {
                CellCoord coord = parseCellCoord(primaryKey);
                yield updateCellRow(form.id(), coord.rowIndex(), coord.colIndex(), safeUpdates);
            }
            default -> throw new IllegalArgumentException("Unknown form datasource table: " + tableName);
        };
    }

    public synchronized int deleteRow(String datasourceId, String tableName, String primaryKey) {
        if (primaryKey == null || primaryKey.isBlank()) {
            throw new IllegalArgumentException("Primary key must not be blank");
        }
        if (isCatalogDatasource(datasourceId)) {
            String canonicalTable = FormSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonicalTable) {
                case FormSchemas.TABLE_FORMS -> deleteForm(primaryKey.trim(), false) ? 1 : 0;
                case FormSchemas.TABLE_FORM_COLUMNS -> {
                    FormIndexKey parsed = parseFormIndexKey(primaryKey, "columnKey");
                    removeColumn(parsed.formId(), parsed.index());
                    yield 1;
                }
                case FormSchemas.TABLE_FORM_ROWS -> {
                    FormIndexKey parsed = parseFormIndexKey(primaryKey, "rowKey");
                    removeRow(parsed.formId(), parsed.index());
                    yield 1;
                }
                case FormSchemas.TABLE_FORM_CELLS -> {
                    FormCellKey parsed = parseFormCellKey(primaryKey);
                    yield clearCell(parsed.formId(), parsed.rowIndex(), parsed.colIndex()) ? 1 : 0;
                }
                default -> throw new IllegalArgumentException("Unknown forms datasource table: " + tableName);
            };
        }
        FormDefinition form = catalog.get(requireFormIdFromDs(datasourceId));
        String canonicalTable = FormSchemas.canonicalizePerFormTable(tableName);
        return switch (canonicalTable) {
            case FormSchemas.TABLE_FORM -> {
                if (!form.id().equalsIgnoreCase(primaryKey.trim())) {
                    yield 0;
                }
                yield deleteForm(form.id(), false) ? 1 : 0;
            }
            case FormSchemas.TABLE_COLUMNS -> {
                removeColumn(form.id(), parseIntKey(primaryKey, "columnIndex"));
                yield 1;
            }
            case FormSchemas.TABLE_ROWS -> {
                removeRow(form.id(), parseIntKey(primaryKey, "rowIndex"));
                yield 1;
            }
            case FormSchemas.TABLE_CELLS -> {
                CellCoord coord = parseCellCoord(primaryKey);
                yield clearCell(form.id(), coord.rowIndex(), coord.colIndex()) ? 1 : 0;
            }
            default -> throw new IllegalArgumentException("Unknown form datasource table: " + tableName);
        };
    }

    // ==================== Datasource Mutation Helpers ====================

    private Map<String, Object> insertFormRow(Map<String, Object> values) {
        String id = requireString(values, "id");
        if (catalog.contains(id)) {
            throw new IllegalArgumentException("Form already exists: " + id);
        }
        FormDefinition created = buildFormFromValues(id, values);
        FormDefinition saved = saveForm(created);
        return toFormHeaderRow(saved);
    }

    private void updateFormRow(String formId, Map<String, Object> updates) {
        FormDefinition existing = catalog.get(formId);
        if (updates.containsKey("definition") && updates.get("definition") != null) {
            FormDefinition parsed = parseFormDefinition(updates.get("definition"), existing.id());
            if (!existing.id().equalsIgnoreCase(parsed.id())) {
                throw new IllegalArgumentException(
                        "Cannot change form id via updateRow ('" + existing.id() + "' -> '" + parsed.id() + "')");
            }
            saveForm(parsed.withId(existing.id()));
            return;
        }
        String title = updates.containsKey("title") ? optString(updates, "title") : existing.title();
        String description = updates.containsKey("description") ? optString(updates, "description") : existing.description();
        String datasourceId = updates.containsKey("datasourceId") ? optString(updates, "datasourceId") : existing.datasourceId();
        String tableName = updates.containsKey("tableName") ? optString(updates, "tableName") : existing.tableName();
        Boolean readOnly = updates.containsKey("readOnly") ? optBoolean(updates, "readOnly") : existing.readOnly();
        Boolean allowFilter = updates.containsKey("allowFilter") ? optBoolean(updates, "allowFilter") : existing.allowFilter();
        Boolean allowSort = updates.containsKey("allowSort") ? optBoolean(updates, "allowSort") : existing.allowSort();
        Map<String, Object> properties = updates.containsKey("properties")
                ? parseJsonMap(updates.get("properties"))
                : existing.properties();

        int targetRows = updates.containsKey("rowCount")
                ? requireInt(updates, "rowCount")
                : existing.rowCount();
        int targetCols = updates.containsKey("columnCount")
                ? requireInt(updates, "columnCount")
                : existing.columnCount();

        if (targetRows != existing.rowCount() || targetCols != existing.columnCount()) {
            existing = buildResizedForm(existing, targetRows, targetCols);
        }

        Map<String, String> viewParameters = updates.containsKey("viewParameters")
                ? parseStringMap(updates.get("viewParameters")) : existing.viewParameters();
        List<FormWriteTarget> writeTargets = updates.containsKey("writeTargets")
                ? parseTypedList(updates.get("writeTargets"), new TypeReference<>() {})
                : existing.writeTargets();
        FormCodeBehindConfig codeBehind = updates.containsKey("codeBehind")
                ? parseTypedObject(parseJsonAny(updates.get("codeBehind")), FormCodeBehindConfig.class)
                : existing.codeBehind();
        String group = updates.containsKey("group") ? optString(updates, "group") : existing.group();
        FormDefinition updated = new FormDefinition(
                existing.id(), title, description, datasourceId, tableName,
                readOnly, allowFilter, allowSort, existing.columns(), existing.rows(), existing.cells(), properties,
                viewParameters, writeTargets, codeBehind, group);
        saveForm(updated);
    }

    private Map<String, Object> insertColumnRow(String formId, Map<String, Object> values, boolean includeFormId) {
        FormDefinition form = catalog.get(formId);
        Integer requestedIndex = optInteger(values, "columnIndex");
        int targetIndex = requestedIndex == null ? form.columnCount() : requestedIndex;
        FormColumn col = buildColumnFromValues(values, null);
        validateTrackBounds("Column " + targetIndex, col.width(), col.unit(), col.minWidth(), col.maxWidth());
        FormDefinition saved = insertColumn(form.id(), targetIndex, col);
        return toColumnRow(saved.id(), targetIndex, saved.columns().get(targetIndex), includeFormId);
    }

    private int updateColumnRow(String formId, int columnIndex, Map<String, Object> updates) {
        FormDefinition form = catalog.get(formId);
        validateIndex("Column", columnIndex, form.columnCount());
        FormColumn existing = form.columns().get(columnIndex);
        FormColumn updated = buildColumnFromValues(updates, existing);
        updateColumn(form.id(), columnIndex, updated);
        return 1;
    }

    private Map<String, Object> insertRowTrackRow(String formId, Map<String, Object> values, boolean includeFormId) {
        FormDefinition form = catalog.get(formId);
        Integer requestedIndex = optInteger(values, "rowIndex");
        int targetIndex = requestedIndex == null ? form.rowCount() : requestedIndex;
        FormRow row = buildRowFromValues(values, null);
        validateTrackBounds("Row " + targetIndex, row.height(), row.unit(), row.minHeight(), row.maxHeight());
        FormDefinition saved = insertRow(form.id(), targetIndex, row);
        return toRowTrackRow(saved.id(), targetIndex, saved.rows().get(targetIndex), includeFormId);
    }

    private int updateRowTrackRow(String formId, int rowIndex, Map<String, Object> updates) {
        FormDefinition form = catalog.get(formId);
        validateIndex("Row", rowIndex, form.rowCount());
        FormRow existing = form.rows().get(rowIndex);
        FormRow updated = buildRowFromValues(updates, existing);
        updateRow(form.id(), rowIndex, updated);
        return 1;
    }

    private Map<String, Object> insertCellRow(String formId, Map<String, Object> values, boolean includeFormId) {
        FormDefinition form = catalog.get(formId);
        int rowIndex = requireInt(values, "rowIndex");
        int colIndex = requireInt(values, "columnIndex");
        if (rowIndex < 0 || rowIndex >= form.rowCount() || colIndex < 0 || colIndex >= form.columnCount()) {
            throw new IllegalArgumentException(
                    "Cell coordinate (" + rowIndex + "," + colIndex + ") out of bounds for form '" + form.id() + "'");
        }
        Optional<FormCell> occupied = form.findOccupyingCell(rowIndex, colIndex);
        if (occupied.isPresent() && !occupied.get().isEmpty()) {
            throw new IllegalArgumentException(
                    "Cell (" + rowIndex + "," + colIndex + ") in form '" + form.id() + "' is already occupied");
        }
        FormCell cell = buildCellFromValues(rowIndex, colIndex, values, null, true);
        FormDefinition saved = setCell(form.id(), cell);
        FormCell stored = saved.getCell(rowIndex, colIndex);
        return toCellRow(saved.id(), stored, includeFormId);
    }

    private int updateCellRow(String formId, int rowIndex, int colIndex, Map<String, Object> updates) {
        FormDefinition form = catalog.get(formId);
        if (rowIndex < 0 || rowIndex >= form.rowCount() || colIndex < 0 || colIndex >= form.columnCount()) {
            throw new IllegalArgumentException(
                    "Cell coordinate (" + rowIndex + "," + colIndex + ") out of bounds for form '" + form.id() + "'");
        }
        FormCell existing = form.findExactCell(rowIndex, colIndex).orElse(FormCell.empty(rowIndex, colIndex));
        int targetRow = updates.containsKey("rowIndex") ? requireInt(updates, "rowIndex") : rowIndex;
        int targetCol = updates.containsKey("columnIndex") ? requireInt(updates, "columnIndex") : colIndex;

        FormCell updated = buildCellFromValues(targetRow, targetCol, updates, existing, false);
        List<FormCell> nextCells = new ArrayList<>(form.cells().size());
        for (FormCell c : form.cells()) {
            if (c.row() == rowIndex && c.column() == colIndex) {
                continue;
            }
            nextCells.add(c);
        }
        if (!updated.isEmpty()) {
            nextCells.add(updated);
        }
        saveForm(form.withCells(nextCells));
        return 1;
    }

    // ==================== Row Mappers & Converters ====================

    private List<Map<String, Object>> loadAllColumnRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (FormDefinition form : catalog.listForms()) {
            rows.addAll(toColumnRows(form, true));
        }
        return rows;
    }

    private List<Map<String, Object>> loadAllRowTrackRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (FormDefinition form : catalog.listForms()) {
            rows.addAll(toRowTrackRows(form, true));
        }
        return rows;
    }

    private List<Map<String, Object>> loadAllCellRows(boolean includeEmpty) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (FormDefinition form : catalog.listForms()) {
            rows.addAll(toCellRows(form, true, includeEmpty));
        }
        return rows;
    }

    private static Map<String, Object> toFormHeaderRow(FormDefinition form) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", form.id());
        row.put("title", form.title());
        row.put("description", form.description());
        row.put("datasourceId", form.datasourceId());
        row.put("tableName", form.tableName());
        row.put("readOnly", form.isReadOnly());
        row.put("allowFilter", form.isFilterAllowed());
        row.put("allowSort", form.isSortAllowed());
        row.put("rowCount", form.rowCount());
        row.put("columnCount", form.columnCount());
        row.put("properties", form.properties().isEmpty() ? null : form.properties());
        row.put("viewParameters", form.viewParameters().isEmpty() ? null : form.viewParameters());
        row.put("writeTargets", form.writeTargets().isEmpty() ? null : form.writeTargets());
        row.put("codeBehind", form.codeBehind());
        row.put("group", form.group());
        Map<String, Object> definitionMap = JsonSupport.MAPPER.convertValue(form, new TypeReference<>() {});
        row.put("definition", definitionMap);
        return row;
    }

    private static List<Map<String, Object>> toColumnRows(FormDefinition form, boolean includeFormId) {
        List<Map<String, Object>> out = new ArrayList<>(form.columnCount());
        for (int i = 0; i < form.columnCount(); i++) {
            out.add(toColumnRow(form.id(), i, form.columns().get(i), includeFormId));
        }
        return out;
    }

    private static Map<String, Object> toColumnRow(String formId, int index, FormColumn col, boolean includeFormId) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (includeFormId) {
            row.put("columnKey", formId + ":" + index);
            row.put("formId", formId);
        }
        row.put("columnIndex", index);
        row.put("label", col.label());
        row.put("width", col.width());
        row.put("unit", col.unit().name());
        row.put("minWidth", col.minWidth());
        row.put("maxWidth", col.maxWidth());
        row.put("resizable", col.isResizable());
        return row;
    }

    private static List<Map<String, Object>> toRowTrackRows(FormDefinition form, boolean includeFormId) {
        List<Map<String, Object>> out = new ArrayList<>(form.rowCount());
        for (int i = 0; i < form.rowCount(); i++) {
            out.add(toRowTrackRow(form.id(), i, form.rows().get(i), includeFormId));
        }
        return out;
    }

    private static Map<String, Object> toRowTrackRow(String formId, int index, FormRow r, boolean includeFormId) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (includeFormId) {
            row.put("rowKey", formId + ":" + index);
            row.put("formId", formId);
        }
        row.put("rowIndex", index);
        row.put("label", r.label());
        row.put("height", r.height());
        row.put("unit", r.unit().name());
        row.put("minHeight", r.minHeight());
        row.put("maxHeight", r.maxHeight());
        row.put("resizable", r.isResizable());
        return row;
    }

    private static List<Map<String, Object>> toCellRows(FormDefinition form, boolean includeFormId, boolean includeEmpty) {
        List<FormCell> source = includeEmpty ? form.allGridCells() : form.populatedCells();
        List<Map<String, Object>> out = new ArrayList<>(source.size());
        for (FormCell cell : source) {
            out.add(toCellRow(form.id(), cell, includeFormId));
        }
        return out;
    }

    private static Map<String, Object> toCellRow(String formId, FormCell cell, boolean includeFormId) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("cellKey", includeFormId ? (formId + ":" + cell.cellKey()) : cell.cellKey());
        if (includeFormId) {
            row.put("formId", formId);
        }
        row.put("rowIndex", cell.row());
        row.put("columnIndex", cell.column());
        row.put("rowSpan", cell.effectiveRowSpan());
        row.put("colSpan", cell.effectiveColSpan());
        row.put("contentKind", cell.contentKind().name());

        FormWidget w = cell.widget();
        row.put("widgetType", w != null ? w.type().name() : null);
        row.put("widgetId", w != null ? w.widgetId() : null);
        row.put("label", w != null ? w.label() : null);
        row.put("fieldName", w != null ? w.fieldName() : null);
        row.put("placeholder", w != null ? w.placeholder() : null);
        row.put("defaultValue", w != null ? w.defaultValue() : null);
        row.put("required", w != null ? w.isRequired() : null);
        row.put("readOnly", w != null ? w.isReadOnly() : null);
        row.put("disabled", w != null ? w.isDisabled() : null);
        row.put("visible", w != null ? w.isVisible() : null);
        row.put("tooltip", w != null ? w.tooltip() : null);
        row.put("options", (w != null && !w.options().isEmpty()) ? w.options() : null);
        row.put("validation", w != null ? w.validation() : null);
        row.put("alignment", w != null ? w.alignment() : null);
        row.put("properties", (w != null && !w.properties().isEmpty()) ? w.properties() : null);
        row.put("lookup", w != null ? w.lookup() : null);

        SubformRef sf = cell.subform();
        row.put("subformId", sf != null ? sf.formId() : null);
        row.put("subformTitle", sf != null ? sf.title() : null);
        row.put("subformDatasourceId", sf != null ? sf.datasourceId() : null);
        row.put("subformTableName", sf != null ? sf.tableName() : null);
        row.put("subformFieldMappings", (sf != null && !sf.fieldMappings().isEmpty()) ? sf.fieldMappings() : null);
        row.put("subformReadOnly", sf != null ? sf.readOnly() : null);
        row.put("subformScrollable", sf != null ? sf.isScrollable() : null);
        row.put("subformDisplayMode", sf != null ? sf.displayMode() : null);
        row.put("subformLinkMode", sf != null ? sf.linkMode() : null);
        row.put("subformForeignKeyName", sf != null ? sf.foreignKeyName() : null);
        row.put("subformPredicate", sf != null ? sf.predicate() : null);
        return row;
    }

    private FormDefinition buildFormFromValues(String id, Map<String, Object> values) {
        if (values.containsKey("definition") && values.get("definition") != null) {
            FormDefinition parsed = parseFormDefinition(values.get("definition"), id);
            return new FormDefinition(
                    id,
                    values.containsKey("title") ? optString(values, "title") : parsed.title(),
                    values.containsKey("description") ? optString(values, "description") : parsed.description(),
                    values.containsKey("datasourceId") ? optString(values, "datasourceId") : parsed.datasourceId(),
                    values.containsKey("tableName") ? optString(values, "tableName") : parsed.tableName(),
                    values.containsKey("readOnly") ? optBoolean(values, "readOnly") : parsed.readOnly(),
                    values.containsKey("allowFilter") ? optBoolean(values, "allowFilter") : parsed.allowFilter(),
                    values.containsKey("allowSort") ? optBoolean(values, "allowSort") : parsed.allowSort(),
                    parsed.columns(),
                    parsed.rows(),
                    parsed.cells(),
                    values.containsKey("properties") ? parseJsonMap(values.get("properties")) : parsed.properties(),
                    values.containsKey("viewParameters") ? parseStringMap(values.get("viewParameters")) : parsed.viewParameters(),
                    values.containsKey("writeTargets")
                            ? parseTypedList(values.get("writeTargets"), new TypeReference<>() {})
                            : parsed.writeTargets(),
                    values.containsKey("codeBehind")
                            ? parseTypedObject(parseJsonAny(values.get("codeBehind")), FormCodeBehindConfig.class)
                            : parsed.codeBehind(),
                    values.containsKey("group") ? optString(values, "group") : parsed.group());
        }

        List<FormColumn> columns = values.containsKey("columns") && values.get("columns") != null
                ? parseTypedList(values.get("columns"), new TypeReference<>() {})
                : null;
        List<FormRow> rows = values.containsKey("rows") && values.get("rows") != null
                ? parseTypedList(values.get("rows"), new TypeReference<>() {})
                : null;
        List<FormCell> cells = values.containsKey("cells") && values.get("cells") != null
                ? parseTypedList(values.get("cells"), new TypeReference<>() {})
                : List.of();

        if (columns == null) {
            int colCount = values.containsKey("columnCount") ? requireInt(values, "columnCount") : 1;
            if (colCount < 0) {
                throw new IllegalArgumentException("columnCount must be >= 0, got: " + colCount);
            }
            columns = new ArrayList<>(colCount);
            for (int i = 0; i < colCount; i++) {
                columns.add(FormColumn.defaultColumn());
            }
        }
        if (rows == null) {
            int rowCount = values.containsKey("rowCount") ? requireInt(values, "rowCount") : 1;
            if (rowCount < 0) {
                throw new IllegalArgumentException("rowCount must be >= 0, got: " + rowCount);
            }
            rows = new ArrayList<>(rowCount);
            for (int i = 0; i < rowCount; i++) {
                rows.add(FormRow.defaultRow());
            }
        }
        return new FormDefinition(
                id,
                optString(values, "title"),
                optString(values, "description"),
                optString(values, "datasourceId"),
                optString(values, "tableName"),
                optBoolean(values, "readOnly"),
                optBoolean(values, "allowFilter"),
                optBoolean(values, "allowSort"),
                columns,
                rows,
                cells,
                parseJsonMap(values.get("properties")),
                parseStringMap(values.get("viewParameters")),
                parseTypedList(values.get("writeTargets"), new TypeReference<>() {}),
                parseTypedObject(parseJsonAny(values.get("codeBehind")), FormCodeBehindConfig.class),
                optString(values, "group"));
    }

    private static FormColumn buildColumnFromValues(Map<String, Object> values, FormColumn existing) {
        String label = values.containsKey("label")
                ? optString(values, "label")
                : (existing != null ? existing.label() : null);
        FormSizeUnit unit = values.containsKey("unit")
                ? parseEnum(values.get("unit"), FormSizeUnit.class, "unit")
                : (existing != null ? existing.unit() : null);
        Double width;
        if (values.containsKey("width")) {
            width = optDouble(values, "width");
            if (width != null && unit == FormSizeUnit.AUTO && !values.containsKey("unit")) {
                unit = FormSizeUnit.PX;
            }
        } else {
            width = (unit == FormSizeUnit.AUTO) ? null : (existing != null ? existing.width() : null);
        }
        if (unit == null) {
            unit = width == null ? FormSizeUnit.FR : FormSizeUnit.PX;
        }
        Double minWidth = values.containsKey("minWidth")
                ? optDouble(values, "minWidth")
                : (existing != null ? existing.minWidth() : null);
        Double maxWidth = values.containsKey("maxWidth")
                ? optDouble(values, "maxWidth")
                : (existing != null ? existing.maxWidth() : null);
        Boolean resizable = values.containsKey("resizable")
                ? optBoolean(values, "resizable")
                : (existing != null ? existing.resizable() : Boolean.TRUE);
        return new FormColumn(label, width, unit, minWidth, maxWidth, resizable);
    }

    private static FormRow buildRowFromValues(Map<String, Object> values, FormRow existing) {
        String label = values.containsKey("label")
                ? optString(values, "label")
                : (existing != null ? existing.label() : null);
        FormSizeUnit unit = values.containsKey("unit")
                ? parseEnum(values.get("unit"), FormSizeUnit.class, "unit")
                : (existing != null ? existing.unit() : null);
        Double height;
        if (values.containsKey("height")) {
            height = optDouble(values, "height");
            if (height != null && unit == FormSizeUnit.AUTO && !values.containsKey("unit")) {
                unit = FormSizeUnit.PX;
            }
        } else {
            height = (unit == FormSizeUnit.AUTO) ? null : (existing != null ? existing.height() : null);
        }
        if (unit == null) {
            unit = height == null ? FormSizeUnit.AUTO : FormSizeUnit.PX;
        }
        Double minHeight = values.containsKey("minHeight")
                ? optDouble(values, "minHeight")
                : (existing != null ? existing.minHeight() : null);
        Double maxHeight = values.containsKey("maxHeight")
                ? optDouble(values, "maxHeight")
                : (existing != null ? existing.maxHeight() : null);
        Boolean resizable = values.containsKey("resizable")
                ? optBoolean(values, "resizable")
                : (existing != null ? existing.resizable() : Boolean.TRUE);
        return new FormRow(label, height, unit, minHeight, maxHeight, resizable);
    }

    private static FormCell buildCellFromValues(
            int rowIndex,
            int colIndex,
            Map<String, Object> values,
            FormCell existing,
            boolean requireNonEmpty) {
        int rowSpan = values.containsKey("rowSpan")
                ? requireInt(values, "rowSpan")
                : (existing != null ? existing.effectiveRowSpan() : 1);
        int colSpan = values.containsKey("colSpan")
                ? requireInt(values, "colSpan")
                : (existing != null ? existing.effectiveColSpan() : 1);

        FormCellContentKind kind = values.containsKey("contentKind") && values.get("contentKind") != null
                ? parseEnum(values.get("contentKind"), FormCellContentKind.class, "contentKind")
                : inferContentKind(values, existing);

        if (kind == FormCellContentKind.EMPTY) {
            if (requireNonEmpty) {
                throw new IllegalArgumentException(
                        "Cell insert requires contentKind WIDGET (with widgetType) or SUBFORM (with subformId)");
            }
            return FormCell.empty(rowIndex, colIndex);
        }

        if (kind == FormCellContentKind.WIDGET) {
            FormWidget prev = (existing != null && existing.widget() != null) ? existing.widget() : null;
            FormWidgetType widgetType = values.containsKey("widgetType") && values.get("widgetType") != null
                    ? parseEnum(values.get("widgetType"), FormWidgetType.class, "widgetType")
                    : (prev != null ? prev.type() : null);
            if (widgetType == null) {
                throw new IllegalArgumentException("WIDGET cell requires non-null 'widgetType'");
            }
            String widgetId = values.containsKey("widgetId") ? optString(values, "widgetId") : (prev != null ? prev.widgetId() : null);
            String label = values.containsKey("label") ? optString(values, "label") : (prev != null ? prev.label() : null);
            String fieldName = values.containsKey("fieldName") ? optString(values, "fieldName") : (prev != null ? prev.fieldName() : null);
            String placeholder = values.containsKey("placeholder") ? optPlaceholder(values) : (prev != null ? prev.placeholder() : null);
            Object defaultValue = values.containsKey("defaultValue") ? parseJsonAny(values.get("defaultValue")) : (prev != null ? prev.defaultValue() : null);
            Boolean required = values.containsKey("required") ? optBoolean(values, "required") : (prev != null ? prev.required() : Boolean.FALSE);
            Boolean readOnly = values.containsKey("readOnly") ? optBoolean(values, "readOnly") : (prev != null ? prev.readOnly() : Boolean.FALSE);
            Boolean disabled = values.containsKey("disabled") ? optBoolean(values, "disabled") : (prev != null ? prev.disabled() : Boolean.FALSE);
            Boolean visible = values.containsKey("visible") ? optBoolean(values, "visible") : (prev != null ? prev.visible() : Boolean.TRUE);
            String tooltip = values.containsKey("tooltip") ? optString(values, "tooltip") : (prev != null ? prev.tooltip() : null);
            List<FormWidgetOption> options = values.containsKey("options")
                    ? parseTypedList(values.get("options"), new TypeReference<>() {})
                    : (prev != null ? prev.options() : List.of());
            FormWidgetValidation validation = values.containsKey("validation")
                    ? parseTypedObject(values.get("validation"), FormWidgetValidation.class)
                    : (prev != null ? prev.validation() : null);
            FormAlignment alignment = values.containsKey("alignment")
                    ? parseTypedObject(values.get("alignment"), FormAlignment.class)
                    : (prev != null ? prev.alignment() : null);
            Map<String, Object> properties = values.containsKey("properties")
                    ? parseJsonMap(values.get("properties"))
                    : (prev != null ? prev.properties() : Map.of());
            FormFieldLookup lookup = values.containsKey("lookup")
                    ? parseTypedObject(parseJsonAny(values.get("lookup")), FormFieldLookup.class)
                    : (prev != null ? prev.lookup() : null);

            FormWidget widget = new FormWidget(
                    widgetType, widgetId, label, fieldName, placeholder, defaultValue,
                    required, readOnly, disabled, visible, tooltip, options, validation, alignment, properties, lookup);
            return FormCell.widget(rowIndex, colIndex, rowSpan, colSpan, widget);
        }

        // SUBFORM
        SubformRef prev = (existing != null && existing.subform() != null) ? existing.subform() : null;
        String subformId = values.containsKey("subformId")
                ? optString(values, "subformId")
                : (prev != null ? prev.formId() : null);
        if (subformId == null || subformId.isBlank()) {
            throw new IllegalArgumentException("SUBFORM cell requires non-blank 'subformId'");
        }
        String subformTitle = values.containsKey("subformTitle") ? optString(values, "subformTitle") : (prev != null ? prev.title() : null);
        String subformDsId = values.containsKey("subformDatasourceId") ? optString(values, "subformDatasourceId") : (prev != null ? prev.datasourceId() : null);
        String subformTable = values.containsKey("subformTableName") ? optString(values, "subformTableName") : (prev != null ? prev.tableName() : null);
        Map<String, String> fieldMappings = values.containsKey("subformFieldMappings")
                ? parseStringMap(values.get("subformFieldMappings"))
                : (prev != null ? prev.fieldMappings() : Map.of());
        Boolean subformReadOnly = values.containsKey("subformReadOnly") ? optBoolean(values, "subformReadOnly") : (prev != null ? prev.readOnly() : null);
        Boolean subformScrollable = values.containsKey("subformScrollable") ? optBoolean(values, "subformScrollable") : (prev != null ? prev.scrollable() : Boolean.TRUE);
        String subformDisplayMode = values.containsKey("subformDisplayMode")
                ? optString(values, "subformDisplayMode")
                : (prev != null ? prev.displayMode() : "SINGLE");
        String subformLinkMode;
        if (values.containsKey("subformLinkMode")) {
            subformLinkMode = optString(values, "subformLinkMode");
        } else if (prev != null && !"NONE".equalsIgnoreCase(prev.linkMode())) {
            subformLinkMode = prev.linkMode();
        } else {
            subformLinkMode = null;
        }
        String subformForeignKeyName = values.containsKey("subformForeignKeyName")
                ? optString(values, "subformForeignKeyName")
                : (prev != null ? prev.foreignKeyName() : null);
        String subformPredicate = values.containsKey("subformPredicate")
                ? optString(values, "subformPredicate")
                : (prev != null ? prev.predicate() : null);

        SubformRef subform = new SubformRef(
                subformId, subformTitle, subformDsId, subformTable, fieldMappings,
                subformReadOnly, subformScrollable, subformDisplayMode,
                subformLinkMode, subformForeignKeyName, subformPredicate);
        return FormCell.subform(rowIndex, colIndex, rowSpan, colSpan, subform);
    }

    private static FormCellContentKind inferContentKind(Map<String, Object> values, FormCell existing) {
        boolean hasWidgetType = values.get("widgetType") != null && !String.valueOf(values.get("widgetType")).isBlank();
        boolean hasSubformId = values.get("subformId") != null && !String.valueOf(values.get("subformId")).isBlank();
        if (hasWidgetType && hasSubformId) {
            throw new IllegalArgumentException("Cell cannot specify both 'widgetType' and 'subformId'");
        }
        if (hasWidgetType) {
            return FormCellContentKind.WIDGET;
        }
        if (hasSubformId) {
            return FormCellContentKind.SUBFORM;
        }
        return existing != null ? existing.contentKind() : FormCellContentKind.EMPTY;
    }

    // ==================== Subform Validation & Cycle Detection ====================

    private FormDefinition resolveAndValidateSubforms(FormDefinition form, Map<String, FormDefinition> batchForms) {
        if (form.cells().isEmpty()) {
            return form;
        }
        boolean modified = false;
        List<FormCell> updatedCells = new ArrayList<>(form.cells().size());
        for (FormCell cell : form.cells()) {
            if (cell.contentKind() != FormCellContentKind.SUBFORM || cell.subform() == null) {
                updatedCells.add(cell);
                continue;
            }
            SubformRef ref = cell.subform();
            FormDefinition target = resolveTargetForm(ref.formId(), batchForms)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Form '" + form.id() + "' cell (" + cell.row() + "," + cell.column()
                                    + ") references unknown predefined subform '" + ref.formId() + "'"));
            if (!target.id().equals(ref.formId())) {
                SubformRef canonicalRef = ref.withFormId(target.id());
                updatedCells.add(FormCell.subform(
                        cell.row(), cell.column(), cell.effectiveRowSpan(), cell.effectiveColSpan(), canonicalRef));
                modified = true;
            } else {
                updatedCells.add(cell);
            }
        }
        return modified ? form.withCells(updatedCells) : form;
    }

    private void checkForCycles(FormDefinition candidate, Map<String, FormDefinition> batchForms) {
        Set<String> visiting = new HashSet<>();
        Set<String> safe = new HashSet<>();
        visiting.add(candidate.id().toLowerCase(Locale.ROOT));
        checkSubformDeps(candidate, visiting, safe, batchForms);
    }

    private void checkSubformDeps(
            FormDefinition form,
            Set<String> visiting,
            Set<String> safe,
            Map<String, FormDefinition> batchForms) {
        for (String refId : form.referencedSubformIds()) {
            String key = refId.toLowerCase(Locale.ROOT);
            if (safe.contains(key)) {
                continue;
            }
            if (visiting.contains(key)) {
                throw new IllegalArgumentException(
                        "Cyclic subform reference detected in form '" + form.id()
                                + "' referencing '" + refId + "'");
            }
            resolveTargetForm(refId, batchForms).ifPresent(target -> {
                visiting.add(key);
                checkSubformDeps(target, visiting, safe, batchForms);
                visiting.remove(key);
                safe.add(key);
            });
        }
    }

    private Optional<FormDefinition> resolveTargetForm(String formId, Map<String, FormDefinition> batchForms) {
        String key = FormDefinition.normalizeId(formId).toLowerCase(Locale.ROOT);
        FormDefinition fromBatch = batchForms.get(key);
        if (fromBatch != null) {
            return Optional.of(fromBatch);
        }
        return catalog.find(formId);
    }

    // ==================== Grid Helpers ====================

    private FormDefinition replaceColumn(FormDefinition form, int columnIndex, FormColumn updated) {
        List<FormColumn> cols = new ArrayList<>(form.columns());
        cols.set(columnIndex, updated);
        return catalog.register(form.withColumnsAndCells(cols, form.cells()));
    }

    private FormDefinition replaceRow(FormDefinition form, int rowIndex, FormRow updated) {
        List<FormRow> rows = new ArrayList<>(form.rows());
        rows.set(rowIndex, updated);
        return catalog.register(form.withRowsAndCells(rows, form.cells()));
    }

    private static FormCell withPositionAndSpan(FormCell cell, int row, int col, int rowSpan, int colSpan) {
        return new FormCell(row, col, rowSpan, colSpan, cell.contentKind(), cell.widget(), cell.subform());
    }

    private static void validateIndex(String kind, int index, int size) {
        if (index < 0 || index >= size) {
            throw new IllegalArgumentException(kind + " index " + index + " out of bounds [0, " + size + ")");
        }
    }

    private static void validateTrackBounds(
            String label,
            Double size,
            FormSizeUnit unit,
            Double minSize,
            Double maxSize) {
        if (size == null || unit == FormSizeUnit.AUTO) {
            return;
        }
        if (minSize != null && size < minSize) {
            throw new IllegalArgumentException(label + " size (" + size + ") must be >= min (" + minSize + ")");
        }
        if (maxSize != null && size > maxSize) {
            throw new IllegalArgumentException(label + " size (" + size + ") must be <= max (" + maxSize + ")");
        }
    }

    private static boolean isCatalogDatasource(String datasourceId) {
        return datasourceId != null && FormSchemas.FORMS_DATASOURCE_ID.equalsIgnoreCase(datasourceId.trim());
    }

    private static String requireFormIdFromDs(String datasourceId) {
        if (datasourceId == null || !datasourceId.trim().toLowerCase().startsWith(FormSchemas.FORM_PREFIX)) {
            throw new IllegalArgumentException("Unsupported form datasource id: " + datasourceId);
        }
        String formId = FormDefinition.normalizeId(datasourceId);
        if (formId.isBlank()) {
            throw new IllegalArgumentException("Form datasource id must include a form name: " + datasourceId);
        }
        return formId;
    }

    // ==================== Key Parsing Helpers ====================

    private record FormIndexKey(String formId, int index) {
    }

    private record FormCellKey(String formId, int rowIndex, int colIndex) {
    }

    private record CellCoord(int rowIndex, int colIndex) {
    }

    private static FormIndexKey parseFormIndexKey(String rawKey, String keyName) {
        int sep = rawKey.lastIndexOf(':');
        if (sep <= 0 || sep >= rawKey.length() - 1) {
            throw new IllegalArgumentException("Invalid " + keyName + " '" + rawKey + "' (expected <formId>:<index>)");
        }
        String formId = rawKey.substring(0, sep).trim();
        int idx = parseIntKey(rawKey.substring(sep + 1), keyName);
        return new FormIndexKey(formId, idx);
    }

    private static FormCellKey parseFormCellKey(String rawKey) {
        int lastSep = rawKey.lastIndexOf(':');
        if (lastSep <= 0 || lastSep >= rawKey.length() - 1) {
            throw new IllegalArgumentException("Invalid cellKey '" + rawKey + "' (expected <formId>:<row>:<col>)");
        }
        int prevSep = rawKey.lastIndexOf(':', lastSep - 1);
        if (prevSep <= 0 || prevSep >= lastSep - 1) {
            throw new IllegalArgumentException("Invalid cellKey '" + rawKey + "' (expected <formId>:<row>:<col>)");
        }
        String formId = rawKey.substring(0, prevSep).trim();
        int row = parseIntKey(rawKey.substring(prevSep + 1, lastSep), "rowIndex");
        int col = parseIntKey(rawKey.substring(lastSep + 1), "columnIndex");
        return new FormCellKey(formId, row, col);
    }

    private static CellCoord parseCellCoord(String rawKey) {
        int sep = rawKey.lastIndexOf(':');
        if (sep <= 0 || sep >= rawKey.length() - 1) {
            throw new IllegalArgumentException("Invalid cellKey '" + rawKey + "' (expected <row>:<col>)");
        }
        int row = parseIntKey(rawKey.substring(0, sep), "rowIndex");
        int col = parseIntKey(rawKey.substring(sep + 1), "columnIndex");
        return new CellCoord(row, col);
    }

    private static int parseIntKey(String raw, String field) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + field + ": " + raw, e);
        }
    }

    // ==================== Filter, Sort & Pagination ====================

    private static QueryResult paginateFilterSort(
            List<String> columns,
            List<Map<String, Object>> sourceRows,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) {
        int boundedLimit = limit == Integer.MAX_VALUE
                ? Math.max(1, sourceRows.size())
                : Math.clamp(limit <= 0 ? 100 : limit, 1, 1000);
        int maxLimit = limit == Integer.MAX_VALUE ? boundedLimit : InMemoryGridQueryEngine.DEFAULT_MAX_LIMIT;
        return InMemoryGridQueryEngine.query(
                columns,
                sourceRows,
                r -> r,
                boundedLimit,
                offset,
                rawCursor,
                sortBy,
                sortDir,
                filter,
                filterColumn,
                includeTotal,
                maxLimit).result();
    }

    // ==================== Value Extraction & JSON Parsing ====================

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

    private static String optPlaceholder(Map<String, Object> map) {
        if (!map.containsKey("placeholder") || map.get("placeholder") == null) {
            return null;
        }
        String text = String.valueOf(map.get("placeholder"));
        return text.isEmpty() ? null : text;
    }

    private static int requireInt(Map<String, Object> map, String key) {
        Integer val = optInteger(map, key);
        if (val == null) {
            throw new IllegalArgumentException("Missing required integer field '" + key + "'");
        }
        return val;
    }

    private static Integer optInteger(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object raw = map.get(key);
        if (raw instanceof Number n) {
            return n.intValue();
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for '" + key + "': " + raw, e);
        }
    }

    private static Double optDouble(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object raw = map.get(key);
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
            return null;
        }
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid number for '" + key + "': " + raw, e);
        }
    }

    private static Boolean optBoolean(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object raw = map.get(key);
        if (raw instanceof Boolean b) {
            return b;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
            return null;
        }
        if ("true".equalsIgnoreCase(text)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(text)) {
            return Boolean.FALSE;
        }
        throw new IllegalArgumentException("Invalid boolean for '" + key + "': " + raw);
    }

    private static <E extends Enum<E>> E parseEnum(Object raw, Class<E> enumType, String field) {
        if (raw == null) {
            return null;
        }
        if (enumType.isInstance(raw)) {
            return enumType.cast(raw);
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Enum.valueOf(enumType, text.toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid " + field + " '" + raw + "'", e);
        }
    }

    private static FormDefinition parseFormDefinition(Object raw, String fallbackId) {
        if (raw instanceof FormDefinition def) {
            return def;
        }
        try {
            if (raw instanceof String text) {
                Map<String, Object> map = JsonSupport.MAPPER.readValue(text, new TypeReference<>() {});
                map.putIfAbsent("id", fallbackId);
                return JsonSupport.MAPPER.convertValue(map, FormDefinition.class);
            }
            if (raw instanceof Map<?, ?> rawMap) {
                Map<String, Object> copy = new LinkedHashMap<>();
                rawMap.forEach((k, v) -> copy.put(String.valueOf(k), v));
                copy.putIfAbsent("id", fallbackId);
                return JsonSupport.MAPPER.convertValue(copy, FormDefinition.class);
            }
            return JsonSupport.MAPPER.convertValue(raw, FormDefinition.class);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid form definition payload: " + e.getMessage(), e);
        }
    }

    private static Map<String, Object> parseJsonMap(Object raw) {
        if (raw == null) {
            return Map.of();
        }
        if (raw instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            m.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
            return Map.of();
        }
        try {
            return JsonSupport.MAPPER.readValue(text, new TypeReference<>() {});
        } catch (Exception e) {
            throw new IllegalArgumentException("Expected JSON object: " + e.getMessage(), e);
        }
    }

    private static Map<String, String> parseStringMap(Object raw) {
        Map<String, Object> map = parseJsonMap(raw);
        if (map.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        map.forEach((k, v) -> out.put(k, v == null ? null : String.valueOf(v)));
        return out;
    }

    private static Object parseJsonAny(Object raw) {
        if (!(raw instanceof String text)) {
            return raw;
        }
        String trimmed = text.trim();
        if ((trimmed.startsWith("{") && trimmed.endsWith("}"))
                || (trimmed.startsWith("[") && trimmed.endsWith("]"))) {
            try {
                return JsonSupport.MAPPER.readValue(trimmed, Object.class);
            } catch (Exception ignored) {
                return raw;
            }
        }
        return raw;
    }

    private static <T> List<T> parseTypedList(Object raw, TypeReference<List<T>> typeRef) {
        if (raw == null) {
            return List.of();
        }
        try {
            if (raw instanceof String text) {
                String trimmed = text.trim();
                if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) {
                    return List.of();
                }
                return JsonSupport.MAPPER.readValue(trimmed, typeRef);
            }
            return JsonSupport.MAPPER.convertValue(raw, typeRef);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid JSON array payload: " + e.getMessage(), e);
        }
    }

    private static <T> T parseTypedObject(Object raw, Class<T> type) {
        if (raw == null) {
            return null;
        }
        if (type.isInstance(raw)) {
            return type.cast(raw);
        }
        try {
            if (raw instanceof String text) {
                String trimmed = text.trim();
                if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) {
                    return null;
                }
                return JsonSupport.MAPPER.readValue(trimmed, type);
            }
            return JsonSupport.MAPPER.convertValue(raw, type);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid " + type.getSimpleName() + " payload: " + e.getMessage(), e);
        }
    }
}
