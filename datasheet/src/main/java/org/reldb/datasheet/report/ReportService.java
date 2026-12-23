package org.reldb.datasheet.report;

import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.util.InMemoryGridQueryEngine;
import org.reldb.datasheet.sdk.CellUri;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Core service managing {@link ReportDefinition} lifecycles, automatic report generation,
 * datasource/view reference cascading, and the virtual {@code reports} / {@code report:<id>}
 * grid datasources for programmatic query and modification.
 */
@Slf4j
@RequiredArgsConstructor
public class ReportService {

    private final String cellId;
    private final ReportCatalog catalog;
    @Setter
    private volatile String datasheetId = "default";
    @Setter
    private volatile DataProviderRegistry providerRegistry;
    @Setter
    private volatile BiConsumer<String, String> onReportRenamed;
    @Setter
    private volatile Consumer<String> onReportDeleted;
    @Setter
    private volatile CodeWorkspaceManager codeWorkspaceManager;

    // ==================== Lifecycle & CRUD ====================

    public synchronized ReportDefinition saveReport(ReportDefinition report) {
        if (report == null) {
            throw new IllegalArgumentException("Report definition must not be null");
        }
        validateUniqueIds(report);
        Optional<ReportDefinition> existing = catalog.find(report.id());
        String createdAt = existing.map(ReportDefinition::createdAt).orElse(report.createdAt());
        ReportDefinition normalized = new ReportDefinition(
                report.id(),
                report.title(),
                report.subtitle(),
                report.description(),
                report.datasourceId(),
                report.tableName(),
                report.viewParameters(),
                report.filter(),
                report.pageSetup(),
                report.header(),
                report.footer(),
                report.columns(),
                report.breakpoints(),
                report.sections(),
                report.charts(),
                report.summaryBar(),
                report.properties(),
                createdAt,
                Instant.now().toString(),
                report.group(),
                report.codeBehind(),
                report.definitionMode(),
                report.gridLayout());
        normalized = repackageLiveCodeBehindIfNeeded(existing.orElse(null), normalized);
        return catalog.register(normalized);
    }

    private ReportDefinition repackageLiveCodeBehindIfNeeded(ReportDefinition previous, ReportDefinition incoming) {
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        ReportCodeBehindConfig cb = incoming.codeBehind();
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
        List<ReportDefinition> samePluginOthers = catalog.listReports().stream()
                .filter(other -> !other.id().equalsIgnoreCase(incoming.id()))
                .filter(other -> other.codeBehind() != null
                        && cb.pluginName().equalsIgnoreCase(other.codeBehind().pluginName())
                        && (other.codeBehind().gitRepo() == null || "code".equalsIgnoreCase(other.codeBehind().gitRepo())))
                .toList();
        boolean conflictGroup = samePluginOthers.stream()
                .anyMatch(other -> !Objects.equals(other.group(), incoming.group()));
        if (conflictGroup) {
            log.warn("Skipping automatic repackaging of shared report plugin '{}' for report '{}' (group='{}') because another report uses it in a different group",
                    cb.pluginName(), incoming.id(), incoming.group());
            return incoming;
        }
        Optional<String> movedPath = cwm.repackageComponentForGroup("REPORT", cb.pluginName(), cb.sourcePath(), incoming.group());
        if (movedPath.isPresent() && !movedPath.get().equals(cb.sourcePath())) {
            String nextPath = movedPath.get();
            for (ReportDefinition other : samePluginOthers) {
                catalog.register(other.withCodeBehind(other.codeBehind().withSourcePath(nextPath)));
            }
            return incoming.withCodeBehind(cb.withSourcePath(nextPath));
        }
        return incoming;
    }

    public synchronized void saveReports(List<ReportDefinition> reports) {
        if (reports == null || reports.isEmpty()) {
            return;
        }
        Map<String, ReportDefinition> seen = new LinkedHashMap<>();
        List<ReportDefinition> normalized = new ArrayList<>(reports.size());
        String now = Instant.now().toString();
        for (ReportDefinition r : reports) {
            if (r == null) {
                throw new IllegalArgumentException("Reports list must not contain null entries");
            }
            validateUniqueIds(r);
            String key = r.id().toLowerCase(Locale.ROOT);
            if (seen.containsKey(key)) {
                throw new IllegalArgumentException("Duplicate report id in batch: " + r.id());
            }
            Optional<ReportDefinition> existing = catalog.find(r.id());
            String createdAt = existing.map(ReportDefinition::createdAt).orElse(r.createdAt());
            ReportDefinition norm = new ReportDefinition(
                    r.id(), r.title(), r.subtitle(), r.description(), r.datasourceId(), r.tableName(),
                    r.viewParameters(), r.filter(), r.pageSetup(), r.header(), r.footer(),
                    r.columns(), r.breakpoints(), r.sections(), r.charts(), r.summaryBar(),
                    r.properties(), createdAt, now, r.group(), r.codeBehind(),
                    r.definitionMode(), r.gridLayout());
            seen.put(key, norm);
            normalized.add(norm);
        }
        for (ReportDefinition norm : normalized) {
            catalog.register(norm);
        }
    }

    public ReportDefinition getReport(String reportId) {
        return catalog.get(reportId);
    }

    public Optional<ReportDefinition> findReport(String reportId) {
        return catalog.find(reportId);
    }

    public List<ReportDefinition> listReports() {
        return catalog.listReports();
    }

    public synchronized boolean deleteReport(String reportId) {
        Optional<ReportDefinition> existingOpt = catalog.find(reportId);
        if (existingOpt.isEmpty()) {
            return false;
        }
        String removedId = existingOpt.get().id();
        boolean removed = catalog.unregister(removedId);
        if (removed && onReportDeleted != null) {
            onReportDeleted.accept(removedId);
        }
        return removed;
    }

    public synchronized ReportDefinition renameReport(String oldId, String newId) {
        ReportDefinition existing = catalog.get(oldId);
        ReportDefinition renamed = existing.withId(newId);
        if (existing.id().equals(renamed.id())) {
            return existing;
        }
        if (!existing.id().equalsIgnoreCase(renamed.id()) && catalog.contains(renamed.id())) {
            throw new IllegalArgumentException("Report already exists: " + renamed.id());
        }
        catalog.unregister(existing.id());
        ReportDefinition registered = catalog.register(renamed);
        if (onReportRenamed != null) {
            onReportRenamed.accept(existing.id(), registered.id());
        }
        return registered;
    }

    public synchronized ReportDefinition duplicateReport(String sourceId, String newId, String newTitle) {
        ReportDefinition existing = catalog.get(sourceId);
        String cleanNewId = ReportDefinition.normalizeId(newId);
        if (cleanNewId.isBlank()) {
            throw new IllegalArgumentException("New report id must not be blank");
        }
        if (catalog.contains(cleanNewId)) {
            throw new IllegalArgumentException("Report already exists: " + cleanNewId);
        }
        String effectiveTitle = (newTitle == null || newTitle.isBlank())
                ? existing.title() + " (Copy)"
                : newTitle.trim();
        String now = Instant.now().toString();
        ReportDefinition copy = new ReportDefinition(
                cleanNewId,
                effectiveTitle,
                existing.subtitle(),
                existing.description(),
                existing.datasourceId(),
                existing.tableName(),
                existing.viewParameters(),
                existing.filter(),
                existing.pageSetup(),
                existing.header(),
                existing.footer(),
                existing.columns(),
                existing.breakpoints(),
                existing.sections(),
                existing.charts(),
                existing.summaryBar(),
                existing.properties(),
                now,
                now,
                existing.group(),
                existing.codeBehind(),
                existing.definitionMode(),
                existing.gridLayout());
        return saveReport(copy);
    }

    public synchronized ReportDefinition generateReportFromTable(
            String reportId,
            String title,
            String datasourceId,
            String tableName,
            String requestedGroupField,
            boolean includeCharts,
            boolean save) {
        if (datasourceId == null || datasourceId.isBlank() || tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("datasourceId and tableName are required to generate a report");
        }
        String ds = datasourceId.trim();
        String tbl = tableName.trim();
        String normId = (reportId == null || reportId.isBlank())
                ? sanitizeId(tbl + "-summary")
                : ReportDefinition.normalizeId(reportId);
        String effectiveTitle = (title == null || title.isBlank())
                ? tbl + " Summary Report"
                : title.trim();

        TableMetadata schema = null;
        if (providerRegistry != null) {
            try {
                schema = providerRegistry.resolve(ds).inspectTable(ds, tbl);
            } catch (Exception ignored) {
            }
        }

        List<ReportColumn> columns = new ArrayList<>();
        String categoryCol = null;
        List<String> numericCols = new ArrayList<>();
        if (schema != null) {
            for (ColumnMetadata col : schema.columns()) {
                ReportValueFormat fmt = inferValueFormat(col);
                ReportAggregateType agg = inferAggregate(col, fmt);
                String align = (fmt == ReportValueFormat.INTEGER || fmt == ReportValueFormat.DECIMAL || fmt == ReportValueFormat.CURRENCY)
                        ? "RIGHT"
                        : (fmt == ReportValueFormat.BOOLEAN ? "CENTER" : "LEFT");
                columns.add(new ReportColumn(
                        col.name(),
                        prettifyLabel(col.name()),
                        null,
                        fmt,
                        "$",
                        fmt == ReportValueFormat.CURRENCY || fmt == ReportValueFormat.DECIMAL ? 2 : null,
                        align,
                        null,
                        Boolean.TRUE,
                        "NONE",
                        null,
                        agg));
                if ((fmt == ReportValueFormat.INTEGER || fmt == ReportValueFormat.DECIMAL || fmt == ReportValueFormat.CURRENCY)
                        && !col.primaryKey()) {
                    numericCols.add(col.name());
                } else if (categoryCol == null && !col.primaryKey()
                        && (col.datasheetType() == DatasheetType.STRING || col.datasheetType() == DatasheetType.TEXT)) {
                    categoryCol = col.name();
                }
            }
        }

        String groupField = (requestedGroupField != null && !requestedGroupField.isBlank())
                ? requestedGroupField.trim()
                : categoryCol;

        List<ReportBreakpoint> breakpoints = new ArrayList<>();
        if (groupField != null && !groupField.isBlank()) {
            List<ReportSummaryMetric> bpMetrics = new ArrayList<>();
            if (!numericCols.isEmpty()) {
                String primaryNum = numericCols.getFirst();
                bpMetrics.add(new ReportSummaryMetric(
                        "bp-sum", "Total " + prettifyLabel(primaryNum), primaryNum,
                        ReportAggregateType.SUM, inferFormatByName(primaryNum), "$", 2, null, null, null));
            }
            breakpoints.add(new ReportBreakpoint(
                    "bp-" + sanitizeId(groupField),
                    groupField,
                    prettifyLabel(groupField),
                    "ASC",
                    Boolean.TRUE,
                    "{{label}}: {{value}} ({{count}} records)",
                    Boolean.TRUE,
                    "Subtotal — {{value}}",
                    Boolean.FALSE,
                    Boolean.FALSE,
                    Boolean.TRUE,
                    Boolean.FALSE,
                    bpMetrics,
                    null));
        }

        List<ReportSummaryMetric> kpis = new ArrayList<>();
        kpis.add(new ReportSummaryMetric(
                "kpi-count", "Records", null, ReportAggregateType.COUNT,
                ReportValueFormat.INTEGER, "$", 0, null, null, "#1d4ed8"));
        for (int i = 0; i < Math.min(3, numericCols.size()); i++) {
            String field = numericCols.get(i);
            ReportValueFormat fmt = inferFormatByName(field);
            kpis.add(new ReportSummaryMetric(
                    "kpi-" + i,
                    "Total " + prettifyLabel(field),
                    field,
                    ReportAggregateType.SUM,
                    fmt,
                    "$",
                    fmt == ReportValueFormat.INTEGER ? 0 : 2,
                    null,
                    null,
                    null));
        }

        List<ReportChart> charts = new ArrayList<>();
        if (includeCharts && !numericCols.isEmpty() && groupField != null) {
            String primaryVal = numericCols.getFirst();
            charts.add(new ReportChart(
                    "chart-bar",
                    prettifyLabel(primaryVal) + " by " + prettifyLabel(groupField),
                    "2D Category Breakdown",
                    ReportChartType.BAR,
                    null, null, null,
                    groupField, null, List.of(primaryVal), null, ReportAggregateType.SUM,
                    prettifyLabel(groupField), prettifyLabel(primaryVal), null,
                    680, 360, Boolean.TRUE, Boolean.TRUE, List.of(), 24.0, 36.0, Map.of()));
            if (numericCols.size() >= 2) {
                charts.add(new ReportChart(
                        "chart-3d",
                        "3D " + prettifyLabel(primaryVal) + " Overview",
                        "3D Perspective Comparison",
                        ReportChartType.BAR_3D,
                        null, null, null,
                        groupField, null, List.of(primaryVal, numericCols.get(1)), null, ReportAggregateType.SUM,
                        prettifyLabel(groupField), prettifyLabel(primaryVal), "Metric",
                        680, 380, Boolean.TRUE, Boolean.FALSE, List.of(), 26.0, 38.0, Map.of()));
            }
        }

        List<ReportSection> sections = new ArrayList<>();
        sections.add(new ReportSection(
                "sec-banner", ReportSectionType.TITLE_BANNER, ReportSectionPlacement.REPORT_HEADER,
                effectiveTitle, "Generated from " + ds + " / " + tbl, null,
                null, null, null, null, List.of(), List.of(), List.of(),
                Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Map.of()));
        sections.add(new ReportSection(
                "sec-kpis", ReportSectionType.KPI_SUMMARY_BAR, ReportSectionPlacement.BODY,
                "Executive Overview", null, null,
                null, null, null, null, List.of(), kpis, List.of(),
                Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Map.of()));
        if (!charts.isEmpty()) {
            sections.add(new ReportSection(
                    "sec-charts", ReportSectionType.CHART, ReportSectionPlacement.BODY,
                    "Visual Analytics", null, null,
                    null, null, null, null,
                    charts.stream().map(ReportChart::id).toList(),
                    List.of(), List.of(), Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Map.of()));
        }
        sections.add(new ReportSection(
                "sec-details", ReportSectionType.DETAIL_TABLE, ReportSectionPlacement.BODY,
                "Detailed Records", null, null,
                null, null, null, null, List.of(), List.of(), List.of(),
                Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Map.of()));

        ReportSummaryBar summaryBar = new ReportSummaryBar(
                Boolean.TRUE, "Grand Totals", "BOTTOM", Boolean.TRUE, kpis, null);

        String now = Instant.now().toString();
        ReportDefinition def = new ReportDefinition(
                normId,
                effectiveTitle,
                "Source: " + ds + " / " + tbl,
                "Auto-generated summary report for " + ds + "." + tbl,
                ds,
                tbl,
                Map.of(),
                null,
                ReportPageSetup.defaults(),
                ReportBand.defaultHeader(),
                ReportBand.defaultFooter(),
                columns,
                breakpoints,
                sections,
                charts,
                summaryBar,
                Map.of(),
                now,
                now);
        return save ? saveReport(def) : def;
    }

    // ==================== Datasource / View Reference Cascading ====================

    public synchronized int renameGitRepoReferences(String oldRepo, String newRepo) {
        if (oldRepo == null || oldRepo.isBlank() || newRepo == null || newRepo.isBlank()) {
            return 0;
        }
        int updated = 0;
        for (ReportDefinition r : catalog.listReports()) {
            ReportCodeBehindConfig cb = r.codeBehind();
            if (cb != null && cb.gitRepo() != null && cb.gitRepo().equalsIgnoreCase(oldRepo.trim())) {
                catalog.register(r.withCodeBehind(cb.withGitRepo(newRepo.trim())));
                updated++;
            }
        }
        return updated;
    }

    public synchronized int renameDatasourceReferences(String oldDsId, String newDsId) {
        if (oldDsId == null || oldDsId.isBlank() || newDsId == null || newDsId.isBlank()) {
            return 0;
        }
        return renameReferences(false, oldDsId.trim(), newDsId.trim());
    }

    public synchronized int renameViewReferences(String oldViewName, String newViewName) {
        if (oldViewName == null || oldViewName.isBlank() || newViewName == null || newViewName.isBlank()) {
            return 0;
        }
        return renameReferences(true, oldViewName.trim(), newViewName.trim());
    }

    private int renameReferences(boolean isView, String oldTarget, String newTarget) {
        int updatedCount = 0;
        for (ReportDefinition r : catalog.listReports()) {
            boolean changed = false;
            String nextDs = r.datasourceId();
            String nextTbl = r.tableName();
            if (isView) {
                if ("views".equalsIgnoreCase(nextDs) && oldTarget.equalsIgnoreCase(nextTbl)) {
                    nextTbl = newTarget;
                    changed = true;
                }
            } else if (oldTarget.equalsIgnoreCase(nextDs)) {
                nextDs = newTarget;
                changed = true;
            }

            List<ReportSection> nextSections = new ArrayList<>(r.sections().size());
            for (ReportSection sec : r.sections()) {
                String sDs = sec.datasourceId();
                String sTbl = sec.tableName();
                boolean secChanged = false;
                if (isView) {
                    if ("views".equalsIgnoreCase(sDs) && oldTarget.equalsIgnoreCase(sTbl)) {
                        sTbl = newTarget;
                        secChanged = true;
                    }
                } else if (oldTarget.equalsIgnoreCase(sDs)) {
                    sDs = newTarget;
                    secChanged = true;
                }
                if (secChanged) {
                    changed = true;
                    nextSections.add(sec.withTarget(sDs, sTbl));
                } else {
                    nextSections.add(sec);
                }
            }

            List<ReportChart> nextCharts = new ArrayList<>(r.charts().size());
            for (ReportChart ch : r.charts()) {
                String cDs = ch.datasourceId();
                String cTbl = ch.tableName();
                boolean chChanged = false;
                if (isView) {
                    if ("views".equalsIgnoreCase(cDs) && oldTarget.equalsIgnoreCase(cTbl)) {
                        cTbl = newTarget;
                        chChanged = true;
                    }
                } else if (oldTarget.equalsIgnoreCase(cDs)) {
                    cDs = newTarget;
                    chChanged = true;
                }
                if (chChanged) {
                    changed = true;
                    nextCharts.add(ch.withTarget(cDs, cTbl));
                } else {
                    nextCharts.add(ch);
                }
            }

            if (changed) {
                catalog.register(new ReportDefinition(
                        r.id(), r.title(), r.subtitle(), r.description(), nextDs, nextTbl,
                        r.viewParameters(), r.filter(), r.pageSetup(), r.header(), r.footer(),
                        r.columns(), r.breakpoints(), nextSections, nextCharts, r.summaryBar(),
                        r.properties(), r.createdAt(), Instant.now().toString(), r.group(), r.codeBehind(),
                        r.definitionMode(), r.gridLayout()));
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

        for (ReportDefinition r : catalog.listReports()) {
            boolean changed = false;
            String nextDs = r.datasourceId();
            String nextTbl = r.tableName();
            if (nextDs != null && nextDs.equalsIgnoreCase(src)) {
                String mapped = nextTbl == null ? null : migratedTableMapLower.get(nextTbl.trim().toLowerCase(Locale.ROOT));
                if (wholeDatabase || mapped != null) {
                    nextDs = tgt;
                    if (mapped != null) {
                        nextTbl = mapped;
                    }
                    changed = true;
                }
            }

            List<ReportSection> nextSections = new ArrayList<>(r.sections().size());
            for (ReportSection sec : r.sections()) {
                if (sec.datasourceId() != null && sec.datasourceId().equalsIgnoreCase(src)) {
                    String mapped = sec.tableName() == null ? null
                            : migratedTableMapLower.get(sec.tableName().trim().toLowerCase(Locale.ROOT));
                    if (wholeDatabase || mapped != null) {
                        changed = true;
                        nextSections.add(sec.withTarget(tgt, mapped != null ? mapped : sec.tableName()));
                        continue;
                    }
                }
                nextSections.add(sec);
            }

            List<ReportChart> nextCharts = new ArrayList<>(r.charts().size());
            for (ReportChart ch : r.charts()) {
                if (ch.datasourceId() != null && ch.datasourceId().equalsIgnoreCase(src)) {
                    String mapped = ch.tableName() == null ? null
                            : migratedTableMapLower.get(ch.tableName().trim().toLowerCase(Locale.ROOT));
                    if (wholeDatabase || mapped != null) {
                        changed = true;
                        nextCharts.add(ch.withTarget(tgt, mapped != null ? mapped : ch.tableName()));
                        continue;
                    }
                }
                nextCharts.add(ch);
            }

            if (changed) {
                catalog.register(new ReportDefinition(
                        r.id(), r.title(), r.subtitle(), r.description(), nextDs, nextTbl,
                        r.viewParameters(), r.filter(), r.pageSetup(), r.header(), r.footer(),
                        r.columns(), r.breakpoints(), nextSections, nextCharts, r.summaryBar(),
                        r.properties(), r.createdAt(), Instant.now().toString(), r.group(), r.codeBehind(),
                        r.definitionMode(), r.gridLayout()));
                updatedCount++;
            }
        }
        return updatedCount;
    }

    // ==================== GridDataProvider Datasource Surface ====================

    public boolean supportsDatasource(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            return false;
        }
        String trimmed = datasourceId.trim();
        if (ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(trimmed)) {
            return true;
        }
        if (trimmed.toLowerCase(Locale.ROOT).startsWith(ReportSchemas.REPORT_PREFIX)) {
            String bare = ReportDefinition.normalizeId(trimmed);
            return catalog.contains(bare);
        }
        return false;
    }

    public String canonicalizeDatasourceId(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            return "";
        }
        String trimmed = datasourceId.trim();
        if (ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(trimmed)) {
            return ReportSchemas.REPORTS_DATASOURCE_ID;
        }
        if (trimmed.toLowerCase(Locale.ROOT).startsWith(ReportSchemas.REPORT_PREFIX)) {
            return catalog.find(trimmed)
                    .map(ReportDefinition::fullDatasourceId)
                    .orElse(ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(trimmed));
        }
        return trimmed;
    }

    public List<String> listTables(String datasourceId) {
        if (isCatalogDatasource(datasourceId)) {
            return ReportSchemas.catalogTables();
        }
        catalog.get(requireReportIdFromDs(datasourceId));
        return ReportSchemas.perReportTables();
    }

    public TableMetadata inspectTable(String datasourceId, String tableName) {
        if (isCatalogDatasource(datasourceId)) {
            return ReportSchemas.schemaForCatalog(tableName);
        }
        ReportDefinition report = catalog.get(requireReportIdFromDs(datasourceId));
        return ReportSchemas.schemaForReport(report.id(), tableName);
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
            String canonicalTable = ReportSchemas.canonicalizeCatalogTable(tableName);
            allRows = switch (canonicalTable) {
                case ReportSchemas.TABLE_REPORTS -> catalog.listReports().stream().map(this::toReportHeaderRow).toList();
                case ReportSchemas.TABLE_REPORT_COLUMNS -> loadAllColumnRows();
                case ReportSchemas.TABLE_REPORT_BREAKPOINTS -> loadAllBreakpointRows();
                case ReportSchemas.TABLE_REPORT_SECTIONS -> loadAllSectionRows();
                case ReportSchemas.TABLE_REPORT_CHARTS -> loadAllChartRows();
                default -> throw new IllegalArgumentException("Unknown reports datasource table: " + tableName);
            };
        } else {
            ReportDefinition report = catalog.get(requireReportIdFromDs(datasourceId));
            String canonicalTable = ReportSchemas.canonicalizePerReportTable(tableName);
            allRows = switch (canonicalTable) {
                case ReportSchemas.TABLE_REPORT -> List.of(toReportHeaderRow(report));
                case ReportSchemas.TABLE_COLUMNS -> toPerReportColumnRows(report);
                case ReportSchemas.TABLE_BREAKPOINTS -> toPerReportBreakpointRows(report);
                case ReportSchemas.TABLE_SECTIONS -> toPerReportSectionRows(report);
                case ReportSchemas.TABLE_CHARTS -> toPerReportChartRows(report);
                default -> throw new IllegalArgumentException("Unknown report datasource table: " + tableName);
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
            String canonical = ReportSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonical) {
                case ReportSchemas.TABLE_REPORTS -> catalog.find(pk).map(this::toReportHeaderRow);
                case ReportSchemas.TABLE_REPORT_COLUMNS -> {
                    CompositeKey k = parseCompositeKeyOrNull(pk);
                    if (k == null) yield Optional.empty();
                    yield catalog.find(k.reportId()).flatMap(r -> findIndexedRow(r.columns(),
                            c -> c.fieldName().equalsIgnoreCase(k.itemId()),
                            (c, idx) -> toColumnRow(r.id(), c, idx, true)));
                }
                case ReportSchemas.TABLE_REPORT_BREAKPOINTS -> {
                    CompositeKey k = parseCompositeKeyOrNull(pk);
                    if (k == null) yield Optional.empty();
                    yield catalog.find(k.reportId()).flatMap(r -> findIndexedRow(r.breakpoints(),
                            b -> b.id().equalsIgnoreCase(k.itemId()),
                            (b, idx) -> toBreakpointRow(r.id(), b, idx, true)));
                }
                case ReportSchemas.TABLE_REPORT_SECTIONS -> {
                    CompositeKey k = parseCompositeKeyOrNull(pk);
                    if (k == null) yield Optional.empty();
                    yield catalog.find(k.reportId()).flatMap(r -> findIndexedRow(r.sections(),
                            s -> s.id().equalsIgnoreCase(k.itemId()),
                            (s, idx) -> toSectionRow(r.id(), s, idx, true)));
                }
                case ReportSchemas.TABLE_REPORT_CHARTS -> {
                    CompositeKey k = parseCompositeKeyOrNull(pk);
                    if (k == null) yield Optional.empty();
                    yield catalog.find(k.reportId()).flatMap(r -> findIndexedRow(r.charts(),
                            c -> c.id().equalsIgnoreCase(k.itemId()),
                            (c, idx) -> toChartRow(r.id(), c, idx, true)));
                }
                default -> throw new IllegalArgumentException("Unknown reports datasource table: " + tableName);
            };
        }
        ReportDefinition report = catalog.get(requireReportIdFromDs(datasourceId));
        String canonical = ReportSchemas.canonicalizePerReportTable(tableName);
        return switch (canonical) {
            case ReportSchemas.TABLE_REPORT -> report.id().equalsIgnoreCase(pk)
                    ? Optional.of(toReportHeaderRow(report))
                    : Optional.empty();
            case ReportSchemas.TABLE_COLUMNS -> findIndexedRow(report.columns(),
                    c -> c.fieldName().equalsIgnoreCase(pk),
                    (c, idx) -> toColumnRow(report.id(), c, idx, false));
            case ReportSchemas.TABLE_BREAKPOINTS -> findIndexedRow(report.breakpoints(),
                    b -> b.id().equalsIgnoreCase(pk),
                    (b, idx) -> toBreakpointRow(report.id(), b, idx, false));
            case ReportSchemas.TABLE_SECTIONS -> findIndexedRow(report.sections(),
                    s -> s.id().equalsIgnoreCase(pk),
                    (s, idx) -> toSectionRow(report.id(), s, idx, false));
            case ReportSchemas.TABLE_CHARTS -> findIndexedRow(report.charts(),
                    c -> c.id().equalsIgnoreCase(pk),
                    (c, idx) -> toChartRow(report.id(), c, idx, false));
            default -> throw new IllegalArgumentException("Unknown report datasource table: " + tableName);
        };
    }

    private static CompositeKey parseCompositeKeyOrNull(String rawKey) {
        int sep = rawKey.indexOf(':');
        if (sep <= 0 || sep >= rawKey.length() - 1) {
            return null;
        }
        return new CompositeKey(rawKey.substring(0, sep).trim(), rawKey.substring(sep + 1).trim());
    }

    private static <T> Optional<Map<String, Object>> findIndexedRow(
            List<T> items,
            java.util.function.Predicate<T> matcher,
            java.util.function.BiFunction<T, Integer, Map<String, Object>> mapper) {
        for (int i = 0; i < items.size(); i++) {
            T item = items.get(i);
            if (matcher.test(item)) {
                return Optional.of(mapper.apply(item, i));
            }
        }
        return Optional.empty();
    }

    private static void validateUniqueIds(ReportDefinition r) {
        Set<String> cols = new LinkedHashSet<>();
        for (ReportColumn c : r.columns()) {
            if (!cols.add(c.fieldName().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Duplicate column fieldName '" + c.fieldName() + "' in report '" + r.id() + "'");
            }
        }
        Set<String> bps = new LinkedHashSet<>();
        for (ReportBreakpoint b : r.breakpoints()) {
            if (!bps.add(b.id().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Duplicate breakpoint id '" + b.id() + "' in report '" + r.id() + "'");
            }
        }
        Set<String> secs = new LinkedHashSet<>();
        for (ReportSection s : r.sections()) {
            if (!secs.add(s.id().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Duplicate section id '" + s.id() + "' in report '" + r.id() + "'");
            }
        }
        Set<String> charts = new LinkedHashSet<>();
        for (ReportChart ch : r.charts()) {
            if (!charts.add(ch.id().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Duplicate chart id '" + ch.id() + "' in report '" + r.id() + "'");
            }
        }
    }

    public synchronized Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values) {
        Map<String, Object> safe = values == null ? Map.of() : values;
        if (isCatalogDatasource(datasourceId)) {
            String canonical = ReportSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonical) {
                case ReportSchemas.TABLE_REPORTS -> insertReportHeaderRow(safe);
                case ReportSchemas.TABLE_REPORT_COLUMNS -> insertColumnRow(requireString(safe, "reportId"), safe, true);
                case ReportSchemas.TABLE_REPORT_BREAKPOINTS -> insertBreakpointRow(requireString(safe, "reportId"), safe, true);
                case ReportSchemas.TABLE_REPORT_SECTIONS -> insertSectionRow(requireString(safe, "reportId"), safe, true);
                case ReportSchemas.TABLE_REPORT_CHARTS -> insertChartRow(requireString(safe, "reportId"), safe, true);
                default -> throw new IllegalArgumentException("Unknown reports datasource table: " + tableName);
            };
        }
        ReportDefinition report = catalog.get(requireReportIdFromDs(datasourceId));
        String canonical = ReportSchemas.canonicalizePerReportTable(tableName);
        return switch (canonical) {
            case ReportSchemas.TABLE_REPORT -> throw new IllegalArgumentException(
                    "Cannot insert into single-report table 'Report' for '" + report.fullDatasourceId()
                            + "'; insert into 'reports / Reports' to create a new report");
            case ReportSchemas.TABLE_COLUMNS -> insertColumnRow(report.id(), safe, false);
            case ReportSchemas.TABLE_BREAKPOINTS -> insertBreakpointRow(report.id(), safe, false);
            case ReportSchemas.TABLE_SECTIONS -> insertSectionRow(report.id(), safe, false);
            case ReportSchemas.TABLE_CHARTS -> insertChartRow(report.id(), safe, false);
            default -> throw new IllegalArgumentException("Unknown report datasource table: " + tableName);
        };
    }

    public synchronized int updateRow(String datasourceId, String tableName, String primaryKey, Map<String, Object> updates) {
        if (primaryKey == null || primaryKey.isBlank()) {
            throw new IllegalArgumentException("Primary key must not be blank");
        }
        Map<String, Object> safe = updates == null ? Map.of() : updates;
        if (isCatalogDatasource(datasourceId)) {
            String canonical = ReportSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonical) {
                case ReportSchemas.TABLE_REPORTS -> {
                    updateReportHeaderRow(primaryKey.trim(), safe);
                    yield 1;
                }
                case ReportSchemas.TABLE_REPORT_COLUMNS -> {
                    CompositeKey k = parseCompositeKey(primaryKey, "columnKey");
                    yield updateColumnRow(k.reportId(), k.itemId(), safe);
                }
                case ReportSchemas.TABLE_REPORT_BREAKPOINTS -> {
                    CompositeKey k = parseCompositeKey(primaryKey, "breakpointKey");
                    yield updateBreakpointRow(k.reportId(), k.itemId(), safe);
                }
                case ReportSchemas.TABLE_REPORT_SECTIONS -> {
                    CompositeKey k = parseCompositeKey(primaryKey, "sectionKey");
                    yield updateSectionRow(k.reportId(), k.itemId(), safe);
                }
                case ReportSchemas.TABLE_REPORT_CHARTS -> {
                    CompositeKey k = parseCompositeKey(primaryKey, "chartKey");
                    yield updateChartRow(k.reportId(), k.itemId(), safe);
                }
                default -> throw new IllegalArgumentException("Unknown reports datasource table: " + tableName);
            };
        }
        ReportDefinition report = catalog.get(requireReportIdFromDs(datasourceId));
        String canonical = ReportSchemas.canonicalizePerReportTable(tableName);
        return switch (canonical) {
            case ReportSchemas.TABLE_REPORT -> {
                if (!report.id().equalsIgnoreCase(primaryKey.trim())) {
                    throw new IllegalArgumentException("Unknown report primary key '" + primaryKey + "'");
                }
                updateReportHeaderRow(report.id(), safe);
                yield 1;
            }
            case ReportSchemas.TABLE_COLUMNS -> updateColumnRow(report.id(), primaryKey.trim(), safe);
            case ReportSchemas.TABLE_BREAKPOINTS -> updateBreakpointRow(report.id(), primaryKey.trim(), safe);
            case ReportSchemas.TABLE_SECTIONS -> updateSectionRow(report.id(), primaryKey.trim(), safe);
            case ReportSchemas.TABLE_CHARTS -> updateChartRow(report.id(), primaryKey.trim(), safe);
            default -> throw new IllegalArgumentException("Unknown report datasource table: " + tableName);
        };
    }

    public synchronized int deleteRow(String datasourceId, String tableName, String primaryKey) {
        if (primaryKey == null || primaryKey.isBlank()) {
            throw new IllegalArgumentException("Primary key must not be blank");
        }
        if (isCatalogDatasource(datasourceId)) {
            String canonical = ReportSchemas.canonicalizeCatalogTable(tableName);
            return switch (canonical) {
                case ReportSchemas.TABLE_REPORTS -> deleteReport(primaryKey.trim()) ? 1 : 0;
                case ReportSchemas.TABLE_REPORT_COLUMNS -> {
                    CompositeKey k = parseCompositeKey(primaryKey, "columnKey");
                    yield deleteColumnRow(k.reportId(), k.itemId());
                }
                case ReportSchemas.TABLE_REPORT_BREAKPOINTS -> {
                    CompositeKey k = parseCompositeKey(primaryKey, "breakpointKey");
                    yield deleteBreakpointRow(k.reportId(), k.itemId());
                }
                case ReportSchemas.TABLE_REPORT_SECTIONS -> {
                    CompositeKey k = parseCompositeKey(primaryKey, "sectionKey");
                    yield deleteSectionRow(k.reportId(), k.itemId());
                }
                case ReportSchemas.TABLE_REPORT_CHARTS -> {
                    CompositeKey k = parseCompositeKey(primaryKey, "chartKey");
                    yield deleteChartRow(k.reportId(), k.itemId());
                }
                default -> throw new IllegalArgumentException("Unknown reports datasource table: " + tableName);
            };
        }
        ReportDefinition report = catalog.get(requireReportIdFromDs(datasourceId));
        String canonical = ReportSchemas.canonicalizePerReportTable(tableName);
        return switch (canonical) {
            case ReportSchemas.TABLE_REPORT -> report.id().equalsIgnoreCase(primaryKey.trim()) && deleteReport(report.id()) ? 1 : 0;
            case ReportSchemas.TABLE_COLUMNS -> deleteColumnRow(report.id(), primaryKey.trim());
            case ReportSchemas.TABLE_BREAKPOINTS -> deleteBreakpointRow(report.id(), primaryKey.trim());
            case ReportSchemas.TABLE_SECTIONS -> deleteSectionRow(report.id(), primaryKey.trim());
            case ReportSchemas.TABLE_CHARTS -> deleteChartRow(report.id(), primaryKey.trim());
            default -> throw new IllegalArgumentException("Unknown report datasource table: " + tableName);
        };
    }

    // ==================== Header Row Mutations ====================

    private Map<String, Object> insertReportHeaderRow(Map<String, Object> values) {
        String id = requireString(values, "id");
        if (catalog.contains(id)) {
            throw new IllegalArgumentException("Report already exists: " + id);
        }
        ReportDefinition created;
        if (values.containsKey("definition") && values.get("definition") != null) {
            created = parseTyped(values.get("definition"), ReportDefinition.class, id).withId(id);
        } else {
            created = new ReportDefinition(
                    id,
                    optString(values, "title"),
                    optString(values, "subtitle"),
                    optString(values, "description"),
                    optString(values, "datasourceId"),
                    optString(values, "tableName"),
                    parseStringMap(values.get("viewParameters")),
                    optString(values, "filter"),
                    parseOptionalTyped(values.get("pageSetup"), ReportPageSetup.class),
                    parseOptionalTyped(values.get("header"), ReportBand.class),
                    parseOptionalTyped(values.get("footer"), ReportBand.class),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    parseOptionalTyped(values.get("summaryBar"), ReportSummaryBar.class),
                    parseJsonMap(values.get("properties")),
                    null,
                    null,
                    optString(values, "group"),
                    parseOptionalTyped(values.get("codeBehind"), ReportCodeBehindConfig.class),
                    parseEnum(values.get("definitionMode"), ReportDefinitionMode.class, ReportDefinitionMode.STRUCTURED),
                    parseOptionalTyped(values.get("gridLayout"), ReportGridLayout.class));
        }
        return toReportHeaderRow(saveReport(created));
    }

    private void updateReportHeaderRow(String reportId, Map<String, Object> updates) {
        ReportDefinition existing = catalog.get(reportId);
        if (updates.containsKey("definition") && updates.get("definition") != null) {
            ReportDefinition parsed = parseTyped(updates.get("definition"), ReportDefinition.class, existing.id());
            if (!existing.id().equalsIgnoreCase(parsed.id())) {
                throw new IllegalArgumentException("Cannot change report id via updateRow");
            }
            saveReport(parsed.withId(existing.id()));
            return;
        }
        String title = updates.containsKey("title") ? optString(updates, "title") : existing.title();
        String subtitle = updates.containsKey("subtitle") ? optString(updates, "subtitle") : existing.subtitle();
        String description = updates.containsKey("description") ? optString(updates, "description") : existing.description();
        String dsId = updates.containsKey("datasourceId") ? optString(updates, "datasourceId") : existing.datasourceId();
        String tbl = updates.containsKey("tableName") ? optString(updates, "tableName") : existing.tableName();
        Map<String, String> viewParams = updates.containsKey("viewParameters")
                ? parseStringMap(updates.get("viewParameters"))
                : existing.viewParameters();
        String filter = updates.containsKey("filter") ? optString(updates, "filter") : existing.filter();
        ReportPageSetup pageSetup = updates.containsKey("pageSetup")
                ? parseOptionalTyped(updates.get("pageSetup"), ReportPageSetup.class)
                : existing.pageSetup();
        ReportBand header = updates.containsKey("header")
                ? parseOptionalTyped(updates.get("header"), ReportBand.class)
                : existing.header();
        ReportBand footer = updates.containsKey("footer")
                ? parseOptionalTyped(updates.get("footer"), ReportBand.class)
                : existing.footer();
        ReportSummaryBar summaryBar = updates.containsKey("summaryBar")
                ? parseOptionalTyped(updates.get("summaryBar"), ReportSummaryBar.class)
                : existing.summaryBar();
        Map<String, Object> props = updates.containsKey("properties")
                ? parseJsonMap(updates.get("properties"))
                : existing.properties();
        String group = updates.containsKey("group") ? optString(updates, "group") : existing.group();
        ReportCodeBehindConfig codeBehind = updates.containsKey("codeBehind")
                ? parseOptionalTyped(updates.get("codeBehind"), ReportCodeBehindConfig.class)
                : existing.codeBehind();
        ReportDefinitionMode definitionMode = updates.containsKey("definitionMode")
                ? parseEnum(updates.get("definitionMode"), ReportDefinitionMode.class, existing.effectiveDefinitionMode())
                : existing.effectiveDefinitionMode();
        ReportGridLayout gridLayout = updates.containsKey("gridLayout")
                ? parseOptionalTyped(updates.get("gridLayout"), ReportGridLayout.class)
                : existing.gridLayout();
        saveReport(new ReportDefinition(
                existing.id(), title, subtitle, description, dsId, tbl, viewParams, filter,
                pageSetup, header, footer, existing.columns(), existing.breakpoints(),
                existing.sections(), existing.charts(), summaryBar, props,
                existing.createdAt(), Instant.now().toString(), group, codeBehind,
                definitionMode, gridLayout));
    }

    // ==================== Sub-table Mutations (Columns, Breakpoints, Sections, Charts) ====================

    private Map<String, Object> insertColumnRow(String reportId, Map<String, Object> values, boolean includeReportId) {
        ReportDefinition report = catalog.get(reportId);
        ReportColumn col = columnFromMap(values, null);
        List<ReportColumn> next = new ArrayList<>(report.columns());
        if (next.stream().anyMatch(c -> c.fieldName().equalsIgnoreCase(col.fieldName()))) {
            throw new IllegalArgumentException("Column '" + col.fieldName() + "' already exists in report '" + report.id() + "'");
        }
        Integer reqOrder = optInt(values, "columnOrder");
        int idx = reqOrder == null ? next.size() : Math.clamp(reqOrder, 0, next.size());
        next.add(idx, col);
        ReportDefinition saved = saveReport(report.withColumns(next));
        return toColumnRow(saved.id(), col, idx, includeReportId);
    }

    private int updateColumnRow(String reportId, String fieldName, Map<String, Object> updates) {
        ReportDefinition report = catalog.get(reportId);
        List<ReportColumn> list = new ArrayList<>(report.columns());
        int idx = findIndex(list.size(), i -> list.get(i).fieldName().equalsIgnoreCase(fieldName));
        if (idx < 0) {
            throw new IllegalArgumentException("Column '" + fieldName + "' not found in report '" + report.id() + "'");
        }
        ReportColumn merged = columnFromMap(updates, list.get(idx));
        list.remove(idx);
        Integer reqOrder = optInt(updates, "columnOrder");
        int targetIdx = reqOrder == null ? idx : Math.clamp(reqOrder, 0, list.size());
        list.add(targetIdx, merged);
        saveReport(report.withColumns(list));
        return 1;
    }

    private int deleteColumnRow(String reportId, String fieldName) {
        ReportDefinition report = catalog.get(reportId);
        List<ReportColumn> remaining = report.columns().stream()
                .filter(c -> !c.fieldName().equalsIgnoreCase(fieldName))
                .toList();
        if (remaining.size() == report.columns().size()) {
            return 0;
        }
        saveReport(report.withColumns(remaining));
        return 1;
    }

    private Map<String, Object> insertBreakpointRow(String reportId, Map<String, Object> values, boolean includeReportId) {
        ReportDefinition report = catalog.get(reportId);
        ReportBreakpoint bp = breakpointFromMap(values, null);
        List<ReportBreakpoint> next = new ArrayList<>(report.breakpoints());
        if (next.stream().anyMatch(b -> b.id().equalsIgnoreCase(bp.id()))) {
            throw new IllegalArgumentException("Breakpoint '" + bp.id() + "' already exists in report '" + report.id() + "'");
        }
        Integer reqLevel = optInt(values, "level");
        int idx = reqLevel == null ? next.size() : Math.clamp(reqLevel, 0, next.size());
        next.add(idx, bp);
        ReportDefinition saved = saveReport(report.withBreakpoints(next));
        return toBreakpointRow(saved.id(), bp, idx, includeReportId);
    }

    private int updateBreakpointRow(String reportId, String bpId, Map<String, Object> updates) {
        ReportDefinition report = catalog.get(reportId);
        List<ReportBreakpoint> list = new ArrayList<>(report.breakpoints());
        int idx = findIndex(list.size(), i -> list.get(i).id().equalsIgnoreCase(bpId));
        if (idx < 0) {
            throw new IllegalArgumentException("Breakpoint '" + bpId + "' not found in report '" + report.id() + "'");
        }
        ReportBreakpoint merged = breakpointFromMap(updates, list.get(idx));
        list.remove(idx);
        Integer reqLevel = optInt(updates, "level");
        int targetIdx = reqLevel == null ? idx : Math.clamp(reqLevel, 0, list.size());
        list.add(targetIdx, merged);
        saveReport(report.withBreakpoints(list));
        return 1;
    }

    private int deleteBreakpointRow(String reportId, String bpId) {
        ReportDefinition report = catalog.get(reportId);
        List<ReportBreakpoint> remaining = report.breakpoints().stream()
                .filter(b -> !b.id().equalsIgnoreCase(bpId))
                .toList();
        if (remaining.size() == report.breakpoints().size()) {
            return 0;
        }
        saveReport(report.withBreakpoints(remaining));
        return 1;
    }

    private Map<String, Object> insertSectionRow(String reportId, Map<String, Object> values, boolean includeReportId) {
        ReportDefinition report = catalog.get(reportId);
        ReportSection sec = sectionFromMap(values, null);
        List<ReportSection> next = new ArrayList<>(report.sections());
        if (next.stream().anyMatch(s -> s.id().equalsIgnoreCase(sec.id()))) {
            throw new IllegalArgumentException("Section '" + sec.id() + "' already exists in report '" + report.id() + "'");
        }
        Integer reqOrder = optInt(values, "sectionOrder");
        int idx = reqOrder == null ? next.size() : Math.clamp(reqOrder, 0, next.size());
        next.add(idx, sec);
        ReportDefinition saved = saveReport(report.withSections(next));
        return toSectionRow(saved.id(), sec, idx, includeReportId);
    }

    private int updateSectionRow(String reportId, String sectionId, Map<String, Object> updates) {
        ReportDefinition report = catalog.get(reportId);
        List<ReportSection> list = new ArrayList<>(report.sections());
        int idx = findIndex(list.size(), i -> list.get(i).id().equalsIgnoreCase(sectionId));
        if (idx < 0) {
            throw new IllegalArgumentException("Section '" + sectionId + "' not found in report '" + report.id() + "'");
        }
        ReportSection merged = sectionFromMap(updates, list.get(idx));
        list.remove(idx);
        Integer reqOrder = optInt(updates, "sectionOrder");
        int targetIdx = reqOrder == null ? idx : Math.clamp(reqOrder, 0, list.size());
        list.add(targetIdx, merged);
        saveReport(report.withSections(list));
        return 1;
    }

    private int deleteSectionRow(String reportId, String sectionId) {
        ReportDefinition report = catalog.get(reportId);
        List<ReportSection> remaining = report.sections().stream()
                .filter(s -> !s.id().equalsIgnoreCase(sectionId))
                .toList();
        if (remaining.size() == report.sections().size()) {
            return 0;
        }
        saveReport(report.withSections(remaining));
        return 1;
    }

    private Map<String, Object> insertChartRow(String reportId, Map<String, Object> values, boolean includeReportId) {
        ReportDefinition report = catalog.get(reportId);
        ReportChart ch = chartFromMap(values, null);
        List<ReportChart> next = new ArrayList<>(report.charts());
        if (next.stream().anyMatch(c -> c.id().equalsIgnoreCase(ch.id()))) {
            throw new IllegalArgumentException("Chart '" + ch.id() + "' already exists in report '" + report.id() + "'");
        }
        Integer reqOrder = optInt(values, "chartOrder");
        int idx = reqOrder == null ? next.size() : Math.clamp(reqOrder, 0, next.size());
        next.add(idx, ch);
        ReportDefinition saved = saveReport(report.withCharts(next));
        return toChartRow(saved.id(), ch, idx, includeReportId);
    }

    private int updateChartRow(String reportId, String chartId, Map<String, Object> updates) {
        ReportDefinition report = catalog.get(reportId);
        List<ReportChart> list = new ArrayList<>(report.charts());
        int idx = findIndex(list.size(), i -> list.get(i).id().equalsIgnoreCase(chartId));
        if (idx < 0) {
            throw new IllegalArgumentException("Chart '" + chartId + "' not found in report '" + report.id() + "'");
        }
        ReportChart merged = chartFromMap(updates, list.get(idx));
        list.remove(idx);
        Integer reqOrder = optInt(updates, "chartOrder");
        int targetIdx = reqOrder == null ? idx : Math.clamp(reqOrder, 0, list.size());
        list.add(targetIdx, merged);
        saveReport(report.withCharts(list));
        return 1;
    }

    private int deleteChartRow(String reportId, String chartId) {
        ReportDefinition report = catalog.get(reportId);
        List<ReportChart> remaining = report.charts().stream()
                .filter(c -> !c.id().equalsIgnoreCase(chartId))
                .toList();
        if (remaining.size() == report.charts().size()) {
            return 0;
        }
        saveReport(report.withCharts(remaining));
        return 1;
    }

    // ==================== Row Mappers ====================

    private Map<String, Object> toReportHeaderRow(ReportDefinition report) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", report.id());
        row.put("title", report.title());
        row.put("subtitle", report.subtitle());
        row.put("description", report.description());
        row.put("datasourceId", report.datasourceId());
        row.put("tableName", report.tableName());
        row.put("viewParameters", report.viewParameters().isEmpty() ? null : report.viewParameters());
        row.put("filter", report.filter());
        row.put("pageSetup", toMap(report.pageSetup()));
        row.put("header", toMap(report.header()));
        row.put("footer", toMap(report.footer()));
        row.put("summaryBar", toMap(report.summaryBar()));
        row.put("properties", report.properties().isEmpty() ? null : report.properties());
        row.put("group", report.group());
        row.put("codeBehind", toMap(report.codeBehind()));
        row.put("definitionMode", report.effectiveDefinitionMode().name());
        row.put("gridLayout", toMap(report.gridLayout()));
        row.put("uri", CellUri.forReport(cellId, datasheetId, report.id()).toString());
        row.put("createdAt", report.createdAt());
        row.put("updatedAt", report.updatedAt());
        row.put("definition", toMap(report));
        return row;
    }

    private List<Map<String, Object>> loadAllColumnRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ReportDefinition r : catalog.listReports()) {
            for (int i = 0; i < r.columns().size(); i++) {
                rows.add(toColumnRow(r.id(), r.columns().get(i), i, true));
            }
        }
        return rows;
    }

    private List<Map<String, Object>> toPerReportColumnRows(ReportDefinition r) {
        List<Map<String, Object>> rows = new ArrayList<>(r.columns().size());
        for (int i = 0; i < r.columns().size(); i++) {
            rows.add(toColumnRow(r.id(), r.columns().get(i), i, false));
        }
        return rows;
    }

    private static Map<String, Object> toColumnRow(String reportId, ReportColumn c, int order, boolean includeReportId) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (includeReportId) {
            row.put("columnKey", reportId + ":" + c.fieldName());
            row.put("reportId", reportId);
        }
        row.put("columnOrder", order);
        row.put("fieldName", c.fieldName());
        row.put("label", c.label());
        row.put("expression", c.expression());
        row.put("format", c.effectiveFormat().name());
        row.put("currencySymbol", c.currencySymbol());
        row.put("decimals", c.decimals());
        row.put("align", c.effectiveAlign());
        row.put("widthPercent", c.widthPercent());
        row.put("visible", c.isVisible());
        row.put("sortDirection", c.sortDirection());
        row.put("sortOrder", c.sortOrder());
        row.put("aggregate", c.effectiveAggregate().name());
        return row;
    }

    private List<Map<String, Object>> loadAllBreakpointRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ReportDefinition r : catalog.listReports()) {
            for (int i = 0; i < r.breakpoints().size(); i++) {
                rows.add(toBreakpointRow(r.id(), r.breakpoints().get(i), i, true));
            }
        }
        return rows;
    }

    private List<Map<String, Object>> toPerReportBreakpointRows(ReportDefinition r) {
        List<Map<String, Object>> rows = new ArrayList<>(r.breakpoints().size());
        for (int i = 0; i < r.breakpoints().size(); i++) {
            rows.add(toBreakpointRow(r.id(), r.breakpoints().get(i), i, false));
        }
        return rows;
    }

    private static Map<String, Object> toBreakpointRow(String reportId, ReportBreakpoint b, int level, boolean includeReportId) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (includeReportId) {
            row.put("breakpointKey", reportId + ":" + b.id());
            row.put("reportId", reportId);
        }
        row.put("level", level);
        row.put("id", b.id());
        row.put("fieldName", b.fieldName());
        row.put("label", b.label());
        row.put("sortDirection", b.sortDirection());
        row.put("showGroupHeader", b.isShowGroupHeader());
        row.put("headerTemplate", b.headerTemplate());
        row.put("showSubtotalBar", b.isShowSubtotalBar());
        row.put("subtotalLabel", b.subtotalLabel());
        row.put("pageBreakBefore", b.isPageBreakBefore());
        row.put("pageBreakAfter", b.isPageBreakAfter());
        row.put("keepTogether", b.isKeepTogether());
        row.put("hideDetailRows", b.isHideDetailRows());
        row.put("summaryMetrics", b.summaryMetrics().isEmpty() ? null : b.summaryMetrics());
        row.put("backgroundColor", b.backgroundColor());
        return row;
    }

    private List<Map<String, Object>> loadAllSectionRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ReportDefinition r : catalog.listReports()) {
            for (int i = 0; i < r.sections().size(); i++) {
                rows.add(toSectionRow(r.id(), r.sections().get(i), i, true));
            }
        }
        return rows;
    }

    private List<Map<String, Object>> toPerReportSectionRows(ReportDefinition r) {
        List<Map<String, Object>> rows = new ArrayList<>(r.sections().size());
        for (int i = 0; i < r.sections().size(); i++) {
            rows.add(toSectionRow(r.id(), r.sections().get(i), i, false));
        }
        return rows;
    }

    private static Map<String, Object> toSectionRow(String reportId, ReportSection s, int order, boolean includeReportId) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (includeReportId) {
            row.put("sectionKey", reportId + ":" + s.id());
            row.put("reportId", reportId);
        }
        row.put("sectionOrder", order);
        row.put("id", s.id());
        row.put("sectionType", s.sectionType().name());
        row.put("placement", s.placement().name());
        row.put("title", s.title());
        row.put("subtitle", s.subtitle());
        row.put("content", s.content());
        row.put("datasourceId", s.datasourceId());
        row.put("tableName", s.tableName());
        row.put("filter", s.filter());
        row.put("groupByField", s.groupByField());
        row.put("chartIds", s.chartIds().isEmpty() ? null : s.chartIds());
        row.put("metrics", s.metrics().isEmpty() ? null : s.metrics());
        row.put("columns", s.columns().isEmpty() ? null : s.columns());
        row.put("pageBreakBefore", s.isPageBreakBefore());
        row.put("pageBreakAfter", s.isPageBreakAfter());
        row.put("visible", s.isVisible());
        row.put("properties", s.properties().isEmpty() ? null : s.properties());
        return row;
    }

    private List<Map<String, Object>> loadAllChartRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ReportDefinition r : catalog.listReports()) {
            for (int i = 0; i < r.charts().size(); i++) {
                rows.add(toChartRow(r.id(), r.charts().get(i), i, true));
            }
        }
        return rows;
    }

    private List<Map<String, Object>> toPerReportChartRows(ReportDefinition r) {
        List<Map<String, Object>> rows = new ArrayList<>(r.charts().size());
        for (int i = 0; i < r.charts().size(); i++) {
            rows.add(toChartRow(r.id(), r.charts().get(i), i, false));
        }
        return rows;
    }

    private static Map<String, Object> toChartRow(String reportId, ReportChart c, int order, boolean includeReportId) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (includeReportId) {
            row.put("chartKey", reportId + ":" + c.id());
            row.put("reportId", reportId);
        }
        row.put("chartOrder", order);
        row.put("id", c.id());
        row.put("title", c.title());
        row.put("subtitle", c.subtitle());
        row.put("chartType", c.chartType().name());
        row.put("datasourceId", c.datasourceId());
        row.put("tableName", c.tableName());
        row.put("filter", c.filter());
        row.put("categoryField", c.categoryField());
        row.put("seriesField", c.seriesField());
        row.put("valueFields", c.valueFields().isEmpty() ? null : c.valueFields());
        row.put("zField", c.zField());
        row.put("aggregate", c.aggregate().name());
        row.put("xAxisLabel", c.xAxisLabel());
        row.put("yAxisLabel", c.yAxisLabel());
        row.put("zAxisLabel", c.zAxisLabel());
        row.put("width", c.effectiveWidth());
        row.put("height", c.effectiveHeight());
        row.put("showLegend", c.isShowLegend());
        row.put("showDataLabels", c.isShowDataLabels());
        row.put("palette", c.palette().isEmpty() ? null : c.palette());
        row.put("cameraElevation", c.cameraElevation());
        row.put("cameraAzimuth", c.cameraAzimuth());
        row.put("properties", c.properties().isEmpty() ? null : c.properties());
        return row;
    }

    // ==================== Sub-Record Converters ====================

    private static ReportColumn columnFromMap(Map<String, Object> m, ReportColumn base) {
        String fieldName = m.containsKey("fieldName") ? requireString(m, "fieldName") : (base != null ? base.fieldName() : requireString(m, "fieldName"));
        String label = m.containsKey("label") ? optString(m, "label") : (base != null ? base.label() : fieldName);
        String expression = m.containsKey("expression") ? optString(m, "expression") : (base != null ? base.expression() : null);
        ReportValueFormat fmt = m.containsKey("format") ? parseEnum(m.get("format"), ReportValueFormat.class, ReportValueFormat.AUTO) : (base != null ? base.effectiveFormat() : ReportValueFormat.AUTO);
        String curr = m.containsKey("currencySymbol") ? optString(m, "currencySymbol") : (base != null ? base.currencySymbol() : "$");
        Integer decimals = m.containsKey("decimals") ? optInt(m, "decimals") : (base != null ? base.decimals() : null);
        String align = m.containsKey("align") ? optString(m, "align") : (base != null ? base.effectiveAlign() : null);
        Double widthPct = m.containsKey("widthPercent") ? optDouble(m, "widthPercent") : (base != null ? base.widthPercent() : null);
        Boolean visible = m.containsKey("visible") ? optBoolean(m, "visible") : (base != null ? Boolean.valueOf(base.isVisible()) : Boolean.TRUE);
        String sortDir = m.containsKey("sortDirection") ? optString(m, "sortDirection") : (base != null ? base.sortDirection() : "NONE");
        Integer sortOrder = m.containsKey("sortOrder") ? optInt(m, "sortOrder") : (base != null ? base.sortOrder() : null);
        ReportAggregateType agg = m.containsKey("aggregate") ? parseEnum(m.get("aggregate"), ReportAggregateType.class, ReportAggregateType.NONE) : (base != null ? base.effectiveAggregate() : ReportAggregateType.NONE);
        return new ReportColumn(fieldName, label, expression, fmt, curr, decimals, align, widthPct, visible, sortDir, sortOrder, agg);
    }

    private static ReportBreakpoint breakpointFromMap(Map<String, Object> m, ReportBreakpoint base) {
        String id = m.containsKey("id") ? optString(m, "id") : (base != null ? base.id() : null);
        String fieldName = m.containsKey("fieldName") ? requireString(m, "fieldName") : (base != null ? base.fieldName() : requireString(m, "fieldName"));
        String label = m.containsKey("label") ? optString(m, "label") : (base != null ? base.label() : fieldName);
        String sortDir = m.containsKey("sortDirection") ? optString(m, "sortDirection") : (base != null ? base.sortDirection() : "ASC");
        Boolean showHdr = m.containsKey("showGroupHeader") ? optBoolean(m, "showGroupHeader") : (base != null ? Boolean.valueOf(base.isShowGroupHeader()) : Boolean.TRUE);
        String hdrTpl = m.containsKey("headerTemplate") ? optString(m, "headerTemplate") : (base != null ? base.headerTemplate() : null);
        Boolean showSub = m.containsKey("showSubtotalBar") ? optBoolean(m, "showSubtotalBar") : (base != null ? Boolean.valueOf(base.isShowSubtotalBar()) : Boolean.TRUE);
        String subLbl = m.containsKey("subtotalLabel") ? optString(m, "subtotalLabel") : (base != null ? base.subtotalLabel() : null);
        Boolean pbBefore = m.containsKey("pageBreakBefore") ? optBoolean(m, "pageBreakBefore") : (base != null ? Boolean.valueOf(base.isPageBreakBefore()) : Boolean.FALSE);
        Boolean pbAfter = m.containsKey("pageBreakAfter") ? optBoolean(m, "pageBreakAfter") : (base != null ? Boolean.valueOf(base.isPageBreakAfter()) : Boolean.FALSE);
        Boolean keep = m.containsKey("keepTogether") ? optBoolean(m, "keepTogether") : (base != null ? Boolean.valueOf(base.isKeepTogether()) : Boolean.TRUE);
        Boolean hideDetail = m.containsKey("hideDetailRows") ? optBoolean(m, "hideDetailRows") : (base != null ? Boolean.valueOf(base.isHideDetailRows()) : Boolean.FALSE);
        List<ReportSummaryMetric> metrics = m.containsKey("summaryMetrics")
                ? parseTypedList(m.get("summaryMetrics"), ReportSummaryMetric.class)
                : (base != null ? base.summaryMetrics() : List.of());
        String bg = m.containsKey("backgroundColor") ? optString(m, "backgroundColor") : (base != null ? base.backgroundColor() : null);
        return new ReportBreakpoint(id, fieldName, label, sortDir, showHdr, hdrTpl, showSub, subLbl, pbBefore, pbAfter, keep, hideDetail, metrics, bg);
    }

    private static ReportSection sectionFromMap(Map<String, Object> m, ReportSection base) {
        String id = m.containsKey("id") ? requireString(m, "id") : (base != null ? base.id() : requireString(m, "id"));
        ReportSectionType type = m.containsKey("sectionType") ? parseEnum(m.get("sectionType"), ReportSectionType.class, ReportSectionType.RICH_TEXT) : (base != null ? base.sectionType() : ReportSectionType.RICH_TEXT);
        ReportSectionPlacement placement = m.containsKey("placement") ? parseEnum(m.get("placement"), ReportSectionPlacement.class, ReportSectionPlacement.BODY) : (base != null ? base.placement() : ReportSectionPlacement.BODY);
        String title = m.containsKey("title") ? optString(m, "title") : (base != null ? base.title() : null);
        String subtitle = m.containsKey("subtitle") ? optString(m, "subtitle") : (base != null ? base.subtitle() : null);
        String content = m.containsKey("content") ? optRawContent(m) : (base != null ? base.content() : null);
        String dsId = m.containsKey("datasourceId") ? optString(m, "datasourceId") : (base != null ? base.datasourceId() : null);
        String tbl = m.containsKey("tableName") ? optString(m, "tableName") : (base != null ? base.tableName() : null);
        String filter = m.containsKey("filter") ? optString(m, "filter") : (base != null ? base.filter() : null);
        String groupBy = m.containsKey("groupByField") ? optString(m, "groupByField") : (base != null ? base.groupByField() : null);
        List<String> chartIds = m.containsKey("chartIds") ? parseStringList(m.get("chartIds")) : (base != null ? base.chartIds() : List.of());
        List<ReportSummaryMetric> metrics = m.containsKey("metrics") ? parseTypedList(m.get("metrics"), ReportSummaryMetric.class) : (base != null ? base.metrics() : List.of());
        List<ReportColumn> cols = m.containsKey("columns") ? parseTypedList(m.get("columns"), ReportColumn.class) : (base != null ? base.columns() : List.of());
        Boolean pbBefore = m.containsKey("pageBreakBefore") ? optBoolean(m, "pageBreakBefore") : (base != null ? Boolean.valueOf(base.isPageBreakBefore()) : Boolean.FALSE);
        Boolean pbAfter = m.containsKey("pageBreakAfter") ? optBoolean(m, "pageBreakAfter") : (base != null ? Boolean.valueOf(base.isPageBreakAfter()) : Boolean.FALSE);
        Boolean visible = m.containsKey("visible") ? optBoolean(m, "visible") : (base != null ? Boolean.valueOf(base.isVisible()) : Boolean.TRUE);
        Map<String, Object> props = m.containsKey("properties") ? parseJsonMap(m.get("properties")) : (base != null ? base.properties() : Map.of());
        return new ReportSection(id, type, placement, title, subtitle, content, dsId, tbl, filter, groupBy, chartIds, metrics, cols, pbBefore, pbAfter, visible, props);
    }

    private static ReportChart chartFromMap(Map<String, Object> m, ReportChart base) {
        String id = m.containsKey("id") ? requireString(m, "id") : (base != null ? base.id() : requireString(m, "id"));
        String title = m.containsKey("title") ? optString(m, "title") : (base != null ? base.title() : id);
        String subtitle = m.containsKey("subtitle") ? optString(m, "subtitle") : (base != null ? base.subtitle() : null);
        ReportChartType chartType = m.containsKey("chartType") ? parseEnum(m.get("chartType"), ReportChartType.class, ReportChartType.BAR) : (base != null ? base.chartType() : ReportChartType.BAR);
        String dsId = m.containsKey("datasourceId") ? optString(m, "datasourceId") : (base != null ? base.datasourceId() : null);
        String tbl = m.containsKey("tableName") ? optString(m, "tableName") : (base != null ? base.tableName() : null);
        String filter = m.containsKey("filter") ? optString(m, "filter") : (base != null ? base.filter() : null);
        String cat = m.containsKey("categoryField") ? optString(m, "categoryField") : (base != null ? base.categoryField() : null);
        String ser = m.containsKey("seriesField") ? optString(m, "seriesField") : (base != null ? base.seriesField() : null);
        List<String> valFields = m.containsKey("valueFields") ? parseStringList(m.get("valueFields")) : (base != null ? base.valueFields() : List.of());
        String zField = m.containsKey("zField") ? optString(m, "zField") : (base != null ? base.zField() : null);
        ReportAggregateType agg = m.containsKey("aggregate") ? parseEnum(m.get("aggregate"), ReportAggregateType.class, ReportAggregateType.SUM) : (base != null ? base.aggregate() : ReportAggregateType.SUM);
        String xLbl = m.containsKey("xAxisLabel") ? optString(m, "xAxisLabel") : (base != null ? base.xAxisLabel() : null);
        String yLbl = m.containsKey("yAxisLabel") ? optString(m, "yAxisLabel") : (base != null ? base.yAxisLabel() : null);
        String zLbl = m.containsKey("zAxisLabel") ? optString(m, "zAxisLabel") : (base != null ? base.zAxisLabel() : null);
        Integer w = m.containsKey("width") ? optInt(m, "width") : (base != null ? Integer.valueOf(base.effectiveWidth()) : Integer.valueOf(720));
        Integer h = m.containsKey("height") ? optInt(m, "height") : (base != null ? Integer.valueOf(base.effectiveHeight()) : Integer.valueOf(400));
        Boolean legend = m.containsKey("showLegend") ? optBoolean(m, "showLegend") : (base != null ? Boolean.valueOf(base.isShowLegend()) : Boolean.TRUE);
        Boolean labels = m.containsKey("showDataLabels") ? optBoolean(m, "showDataLabels") : (base != null ? Boolean.valueOf(base.isShowDataLabels()) : Boolean.FALSE);
        List<String> pal = m.containsKey("palette") ? parseStringList(m.get("palette")) : (base != null ? base.palette() : List.of());
        Double elev = m.containsKey("cameraElevation") ? optDouble(m, "cameraElevation") : (base != null ? base.cameraElevation() : Double.valueOf(24.0));
        Double azim = m.containsKey("cameraAzimuth") ? optDouble(m, "cameraAzimuth") : (base != null ? base.cameraAzimuth() : Double.valueOf(36.0));
        Map<String, Object> props = m.containsKey("properties") ? parseJsonMap(m.get("properties")) : (base != null ? base.properties() : Map.of());
        return new ReportChart(id, title, subtitle, chartType, dsId, tbl, filter, cat, ser, valFields, zField, agg, xLbl, yLbl, zLbl, w, h, legend, labels, pal, elev, azim, props);
    }

    // ==================== Schema Inference Helpers ====================

    private static ReportValueFormat inferValueFormat(ColumnMetadata col) {
        if (col.datasheetType() == null) {
            return ReportValueFormat.AUTO;
        }
        return switch (col.datasheetType()) {
            case INTEGER -> ReportValueFormat.INTEGER;
            case DECIMAL -> inferFormatByName(col.name());
            case BOOLEAN -> ReportValueFormat.BOOLEAN;
            case DATE -> ReportValueFormat.DATE;
            case TIMESTAMP -> ReportValueFormat.TIMESTAMP;
            default -> ReportValueFormat.TEXT;
        };
    }

    private static ReportValueFormat inferFormatByName(String colName) {
        String lower = colName.toLowerCase(Locale.ROOT);
        if (lower.contains("price") || lower.contains("amount") || lower.contains("cost")
                || lower.contains("budget") || lower.contains("usd") || lower.contains("eur")
                || lower.contains("total") || lower.contains("revenue") || lower.contains("valuation")) {
            return ReportValueFormat.CURRENCY;
        }
        if (lower.contains("pct") || lower.contains("percent") || lower.contains("rate") || lower.contains("ratio")) {
            return ReportValueFormat.PERCENT;
        }
        return ReportValueFormat.DECIMAL;
    }

    private static ReportAggregateType inferAggregate(ColumnMetadata col, ReportValueFormat fmt) {
        if (col.primaryKey()) {
            return ReportAggregateType.NONE;
        }
        return switch (fmt) {
            case INTEGER, DECIMAL, CURRENCY -> ReportAggregateType.SUM;
            case PERCENT -> ReportAggregateType.AVG;
            default -> ReportAggregateType.NONE;
        };
    }

    private static String prettifyLabel(String name) {
        String spaced = name.replace('_', ' ').replace('-', ' ').trim();
        if (spaced.isEmpty()) {
            return name;
        }
        String[] words = spaced.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (i > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0)));
            if (w.length() > 1) sb.append(w.substring(1));
        }
        return sb.toString();
    }

    private static String sanitizeId(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "report" : s;
    }

    // ==================== Helpers & Pagination ====================

    private static boolean isCatalogDatasource(String datasourceId) {
        return datasourceId != null
                && ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(datasourceId.trim());
    }

    private static String requireReportIdFromDs(String datasourceId) {
        if (datasourceId == null || !datasourceId.trim().toLowerCase(Locale.ROOT).startsWith(ReportSchemas.REPORT_PREFIX)) {
            throw new IllegalArgumentException("Unsupported report datasource id: " + datasourceId);
        }
        String reportId = ReportDefinition.normalizeId(datasourceId);
        if (reportId.isBlank()) {
            throw new IllegalArgumentException("Report datasource id must include a report id: " + datasourceId);
        }
        return reportId;
    }

    private record CompositeKey(String reportId, String itemId) {
    }

    private static CompositeKey parseCompositeKey(String rawKey, String keyName) {
        int sep = rawKey.indexOf(':');
        if (sep <= 0 || sep >= rawKey.length() - 1) {
            throw new IllegalArgumentException("Invalid " + keyName + " '" + rawKey + "' (expected <reportId>:<itemId>)");
        }
        return new CompositeKey(rawKey.substring(0, sep).trim(), rawKey.substring(sep + 1).trim());
    }

    private static int findIndex(int size, java.util.function.IntPredicate predicate) {
        for (int i = 0; i < size; i++) {
            if (predicate.test(i)) {
                return i;
            }
        }
        return -1;
    }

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
        return InMemoryGridQueryEngine.queryRows(
                columns, sourceRows, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal).result();
    }

    private static Map<String, Object> toMap(Object value) {
        return value == null ? null : JsonSupport.MAPPER.convertValue(value, new TypeReference<>() {});
    }

    private static String requireString(Map<String, Object> map, String key) {
        String val = optString(map, key);
        if (val == null || val.isBlank()) {
            throw new IllegalArgumentException("Missing required field '" + key + "'");
        }
        return val;
    }

    private static String optString(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) return null;
        String text = String.valueOf(map.get(key)).trim();
        return text.isEmpty() ? null : text;
    }

    private static String optRawContent(Map<String, Object> map) {
        if (!map.containsKey("content") || map.get("content") == null) return null;
        String text = String.valueOf(map.get("content"));
        return text.isBlank() ? null : text;
    }

    private static Integer optInt(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) return null;
        Object raw = map.get(key);
        if (raw instanceof Number n) return n.intValue();
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) return null;
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for '" + key + "': " + raw, e);
        }
    }

    private static Double optDouble(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) return null;
        Object raw = map.get(key);
        if (raw instanceof Number n) return n.doubleValue();
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) return null;
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid decimal for '" + key + "': " + raw, e);
        }
    }

    private static Boolean optBoolean(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) return null;
        Object raw = map.get(key);
        if (raw instanceof Boolean b) return b;
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) return null;
        if ("true".equalsIgnoreCase(text)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(text)) return Boolean.FALSE;
        throw new IllegalArgumentException("Invalid boolean for '" + key + "': " + raw);
    }

    private static <E extends Enum<E>> E parseEnum(Object raw, Class<E> enumType, E defaultVal) {
        if (raw == null) return defaultVal;
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) return defaultVal;
        try {
            return Enum.valueOf(enumType, text.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            String allowed = String.join(", ", Arrays.stream(enumType.getEnumConstants()).map(Enum::name).toList());
            throw new IllegalArgumentException(
                    "Invalid " + enumType.getSimpleName() + " value '" + text + "' (allowed: " + allowed + ")", e);
        }
    }

    private static <T> T parseTyped(Object raw, Class<T> type, String fallbackId) {
        try {
            if (raw instanceof String text) {
                Map<String, Object> map = JsonSupport.MAPPER.readValue(text, new TypeReference<>() {});
                if (fallbackId != null) map.putIfAbsent("id", fallbackId);
                return JsonSupport.MAPPER.convertValue(map, type);
            }
            if (raw instanceof Map<?, ?> rawMap) {
                Map<String, Object> copy = new LinkedHashMap<>();
                rawMap.forEach((k, v) -> copy.put(String.valueOf(k), v));
                if (fallbackId != null) copy.putIfAbsent("id", fallbackId);
                return JsonSupport.MAPPER.convertValue(copy, type);
            }
            return JsonSupport.MAPPER.convertValue(raw, type);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid " + type.getSimpleName() + " payload: " + e.getMessage(), e);
        }
    }

    private static <T> T parseOptionalTyped(Object raw, Class<T> type) {
        if (raw == null) return null;
        if (raw instanceof String s && (s.isBlank() || "null".equalsIgnoreCase(s.trim()))) return null;
        return parseTyped(raw, type, null);
    }

    private static <T> List<T> parseTypedList(Object raw, Class<T> elemType) {
        if (raw == null) return List.of();
        try {
            Object parsed = raw;
            if (raw instanceof String text) {
                String trimmed = text.trim();
                if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) return List.of();
                parsed = JsonSupport.MAPPER.readValue(trimmed, new TypeReference<List<Object>>() {});
            }
            if (parsed instanceof List<?> list) {
                List<T> out = new ArrayList<>(list.size());
                for (Object item : list) {
                    if (item != null) {
                        out.add(JsonSupport.MAPPER.convertValue(item, elemType));
                    }
                }
                return out;
            }
            return List.of();
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid " + elemType.getSimpleName() + " list payload: " + e.getMessage(), e);
        }
    }

    private static List<String> parseStringList(Object raw) {
        if (raw == null) return List.of();
        try {
            if (raw instanceof String text) {
                String trimmed = text.trim();
                if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) return List.of();
                if (trimmed.startsWith("[")) {
                    return JsonSupport.MAPPER.readValue(trimmed, new TypeReference<>() {});
                }
                List<String> out = new ArrayList<>();
                for (String p : trimmed.split(",")) {
                    if (!p.isBlank()) out.add(p.trim());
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
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid string array payload: " + e.getMessage(), e);
        }
    }

    private static Map<String, String> parseStringMap(Object raw) {
        Map<String, Object> m = parseJsonMap(raw);
        if (m.isEmpty()) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        m.forEach((k, v) -> {
            if (v != null) out.put(k, String.valueOf(v));
        });
        return out;
    }

    private static Map<String, Object> parseJsonMap(Object raw) {
        if (raw == null) return Map.of();
        if (raw instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            m.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text)) return Map.of();
        try {
            return JsonSupport.MAPPER.readValue(text, new TypeReference<>() {});
        } catch (Exception e) {
            throw new IllegalArgumentException("Expected JSON object: " + e.getMessage(), e);
        }
    }
}
