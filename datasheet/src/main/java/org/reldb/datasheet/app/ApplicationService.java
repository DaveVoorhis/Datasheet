package org.reldb.datasheet.app;

import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.form.FormCatalog;
import org.reldb.datasheet.form.FormCell;
import org.reldb.datasheet.form.FormCellContentKind;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormWidget;
import org.reldb.datasheet.form.FormWidgetType;
import org.reldb.datasheet.form.FormWriteTarget;
import org.reldb.datasheet.report.ReportCatalog;
import org.reldb.datasheet.report.ReportChart;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.report.ReportSection;
import org.reldb.datasheet.util.InMemoryGridQueryEngine;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Core service managing {@link ApplicationDefinition} lifecycles, form &amp; report referential integrity,
 * runtime resolution, and the virtual {@code applications} / {@code app:<id>} grid datasources.
 */
@RequiredArgsConstructor
public class ApplicationService {

    private final String siteId;
    private final ApplicationCatalog catalog;
    private final FormCatalog formCatalog;
    @Setter
    private volatile String datasheetId = "default";
    @Setter
    private volatile ReportCatalog reportCatalog;

    public ApplicationService(
            String siteId,
            ApplicationCatalog catalog,
            FormCatalog formCatalog,
            ReportCatalog reportCatalog) {
        this(siteId, catalog, formCatalog);
        this.reportCatalog = reportCatalog;
    }

    public boolean hasReport(String reportId) {
        return reportCatalog != null && reportId != null && reportCatalog.contains(reportId);
    }

    public boolean hasForm(String formId) {
        return formCatalog != null && formId != null && formCatalog.contains(formId);
    }

    /**
     * Resolved forms, reports, and view dependencies for launching an application.
     */
    public record ResolvedApplicationForms(
            List<String> navigableFormIds,
            List<String> includedFormIds,
            List<String> allowedFormIds,
            List<FormDefinition> forms,
            Set<String> referencedViewNames,
            List<String> navigableReportIds,
            List<String> allowedReportIds,
            List<ReportDefinition> reports,
            Set<String> referencedUpdateIds) {

        public ResolvedApplicationForms(
                List<String> navigableFormIds,
                List<String> includedFormIds,
                List<String> allowedFormIds,
                List<FormDefinition> forms,
                Set<String> referencedViewNames,
                List<String> navigableReportIds,
                List<String> allowedReportIds,
                List<ReportDefinition> reports) {
            this(navigableFormIds, includedFormIds, allowedFormIds, forms, referencedViewNames,
                    navigableReportIds, allowedReportIds, reports, Set.of());
        }
    }

    /**
     * Result of cutting or recording a versioned application release.
     */
    public record ReleaseResult(
            ApplicationDefinition application,
            ApplicationRelease release,
            String previousVersion,
            String version,
            boolean versionBumped) {
    }

    // ==================== Lifecycle & Validation ====================

    public synchronized ApplicationDefinition saveApplication(ApplicationDefinition app) {
        if (app == null) {
            throw new IllegalArgumentException("Application definition must not be null");
        }
        ApplicationDefinition validated = validateAndCanonicalize(app);
        Optional<ApplicationDefinition> existing = catalog.find(validated.id());
        String createdAt = existing.map(ApplicationDefinition::createdAt).orElse(validated.createdAt());
        String lastReleasedVersion = validated.lastReleasedVersion();
        List<ApplicationRelease> releases = validated.releases();
        if (existing.isPresent() && lastReleasedVersion == null && releases.isEmpty()) {
            lastReleasedVersion = existing.get().lastReleasedVersion();
            releases = existing.get().releases();
        }
        ApplicationDefinition normalized = new ApplicationDefinition(
                validated.id(),
                validated.name(),
                validated.description(),
                validated.version(),
                validated.homeFormId(),
                validated.formIds(),
                validated.reportIds(),
                validated.showNavigation(),
                validated.readOnly(),
                validated.properties(),
                validated.icon(),
                validated.versionBumpMode(),
                lastReleasedVersion,
                releases,
                createdAt,
                Instant.now().toString(),
                validated.group());
        return catalog.register(normalized);
    }

    public synchronized ReleaseResult releaseApplication(
            String appId,
            String requestedBump,
            String explicitVersion,
            String notes,
            String channel,
            String target,
            boolean forceBump) {
        ApplicationDefinition existing = catalog.get(appId);
        String defaultLevel = ApplicationVersionSupport.MODE_MANUAL.equals(existing.effectiveVersionBumpMode())
                ? ApplicationVersionSupport.MODE_PATCH
                : existing.effectiveVersionBumpMode();
        String effectiveBump = ApplicationVersionSupport.normalizeRequestedBump(requestedBump, defaultLevel);
        ApplicationVersionSupport.VersionResolution resolution = ApplicationVersionSupport.resolveNextVersion(
                existing.version(),
                existing.lastReleasedVersion(),
                effectiveBump,
                explicitVersion,
                forceBump);
        ApplicationRelease rel = new ApplicationRelease(
                resolution.targetVersion(),
                Instant.now().toString(),
                notes,
                channel,
                target);
        ApplicationDefinition saved = saveApplication(existing.withVersionAndRelease(resolution.targetVersion(), rel));
        return new ReleaseResult(
                saved,
                rel,
                resolution.previousVersion(),
                resolution.targetVersion(),
                resolution.bumped());
    }

    public synchronized Optional<ReleaseResult> maybeAutoReleaseForArtifact(
            String appId,
            String requestedBump,
            String notes,
            String channel,
            String target,
            boolean forceBump) {
        ApplicationDefinition existing = catalog.get(appId);
        String effectiveBump = ApplicationVersionSupport.normalizeRequestedBump(
                requestedBump, existing.effectiveVersionBumpMode());
        if (ApplicationVersionSupport.BUMP_NONE.equals(effectiveBump)
                || ApplicationVersionSupport.MODE_MANUAL.equals(effectiveBump)) {
            return Optional.empty();
        }
        return Optional.of(releaseApplication(appId, effectiveBump, null, notes, channel, target, forceBump));
    }

    /**
     * Returns {@code true} if exporting an artifact with {@code requestedBump} will record a release
     * and potentially increment the application's persisted version.
     */
    public boolean willArtifactExportMutateVersion(String appId, String requestedBump) {
        ApplicationDefinition existing = catalog.get(appId);
        String effectiveBump = ApplicationVersionSupport.normalizeRequestedBump(
                requestedBump, existing.effectiveVersionBumpMode());
        return ApplicationVersionSupport.MODE_PATCH.equals(effectiveBump)
                || ApplicationVersionSupport.MODE_MINOR.equals(effectiveBump)
                || ApplicationVersionSupport.MODE_MAJOR.equals(effectiveBump);
    }

    public synchronized ApplicationDefinition setApplicationIcon(String appId, String iconDataUri) {
        ApplicationDefinition existing = catalog.get(appId);
        return saveApplication(existing.withIcon(iconDataUri));
    }

    public synchronized ApplicationIconSupport.GeneratedIcon generateApplicationIcon(
            String appId,
            ApplicationIconSupport.IconSpec spec,
            boolean apply) {
        ApplicationDefinition existing = catalog.get(appId);
        ApplicationIconSupport.GeneratedIcon generated = ApplicationIconSupport.generateIcon(
                existing.id(), existing.name(), existing.description(), spec);
        if (apply) {
            saveApplication(existing.withIcon(generated.dataUri()));
        }
        return generated;
    }

    public synchronized ApplicationDefinition clearApplicationIcon(String appId) {
        ApplicationDefinition existing = catalog.get(appId);
        return saveApplication(existing.withIcon(null));
    }

    public synchronized void saveApplications(List<ApplicationDefinition> apps) {
        if (apps == null || apps.isEmpty()) {
            return;
        }
        Map<String, ApplicationDefinition> seen = new LinkedHashMap<>();
        List<ApplicationDefinition> validated = new ArrayList<>(apps.size());
        String now = Instant.now().toString();
        for (ApplicationDefinition app : apps) {
            if (app == null) {
                throw new IllegalArgumentException("Applications list must not contain null entries");
            }
            String key = app.id().toLowerCase(Locale.ROOT);
            if (seen.containsKey(key)) {
                throw new IllegalArgumentException("Duplicate application id in batch: " + app.id());
            }
            ApplicationDefinition norm = validateAndCanonicalize(app);
            Optional<ApplicationDefinition> existing = catalog.find(norm.id());
            if (existing.isPresent()) {
                String createdAt = existing.get().createdAt();
                String lastRel = norm.lastReleasedVersion();
                List<ApplicationRelease> rels = norm.releases();
                if (lastRel == null && rels.isEmpty()) {
                    lastRel = existing.get().lastReleasedVersion();
                    rels = existing.get().releases();
                }
                norm = new ApplicationDefinition(
                        norm.id(), norm.name(), norm.description(), norm.version(),
                        norm.homeFormId(), norm.formIds(), norm.reportIds(),
                        norm.showNavigation(), norm.readOnly(), norm.properties(),
                        norm.icon(), norm.versionBumpMode(), lastRel, rels, createdAt, now, norm.group());
            }
            seen.put(key, norm);
            validated.add(norm);
        }
        for (ApplicationDefinition app : validated) {
            catalog.register(app);
        }
    }

    public ApplicationDefinition getApplication(String appId) {
        return catalog.get(appId);
    }

    public Optional<ApplicationDefinition> findApplication(String appId) {
        return catalog.find(appId);
    }

    public List<ApplicationDefinition> listApplications() {
        return catalog.listApplications();
    }

    public synchronized boolean deleteApplication(String appId) {
        return catalog.unregister(appId);
    }

    public synchronized ApplicationDefinition renameApplication(String oldId, String newId) {
        ApplicationDefinition existing = catalog.get(oldId);
        ApplicationDefinition renamed = existing.withId(newId);
        if (existing.id().equals(renamed.id())) {
            return existing;
        }
        if (!existing.id().equalsIgnoreCase(renamed.id()) && catalog.contains(renamed.id())) {
            throw new IllegalArgumentException("Application already exists: " + renamed.id());
        }
        catalog.unregister(existing.id());
        return catalog.register(renamed);
    }

    public synchronized ApplicationDefinition duplicateApplication(String sourceId, String newId, String newName) {
        ApplicationDefinition existing = catalog.get(sourceId);
        String cleanNewId = ApplicationDefinition.normalizeId(newId);
        if (cleanNewId.isBlank()) {
            throw new IllegalArgumentException("New application id must not be blank");
        }
        if (catalog.contains(cleanNewId)) {
            throw new IllegalArgumentException("Application already exists: " + cleanNewId);
        }
        String now = Instant.now().toString();
        String effectiveName = (newName == null || newName.isBlank())
                ? existing.name() + " (Copy)"
                : newName.trim();
        ApplicationDefinition copy = new ApplicationDefinition(
                cleanNewId,
                effectiveName,
                existing.description(),
                existing.version(),
                existing.homeFormId(),
                existing.formIds(),
                existing.reportIds(),
                existing.showNavigation(),
                existing.readOnly(),
                existing.properties(),
                existing.icon(),
                existing.versionBumpMode(),
                null,
                List.of(),
                now,
                now,
                existing.group());
        return saveApplication(copy);
    }

    // ==================== Form Referential Integrity & Resolution ====================

    public ResolvedApplicationForms resolveApplicationForms(ApplicationDefinition app) {
        if (app == null) {
            throw new IllegalArgumentException("Application must not be null");
        }
        List<String> navigableIds = new ArrayList<>();
        Set<String> navSeen = new LinkedHashSet<>();
        for (String fid : app.effectiveNavigableFormIds()) {
            formCatalog.find(fid).ifPresent(f -> {
                if (navSeen.add(f.id().toLowerCase(Locale.ROOT))) {
                    navigableIds.add(f.id());
                }
            });
        }

        List<String> includedIds = new ArrayList<>();
        Set<String> includedSeen = new LinkedHashSet<>();
        List<String> referencedReportIds = new ArrayList<>();
        Set<String> referencedUpdateIds = new LinkedHashSet<>();
        Queue<String> queue = new ArrayDeque<>(navigableIds);
        while (!queue.isEmpty()) {
            String candidate = queue.poll();
            Optional<FormDefinition> formOpt = formCatalog.find(candidate);
            if (formOpt.isEmpty()) {
                continue;
            }
            FormDefinition form = formOpt.get();
            if (!includedSeen.add(form.id().toLowerCase(Locale.ROOT))) {
                continue;
            }
            includedIds.add(form.id());

            queue.addAll(form.referencedSubformIds());
            for (FormCell cell : form.cells()) {
                if (cell.contentKind() != FormCellContentKind.WIDGET || cell.widget() == null) {
                    continue;
                }
                FormWidget w = cell.widget();
                if (w.type() == FormWidgetType.BUTTON) {
                    Object actionObj = w.properties().get("action");
                    String action = actionObj == null ? "" : String.valueOf(actionObj).trim().toUpperCase(Locale.ROOT);
                    switch (action) {
                        case "OPEN_FORM" -> {
                            Object targetObj = w.properties().get("targetFormId");
                            if (targetObj != null && !String.valueOf(targetObj).isBlank()) {
                                queue.add(FormDefinition.normalizeId(String.valueOf(targetObj)));
                            }
                        }
                        case "OPEN_REPORT" -> {
                            Object targetObj = w.properties().get("targetReportId");
                            if (targetObj != null && !String.valueOf(targetObj).isBlank()) {
                                referencedReportIds.add(ReportDefinition.normalizeId(String.valueOf(targetObj)));
                            }
                        }
                        case "OPEN_URI" -> {
                            Object uriObj = w.properties().get("targetUri");
                            if (uriObj != null) {
                                String rawUri = String.valueOf(uriObj);
                                extractFormIdFromUri(rawUri).ifPresent(queue::add);
                                extractReportIdFromUri(rawUri).ifPresent(referencedReportIds::add);
                            }
                        }
                        case "RUN_UPDATE" -> {
                            Object targetObj = w.properties().get("updateId");
                            if (targetObj != null) {
                                String raw = normalizeUpdateIdRef(String.valueOf(targetObj));
                                if (!raw.isEmpty() && !raw.contains("{{")) {
                                    referencedUpdateIds.add(raw);
                                }
                            }
                        }
                        default -> {
                        }
                    }
                }
            }
        }

        List<String> allowedIds = new ArrayList<>(includedIds);

        List<FormDefinition> resolvedForms = new ArrayList<>(allowedIds.size());
        Set<String> viewNames = new LinkedHashSet<>();
        for (String fid : allowedIds) {
            formCatalog.find(fid).ifPresent(form -> {
                resolvedForms.add(form);
                if ("views".equalsIgnoreCase(form.datasourceId()) && form.tableName() != null) {
                    viewNames.add(form.tableName());
                }
                for (FormWriteTarget wt : form.writeTargets()) {
                    if ("views".equalsIgnoreCase(wt.datasourceId()) && wt.tableName() != null) {
                        viewNames.add(wt.tableName());
                    }
                }
                for (FormCell cell : form.cells()) {
                    if (cell.subform() != null
                            && "views".equalsIgnoreCase(cell.subform().datasourceId())
                            && cell.subform().tableName() != null) {
                        viewNames.add(cell.subform().tableName());
                    }
                    if (cell.widget() != null
                            && cell.widget().lookup() != null
                            && "views".equalsIgnoreCase(cell.widget().lookup().targetDatasourceId())
                            && cell.widget().lookup().targetTable() != null) {
                        viewNames.add(cell.widget().lookup().targetTable());
                    }
                    if (cell.widget() != null && cell.widget().properties() != null) {
                        Object dsObj = cell.widget().properties().get("lookupDatasourceId");
                        Object tblObj = cell.widget().properties().get("lookupTableName");
                        if (dsObj != null && "views".equalsIgnoreCase(String.valueOf(dsObj).trim())
                                && tblObj != null && !String.valueOf(tblObj).isBlank()) {
                            viewNames.add(String.valueOf(tblObj).trim());
                        }
                    }
                }
            });
        }

        List<String> navigableReportIds = new ArrayList<>();
        Set<String> navReportSeen = new LinkedHashSet<>();
        if (reportCatalog != null) {
            for (String rid : app.effectiveNavigableReportIds()) {
                reportCatalog.find(rid).ifPresent(r -> {
                    if (navReportSeen.add(r.id().toLowerCase(Locale.ROOT))) {
                        navigableReportIds.add(r.id());
                    }
                });
            }
        }

        List<String> allowedReportIds = new ArrayList<>(navigableReportIds);
        Set<String> allowedReportSeen = new LinkedHashSet<>(navReportSeen);
        if (reportCatalog != null) {
            for (String rid : referencedReportIds) {
                reportCatalog.find(rid).ifPresent(r -> {
                    if (allowedReportSeen.add(r.id().toLowerCase(Locale.ROOT))) {
                        allowedReportIds.add(r.id());
                    }
                });
            }
        }

        List<ReportDefinition> resolvedReports = new ArrayList<>(allowedReportIds.size());
        if (reportCatalog != null) {
            for (String rid : allowedReportIds) {
                reportCatalog.find(rid).ifPresent(report -> {
                    resolvedReports.add(report);
                    if ("views".equalsIgnoreCase(report.datasourceId()) && report.tableName() != null) {
                        viewNames.add(report.tableName());
                    }
                    for (ReportSection sec : report.sections()) {
                        if ("views".equalsIgnoreCase(sec.datasourceId()) && sec.tableName() != null) {
                            viewNames.add(sec.tableName());
                        }
                    }
                    for (ReportChart ch : report.charts()) {
                        if ("views".equalsIgnoreCase(ch.datasourceId()) && ch.tableName() != null) {
                            viewNames.add(ch.tableName());
                        }
                    }
                });
            }
        }

        return new ResolvedApplicationForms(
                List.copyOf(navigableIds),
                List.copyOf(includedIds),
                List.copyOf(allowedIds),
                List.copyOf(resolvedForms),
                Set.copyOf(viewNames),
                List.copyOf(navigableReportIds),
                List.copyOf(allowedReportIds),
                List.copyOf(resolvedReports),
                Set.copyOf(referencedUpdateIds));
    }

    private static String normalizeUpdateIdRef(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 8 && trimmed.regionMatches(true, 0, "updates/", 0, 8)) {
            trimmed = trimmed.substring(8).trim();
        }
        return trimmed;
    }

    public synchronized void renameFormReferences(String oldFormId, String newFormId) {
        if (oldFormId == null || oldFormId.isBlank() || newFormId == null || newFormId.isBlank()) {
            return;
        }
        String oldTrim = FormDefinition.normalizeId(oldFormId);
        String newTrim = FormDefinition.normalizeId(newFormId);
        for (ApplicationDefinition app : catalog.listApplications()) {
            boolean changed = false;
            String nextHome = app.homeFormId();
            if (nextHome.equalsIgnoreCase(oldTrim)) {
                nextHome = newTrim;
                changed = true;
            }
            List<String> nextFormIds = new ArrayList<>(app.formIds().size());
            for (String fid : app.formIds()) {
                if (fid.equalsIgnoreCase(oldTrim)) {
                    nextFormIds.add(newTrim);
                    changed = true;
                } else {
                    nextFormIds.add(fid);
                }
            }
            if (changed) {
                catalog.register(app.withHomeFormId(nextHome).withFormIds(nextFormIds));
            }
        }
    }

    public synchronized void handleFormDeletion(String formId, boolean force) {
        if (formId == null || formId.isBlank()) {
            return;
        }
        String normForm = FormDefinition.normalizeId(formId);
        List<ApplicationDefinition> homeRefs = catalog.findByHomeForm(normForm);
        if (!force && !homeRefs.isEmpty()) {
            String appIds = homeRefs.stream().map(ApplicationDefinition::id).collect(Collectors.joining(", "));
            throw new IllegalStateException(
                    "Cannot delete form '" + normForm + "' because it is the home form of application(s): " + appIds);
        }

        for (ApplicationDefinition app : catalog.listApplications()) {
            boolean isHome = app.homeFormId().equalsIgnoreCase(normForm);
            boolean inList = app.formIds().stream().anyMatch(f -> f.equalsIgnoreCase(normForm));
            if (!isHome && !inList) {
                continue;
            }
            List<String> remaining = app.formIds().stream()
                    .filter(f -> !f.equalsIgnoreCase(normForm))
                    .toList();
            if (isHome) {
                if (remaining.isEmpty()) {
                    catalog.unregister(app.id());
                } else {
                    catalog.register(app.withHomeFormId(remaining.getFirst()).withFormIds(remaining));
                }
            } else {
                catalog.register(app.withFormIds(remaining));
            }
        }
    }

    public synchronized void renameReportReferences(String oldReportId, String newReportId) {
        if (oldReportId == null || oldReportId.isBlank() || newReportId == null || newReportId.isBlank()) {
            return;
        }
        String oldTrim = ReportDefinition.normalizeId(oldReportId);
        String newTrim = ReportDefinition.normalizeId(newReportId);
        for (ApplicationDefinition app : catalog.listApplications()) {
            boolean changed = false;
            List<String> nextReportIds = new ArrayList<>(app.reportIds().size());
            for (String rid : app.reportIds()) {
                if (rid.equalsIgnoreCase(oldTrim)) {
                    nextReportIds.add(newTrim);
                    changed = true;
                } else {
                    nextReportIds.add(rid);
                }
            }
            if (changed) {
                catalog.register(app.withReportIds(nextReportIds));
            }
        }
    }

    public synchronized void handleReportDeletion(String reportId) {
        if (reportId == null || reportId.isBlank()) {
            return;
        }
        String normReport = ReportDefinition.normalizeId(reportId);
        for (ApplicationDefinition app : catalog.listApplications()) {
            if (app.reportIds().stream().noneMatch(r -> r.equalsIgnoreCase(normReport))) {
                continue;
            }
            List<String> remaining = app.reportIds().stream()
                    .filter(r -> !r.equalsIgnoreCase(normReport))
                    .toList();
            catalog.register(app.withReportIds(remaining));
        }
    }

    // ==================== GridDataProvider Datasource Surface ====================

    public boolean supportsDatasource(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            return false;
        }
        String trimmed = datasourceId.trim();
        if (ApplicationSchemas.APPLICATIONS_DATASOURCE_ID.equalsIgnoreCase(trimmed)) {
            return true;
        }
        if (trimmed.toLowerCase(Locale.ROOT).startsWith(ApplicationSchemas.APP_PREFIX)) {
            String bare = ApplicationDefinition.normalizeId(trimmed);
            return catalog.contains(bare);
        }
        return false;
    }

    public String canonicalizeDatasourceId(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            return "";
        }
        String trimmed = datasourceId.trim();
        if (ApplicationSchemas.APPLICATIONS_DATASOURCE_ID.equalsIgnoreCase(trimmed)) {
            return ApplicationSchemas.APPLICATIONS_DATASOURCE_ID;
        }
        if (trimmed.toLowerCase(Locale.ROOT).startsWith(ApplicationSchemas.APP_PREFIX)) {
            return catalog.find(trimmed)
                    .map(ApplicationDefinition::fullDatasourceId)
                    .orElse(ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(trimmed));
        }
        return trimmed;
    }

    public List<String> listTables(String datasourceId) {
        if (isCatalogDatasource(datasourceId)) {
            return ApplicationSchemas.catalogTables();
        }
        catalog.get(requireAppIdFromDs(datasourceId));
        return ApplicationSchemas.perAppTables();
    }

    public TableMetadata inspectTable(String datasourceId, String tableName) {
        if (isCatalogDatasource(datasourceId)) {
            return ApplicationSchemas.schemaForCatalog(tableName);
        }
        ApplicationDefinition app = catalog.get(requireAppIdFromDs(datasourceId));
        return ApplicationSchemas.schemaForApp(app.id(), tableName);
    }

    public QueryResult listRows(
            String datasourceId,
            String tableName,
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

        List<Map<String, Object>> allRows;
        if (isCatalogDatasource(datasourceId)) {
            String canonicalTable = ApplicationSchemas.canonicalizeCatalogTable(tableName);
            allRows = switch (canonicalTable) {
                case ApplicationSchemas.TABLE_APPLICATIONS -> catalog.listApplications().stream()
                        .map(this::toApplicationHeaderRow)
                        .toList();
                case ApplicationSchemas.TABLE_APPLICATION_FORMS -> loadAllApplicationFormRows();
                case ApplicationSchemas.TABLE_APPLICATION_REPORTS -> loadAllApplicationReportRows();
                case ApplicationSchemas.TABLE_APPLICATION_RELEASES -> loadAllApplicationReleaseRows();
                default -> throw new IllegalArgumentException("Unknown applications datasource table: " + tableName);
            };
        } else {
            ApplicationDefinition app = catalog.get(requireAppIdFromDs(datasourceId));
            String canonicalTable = ApplicationSchemas.canonicalizePerAppTable(tableName);
            allRows = switch (canonicalTable) {
                case ApplicationSchemas.TABLE_APPLICATION -> List.of(toApplicationHeaderRow(app));
                case ApplicationSchemas.TABLE_FORMS -> toPerAppFormRows(app);
                case ApplicationSchemas.TABLE_REPORTS -> toPerAppReportRows(app);
                case ApplicationSchemas.TABLE_RELEASES -> toPerAppReleaseRows(app);
                default -> throw new IllegalArgumentException("Unknown application datasource table: " + tableName);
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
            String canonical = ApplicationSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonical) {
                case ApplicationSchemas.TABLE_APPLICATIONS -> catalog.find(pk).map(this::toApplicationHeaderRow);
                case ApplicationSchemas.TABLE_APPLICATION_FORMS -> {
                    AppChildKey key = parseAppChildKeyOrNull(pk);
                    if (key == null) yield Optional.empty();
                    yield catalog.find(key.appId()).flatMap(app -> findAppFormRow(app, key.childId(), true));
                }
                case ApplicationSchemas.TABLE_APPLICATION_REPORTS -> {
                    AppChildKey key = parseAppChildKeyOrNull(pk);
                    if (key == null) yield Optional.empty();
                    yield catalog.find(key.appId()).flatMap(app -> findAppReportRow(app, key.childId(), true));
                }
                case ApplicationSchemas.TABLE_APPLICATION_RELEASES -> {
                    AppChildKey key = parseAppChildKeyOrNull(pk);
                    if (key == null) yield Optional.empty();
                    yield catalog.find(key.appId()).flatMap(app -> findAppReleaseRow(app, key.childId(), true));
                }
                default -> throw new IllegalArgumentException("Unknown applications datasource table: " + tableName);
            };
        }
        ApplicationDefinition app = catalog.get(requireAppIdFromDs(datasourceId));
        String canonical = ApplicationSchemas.canonicalizePerAppTable(tableName);
        return switch (canonical) {
            case ApplicationSchemas.TABLE_APPLICATION -> app.id().equalsIgnoreCase(pk)
                    ? Optional.of(toApplicationHeaderRow(app))
                    : Optional.empty();
            case ApplicationSchemas.TABLE_FORMS -> findAppFormRow(app, pk, false);
            case ApplicationSchemas.TABLE_REPORTS -> findAppReportRow(app, pk, false);
            case ApplicationSchemas.TABLE_RELEASES -> findAppReleaseRow(app, pk, false);
            default -> throw new IllegalArgumentException("Unknown application datasource table: " + tableName);
        };
    }

    private Optional<Map<String, Object>> findAppFormRow(ApplicationDefinition app, String formId, boolean includeAppId) {
        List<String> navIds = app.effectiveNavigableFormIds();
        for (int i = 0; i < navIds.size(); i++) {
            String fid = navIds.get(i);
            if (fid.equalsIgnoreCase(formId)) {
                FormDefinition form = formCatalog.find(fid).orElse(null);
                return Optional.of(buildAppFormRow(app, form, i, includeAppId));
            }
        }
        return Optional.empty();
    }

    private Optional<Map<String, Object>> findAppReportRow(ApplicationDefinition app, String reportId, boolean includeAppId) {
        List<String> navIds = app.effectiveNavigableReportIds();
        for (int i = 0; i < navIds.size(); i++) {
            String rid = navIds.get(i);
            if (rid.equalsIgnoreCase(reportId)) {
                ReportDefinition report = reportCatalog == null ? null : reportCatalog.find(rid).orElse(null);
                return Optional.of(buildAppReportRow(app, report, rid, i, includeAppId));
            }
        }
        return Optional.empty();
    }

    private static Optional<Map<String, Object>> findAppReleaseRow(ApplicationDefinition app, String rawNum, boolean includeAppId) {
        int num;
        try {
            num = Integer.parseInt(rawNum);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        List<ApplicationRelease> rels = app.releases();
        if (num < 1 || num > rels.size()) {
            return Optional.empty();
        }
        return Optional.of(buildAppReleaseRow(app, rels.get(num - 1), num, includeAppId));
    }

    private static AppChildKey parseAppChildKeyOrNull(String rawKey) {
        int sep = rawKey.lastIndexOf(':');
        if (sep <= 0 || sep >= rawKey.length() - 1) {
            return null;
        }
        return new AppChildKey(rawKey.substring(0, sep).trim(), rawKey.substring(sep + 1).trim());
    }

    public synchronized Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values) {
        Map<String, Object> safeValues = values == null ? Map.of() : values;
        if (isCatalogDatasource(datasourceId)) {
            String canonicalTable = ApplicationSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonicalTable) {
                case ApplicationSchemas.TABLE_APPLICATIONS -> insertApplicationRow(safeValues);
                case ApplicationSchemas.TABLE_APPLICATION_FORMS -> {
                    String appId = requireString(safeValues, "applicationId");
                    yield insertAppFormRow(appId, safeValues, true);
                }
                case ApplicationSchemas.TABLE_APPLICATION_REPORTS -> {
                    String appId = requireString(safeValues, "applicationId");
                    yield insertAppReportRow(appId, safeValues, true);
                }
                case ApplicationSchemas.TABLE_APPLICATION_RELEASES -> throw readOnlyReleasesException();
                default -> throw new IllegalArgumentException("Unknown applications datasource table: " + tableName);
            };
        }
        ApplicationDefinition app = catalog.get(requireAppIdFromDs(datasourceId));
        String canonicalTable = ApplicationSchemas.canonicalizePerAppTable(tableName);
        return switch (canonicalTable) {
            case ApplicationSchemas.TABLE_APPLICATION -> throw new IllegalArgumentException(
                    "Cannot insert into single-application table 'Application' for '" + app.fullDatasourceId()
                            + "'; insert into 'applications / Applications' to create a new application");
            case ApplicationSchemas.TABLE_FORMS -> insertAppFormRow(app.id(), safeValues, false);
            case ApplicationSchemas.TABLE_REPORTS -> insertAppReportRow(app.id(), safeValues, false);
            case ApplicationSchemas.TABLE_RELEASES -> throw readOnlyReleasesException();
            default -> throw new IllegalArgumentException("Unknown application datasource table: " + tableName);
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
            String canonicalTable = ApplicationSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonicalTable) {
                case ApplicationSchemas.TABLE_APPLICATIONS -> {
                    updateApplicationRow(primaryKey.trim(), safeUpdates);
                    yield 1;
                }
                case ApplicationSchemas.TABLE_APPLICATION_FORMS -> {
                    AppChildKey key = parseAppChildKey(primaryKey, "appFormKey", "formId");
                    yield updateAppFormRow(key.appId(), key.childId(), safeUpdates);
                }
                case ApplicationSchemas.TABLE_APPLICATION_REPORTS -> {
                    AppChildKey key = parseAppChildKey(primaryKey, "appReportKey", "reportId");
                    yield updateAppReportRow(key.appId(), key.childId(), safeUpdates);
                }
                case ApplicationSchemas.TABLE_APPLICATION_RELEASES -> throw readOnlyReleasesException();
                default -> throw new IllegalArgumentException("Unknown applications datasource table: " + tableName);
            };
        }
        ApplicationDefinition app = catalog.get(requireAppIdFromDs(datasourceId));
        String canonicalTable = ApplicationSchemas.canonicalizePerAppTable(tableName);
        return switch (canonicalTable) {
            case ApplicationSchemas.TABLE_APPLICATION -> {
                if (!app.id().equalsIgnoreCase(primaryKey.trim())) {
                    throw new IllegalArgumentException(
                            "Unknown application primary key '" + primaryKey + "' for " + app.fullDatasourceId());
                }
                updateApplicationRow(app.id(), safeUpdates);
                yield 1;
            }
            case ApplicationSchemas.TABLE_FORMS -> updateAppFormRow(app.id(), primaryKey.trim(), safeUpdates);
            case ApplicationSchemas.TABLE_REPORTS -> updateAppReportRow(app.id(), primaryKey.trim(), safeUpdates);
            case ApplicationSchemas.TABLE_RELEASES -> throw readOnlyReleasesException();
            default -> throw new IllegalArgumentException("Unknown application datasource table: " + tableName);
        };
    }

    public synchronized int deleteRow(String datasourceId, String tableName, String primaryKey) {
        if (primaryKey == null || primaryKey.isBlank()) {
            throw new IllegalArgumentException("Primary key must not be blank");
        }
        if (isCatalogDatasource(datasourceId)) {
            String canonicalTable = ApplicationSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonicalTable) {
                case ApplicationSchemas.TABLE_APPLICATIONS -> deleteApplication(primaryKey.trim()) ? 1 : 0;
                case ApplicationSchemas.TABLE_APPLICATION_FORMS -> {
                    AppChildKey key = parseAppChildKey(primaryKey, "appFormKey", "formId");
                    yield deleteAppFormRow(key.appId(), key.childId());
                }
                case ApplicationSchemas.TABLE_APPLICATION_REPORTS -> {
                    AppChildKey key = parseAppChildKey(primaryKey, "appReportKey", "reportId");
                    yield deleteAppReportRow(key.appId(), key.childId());
                }
                case ApplicationSchemas.TABLE_APPLICATION_RELEASES -> throw readOnlyReleasesException();
                default -> throw new IllegalArgumentException("Unknown applications datasource table: " + tableName);
            };
        }
        ApplicationDefinition app = catalog.get(requireAppIdFromDs(datasourceId));
        String canonicalTable = ApplicationSchemas.canonicalizePerAppTable(tableName);
        return switch (canonicalTable) {
            case ApplicationSchemas.TABLE_APPLICATION -> {
                if (!app.id().equalsIgnoreCase(primaryKey.trim())) {
                    yield 0;
                }
                yield deleteApplication(app.id()) ? 1 : 0;
            }
            case ApplicationSchemas.TABLE_FORMS -> deleteAppFormRow(app.id(), primaryKey.trim());
            case ApplicationSchemas.TABLE_REPORTS -> deleteAppReportRow(app.id(), primaryKey.trim());
            case ApplicationSchemas.TABLE_RELEASES -> throw readOnlyReleasesException();
            default -> throw new IllegalArgumentException("Unknown application datasource table: " + tableName);
        };
    }

    private static IllegalArgumentException readOnlyReleasesException() {
        return new IllegalArgumentException(
                "Release history tables are read-only; use the Release action or API to record application releases");
    }

    // ==================== Mutation & Validation Helpers ====================

    private ApplicationDefinition validateAndCanonicalize(ApplicationDefinition app) {
        FormDefinition homeForm = formCatalog.find(app.homeFormId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Application '" + app.id() + "' references unknown homeFormId '" + app.homeFormId() + "'"));
        List<String> canonicalFormIds = new ArrayList<>(app.formIds().size());
        for (String fid : app.formIds()) {
            FormDefinition resolved = formCatalog.find(fid)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Application '" + app.id() + "' references unknown form '" + fid + "'"));
            canonicalFormIds.add(resolved.id());
        }
        List<String> canonicalReportIds = new ArrayList<>(app.reportIds().size());
        if (reportCatalog != null) {
            for (String rid : app.reportIds()) {
                ReportDefinition resolved = reportCatalog.find(rid)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "Application '" + app.id() + "' references unknown report '" + rid + "'"));
                canonicalReportIds.add(resolved.id());
            }
        } else {
            canonicalReportIds.addAll(app.reportIds());
        }
        return new ApplicationDefinition(
                app.id(),
                app.name(),
                app.description(),
                app.version(),
                homeForm.id(),
                canonicalFormIds,
                canonicalReportIds,
                app.showNavigation(),
                app.readOnly(),
                app.properties(),
                app.icon(),
                app.versionBumpMode(),
                app.lastReleasedVersion(),
                app.releases(),
                app.createdAt(),
                app.updatedAt(),
                app.group());
    }

    private Map<String, Object> insertApplicationRow(Map<String, Object> values) {
        String id = requireString(values, "id");
        if (catalog.contains(id)) {
            throw new IllegalArgumentException("Application already exists: " + id);
        }
        ApplicationDefinition created;
        if (values.containsKey("definition") && values.get("definition") != null) {
            created = parseApplicationDefinition(values.get("definition"), id).withId(id);
        } else {
            String homeFormId = requireString(values, "homeFormId");
            String name = optString(values, "name");
            String description = optString(values, "description");
            String version = optString(values, "version");
            String versionBumpMode = optString(values, "versionBumpMode");
            List<String> formIds = parseStringList(values.get("formIds"));
            List<String> reportIds = parseStringList(values.get("reportIds"));
            Boolean showNavigation = optBoolean(values, "showNavigation");
            Boolean readOnly = optBoolean(values, "readOnly");
            Map<String, Object> properties = parseJsonMap(values.get("properties"));
            String icon = optString(values, "icon");
            String group = optString(values, "group");
            created = new ApplicationDefinition(
                    id, name, description, version, homeFormId, formIds, reportIds, showNavigation, readOnly,
                    properties, icon, versionBumpMode, null, List.of(), null, null, group);
        }
        return toApplicationHeaderRow(saveApplication(created));
    }

    private void updateApplicationRow(String appId, Map<String, Object> updates) {
        ApplicationDefinition existing = catalog.get(appId);
        if (updates.containsKey("definition") && updates.get("definition") != null) {
            ApplicationDefinition parsed = parseApplicationDefinition(updates.get("definition"), existing.id());
            if (!existing.id().equalsIgnoreCase(parsed.id())) {
                throw new IllegalArgumentException(
                        "Cannot change application id via updateRow ('" + existing.id() + "' -> '" + parsed.id() + "')");
            }
            saveApplication(parsed.withId(existing.id()));
            return;
        }
        String name = updates.containsKey("name") ? optString(updates, "name") : existing.name();
        String description = updates.containsKey("description") ? optString(updates, "description") : existing.description();
        String version = updates.containsKey("version") ? optString(updates, "version") : existing.version();
        String versionBumpMode = updates.containsKey("versionBumpMode")
                ? optString(updates, "versionBumpMode")
                : existing.versionBumpMode();
        String homeFormId = updates.containsKey("homeFormId") ? requireString(updates, "homeFormId") : existing.homeFormId();
        List<String> formIds = updates.containsKey("formIds") ? parseStringList(updates.get("formIds")) : existing.formIds();
        List<String> reportIds = updates.containsKey("reportIds") ? parseStringList(updates.get("reportIds")) : existing.reportIds();
        Boolean showNavigation = updates.containsKey("showNavigation")
                ? optBoolean(updates, "showNavigation")
                : existing.showNavigation();
        Boolean readOnly = updates.containsKey("readOnly")
                ? optBoolean(updates, "readOnly")
                : existing.readOnly();
        Map<String, Object> properties = updates.containsKey("properties")
                ? parseJsonMap(updates.get("properties"))
                : existing.properties();
        String icon = updates.containsKey("icon")
                ? optString(updates, "icon")
                : existing.icon();
        String group = updates.containsKey("group")
                ? optString(updates, "group")
                : existing.group();

        ApplicationDefinition updated = new ApplicationDefinition(
                existing.id(),
                name,
                description,
                version,
                homeFormId,
                formIds,
                reportIds,
                showNavigation,
                readOnly,
                properties,
                icon,
                versionBumpMode,
                existing.lastReleasedVersion(),
                existing.releases(),
                existing.createdAt(),
                Instant.now().toString(),
                group);
        saveApplication(updated);
    }

    private Map<String, Object> insertAppFormRow(String appId, Map<String, Object> values, boolean includeAppId) {
        ApplicationDefinition app = catalog.get(appId);
        String rawFormId = requireString(values, "formId");
        FormDefinition resolvedForm = formCatalog.find(rawFormId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown form: " + rawFormId));

        List<String> mutable = new ArrayList<>(app.effectiveNavigableFormIds());
        boolean alreadyPresent = mutable.stream().anyMatch(f -> f.equalsIgnoreCase(resolvedForm.id()));
        if (alreadyPresent) {
            throw new IllegalArgumentException(
                    "Form '" + resolvedForm.id() + "' is already in application '" + app.id() + "'");
        }

        Integer orderIndex = optOrderIndex(values);
        int targetIdx = orderIndex == null ? mutable.size() : Math.clamp(orderIndex, 0, mutable.size());
        mutable.add(targetIdx, resolvedForm.id());

        Boolean makeHome = optBoolean(values, "isHome");
        String nextHome = Boolean.TRUE.equals(makeHome) ? resolvedForm.id() : app.homeFormId();
        ApplicationDefinition saved = saveApplication(app.withHomeFormId(nextHome).withFormIds(mutable));
        return buildAppFormRow(saved, resolvedForm, targetIdx, includeAppId);
    }

    private int updateAppFormRow(String appId, String formId, Map<String, Object> updates) {
        ApplicationDefinition app = catalog.get(appId);
        List<String> current = new ArrayList<>(app.effectiveNavigableFormIds());
        int currentIdx = -1;
        String matchedFormId = null;
        for (int i = 0; i < current.size(); i++) {
            if (current.get(i).equalsIgnoreCase(formId)) {
                currentIdx = i;
                matchedFormId = current.get(i);
                break;
            }
        }
        if (currentIdx < 0) {
            throw new IllegalArgumentException(
                    "Form '" + formId + "' is not configured in application '" + app.id() + "'");
        }

        String nextHome = app.homeFormId();
        if (updates.containsKey("isHome")) {
            Boolean isHome = optBoolean(updates, "isHome");
            if (Boolean.TRUE.equals(isHome)) {
                nextHome = matchedFormId;
            } else if (Boolean.FALSE.equals(isHome) && matchedFormId.equalsIgnoreCase(app.homeFormId())) {
                throw new IllegalArgumentException(
                        "Cannot unset isHome on current home form '" + matchedFormId
                                + "'; set isHome=true on another form or update homeFormId");
            }
        }

        if (updates.containsKey("orderIndex")) {
            Integer requested = optOrderIndex(updates);
            if (requested != null) {
                current.remove(currentIdx);
                int clamped = Math.clamp(requested, 0, current.size());
                current.add(clamped, matchedFormId);
            }
        }

        saveApplication(app.withHomeFormId(nextHome).withFormIds(current));
        return 1;
    }

    private int deleteAppFormRow(String appId, String formId) {
        ApplicationDefinition app = catalog.get(appId);
        if (app.homeFormId().equalsIgnoreCase(formId)) {
            throw new IllegalArgumentException(
                    "Cannot remove home form '" + app.homeFormId() + "' from application '" + app.id()
                            + "'; update homeFormId first");
        }
        List<String> remaining = app.effectiveNavigableFormIds().stream()
                .filter(f -> !f.equalsIgnoreCase(formId))
                .toList();
        if (remaining.size() == app.effectiveNavigableFormIds().size()) {
            return 0;
        }
        saveApplication(app.withFormIds(remaining));
        return 1;
    }

    private Map<String, Object> insertAppReportRow(String appId, Map<String, Object> values, boolean includeAppId) {
        ApplicationDefinition app = catalog.get(appId);
        String rawReportId = requireString(values, "reportId");
        ReportDefinition resolvedReport = reportCatalog == null
                ? null
                : reportCatalog.find(rawReportId)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown report: " + rawReportId));
        String canonicalId = resolvedReport != null ? resolvedReport.id() : ReportDefinition.normalizeId(rawReportId);

        List<String> mutable = new ArrayList<>(app.effectiveNavigableReportIds());
        boolean alreadyPresent = mutable.stream().anyMatch(r -> r.equalsIgnoreCase(canonicalId));
        if (alreadyPresent) {
            throw new IllegalArgumentException(
                    "Report '" + canonicalId + "' is already in application '" + app.id() + "'");
        }

        Integer orderIndex = optOrderIndex(values);
        int targetIdx = orderIndex == null ? mutable.size() : Math.clamp(orderIndex, 0, mutable.size());
        mutable.add(targetIdx, canonicalId);

        ApplicationDefinition saved = saveApplication(app.withReportIds(mutable));
        return buildAppReportRow(saved, resolvedReport, canonicalId, targetIdx, includeAppId);
    }

    private int updateAppReportRow(String appId, String reportId, Map<String, Object> updates) {
        ApplicationDefinition app = catalog.get(appId);
        List<String> current = new ArrayList<>(app.effectiveNavigableReportIds());
        int currentIdx = -1;
        String matchedReportId = null;
        for (int i = 0; i < current.size(); i++) {
            if (current.get(i).equalsIgnoreCase(reportId)) {
                currentIdx = i;
                matchedReportId = current.get(i);
                break;
            }
        }
        if (currentIdx < 0) {
            throw new IllegalArgumentException(
                    "Report '" + reportId + "' is not configured in application '" + app.id() + "'");
        }

        if (updates.containsKey("orderIndex")) {
            Integer requested = optOrderIndex(updates);
            if (requested != null) {
                current.remove(currentIdx);
                int clamped = Math.clamp(requested, 0, current.size());
                current.add(clamped, matchedReportId);
            }
        }

        saveApplication(app.withReportIds(current));
        return 1;
    }

    private int deleteAppReportRow(String appId, String reportId) {
        ApplicationDefinition app = catalog.get(appId);
        List<String> remaining = app.effectiveNavigableReportIds().stream()
                .filter(r -> !r.equalsIgnoreCase(reportId))
                .toList();
        if (remaining.size() == app.effectiveNavigableReportIds().size()) {
            return 0;
        }
        saveApplication(app.withReportIds(remaining));
        return 1;
    }

    // ==================== Row Mappers ====================

    private Map<String, Object> toApplicationHeaderRow(ApplicationDefinition app) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", app.id());
        row.put("name", app.name());
        row.put("description", app.description());
        row.put("group", app.group());
        row.put("version", app.version());
        row.put("versionBumpMode", app.effectiveVersionBumpMode());
        row.put("lastReleasedVersion", app.lastReleasedVersion());
        row.put("releaseCount", app.releases().size());
        row.put("homeFormId", app.homeFormId());
        row.put("formIds", app.formIds());
        row.put("reportIds", app.reportIds());
        row.put("showNavigation", app.isShowNavigation());
        row.put("readOnly", app.isReadOnly());
        String encodedDs = org.reldb.datasheet.util.UrlPathSupport.encodePathSegment(datasheetId);
        String encodedApp = org.reldb.datasheet.util.UrlPathSupport.encodePathSegment(app.id());
        row.put("launchPath", "/datasheets/" + encodedDs + "/apps/" + encodedApp);
        row.put("uri", SiteUri.forApp(siteId, datasheetId, app.id()).toString());
        row.put("properties", app.properties().isEmpty() ? null : app.properties());
        row.put("icon", app.icon());
        row.put("iconUrl", app.hasIcon()
                ? "/datasheets/" + encodedDs + "/api/v1/applications/" + encodedApp + "/icon?v=" + ApplicationIconSupport.shortHash(app.icon())
                : null);
        row.put("createdAt", app.createdAt());
        row.put("updatedAt", app.updatedAt());
        Map<String, Object> definitionMap = JsonSupport.MAPPER.convertValue(app, new TypeReference<>() {});
        row.put("definition", definitionMap);
        return row;
    }

    private List<Map<String, Object>> loadAllApplicationFormRows() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ApplicationDefinition app : catalog.listApplications()) {
            List<String> navIds = app.effectiveNavigableFormIds();
            for (int i = 0; i < navIds.size(); i++) {
                String fid = navIds.get(i);
                FormDefinition form = formCatalog.find(fid).orElse(null);
                out.add(buildAppFormRow(app, form, i, true));
            }
        }
        return out;
    }

    private List<Map<String, Object>> toPerAppFormRows(ApplicationDefinition app) {
        List<String> navIds = app.effectiveNavigableFormIds();
        List<Map<String, Object>> out = new ArrayList<>(navIds.size());
        for (int i = 0; i < navIds.size(); i++) {
            String fid = navIds.get(i);
            FormDefinition form = formCatalog.find(fid).orElse(null);
            out.add(buildAppFormRow(app, form, i, false));
        }
        return out;
    }

    private static Map<String, Object> buildAppFormRow(
            ApplicationDefinition app,
            FormDefinition form,
            int orderIndex,
            boolean includeAppId) {
        String formId = form != null ? form.id() : app.effectiveNavigableFormIds().get(orderIndex);
        Map<String, Object> row = new LinkedHashMap<>();
        if (includeAppId) {
            row.put("appFormKey", app.id() + ":" + formId);
            row.put("applicationId", app.id());
        }
        row.put("formId", formId);
        row.put("orderIndex", orderIndex);
        row.put("isHome", formId.equalsIgnoreCase(app.homeFormId()));
        if (!includeAppId) {
            row.put("title", form != null ? form.title() : null);
            row.put("datasourceId", form != null ? form.datasourceId() : null);
            row.put("tableName", form != null ? form.tableName() : null);
            row.put("readOnly", form != null ? form.isReadOnly() : null);
        }
        return row;
    }

    private List<Map<String, Object>> loadAllApplicationReportRows() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ApplicationDefinition app : catalog.listApplications()) {
            List<String> navIds = app.effectiveNavigableReportIds();
            for (int i = 0; i < navIds.size(); i++) {
                String rid = navIds.get(i);
                ReportDefinition report = reportCatalog == null ? null : reportCatalog.find(rid).orElse(null);
                out.add(buildAppReportRow(app, report, rid, i, true));
            }
        }
        return out;
    }

    private List<Map<String, Object>> toPerAppReportRows(ApplicationDefinition app) {
        List<String> navIds = app.effectiveNavigableReportIds();
        List<Map<String, Object>> out = new ArrayList<>(navIds.size());
        for (int i = 0; i < navIds.size(); i++) {
            String rid = navIds.get(i);
            ReportDefinition report = reportCatalog == null ? null : reportCatalog.find(rid).orElse(null);
            out.add(buildAppReportRow(app, report, rid, i, false));
        }
        return out;
    }

    private static Map<String, Object> buildAppReportRow(
            ApplicationDefinition app,
            ReportDefinition report,
            String fallbackId,
            int orderIndex,
            boolean includeAppId) {
        String reportId = report != null ? report.id() : fallbackId;
        Map<String, Object> row = new LinkedHashMap<>();
        if (includeAppId) {
            row.put("appReportKey", app.id() + ":" + reportId);
            row.put("applicationId", app.id());
        }
        row.put("reportId", reportId);
        row.put("orderIndex", orderIndex);
        if (!includeAppId) {
            row.put("title", report != null ? report.title() : null);
            row.put("datasourceId", report != null ? report.datasourceId() : null);
            row.put("tableName", report != null ? report.tableName() : null);
            row.put("chartCount", report != null ? report.charts().size() : 0);
        }
        return row;
    }

    private List<Map<String, Object>> loadAllApplicationReleaseRows() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ApplicationDefinition app : catalog.listApplications()) {
            List<ApplicationRelease> rels = app.releases();
            for (int i = 0; i < rels.size(); i++) {
                out.add(buildAppReleaseRow(app, rels.get(i), i + 1, true));
            }
        }
        return out;
    }

    private List<Map<String, Object>> toPerAppReleaseRows(ApplicationDefinition app) {
        List<ApplicationRelease> rels = app.releases();
        List<Map<String, Object>> out = new ArrayList<>(rels.size());
        for (int i = 0; i < rels.size(); i++) {
            out.add(buildAppReleaseRow(app, rels.get(i), i + 1, false));
        }
        return out;
    }

    private static Map<String, Object> buildAppReleaseRow(
            ApplicationDefinition app,
            ApplicationRelease rel,
            int releaseNumber,
            boolean includeAppId) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (includeAppId) {
            row.put("releaseKey", app.id() + ":" + releaseNumber);
            row.put("applicationId", app.id());
        }
        row.put("releaseNumber", releaseNumber);
        row.put("version", rel.version());
        row.put("releasedAt", rel.releasedAt());
        row.put("channel", rel.channel());
        row.put("target", rel.target());
        row.put("notes", rel.notes());
        return row;
    }

    // ==================== URI & Datasource Key Parsing ====================

    private static Optional<String> extractFormIdFromUri(String rawUri) {
        if (rawUri == null || rawUri.isBlank() || rawUri.contains("{{")) {
            return Optional.empty();
        }
        try {
            SiteUri parsed = SiteUri.parse(rawUri);
            if (parsed.isFormUri() && parsed.getFormId() != null) {
                return Optional.of(FormDefinition.normalizeId(parsed.getFormId()));
            }
        } catch (Exception ignored) {
        }
        return Optional.empty();
    }

    private static Optional<String> extractReportIdFromUri(String rawUri) {
        if (rawUri == null || rawUri.isBlank() || rawUri.contains("{{")) {
            return Optional.empty();
        }
        try {
            SiteUri parsed = SiteUri.parse(rawUri);
            if (parsed.isReportUri() && parsed.getReportId() != null) {
                return Optional.of(ReportDefinition.normalizeId(parsed.getReportId()));
            }
        } catch (Exception ignored) {
        }
        return Optional.empty();
    }

    private static boolean isCatalogDatasource(String datasourceId) {
        return datasourceId != null
                && ApplicationSchemas.APPLICATIONS_DATASOURCE_ID.equalsIgnoreCase(datasourceId.trim());
    }

    private static String requireAppIdFromDs(String datasourceId) {
        if (datasourceId == null || !datasourceId.trim().toLowerCase(Locale.ROOT).startsWith(ApplicationSchemas.APP_PREFIX)) {
            throw new IllegalArgumentException("Unsupported application datasource id: " + datasourceId);
        }
        String appId = ApplicationDefinition.normalizeId(datasourceId);
        if (appId.isBlank()) {
            throw new IllegalArgumentException("Application datasource id must include an application id: " + datasourceId);
        }
        return appId;
    }

    private record AppChildKey(String appId, String childId) {
    }

    private static AppChildKey parseAppChildKey(String rawKey, String keyName, String childLabel) {
        int sep = rawKey.lastIndexOf(':');
        if (sep <= 0 || sep >= rawKey.length() - 1) {
            throw new IllegalArgumentException(
                    "Invalid " + keyName + " '" + rawKey + "' (expected <applicationId>:<" + childLabel + ">)");
        }
        String appId = rawKey.substring(0, sep).trim();
        String childId = rawKey.substring(sep + 1).trim();
        return new AppChildKey(appId, childId);
    }

    // ==================== Pagination, Filter & Sort ====================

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
        List<Map<String, Object>> filtered = sourceRows;
        String effectiveFilter = filter;
        if (filter != null && !filter.isBlank() && (filterColumn == null || filterColumn.isBlank())) {
            String needle = filter.trim().toLowerCase(Locale.ROOT);
            filtered = sourceRows.stream()
                    .filter(row -> matchesRowExcludingBlobIcon(row, needle))
                    .toList();
            effectiveFilter = null;
        }
        QueryResult res = InMemoryGridQueryEngine.queryRows(
                columns, filtered, limit, offset, rawCursor, sortBy, sortDir, effectiveFilter, filterColumn, includeTotal).result();
        if (effectiveFilter == null && filter != null && !filter.isBlank() && res.getPageInfo() != null) {
            QueryResult.PageInfo pi = res.getPageInfo();
            return new QueryResult(res.getColumns(), res.getRows(),
                    new QueryResult.PageInfo(pi.limit(), pi.hasMore(), pi.hasPrev(),
                            pi.nextCursor(), pi.prevCursor(), pi.totalCount(), pi.totalCountEstimated(),
                            pi.sortBy(), pi.sortDir(), filter.trim()));
        }
        return res;
    }

    private static boolean matchesRowExcludingBlobIcon(Map<String, Object> row, String needle) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            String k = entry.getKey();
            if ("icon".equalsIgnoreCase(k) || "definition".equalsIgnoreCase(k)) {
                continue;
            }
            Object val = entry.getValue();
            if (val != null && String.valueOf(val).toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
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

    private static Integer optOrderIndex(Map<String, Object> map) {
        if (!map.containsKey("orderIndex") || map.get("orderIndex") == null) {
            return null;
        }
        Object raw = map.get("orderIndex");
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
            throw new IllegalArgumentException("Invalid integer for 'orderIndex': " + raw, e);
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

    private static ApplicationDefinition parseApplicationDefinition(Object raw, String fallbackId) {
        if (raw instanceof ApplicationDefinition def) {
            return def;
        }
        try {
            if (raw instanceof String text) {
                Map<String, Object> map = JsonSupport.MAPPER.readValue(text, new TypeReference<>() {});
                map.putIfAbsent("id", fallbackId);
                return JsonSupport.MAPPER.convertValue(map, ApplicationDefinition.class);
            }
            if (raw instanceof Map<?, ?> rawMap) {
                Map<String, Object> copy = new LinkedHashMap<>();
                rawMap.forEach((k, v) -> copy.put(String.valueOf(k), v));
                copy.putIfAbsent("id", fallbackId);
                return JsonSupport.MAPPER.convertValue(copy, ApplicationDefinition.class);
            }
            return JsonSupport.MAPPER.convertValue(raw, ApplicationDefinition.class);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid application definition payload: " + e.getMessage(), e);
        }
    }

    private static List<String> parseStringList(Object raw) {
        if (raw == null) {
            return List.of();
        }
        try {
            if (raw instanceof String text) {
                String trimmed = text.trim();
                if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) {
                    return List.of();
                }
                if (trimmed.startsWith("[")) {
                    return JsonSupport.MAPPER.readValue(trimmed, new TypeReference<>() {});
                }
                List<String> out = new ArrayList<>();
                for (String part : trimmed.split(",")) {
                    if (!part.isBlank()) {
                        out.add(part.trim());
                    }
                }
                return out;
            }
            if (raw instanceof List<?> list) {
                List<String> out = new ArrayList<>(list.size());
                for (Object item : list) {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        out.add(String.valueOf(item).trim());
                    }
                }
                return out;
            }
            return JsonSupport.MAPPER.convertValue(raw, new TypeReference<>() {});
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid string array payload: " + e.getMessage(), e);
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
}
