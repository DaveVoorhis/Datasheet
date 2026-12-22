package org.reldb.datasheet.report;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.derived.DerivedDataService;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.form.FormPredicateEvaluator;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.ReportEventRequest;
import org.reldb.datasheet.sdk.ReportEventResponse;
import org.reldb.datasheet.sdk.TableMetadata;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Executes a {@link ReportDefinition} against any Datasheet datasource (SQL, View, File, REST,
 * Programmatic, Git, ds://, Form, Application, Report, or System), evaluating computed columns,
 * filters, multi-level breakpoints with subtotals, KPI summary bars, secondary datasets, and
 * 2D/3D chart aggregations.
 */
@RequiredArgsConstructor
public class ReportExecutionEngine {

    public static final int DEFAULT_MAX_ROWS = 10_000;
    private static final int FETCH_PAGE_SIZE = 1_000;

    private final DataProviderRegistry providerRegistry;
    private final DerivedDataService derivedDataService;
    @Setter
    private volatile IamService iamService;
    @Setter
    private volatile ReportCodeBehindService codeBehindService;

    public EvaluatedReport execute(
            ReportDefinition report,
            Map<String, String> runtimeViewParams,
            String runtimeFilter,
            boolean darkThemeCharts) throws Exception {
        return execute(report, runtimeViewParams, runtimeFilter, darkThemeCharts, "PREVIEW");
    }

    public EvaluatedReport execute(
            ReportDefinition report,
            Map<String, String> runtimeViewParams,
            String runtimeFilter,
            boolean darkThemeCharts,
            String outputFormat) throws Exception {
        if (report == null) {
            throw new IllegalArgumentException("Report definition must not be null");
        }
        Instant now = Instant.now();
        Map<String, String> mergedParams = new LinkedHashMap<>(report.viewParameters());
        if (runtimeViewParams != null) {
            runtimeViewParams.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null) {
                    mergedParams.put(k.trim(), v);
                }
            });
        }
        String effectiveRuntimeFilter = runtimeFilter;
        boolean codeBehindOverrodeFilter = false;
        ReportDefinition effectiveReport = report;
        boolean runCodeBehind = codeBehindService != null
                && report.codeBehind() != null
                && report.codeBehind().isActive();
        String fmt = (outputFormat == null || outputFormat.isBlank()) ? "PREVIEW" : outputFormat.trim().toUpperCase(Locale.ROOT);

        if (runCodeBehind) {
            ReportEventResponse beforeResp = codeBehindService.dispatchEvent(
                    effectiveReport,
                    ReportEventRequest.builder()
                            .eventType(ReportEventRequest.EventType.BEFORE_EXECUTE)
                            .outputFormat(fmt)
                            .viewParams(mergedParams)
                            .runtimeFilter(effectiveRuntimeFilter)
                            .build());
            assertCodeBehindOk("BEFORE_EXECUTE", beforeResp);
            if (beforeResp.getSetViewParams() != null) {
                beforeResp.getSetViewParams().forEach((k, v) -> {
                    if (k != null && !k.isBlank() && v != null) {
                        mergedParams.put(k.trim(), v);
                    }
                });
            }
            if (beforeResp.getExtraVariables() != null) {
                beforeResp.getExtraVariables().forEach((k, v) -> {
                    if (k != null && !k.isBlank() && v != null) {
                        mergedParams.put(k.trim(), String.valueOf(v));
                    }
                });
            }
            if (beforeResp.getOverrideFilter() != null) {
                effectiveRuntimeFilter = beforeResp.getOverrideFilter().isBlank() ? null : beforeResp.getOverrideFilter();
                codeBehindOverrodeFilter = true;
            }
            if (beforeResp.getTitleOverride() != null || beforeResp.getSubtitleOverride() != null) {
                effectiveReport = effectiveReport.withTitleAndSubtitle(
                        beforeResp.getTitleOverride() != null ? beforeResp.getTitleOverride() : effectiveReport.title(),
                        beforeResp.getSubtitleOverride() != null ? beforeResp.getSubtitleOverride() : effectiveReport.subtitle());
            }
        }

        DatasetResult primary = loadDataset(
                effectiveReport.datasourceId(),
                effectiveReport.tableName(),
                mergedParams,
                effectiveReport.filter(),
                effectiveRuntimeFilter);

        List<ReportColumn> effectiveColumns = resolveReportColumns(effectiveReport, primary.schema(), primary.rows());
        List<Map<String, Object>> computedRows = computeColumnExpressions(primary.rows(), effectiveColumns, mergedParams);

        if (runCodeBehind) {
            ReportEventResponse xformResp = codeBehindService.dispatchEvent(
                    effectiveReport,
                    ReportEventRequest.builder()
                            .eventType(ReportEventRequest.EventType.TRANSFORM_ROWS)
                            .outputFormat(fmt)
                            .viewParams(mergedParams)
                            .runtimeFilter(effectiveRuntimeFilter)
                            .rows(computedRows)
                            .build());
            assertCodeBehindOk("TRANSFORM_ROWS", xformResp);
            if (xformResp.getRows() != null) {
                List<Map<String, Object>> replaced = new ArrayList<>(xformResp.getRows().size());
                for (Map<String, Object> r : xformResp.getRows()) {
                    replaced.add(r == null ? new LinkedHashMap<>() : new LinkedHashMap<>(r));
                }
                computedRows = replaced;
                if (effectiveReport.columns().isEmpty()) {
                    effectiveColumns = inferColumns(primary.schema(), computedRows);
                }
            }
            if (xformResp.getExtraVariables() != null) {
                xformResp.getExtraVariables().forEach((k, v) -> {
                    if (k != null && !k.isBlank() && v != null) {
                        mergedParams.put(k.trim(), String.valueOf(v));
                    }
                });
            }
        }

        List<Map<String, Object>> sortedRows = effectiveReport.isGridMode()
                ? sortRowsForGridReport(computedRows, effectiveReport.gridLayout(), effectiveColumns)
                : sortRowsForReport(computedRows, effectiveReport.breakpoints(), effectiveColumns);
        List<EvaluatedReport.EvaluatedGroup> groups = buildBreakpointGroups(
                sortedRows, effectiveReport.breakpoints(), 0, effectiveColumns, effectiveReport, mergedParams, now);

        EvaluatedReport.EvaluatedSummaryBar summaryBar = buildSummaryBar(
                effectiveReport.summaryBar(), sortedRows, effectiveColumns, effectiveReport, mergedParams, now);

        Map<String, EvaluatedReport.EvaluatedChart> chartMap = new LinkedHashMap<>();
        for (ReportChart chart : effectiveReport.charts()) {
            EvaluatedReport.EvaluatedChart evalChart = evaluateChart(
                    chart, effectiveReport, sortedRows, mergedParams, now, darkThemeCharts);
            chartMap.put(chart.id(), evalChart);
        }

        List<EvaluatedReport.EvaluatedSection> evaluatedSections = evaluateSections(
                effectiveReport, sortedRows, effectiveColumns, mergedParams, chartMap, now);

        EvaluatedReport.EvaluatedBand resolvedHeader = evaluateBand(effectiveReport.header(), effectiveReport, mergedParams, sortedRows, now);
        EvaluatedReport.EvaluatedBand resolvedFooter = evaluateBand(effectiveReport.footer(), effectiveReport, mergedParams, sortedRows, now);

        if (runCodeBehind) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("totalRowCount", sortedRows.size());
            summary.put("truncated", primary.truncated());
            summary.put("headerTitle", resolvedHeader.title());
            summary.put("headerSubtitle", resolvedHeader.subtitle());
            summary.put("footerLeft", resolvedFooter.leftText());
            summary.put("footerCenter", resolvedFooter.centerText());
            summary.put("footerRight", resolvedFooter.rightText());
            summary.put("summaryBarLabel", summaryBar.label());
            summary.put("sectionCount", evaluatedSections.size());
            summary.put("chartCount", chartMap.size());
            ReportEventResponse afterResp = codeBehindService.dispatchEvent(
                    effectiveReport,
                    ReportEventRequest.builder()
                            .eventType(ReportEventRequest.EventType.AFTER_EVALUATE)
                            .outputFormat(fmt)
                            .viewParams(mergedParams)
                            .runtimeFilter(effectiveRuntimeFilter)
                            .summary(summary)
                            .build());
            assertCodeBehindOk("AFTER_EVALUATE", afterResp);
            if (afterResp.getTitleOverride() != null || afterResp.getSubtitleOverride() != null) {
                effectiveReport = effectiveReport.withTitleAndSubtitle(
                        afterResp.getTitleOverride() != null ? afterResp.getTitleOverride() : effectiveReport.title(),
                        afterResp.getSubtitleOverride() != null ? afterResp.getSubtitleOverride() : effectiveReport.subtitle());
            }
            if (afterResp.getHeaderOverrides() != null) {
                resolvedHeader = applyBandOverrides(resolvedHeader, afterResp.getHeaderOverrides());
            }
            if (afterResp.getFooterOverrides() != null) {
                resolvedFooter = applyBandOverrides(resolvedFooter, afterResp.getFooterOverrides());
            }
            if (afterResp.getSummaryBarLabelOverride() != null) {
                summaryBar = new EvaluatedReport.EvaluatedSummaryBar(
                        summaryBar.enabled(),
                        afterResp.getSummaryBarLabelOverride(),
                        summaryBar.position(),
                        summaryBar.showRowCount(),
                        summaryBar.totalRowCount(),
                        summaryBar.metrics(),
                        summaryBar.formattedColumnAggregates(),
                        summaryBar.backgroundColor());
            }
            if (afterResp.getSectionOverrides() != null && !afterResp.getSectionOverrides().isEmpty()) {
                Map<String, Map<String, String>> secOvs = afterResp.getSectionOverrides();
                List<EvaluatedReport.EvaluatedSection> patched = new ArrayList<>(evaluatedSections.size());
                for (EvaluatedReport.EvaluatedSection s : evaluatedSections) {
                    Map<String, String> ov = secOvs.get(s.section().id());
                    if (ov == null || ov.isEmpty()) {
                        patched.add(s);
                        continue;
                    }
                    String nextTitle = ov.getOrDefault("title", s.resolvedTitle());
                    String nextSubtitle = ov.getOrDefault("subtitle", s.resolvedSubtitle());
                    String nextMd = ov.containsKey("content") ? ov.get("content") : s.resolvedContentMarkdown();
                    String nextHtml = ov.containsKey("content")
                            ? (nextMd == null ? null : ReportExpressionEvaluator.markdownToHtml(nextMd))
                            : s.resolvedContentHtml();
                    patched.add(new EvaluatedReport.EvaluatedSection(
                            s.section(), nextTitle, nextSubtitle, nextMd, nextHtml,
                            s.metrics(), s.columns(), s.rows(), s.formattedSummaryTotals(), s.charts()));
                }
                evaluatedSections = patched;
            }
        }

        List<EvaluatedReport.FilterableField> filterFields = buildFilterableFields(
                primary.schema(),
                codeBehindOverrodeFilter ? primary.rows() : primary.baseRows(),
                effectiveReport.columns());

        EvaluatedGridReport evaluatedGrid = effectiveReport.isGridMode()
                ? evaluateGridReport(effectiveReport, sortedRows, mergedParams, chartMap, now)
                : null;

        return new EvaluatedReport(
                effectiveReport,
                now,
                Collections.unmodifiableMap(mergedParams),
                effectiveColumns,
                sortedRows.size(),
                primary.truncated(),
                groups,
                sortedRows,
                summaryBar,
                evaluatedSections,
                Collections.unmodifiableMap(chartMap),
                resolvedHeader,
                resolvedFooter,
                filterFields,
                evaluatedGrid);
    }

    private static void assertCodeBehindOk(String phase, ReportEventResponse resp) {
        if (resp == null) {
            return;
        }
        if (resp.isCancel() || !resp.isSuccess()) {
            String msg = (resp.getError() != null && !resp.getError().isBlank())
                    ? resp.getError()
                    : ((resp.getMessage() != null && !resp.getMessage().isBlank())
                            ? resp.getMessage()
                            : "Report code-behind cancelled execution during " + phase);
            throw new IllegalStateException(msg);
        }
    }

    private static EvaluatedReport.EvaluatedBand applyBandOverrides(
            EvaluatedReport.EvaluatedBand base,
            Map<String, String> ov) {
        String nextRichText = ov.containsKey("richContent") ? ov.get("richContent") : base.richContentText();
        String nextRichHtml = ov.containsKey("richContent")
                ? (nextRichText == null ? null : ReportExpressionEvaluator.markdownToHtml(nextRichText))
                : base.richContentHtml();
        return new EvaluatedReport.EvaluatedBand(
                base.visible(),
                ov.getOrDefault("title", base.title()),
                ov.getOrDefault("subtitle", base.subtitle()),
                ov.getOrDefault("leftText", base.leftText()),
                ov.getOrDefault("centerText", base.centerText()),
                ov.getOrDefault("rightText", base.rightText()),
                nextRichHtml,
                nextRichText,
                base.showGeneratedDate(),
                base.showPageNumber(),
                base.showPageCount(),
                base.showLogo(),
                base.backgroundColor(),
                base.textColor());
    }

    // ==================== Dataset Loading ====================

    private record DatasetResult(
            TableMetadata schema,
            List<Map<String, Object>> baseRows,
            List<Map<String, Object>> rows,
            boolean truncated) {
    }

    private DatasetResult loadDataset(
            String datasourceId,
            String tableName,
            Map<String, String> viewParams,
            String baseFilter,
            String runtimeFilter) throws Exception {
        if (datasourceId == null || datasourceId.isBlank() || tableName == null || tableName.isBlank()) {
            return new DatasetResult(null, List.of(), List.of(), false);
        }
        String ds = datasourceId.trim();
        String tbl = tableName.trim();
        if (iamService != null) {
            iamService.requireTablePermission(ds, tbl, "read");
        }

        List<Map<String, Object>> collected = new ArrayList<>();
        TableMetadata schema;
        boolean truncated = false;

        if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(ds) && derivedDataService != null) {
            int offset = 0;
            String cursor = null;
            TableMetadata resolvedSchema = null;
            while (true) {
                int fetchSize = Math.min(FETCH_PAGE_SIZE, DEFAULT_MAX_ROWS - collected.size());
                Map<String, Object> invoked = derivedDataService.invoke(
                        tbl, viewParams, fetchSize, offset, cursor, null, null, null, null, false);
                if (resolvedSchema == null && invoked.get("schema") instanceof TableMetadata tm) {
                    resolvedSchema = tm;
                }
                Object rawRows = invoked.get("rows");
                int added = 0;
                if (rawRows instanceof List<?> list) {
                    for (Object item : list) {
                        if (item instanceof Map<?, ?> m) {
                            Map<String, Object> copy = new LinkedHashMap<>();
                            m.forEach((k, v) -> copy.put(String.valueOf(k), v));
                            collected.add(copy);
                            added++;
                        }
                    }
                }
                QueryResult.PageInfo pageInfo = invoked.get("pageInfo") instanceof QueryResult.PageInfo pi ? pi : null;
                if (added == 0 || pageInfo == null || !pageInfo.hasMore()) {
                    break;
                }
                if (collected.size() >= DEFAULT_MAX_ROWS) {
                    truncated = true;
                    break;
                }
                String nextCursor = pageInfo.nextCursor();
                if (nextCursor != null && !nextCursor.equals(cursor)) {
                    cursor = nextCursor;
                } else {
                    cursor = null;
                    offset += added;
                }
            }
            schema = resolvedSchema;
        } else {
            GridDataProvider provider = providerRegistry.resolve(ds);
            String canonicalDs = provider.canonicalizeDatasourceId(ds);
            schema = provider.inspectTable(canonicalDs, tbl);
            Map<String, String> queryParams = new LinkedHashMap<>();
            if (viewParams != null) {
                viewParams.forEach((k, v) -> queryParams.put("param." + k, v));
            }
            int offset = 0;
            String cursor = null;
            while (true) {
                int fetchSize = Math.min(FETCH_PAGE_SIZE, DEFAULT_MAX_ROWS - collected.size());
                QueryResult page = provider.listRows(
                        canonicalDs, tbl, queryParams, fetchSize, offset, cursor,
                        null, null, null, null, false);
                List<Map<String, Object>> pageRows = page.getRows();
                if (pageRows == null || pageRows.isEmpty()) {
                    break;
                }
                for (Map<String, Object> r : pageRows) {
                    collected.add(new LinkedHashMap<>(r));
                }
                if (page.getPageInfo() == null || !page.getPageInfo().hasMore()) {
                    break;
                }
                if (collected.size() >= DEFAULT_MAX_ROWS) {
                    truncated = true;
                    break;
                }
                String nextCursor = page.getPageInfo().nextCursor();
                if (nextCursor != null && !nextCursor.equals(cursor)) {
                    cursor = nextCursor;
                } else {
                    cursor = null;
                    offset += pageRows.size();
                }
            }
        }

        FormPredicateEvaluator.CompiledPredicate compiledBase =
                (baseFilter == null || baseFilter.isBlank()) ? null : FormPredicateEvaluator.parse(baseFilter);
        FormPredicateEvaluator.CompiledPredicate compiledRuntime =
                (runtimeFilter == null || runtimeFilter.isBlank()) ? null : FormPredicateEvaluator.parse(runtimeFilter);
        Map<String, String> safeParams = viewParams == null ? Map.of() : viewParams;
        List<Map<String, Object>> baseRows = new ArrayList<>(collected.size());
        for (Map<String, Object> row : collected) {
            if (compiledBase != null && !compiledBase.test(row, safeParams)) {
                continue;
            }
            baseRows.add(row);
        }
        List<Map<String, Object>> filtered;
        if (compiledRuntime == null) {
            filtered = baseRows;
        } else {
            filtered = new ArrayList<>(baseRows.size());
            for (Map<String, Object> row : baseRows) {
                if (compiledRuntime.test(row, safeParams)) {
                    filtered.add(row);
                }
            }
        }
        return new DatasetResult(schema, baseRows, filtered, truncated);
    }

    private static final int MAX_FILTER_SAMPLE_VALUES = 25;
    private static final int MAX_FILTER_SAMPLE_LENGTH = 120;

    private static List<EvaluatedReport.FilterableField> buildFilterableFields(
            TableMetadata schema,
            List<Map<String, Object>> sampleRows,
            List<ReportColumn> reportColumns) {
        Map<String, String> labelByLower = new LinkedHashMap<>();
        if (reportColumns != null) {
            for (ReportColumn col : reportColumns) {
                if (col != null && col.expression() == null && col.fieldName() != null && !col.fieldName().isBlank()) {
                    String key = col.fieldName().toLowerCase(Locale.ROOT);
                    labelByLower.putIfAbsent(key, col.label() != null && !col.label().isBlank() ? col.label() : col.fieldName());
                }
            }
        }

        class FieldAcc {
            final String name;
            final String label;
            String dataType;
            final LinkedHashSet<String> samples = new LinkedHashSet<>();

            FieldAcc(String name, String label, String dataType) {
                this.name = name;
                this.label = label;
                this.dataType = dataType;
            }
        }

        Map<String, FieldAcc> fields = new LinkedHashMap<>();
        if (schema != null && schema.columns() != null) {
            for (ColumnMetadata col : schema.columns()) {
                if (col == null || col.name() == null || col.name().isBlank()) {
                    continue;
                }
                String name = col.name();
                String key = name.toLowerCase(Locale.ROOT);
                String dataType = (col.datasheetType() == null ? DatasheetType.STRING : col.datasheetType()).name();
                String label = labelByLower.getOrDefault(key, name);
                fields.putIfAbsent(key, new FieldAcc(name, label, dataType));
            }
        }

        List<Map<String, Object>> safeRows = sampleRows == null ? List.of() : sampleRows;
        for (Map<String, Object> row : safeRows) {
            if (row == null) {
                continue;
            }
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                String rawKey = entry.getKey();
                if (rawKey == null || rawKey.isBlank() || rawKey.startsWith("_")) {
                    continue;
                }
                String lower = rawKey.toLowerCase(Locale.ROOT);
                Object val = entry.getValue();
                FieldAcc acc = fields.get(lower);
                if (acc == null) {
                    String inferred = inferSampleDataType(val);
                    acc = new FieldAcc(rawKey, labelByLower.getOrDefault(lower, rawKey), inferred);
                    fields.put(lower, acc);
                } else if ("STRING".equals(acc.dataType) && schema == null && val != null) {
                    String inferred = inferSampleDataType(val);
                    if (!"STRING".equals(inferred)) {
                        acc.dataType = inferred;
                    }
                }
            }
        }

        if (fields.isEmpty() && reportColumns != null) {
            for (ReportColumn col : reportColumns) {
                if (col == null || col.expression() != null || col.fieldName() == null || col.fieldName().isBlank()) {
                    continue;
                }
                String key = col.fieldName().toLowerCase(Locale.ROOT);
                String dt = switch (col.effectiveFormat()) {
                    case INTEGER -> "INTEGER";
                    case DECIMAL, CURRENCY, PERCENT -> "DECIMAL";
                    case BOOLEAN -> "BOOLEAN";
                    case DATE -> "DATE";
                    case TIMESTAMP -> "TIMESTAMP";
                    default -> "STRING";
                };
                String label = (col.label() != null && !col.label().isBlank()) ? col.label() : col.fieldName();
                fields.putIfAbsent(key, new FieldAcc(col.fieldName(), label, dt));
            }
        }

        for (Map<String, Object> row : safeRows) {
            if (row == null) {
                continue;
            }
            for (FieldAcc acc : fields.values()) {
                if (acc.samples.size() >= MAX_FILTER_SAMPLE_VALUES) {
                    continue;
                }
                Object val = ReportExpressionEvaluator.resolveFieldValue(row, acc.name);
                if (val == null || val instanceof Map<?, ?> || val instanceof java.util.Collection<?>) {
                    continue;
                }
                String str = String.valueOf(val).trim();
                if (str.isEmpty() || str.length() > MAX_FILTER_SAMPLE_LENGTH) {
                    continue;
                }
                acc.samples.add(str);
            }
        }

        List<EvaluatedReport.FilterableField> out = new ArrayList<>(fields.size());
        for (FieldAcc acc : fields.values()) {
            List<String> sortedSamples = new ArrayList<>(acc.samples);
            boolean numeric = "INTEGER".equalsIgnoreCase(acc.dataType) || "DECIMAL".equalsIgnoreCase(acc.dataType);
            sortedSamples.sort((a, b) -> {
                if (numeric) {
                    BigDecimal ba = ReportExpressionEvaluator.toNumericOrNull(a);
                    BigDecimal bb = ReportExpressionEvaluator.toNumericOrNull(b);
                    if (ba != null && bb != null) {
                        int cmp = ba.compareTo(bb);
                        if (cmp != 0) {
                            return cmp;
                        }
                    }
                }
                return a.compareToIgnoreCase(b);
            });
            out.add(new EvaluatedReport.FilterableField(acc.name, acc.label, acc.dataType, sortedSamples));
        }
        return List.copyOf(out);
    }

    private static String inferSampleDataType(Object val) {
        if (val instanceof Boolean) {
            return "BOOLEAN";
        }
        if (val instanceof Integer || val instanceof Long || val instanceof Short || val instanceof Byte) {
            return "INTEGER";
        }
        if (val instanceof Number) {
            return "DECIMAL";
        }
        return "STRING";
    }

    private List<ReportColumn> resolveReportColumns(
            ReportDefinition report,
            TableMetadata schema,
            List<Map<String, Object>> rows) {
        if (!report.columns().isEmpty()) {
            return report.columns();
        }
        return inferColumns(schema, rows);
    }

    private List<ReportColumn> inferColumns(TableMetadata schema, List<Map<String, Object>> rows) {
        List<ReportColumn> out = new ArrayList<>();
        if (schema != null && schema.columns() != null && !schema.columns().isEmpty()) {
            for (ColumnMetadata col : schema.columns()) {
                ReportValueFormat fmt = switch (col.datasheetType() == null ? DatasheetType.STRING : col.datasheetType()) {
                    case INTEGER -> ReportValueFormat.INTEGER;
                    case DECIMAL -> ReportValueFormat.DECIMAL;
                    case BOOLEAN -> ReportValueFormat.BOOLEAN;
                    case DATE -> ReportValueFormat.DATE;
                    case TIMESTAMP -> ReportValueFormat.TIMESTAMP;
                    default -> ReportValueFormat.TEXT;
                };
                String align = (fmt == ReportValueFormat.INTEGER || fmt == ReportValueFormat.DECIMAL)
                        ? "RIGHT"
                        : (fmt == ReportValueFormat.BOOLEAN ? "CENTER" : "LEFT");
                ReportAggregateType agg = (!col.primaryKey() && (fmt == ReportValueFormat.INTEGER || fmt == ReportValueFormat.DECIMAL))
                        ? ReportAggregateType.SUM
                        : ReportAggregateType.NONE;
                out.add(new ReportColumn(
                        col.name(), col.name(), null, fmt, "$",
                        fmt == ReportValueFormat.DECIMAL ? 2 : null, align, null,
                        Boolean.TRUE, "NONE", null, agg));
            }
            return out;
        }
        if (!rows.isEmpty()) {
            for (String key : rows.getFirst().keySet()) {
                out.add(ReportColumn.simple(key));
            }
        }
        return out;
    }

    private List<Map<String, Object>> computeColumnExpressions(
            List<Map<String, Object>> rows,
            List<ReportColumn> columns,
            Map<String, String> params) {
        List<ReportColumn> computed = columns.stream()
                .filter(c -> c.expression() != null && !c.expression().isBlank())
                .toList();
        if (computed.isEmpty()) {
            return rows;
        }
        record CompiledCol(String fieldName, FormPredicateEvaluator.CompiledPredicate expr) {
        }
        List<CompiledCol> compiledCols = new ArrayList<>(computed.size());
        for (ReportColumn col : computed) {
            compiledCols.add(new CompiledCol(col.fieldName(), FormPredicateEvaluator.parse(col.expression())));
        }
        Map<String, String> safeParams = params == null ? Map.of() : params;
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> copy = new LinkedHashMap<>(row);
            for (CompiledCol col : compiledCols) {
                copy.put(col.fieldName(), col.expr().evaluate(copy, safeParams));
            }
            out.add(copy);
        }
        return out;
    }

    // ==================== Sorting & Breakpoint Grouping ====================

    private List<Map<String, Object>> sortRowsForReport(
            List<Map<String, Object>> rows,
            List<ReportBreakpoint> breakpoints,
            List<ReportColumn> columns) {
        List<SortSpec> specs = new ArrayList<>();
        for (ReportBreakpoint bp : breakpoints) {
            specs.add(new SortSpec(bp.fieldName(), "DESC".equalsIgnoreCase(bp.sortDirection())));
        }
        columns.stream()
                .filter(c -> "ASC".equalsIgnoreCase(c.sortDirection()) || "DESC".equalsIgnoreCase(c.sortDirection()))
                .sorted(Comparator.comparingInt(c -> c.sortOrder() == null ? Integer.MAX_VALUE : c.sortOrder()))
                .forEach(c -> specs.add(new SortSpec(c.fieldName(), "DESC".equalsIgnoreCase(c.sortDirection()))));
        if (specs.isEmpty()) {
            return rows;
        }
        List<Map<String, Object>> sorted = new ArrayList<>(rows);
        sorted.sort((a, b) -> {
            for (SortSpec s : specs) {
                Object va = ReportExpressionEvaluator.resolveFieldValue(a, s.field());
                Object vb = ReportExpressionEvaluator.resolveFieldValue(b, s.field());
                int cmp = compareValues(va, vb);
                if (cmp != 0) {
                    return s.desc() ? -cmp : cmp;
                }
            }
            return 0;
        });
        return sorted;
    }

    private record SortSpec(String field, boolean desc) {
    }

    private List<EvaluatedReport.EvaluatedGroup> buildBreakpointGroups(
            List<Map<String, Object>> rows,
            List<ReportBreakpoint> breakpoints,
            int level,
            List<ReportColumn> columns,
            ReportDefinition report,
            Map<String, String> params,
            Instant now) {
        if (breakpoints == null || level >= breakpoints.size() || rows.isEmpty()) {
            return List.of();
        }
        ReportBreakpoint bp = breakpoints.get(level);
        Map<String, List<Map<String, Object>>> buckets = new LinkedHashMap<>();
        Map<String, Object> rawKeys = new LinkedHashMap<>();
        Map<String, String> displayLabels = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Object raw = ReportExpressionEvaluator.resolveFieldValue(row, bp.fieldName());
            boolean isBlank = raw == null || String.valueOf(raw).isBlank();
            String bucketKey = isBlank ? "\0BLANK\0" : ("V:" + raw);
            String display = isBlank ? "(Blank)" : String.valueOf(raw);
            buckets.computeIfAbsent(bucketKey, _ -> new ArrayList<>()).add(row);
            rawKeys.putIfAbsent(bucketKey, raw);
            displayLabels.putIfAbsent(bucketKey, display);
        }

        List<EvaluatedReport.EvaluatedGroup> out = new ArrayList<>(buckets.size());
        for (Map.Entry<String, List<Map<String, Object>>> entry : buckets.entrySet()) {
            String bucketKey = entry.getKey();
            String displayVal = displayLabels.get(bucketKey);
            List<Map<String, Object>> grpRows = entry.getValue();
            List<EvaluatedReport.EvaluatedGroup> subgroups = buildBreakpointGroups(
                    grpRows, breakpoints, level + 1, columns, report, params, now);

            Map<String, Object> rawColAggs = new LinkedHashMap<>();
            Map<String, String> fmtColAggs = new LinkedHashMap<>();
            for (ReportColumn col : columns) {
                if (col.effectiveAggregate() != ReportAggregateType.NONE) {
                    Object rawAgg = ReportExpressionEvaluator.computeAggregate(
                            grpRows, col.fieldName(), col.effectiveAggregate());
                    rawColAggs.put(col.fieldName(), rawAgg);
                    fmtColAggs.put(col.fieldName(), formatAggregateValue(col, rawAgg));
                }
            }

            List<EvaluatedReport.EvaluatedMetric> metrics = new ArrayList<>(bp.summaryMetrics().size());
            for (ReportSummaryMetric m : bp.summaryMetrics()) {
                metrics.add(evaluateMetric(m, grpRows));
            }

            Map<String, String> extras = Map.of(
                    "label", bp.label(),
                    "field", bp.fieldName(),
                    "value", displayVal,
                    "count", String.valueOf(grpRows.size()),
                    "rowCount", String.valueOf(grpRows.size()));
            String hdrText = ReportExpressionEvaluator.interpolate(bp.headerTemplate(), report, params, grpRows, extras, now);
            String subLbl = ReportExpressionEvaluator.interpolate(bp.subtotalLabel(), report, params, grpRows, extras, now);

            out.add(new EvaluatedReport.EvaluatedGroup(
                    level,
                    bp,
                    rawKeys.get(bucketKey),
                    displayVal,
                    hdrText,
                    subLbl,
                    grpRows.size(),
                    grpRows,
                    subgroups,
                    Collections.unmodifiableMap(rawColAggs),
                    Collections.unmodifiableMap(fmtColAggs),
                    List.copyOf(metrics)));
        }
        return out;
    }

    private EvaluatedReport.EvaluatedSummaryBar buildSummaryBar(
            ReportSummaryBar bar,
            List<Map<String, Object>> rows,
            List<ReportColumn> columns,
            ReportDefinition report,
            Map<String, String> params,
            Instant now) {
        ReportSummaryBar safe = bar == null ? ReportSummaryBar.disabled() : bar;
        List<EvaluatedReport.EvaluatedMetric> metrics = new ArrayList<>();
        for (ReportSummaryMetric m : safe.metrics()) {
            metrics.add(evaluateMetric(m, rows));
        }
        Map<String, String> colAggs = new LinkedHashMap<>();
        for (ReportColumn col : columns) {
            if (col.effectiveAggregate() != ReportAggregateType.NONE) {
                Object rawAgg = ReportExpressionEvaluator.computeAggregate(
                        rows, col.fieldName(), col.effectiveAggregate());
                colAggs.put(col.fieldName(), formatAggregateValue(col, rawAgg));
            }
        }
        String label = ReportExpressionEvaluator.interpolate(
                safe.label(), report, params, rows, Map.of("count", String.valueOf(rows.size())), now);
        return new EvaluatedReport.EvaluatedSummaryBar(
                safe.isEnabled(),
                label,
                safe.effectivePosition(),
                safe.isShowRowCount(),
                rows.size(),
                List.copyOf(metrics),
                Collections.unmodifiableMap(colAggs),
                safe.backgroundColor());
    }

    private EvaluatedReport.EvaluatedMetric evaluateMetric(ReportSummaryMetric metric, List<Map<String, Object>> rows) {
        Object raw = ReportExpressionEvaluator.computeAggregate(
                rows, metric.fieldName(), metric.effectiveAggregate());
        ReportValueFormat fmt = metric.effectiveFormat();
        if (fmt == ReportValueFormat.AUTO
                && (metric.effectiveAggregate() == ReportAggregateType.COUNT
                || metric.effectiveAggregate() == ReportAggregateType.DISTINCT_COUNT)) {
            fmt = ReportValueFormat.INTEGER;
        }
        String formatted = ReportExpressionEvaluator.formatValue(raw, fmt, metric.currencySymbol(), metric.decimals());
        if (metric.prefix() != null) {
            formatted = metric.prefix() + formatted;
        }
        if (metric.suffix() != null) {
            formatted = formatted + metric.suffix();
        }
        return new EvaluatedReport.EvaluatedMetric(
                metric.id(),
                metric.label(),
                metric.fieldName(),
                metric.effectiveAggregate(),
                raw,
                formatted,
                metric.accentColor());
    }

    // ==================== Sections & Charts ====================

    private List<EvaluatedReport.EvaluatedSection> evaluateSections(
            ReportDefinition report,
            List<Map<String, Object>> primaryRows,
            List<ReportColumn> primaryColumns,
            Map<String, String> params,
            Map<String, EvaluatedReport.EvaluatedChart> chartMap,
            Instant now) throws Exception {
        List<ReportSection> rawSections = report.sections();
        if (rawSections.isEmpty()) {
            // Default minimal body layout when no explicit sections were configured
            rawSections = buildDefaultSections(report);
        }
        List<EvaluatedReport.EvaluatedSection> out = new ArrayList<>(rawSections.size());
        for (ReportSection sec : rawSections) {
            if (!sec.isVisible()) {
                continue;
            }
            String resTitle = sec.title() == null ? null
                    : ReportExpressionEvaluator.interpolate(sec.title(), report, params, primaryRows, Map.of(), now);
            String resSubtitle = sec.subtitle() == null ? null
                    : ReportExpressionEvaluator.interpolate(sec.subtitle(), report, params, primaryRows, Map.of(), now);
            String resMarkdown = sec.content() == null ? null
                    : ReportExpressionEvaluator.interpolate(sec.content(), report, params, primaryRows, Map.of(), now);
            String resHtml = resMarkdown == null ? null : ReportExpressionEvaluator.markdownToHtml(resMarkdown);

            List<Map<String, Object>> metricScopeRows = primaryRows;
            if (sec.sectionType() == ReportSectionType.KPI_SUMMARY_BAR
                    && sec.datasourceId() != null && sec.tableName() != null) {
                metricScopeRows = loadDataset(sec.datasourceId(), sec.tableName(), params, sec.filter(), null).rows();
            } else if (sec.filter() != null && !sec.filter().isBlank()) {
                FormPredicateEvaluator.CompiledPredicate secFilter = FormPredicateEvaluator.parse(sec.filter());
                Map<String, String> safeParams = params == null ? Map.of() : params;
                metricScopeRows = primaryRows.stream()
                        .filter(r -> secFilter.test(r, safeParams))
                        .toList();
            }
            List<EvaluatedReport.EvaluatedMetric> metrics = new ArrayList<>();
            for (ReportSummaryMetric m : sec.metrics()) {
                metrics.add(evaluateMetric(m, metricScopeRows));
            }

            List<ReportColumn> secCols = List.of();
            List<Map<String, Object>> secRows = List.of();
            Map<String, String> secTotals = Map.of();

            if (sec.sectionType() == ReportSectionType.SUB_DATASET_TABLE
                    && sec.datasourceId() != null && sec.tableName() != null) {
                DatasetResult sub = loadDataset(sec.datasourceId(), sec.tableName(), params, sec.filter(), null);
                secCols = sec.columns().isEmpty() ? inferColumns(sub.schema(), sub.rows()) : sec.columns();
                secRows = sortRowsForReport(
                        computeColumnExpressions(sub.rows(), secCols, params),
                        List.of(),
                        secCols);
                Map<String, String> totals = new LinkedHashMap<>();
                for (ReportColumn c : secCols) {
                    if (c.effectiveAggregate() != ReportAggregateType.NONE) {
                        Object rawAgg = ReportExpressionEvaluator.computeAggregate(
                                secRows, c.fieldName(), c.effectiveAggregate());
                        totals.put(c.fieldName(), formatAggregateValue(c, rawAgg));
                    }
                }
                secTotals = Collections.unmodifiableMap(totals);
            } else if (sec.sectionType() == ReportSectionType.SUMMARY_TABLE) {
                SummaryRollup rollup = buildSummaryTable(report, sec, primaryRows, primaryColumns, params);
                secCols = rollup.columns();
                secRows = rollup.rows();
                secTotals = rollup.totals();
            }

            List<EvaluatedReport.EvaluatedChart> secCharts = new ArrayList<>();
            if (sec.sectionType() == ReportSectionType.CHART) {
                if (sec.chartIds().isEmpty()) {
                    secCharts.addAll(chartMap.values());
                } else {
                    for (String cid : sec.chartIds()) {
                        EvaluatedReport.EvaluatedChart found = chartMap.get(cid);
                        if (found != null) {
                            secCharts.add(found);
                        }
                    }
                }
            }

            out.add(new EvaluatedReport.EvaluatedSection(
                    sec, resTitle, resSubtitle, resMarkdown, resHtml,
                    List.copyOf(metrics), secCols, secRows, secTotals, List.copyOf(secCharts)));
        }
        return out;
    }

    private List<ReportSection> buildDefaultSections(ReportDefinition report) {
        List<ReportSection> defaults = new ArrayList<>();
        defaults.add(new ReportSection(
                "auto-banner", ReportSectionType.TITLE_BANNER, ReportSectionPlacement.REPORT_HEADER,
                report.title(), report.subtitle(), null,
                null, null, null, null, List.of(), List.of(), List.of(),
                Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Map.of()));
        if (!report.charts().isEmpty()) {
            defaults.add(new ReportSection(
                    "auto-charts", ReportSectionType.CHART, ReportSectionPlacement.BODY,
                    "Charts & Visualizations", null, null,
                    null, null, null, null,
                    report.charts().stream().map(ReportChart::id).toList(),
                    List.of(), List.of(), Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Map.of()));
        }
        defaults.add(new ReportSection(
                "auto-detail", ReportSectionType.DETAIL_TABLE, ReportSectionPlacement.BODY,
                "Detailed Data", null, null,
                null, null, null, null, List.of(), List.of(), List.of(),
                Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Map.of()));
        return defaults;
    }

    private record SummaryRollup(
            List<ReportColumn> columns,
            List<Map<String, Object>> rows,
            Map<String, String> totals) {
    }

    private SummaryRollup buildSummaryTable(
            ReportDefinition report,
            ReportSection sec,
            List<Map<String, Object>> primaryRows,
            List<ReportColumn> primaryColumns,
            Map<String, String> params) {
        String groupField = sec.groupByField();
        if ((groupField == null || groupField.isBlank()) && !report.breakpoints().isEmpty()) {
            groupField = report.breakpoints().getFirst().fieldName();
        }
        List<ReportColumn> cols = new ArrayList<>();
        if (groupField != null && !groupField.isBlank()) {
            cols.add(new ReportColumn(groupField, groupField, null, ReportValueFormat.TEXT, "$", null, "LEFT", null, Boolean.TRUE, "ASC", 0, ReportAggregateType.NONE));
        }
        cols.add(new ReportColumn("_rowCount", "Records", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", null, Boolean.TRUE, "NONE", null, ReportAggregateType.SUM));
        List<ReportColumn> metricCols = new ArrayList<>();
        if (!sec.columns().isEmpty()) {
            metricCols.addAll(sec.columns());
        } else {
            for (ReportColumn c : primaryColumns) {
                if (c.effectiveAggregate() != ReportAggregateType.NONE
                        && !c.fieldName().equalsIgnoreCase(groupField)) {
                    metricCols.add(c);
                }
            }
        }
        cols.addAll(metricCols);

        List<Map<String, Object>> sourceRows = primaryRows;
        if (sec.filter() != null && !sec.filter().isBlank()) {
            FormPredicateEvaluator.CompiledPredicate secFilter = FormPredicateEvaluator.parse(sec.filter());
            Map<String, String> safeParams = params == null ? Map.of() : params;
            sourceRows = primaryRows.stream()
                    .filter(r -> secFilter.test(r, safeParams))
                    .toList();
        }

        Map<String, List<Map<String, Object>>> buckets = new LinkedHashMap<>();
        if (!sourceRows.isEmpty()) {
            if (groupField == null || groupField.isBlank()) {
                buckets.put("All Records", sourceRows);
            } else {
                for (Map<String, Object> r : sourceRows) {
                    Object raw = ReportExpressionEvaluator.resolveFieldValue(r, groupField);
                    String key = raw == null || String.valueOf(raw).isBlank() ? "(Blank)" : String.valueOf(raw);
                    buckets.computeIfAbsent(key, _ -> new ArrayList<>()).add(r);
                }
            }
        }

        List<Map<String, Object>> summaryRows = new ArrayList<>(buckets.size());
        for (Map.Entry<String, List<Map<String, Object>>> entry : buckets.entrySet()) {
            Map<String, Object> row = new LinkedHashMap<>();
            if (groupField != null && !groupField.isBlank()) {
                row.put(groupField, entry.getKey());
            }
            row.put("_rowCount", entry.getValue().size());
            for (ReportColumn mc : metricCols) {
                ReportAggregateType agg = mc.effectiveAggregate() == ReportAggregateType.NONE
                        ? ReportAggregateType.SUM
                        : mc.effectiveAggregate();
                row.put(mc.fieldName(), ReportExpressionEvaluator.computeAggregate(entry.getValue(), mc.fieldName(), agg));
            }
            summaryRows.add(row);
        }
        summaryRows = sortRowsForReport(summaryRows, List.of(), cols);

        Map<String, String> totals = new LinkedHashMap<>();
        totals.put("_rowCount", ReportExpressionEvaluator.formatValue(sourceRows.size(), ReportValueFormat.INTEGER, "$", 0));
        for (ReportColumn mc : metricCols) {
            ReportAggregateType agg = mc.effectiveAggregate() == ReportAggregateType.NONE
                    ? ReportAggregateType.SUM
                    : mc.effectiveAggregate();
            Object rawTotal = ReportExpressionEvaluator.computeAggregate(sourceRows, mc.fieldName(), agg);
            totals.put(mc.fieldName(), formatAggregateValue(mc, rawTotal));
        }
        return new SummaryRollup(List.copyOf(cols), List.copyOf(summaryRows), Collections.unmodifiableMap(totals));
    }

    private EvaluatedReport.EvaluatedChart evaluateChart(
            ReportChart chart,
            ReportDefinition report,
            List<Map<String, Object>> primaryRows,
            Map<String, String> params,
            Instant now,
            boolean darkThemeCharts) throws Exception {
        List<Map<String, Object>> rows;
        if (chart.datasourceId() != null && chart.tableName() != null) {
            DatasetResult custom = loadDataset(chart.datasourceId(), chart.tableName(), params, chart.filter(), null);
            List<ReportColumn> cols = inferColumns(custom.schema(), custom.rows());
            rows = computeColumnExpressions(custom.rows(), cols, params);
        } else if (chart.filter() != null && !chart.filter().isBlank()) {
            FormPredicateEvaluator.CompiledPredicate chartFilter = FormPredicateEvaluator.parse(chart.filter());
            Map<String, String> safeParams = params == null ? Map.of() : params;
            rows = primaryRows.stream()
                    .filter(r -> chartFilter.test(r, safeParams))
                    .toList();
        } else {
            rows = primaryRows;
        }

        String resTitle = ReportExpressionEvaluator.interpolate(chart.title(), report, params, rows, Map.of(), now);
        String resSubtitle = chart.subtitle() == null ? null
                : ReportExpressionEvaluator.interpolate(chart.subtitle(), report, params, rows, Map.of(), now);

        ReportChartType type = chart.chartType() == null ? ReportChartType.BAR : chart.chartType();
        String categoryField = chart.categoryField();
        String seriesField = chart.seriesField();
        List<String> valueFields = chart.valueFields();
        String zField = chart.zField();

        List<String> categories = new ArrayList<>();
        List<EvaluatedReport.ChartSeriesData> seriesList = new ArrayList<>();
        List<EvaluatedReport.EvaluatedPoint3D> points3D = new ArrayList<>();
        List<List<Double>> zMatrix = new ArrayList<>();
        List<String> xLabels = new ArrayList<>();
        List<String> yLabels = new ArrayList<>();
        double minZ = 0.0;
        double maxZ = 100.0;
        double gaugeValue = 0.0;
        double gaugeMin = 0.0;
        double gaugeMax = 100.0;

        if (type == ReportChartType.GAUGE) {
            String vf = valueFields.isEmpty() ? null : valueFields.getFirst();
            Object aggVal = ReportExpressionEvaluator.computeAggregate(rows, vf, chart.aggregate());
            BigDecimal bd = ReportExpressionEvaluator.toNumericOrNull(aggVal);
            gaugeValue = bd == null ? 0.0 : bd.doubleValue();
            gaugeMin = asDouble(chart.properties().get("min"), 0.0);
            double defaultMax = gaugeValue > 100.0 ? Math.ceil(gaugeValue * 1.25) : 100.0;
            gaugeMax = asDouble(chart.properties().get("max"), defaultMax);
            categories = List.of(chart.yAxisLabel() != null ? chart.yAxisLabel() : (vf == null ? "Value" : vf));
            seriesList = List.of(new EvaluatedReport.ChartSeriesData(chart.title(), List.of(gaugeValue)));
        } else if (type == ReportChartType.SCATTER || type == ReportChartType.BUBBLE
                || type == ReportChartType.SCATTER_3D || type == ReportChartType.LINE_3D) {
            String yField = valueFields.isEmpty() ? null : valueFields.getFirst();
            String effectiveZ = zField != null ? zField : (valueFields.size() > 1 ? valueFields.get(1) : null);
            Map<String, List<EvaluatedReport.EvaluatedPoint3D>> bySeries = new LinkedHashMap<>();
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> r = rows.get(i);
                BigDecimal xv = ReportExpressionEvaluator.toNumericOrNull(ReportExpressionEvaluator.resolveFieldValue(r, categoryField));
                double x = xv == null ? (i + 1.0) : xv.doubleValue();
                BigDecimal yv = ReportExpressionEvaluator.toNumericOrNull(ReportExpressionEvaluator.resolveFieldValue(r, yField));
                double y = yv == null ? 0.0 : yv.doubleValue();
                BigDecimal zv = effectiveZ != null
                        ? ReportExpressionEvaluator.toNumericOrNull(ReportExpressionEvaluator.resolveFieldValue(r, effectiveZ))
                        : null;
                double z = zv == null ? (i + 1.0) : zv.doubleValue();
                String sName = seriesField != null
                        ? nonBlankOrDefault(ReportExpressionEvaluator.resolveFieldValue(r, seriesField), "Series 1")
                        : (yField == null ? "Series 1" : yField);
                Object lblRaw = categoryField != null ? ReportExpressionEvaluator.resolveFieldValue(r, categoryField) : null;
                String lbl = lblRaw == null ? ("#" + (i + 1)) : String.valueOf(lblRaw);
                EvaluatedReport.EvaluatedPoint3D pt = new EvaluatedReport.EvaluatedPoint3D(lbl, sName, x, y, z);
                points3D.add(pt);
                bySeries.computeIfAbsent(sName, _ -> new ArrayList<>()).add(pt);
            }
            for (Map.Entry<String, List<EvaluatedReport.EvaluatedPoint3D>> e : bySeries.entrySet()) {
                List<Double> ys = e.getValue().stream().map(EvaluatedReport.EvaluatedPoint3D::y).toList();
                seriesList.add(new EvaluatedReport.ChartSeriesData(e.getKey(), ys));
            }
        } else if (type == ReportChartType.HISTOGRAM) {
            String vf = !valueFields.isEmpty() ? valueFields.getFirst() : categoryField;
            List<Double> rawVals = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                BigDecimal bd = ReportExpressionEvaluator.toNumericOrNull(ReportExpressionEvaluator.resolveFieldValue(r, vf));
                if (bd != null) rawVals.add(bd.doubleValue());
            }
            if (!rawVals.isEmpty()) {
                double lo = Collections.min(rawVals);
                double hi = Collections.max(rawVals);
                int bins = Math.clamp(Math.round(Math.sqrt(rawVals.size()) + 1), 4, 12);
                double span = (hi - lo) <= 0 ? 1.0 : (hi - lo) / bins;
                double[] counts = new double[bins];
                for (double v : rawVals) {
                    int b = (int) Math.floor((v - lo) / span);
                    if (b >= bins) b = bins - 1;
                    if (b < 0) b = 0;
                    counts[b] += 1.0;
                }
                List<Double> bucketList = new ArrayList<>(bins);
                for (int b = 0; b < bins; b++) {
                    double start = lo + b * span;
                    double end = start + span;
                    categories.add(String.format(Locale.US, "%.1f–%.1f", start, end));
                    bucketList.add(counts[b]);
                }
                seriesList.add(new EvaluatedReport.ChartSeriesData("Frequency", bucketList));
            }
        } else if (type == ReportChartType.HEATMAP || type == ReportChartType.SURFACE_3D) {
            final int MAX_MATRIX_DIM = 150;
            String yFld = seriesField != null ? seriesField : (valueFields.size() > 1 ? valueFields.getFirst() : null);
            String valFld = zField != null ? zField : (!valueFields.isEmpty() ? valueFields.getLast() : null);
            record MatrixKey(String y, String x) {
            }

            Set<String> xSet = new LinkedHashSet<>();
            Set<String> ySet = new LinkedHashSet<>();
            Map<MatrixKey, List<Map<String, Object>>> cellBuckets = new LinkedHashMap<>();
            for (Map<String, Object> r : rows) {
                String xk = nonBlankOrDefault(ReportExpressionEvaluator.resolveFieldValue(r, categoryField), "X");
                String yk = yFld != null
                        ? nonBlankOrDefault(ReportExpressionEvaluator.resolveFieldValue(r, yFld), "Y")
                        : (valFld == null ? "Value" : valFld);
                if (!xSet.contains(xk)) {
                    if (xSet.size() >= MAX_MATRIX_DIM) {
                        continue;
                    }
                    xSet.add(xk);
                }
                if (!ySet.contains(yk)) {
                    if (ySet.size() >= MAX_MATRIX_DIM) {
                        continue;
                    }
                    ySet.add(yk);
                }
                cellBuckets.computeIfAbsent(new MatrixKey(yk, xk), _ -> new ArrayList<>()).add(r);
            }
            xLabels = new ArrayList<>(xSet);
            yLabels = new ArrayList<>(ySet);
            categories = xLabels;
            minZ = Double.POSITIVE_INFINITY;
            maxZ = Double.NEGATIVE_INFINITY;
            for (String yk : yLabels) {
                List<Double> rowVals = new ArrayList<>(xLabels.size());
                for (String xk : xLabels) {
                    List<Map<String, Object>> bucket = cellBuckets.getOrDefault(new MatrixKey(yk, xk), List.of());
                    Object agg = bucket.isEmpty() ? 0.0
                            : ReportExpressionEvaluator.computeAggregate(bucket, valFld, chart.aggregate());
                    BigDecimal bd = ReportExpressionEvaluator.toNumericOrNull(agg);
                    double d = bd == null ? 0.0 : bd.doubleValue();
                    minZ = Math.min(minZ, d);
                    maxZ = Math.max(maxZ, d);
                    rowVals.add(d);
                }
                zMatrix.add(rowVals);
                seriesList.add(new EvaluatedReport.ChartSeriesData(yk, rowVals));
            }
            if (!Double.isFinite(minZ)) {
                minZ = 0.0;
                maxZ = 0.0;
            }
        } else {
            // Categorical charts: BAR, HORIZONTAL_BAR, STACKED_BAR, LINE, AREA, STACKED_AREA, PIE, DONUT, RADAR, WATERFALL, BOX, BAR_3D, STACKED_BAR_3D, PIE_3D
            Map<String, List<Map<String, Object>>> byCategory = new LinkedHashMap<>();
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> r = rows.get(i);
                String cat = categoryField != null
                        ? nonBlankOrDefault(ReportExpressionEvaluator.resolveFieldValue(r, categoryField), "(Blank)")
                        : ("Row " + (i + 1));
                byCategory.computeIfAbsent(cat, _ -> new ArrayList<>()).add(r);
            }
            categories = new ArrayList<>(byCategory.keySet());
            if (type == ReportChartType.BOX && !valueFields.isEmpty()) {
                String vf = valueFields.getFirst();
                if (seriesField != null && !seriesField.isBlank()) {
                    Map<String, Map<String, List<Map<String, Object>>>> bySeriesCat = new LinkedHashMap<>();
                    for (Map.Entry<String, List<Map<String, Object>>> catEntry : byCategory.entrySet()) {
                        String cat = catEntry.getKey();
                        for (Map<String, Object> r : catEntry.getValue()) {
                            String sName = nonBlankOrDefault(ReportExpressionEvaluator.resolveFieldValue(r, seriesField), "Series");
                            bySeriesCat.computeIfAbsent(sName, _ -> new LinkedHashMap<>())
                                    .computeIfAbsent(cat, _ -> new ArrayList<>())
                                    .add(r);
                            BigDecimal bd = ReportExpressionEvaluator.toNumericOrNull(ReportExpressionEvaluator.resolveFieldValue(r, vf));
                            if (bd != null) {
                                points3D.add(new EvaluatedReport.EvaluatedPoint3D(cat, sName, 0, bd.doubleValue(), 0));
                            }
                        }
                    }
                    for (Map.Entry<String, Map<String, List<Map<String, Object>>>> se : bySeriesCat.entrySet()) {
                        List<Double> vals = new ArrayList<>(categories.size());
                        for (String cat : categories) {
                            List<Map<String, Object>> subset = se.getValue().getOrDefault(cat, List.of());
                            Object agg = subset.isEmpty() ? 0.0
                                    : ReportExpressionEvaluator.computeAggregate(subset, vf, ReportAggregateType.MEDIAN);
                            BigDecimal bd = ReportExpressionEvaluator.toNumericOrNull(agg);
                            vals.add(bd == null ? 0.0 : bd.doubleValue());
                        }
                        seriesList.add(new EvaluatedReport.ChartSeriesData(se.getKey(), vals));
                    }
                } else {
                    for (String field : valueFields) {
                        for (String cat : categories) {
                            for (Map<String, Object> r : byCategory.get(cat)) {
                                BigDecimal bd = ReportExpressionEvaluator.toNumericOrNull(ReportExpressionEvaluator.resolveFieldValue(r, field));
                                if (bd != null) {
                                    points3D.add(new EvaluatedReport.EvaluatedPoint3D(cat, field, 0, bd.doubleValue(), 0));
                                }
                            }
                        }
                    }
                    // Populate category-level median series for 2D fallback summary
                    for (String field : valueFields) {
                        List<Double> vals = new ArrayList<>(categories.size());
                        for (String cat : categories) {
                            Object agg = ReportExpressionEvaluator.computeAggregate(byCategory.get(cat), field, ReportAggregateType.MEDIAN);
                            BigDecimal bd = ReportExpressionEvaluator.toNumericOrNull(agg);
                            vals.add(bd == null ? 0.0 : bd.doubleValue());
                        }
                        seriesList.add(new EvaluatedReport.ChartSeriesData(field, vals));
                    }
                }
            } else if (seriesField != null && !seriesField.isBlank()) {
                String vf = valueFields.isEmpty() ? null : valueFields.getFirst();
                Map<String, Map<String, List<Map<String, Object>>>> bySeriesCat = new LinkedHashMap<>();
                for (Map.Entry<String, List<Map<String, Object>>> catEntry : byCategory.entrySet()) {
                    String cat = catEntry.getKey();
                    for (Map<String, Object> r : catEntry.getValue()) {
                        String sName = nonBlankOrDefault(ReportExpressionEvaluator.resolveFieldValue(r, seriesField), "Series");
                        bySeriesCat.computeIfAbsent(sName, _ -> new LinkedHashMap<>())
                                .computeIfAbsent(cat, _ -> new ArrayList<>())
                                .add(r);
                    }
                }
                for (Map.Entry<String, Map<String, List<Map<String, Object>>>> se : bySeriesCat.entrySet()) {
                    List<Double> vals = new ArrayList<>(categories.size());
                    for (String cat : categories) {
                        List<Map<String, Object>> subset = se.getValue().getOrDefault(cat, List.of());
                        Object agg = subset.isEmpty() ? 0.0
                                : ReportExpressionEvaluator.computeAggregate(subset, vf, chart.aggregate());
                        BigDecimal bd = ReportExpressionEvaluator.toNumericOrNull(agg);
                        vals.add(bd == null ? 0.0 : bd.doubleValue());
                    }
                    seriesList.add(new EvaluatedReport.ChartSeriesData(se.getKey(), vals));
                }
            } else {
                List<String> fields = valueFields.isEmpty() ? List.of("") : valueFields;
                for (String vf : fields) {
                    String effField = vf.isBlank() ? null : vf;
                    String sName = effField == null ? "Count" : effField;
                    List<Double> vals = new ArrayList<>(categories.size());
                    for (String cat : categories) {
                        ReportAggregateType aggType = effField == null ? ReportAggregateType.COUNT : chart.aggregate();
                        Object agg = ReportExpressionEvaluator.computeAggregate(byCategory.get(cat), effField, aggType);
                        BigDecimal bd = ReportExpressionEvaluator.toNumericOrNull(agg);
                        vals.add(bd == null ? 0.0 : bd.doubleValue());
                    }
                    seriesList.add(new EvaluatedReport.ChartSeriesData(sName, vals));
                }
            }
        }

        EvaluatedReport.EvaluatedChart draft = new EvaluatedReport.EvaluatedChart(
                chart, resTitle, resSubtitle,
                List.copyOf(categories), List.copyOf(seriesList), List.copyOf(points3D),
                List.copyOf(zMatrix), List.copyOf(xLabels), List.copyOf(yLabels),
                minZ, maxZ, gaugeValue, gaugeMin, gaugeMax, Map.of());
        Map<String, Object> plotlySpec = ReportChartRenderer.buildPlotlySpec(draft, darkThemeCharts);
        return new EvaluatedReport.EvaluatedChart(
                chart, resTitle, resSubtitle,
                draft.categories(), draft.series(), draft.points3D(),
                draft.zMatrix(), draft.xLabels(), draft.yLabels(),
                minZ, maxZ, gaugeValue, gaugeMin, gaugeMax, plotlySpec);
    }

    private EvaluatedReport.EvaluatedBand evaluateBand(
            ReportBand band,
            ReportDefinition report,
            Map<String, String> params,
            List<Map<String, Object>> rows,
            Instant now) {
        ReportBand b = band == null ? ReportBand.defaultHeader() : band;
        String title = b.title() == null ? null : ReportExpressionEvaluator.interpolate(b.title(), report, params, rows, Map.of(), now);
        String subtitle = b.subtitle() == null ? null : ReportExpressionEvaluator.interpolate(b.subtitle(), report, params, rows, Map.of(), now);
        String left = b.leftText() == null ? null : ReportExpressionEvaluator.interpolate(b.leftText(), report, params, rows, Map.of(), now);
        String center = b.centerText() == null ? null : ReportExpressionEvaluator.interpolate(b.centerText(), report, params, rows, Map.of(), now);
        String right = b.rightText() == null ? null : ReportExpressionEvaluator.interpolate(b.rightText(), report, params, rows, Map.of(), now);
        String richText = b.richContent() == null ? null : ReportExpressionEvaluator.interpolate(b.richContent(), report, params, rows, Map.of(), now);
        String richHtml = richText == null ? null : ReportExpressionEvaluator.markdownToHtml(richText);
        return new EvaluatedReport.EvaluatedBand(
                b.isVisible(), title, subtitle, left, center, right,
                richHtml, richText, b.isShowGeneratedDate(), b.isShowPageNumber(),
                b.isShowPageCount(), b.isShowLogo(), b.backgroundColor(), b.textColor());
    }

    // ==================== Banded Grid Layout Evaluation ====================

    private List<Map<String, Object>> sortRowsForGridReport(
            List<Map<String, Object>> rows,
            ReportGridLayout layout,
            List<ReportColumn> columns) {
        List<SortSpec> specs = new ArrayList<>();
        if (layout != null) {
            for (ReportGridBreakSection bs : layout.breakSections()) {
                specs.add(new SortSpec(bs.fieldName(), "DESC".equalsIgnoreCase(bs.sortDirection())));
            }
        }
        columns.stream()
                .filter(c -> "ASC".equalsIgnoreCase(c.sortDirection()) || "DESC".equalsIgnoreCase(c.sortDirection()))
                .sorted(Comparator.comparingInt(c -> c.sortOrder() == null ? Integer.MAX_VALUE : c.sortOrder()))
                .forEach(c -> specs.add(new SortSpec(c.fieldName(), "DESC".equalsIgnoreCase(c.sortDirection()))));
        if (specs.isEmpty()) {
            return rows;
        }
        List<Map<String, Object>> sorted = new ArrayList<>(rows);
        sorted.sort((a, b) -> {
            for (SortSpec s : specs) {
                Object va = ReportExpressionEvaluator.resolveFieldValue(a, s.field());
                Object vb = ReportExpressionEvaluator.resolveFieldValue(b, s.field());
                int cmp = compareValues(va, vb);
                if (cmp != 0) {
                    return s.desc() ? -cmp : cmp;
                }
            }
            return 0;
        });
        return sorted;
    }

    private EvaluatedGridReport evaluateGridReport(
            ReportDefinition report,
            List<Map<String, Object>> sortedRows,
            Map<String, String> params,
            Map<String, EvaluatedReport.EvaluatedChart> chartMap,
            Instant now) {
        ReportGridLayout layout = report.gridLayout();
        if (layout == null) {
            return null;
        }
        Map<String, String> safeParams = params == null ? Map.of() : params;
        EvaluatedGridReport.EvaluatedGridBand reportHeader = evaluateGridBand(
                layout.reportHeader(), report, safeParams, sortedRows, Map.of(), chartMap, now);
        EvaluatedGridReport.EvaluatedGridBand pageHeader = evaluateGridBand(
                layout.pageHeader(), report, safeParams, sortedRows, Map.of(), chartMap, now);

        List<ReportGridBreakSection> breaks = layout.breakSections();
        List<EvaluatedGridReport.EvaluatedGridGroup> gridGroups = List.of();
        List<EvaluatedGridReport.EvaluatedGridBand> bodyRows = List.of();
        if (!breaks.isEmpty() && !sortedRows.isEmpty()) {
            gridGroups = buildGridGroups(layout, report, sortedRows, breaks, 0, safeParams, chartMap, now);
        } else if (layout.body() != null && layout.body().isVisible()) {
            bodyRows = evaluateBodyRows(layout.body(), report, safeParams, sortedRows, chartMap, now);
        }

        EvaluatedGridReport.EvaluatedGridBand pageFooter = evaluateGridBand(
                layout.pageFooter(), report, safeParams, sortedRows, Map.of(), chartMap, now);
        EvaluatedGridReport.EvaluatedGridBand reportFooter = evaluateGridBand(
                layout.reportFooter(), report, safeParams, sortedRows, Map.of(), chartMap, now);
        return new EvaluatedGridReport(reportHeader, pageHeader, gridGroups, bodyRows, pageFooter, reportFooter);
    }

    private List<EvaluatedGridReport.EvaluatedGridGroup> buildGridGroups(
            ReportGridLayout layout,
            ReportDefinition report,
            List<Map<String, Object>> rows,
            List<ReportGridBreakSection> breaks,
            int level,
            Map<String, String> params,
            Map<String, EvaluatedReport.EvaluatedChart> chartMap,
            Instant now) {
        if (level >= breaks.size() || rows.isEmpty()) {
            return List.of();
        }
        ReportGridBreakSection bs = breaks.get(level);
        Map<String, List<Map<String, Object>>> buckets = new LinkedHashMap<>();
        Map<String, Object> rawKeys = new LinkedHashMap<>();
        Map<String, String> displayLabels = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Object raw = ReportExpressionEvaluator.resolveFieldValue(row, bs.fieldName());
            boolean isBlank = raw == null || String.valueOf(raw).isBlank();
            String key = isBlank ? "\0BLANK\0" : ("V:" + raw);
            String display = isBlank ? "(Blank)" : String.valueOf(raw);
            buckets.computeIfAbsent(key, _ -> new ArrayList<>()).add(row);
            rawKeys.putIfAbsent(key, raw);
            displayLabels.putIfAbsent(key, display);
        }

        List<EvaluatedGridReport.EvaluatedGridGroup> out = new ArrayList<>(buckets.size());
        for (Map.Entry<String, List<Map<String, Object>>> entry : buckets.entrySet()) {
            String key = entry.getKey();
            String displayVal = displayLabels.get(key);
            List<Map<String, Object>> grpRows = entry.getValue();
            Map<String, String> extras = Map.ofEntries(
                    Map.entry("label", bs.label()),
                    Map.entry("group.label", bs.label()),
                    Map.entry("field", bs.fieldName()),
                    Map.entry("group.field", bs.fieldName()),
                    Map.entry("value", displayVal),
                    Map.entry("group.value", displayVal),
                    Map.entry("count", String.valueOf(grpRows.size())),
                    Map.entry("group.count", String.valueOf(grpRows.size())),
                    Map.entry("rowCount", String.valueOf(grpRows.size())));

            EvaluatedGridReport.EvaluatedGridBand header = evaluateGridBand(
                    bs.header(), report, params, grpRows, extras, chartMap, now);
            List<EvaluatedGridReport.EvaluatedGridGroup> subgroups = List.of();
            List<EvaluatedGridReport.EvaluatedGridBand> bodyRows = List.of();
            if (level + 1 < breaks.size()) {
                subgroups = buildGridGroups(layout, report, grpRows, breaks, level + 1, params, chartMap, now);
            } else if (!bs.isHideDetailRows() && layout.body() != null && layout.body().isVisible()) {
                bodyRows = evaluateBodyRows(layout.body(), report, params, grpRows, chartMap, now);
            }
            EvaluatedGridReport.EvaluatedGridBand footer = evaluateGridBand(
                    bs.footer(), report, params, grpRows, extras, chartMap, now);
            out.add(new EvaluatedGridReport.EvaluatedGridGroup(
                    level, bs, bs.fieldName(), bs.label(), rawKeys.get(key), displayVal,
                    grpRows.size(), header, subgroups, bodyRows, footer));
        }
        return out;
    }

    private List<EvaluatedGridReport.EvaluatedGridBand> evaluateBodyRows(
            ReportGridBand bodyBand,
            ReportDefinition report,
            Map<String, String> params,
            List<Map<String, Object>> rows,
            Map<String, EvaluatedReport.EvaluatedChart> chartMap,
            Instant now) {
        if (bodyBand == null || !bodyBand.isVisible() || rows.isEmpty()) {
            return List.of();
        }
        Map<String, FormPredicateEvaluator.CompiledPredicate> compiled = compileBandExpressions(bodyBand);
        List<EvaluatedGridReport.EvaluatedGridBand> out = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            Map<String, String> extras = Map.of("rowIndex", String.valueOf(i + 1), "rowCount", String.valueOf(rows.size()));
            out.add(evaluateGridBandInternal(bodyBand, report, params, rows, row, extras, chartMap, now, compiled));
        }
        return out;
    }

    private EvaluatedGridReport.EvaluatedGridBand evaluateGridBand(
            ReportGridBand band,
            ReportDefinition report,
            Map<String, String> params,
            List<Map<String, Object>> scopeRows,
            Map<String, String> extras,
            Map<String, EvaluatedReport.EvaluatedChart> chartMap,
            Instant now) {
        if (band == null) {
            return null;
        }
        Map<String, FormPredicateEvaluator.CompiledPredicate> compiled = compileBandExpressions(band);
        return evaluateGridBandInternal(band, report, params, scopeRows, null, extras, chartMap, now, compiled);
    }

    private static Map<String, FormPredicateEvaluator.CompiledPredicate> compileBandExpressions(ReportGridBand band) {
        Map<String, FormPredicateEvaluator.CompiledPredicate> compiled = new HashMap<>();
        for (ReportGridCell cell : band.cells()) {
            String expr = cell.expression();
            if (expr != null && !expr.isBlank()
                    && (cell.cellType() == ReportGridCellType.EXPRESSION || cell.cellType() == ReportGridCellType.AGGREGATE)) {
                compiled.computeIfAbsent(expr, FormPredicateEvaluator::parse);
            }
        }
        return compiled;
    }

    private EvaluatedGridReport.EvaluatedGridBand evaluateGridBandInternal(
            ReportGridBand band,
            ReportDefinition report,
            Map<String, String> params,
            List<Map<String, Object>> scopeRows,
            Map<String, Object> currentRow,
            Map<String, String> extras,
            Map<String, EvaluatedReport.EvaluatedChart> chartMap,
            Instant now,
            Map<String, FormPredicateEvaluator.CompiledPredicate> compiled) {
        if (!band.isVisible()) {
            return new EvaluatedGridReport.EvaluatedGridBand(
                    band.id(), false, band.columns(), band.rows(), List.of(),
                    band.backgroundColor(), band.borderColor(), band.isShowGridLines(), band.alternateRowColor(),
                    band.isPageBreakBefore(), band.isPageBreakAfter(), band.isKeepTogether(),
                    band.isRepeatOnEveryPage(), band.effectiveGapPx(), band.paddingPx());
        }
        Map<String, String> safeParams = params == null ? Map.of() : params;
        Map<String, String> safeExtras = extras == null ? Map.of() : extras;
        List<EvaluatedGridReport.EvaluatedGridCell> evalCells = new ArrayList<>(band.cells().size());
        for (ReportGridCell cell : band.cells()) {
            String formatted = "";
            String rawText = null;
            EvaluatedReport.EvaluatedChart evalChart = null;
            String imageSrc = cell.imageSrc();
            String label = cell.label() == null
                    ? null
                    : ReportExpressionEvaluator.interpolate(cell.label(), report, safeParams, scopeRows, safeExtras, now);

            switch (cell.cellType()) {
                case LABEL, PAGE_NUMBER -> {
                    String tmpl = cell.text() != null ? cell.text() : (cell.label() != null ? cell.label() : "");
                    rawText = ReportExpressionEvaluator.interpolate(tmpl, report, safeParams, scopeRows, safeExtras, now);
                    formatted = rawText;
                }
                case FIELD -> {
                    Object rawVal = currentRow != null
                            ? ReportExpressionEvaluator.resolveFieldValue(currentRow, cell.fieldName())
                            : (scopeRows != null && !scopeRows.isEmpty()
                                    ? ReportExpressionEvaluator.resolveFieldValue(scopeRows.getFirst(), cell.fieldName())
                                    : null);
                    formatted = applyPrefixSuffix(
                            ReportExpressionEvaluator.formatValue(rawVal, cell.effectiveFormat(), cell.currencySymbol(), cell.decimals()),
                            cell.prefix(),
                            cell.suffix());
                    rawText = rawVal == null ? null : String.valueOf(rawVal);
                }
                case EXPRESSION -> {
                    String expr = cell.expression();
                    Object val = null;
                    if (expr != null && !expr.isBlank()) {
                        FormPredicateEvaluator.CompiledPredicate pred = compiled.get(expr);
                        Map<String, Object> rowCtx = currentRow != null
                                ? currentRow
                                : (scopeRows != null && !scopeRows.isEmpty() ? scopeRows.getFirst() : Map.of());
                        val = pred != null ? pred.evaluate(rowCtx, safeParams) : null;
                    }
                    formatted = applyPrefixSuffix(
                            ReportExpressionEvaluator.formatValue(val, cell.effectiveFormat(), cell.currencySymbol(), cell.decimals()),
                            cell.prefix(),
                            cell.suffix());
                    rawText = val == null ? null : String.valueOf(val);
                }
                case AGGREGATE -> {
                    ReportAggregateType aggType = cell.effectiveAggregate() == ReportAggregateType.NONE
                            ? ReportAggregateType.SUM
                            : cell.effectiveAggregate();
                    List<Map<String, Object>> aggRows = scopeRows == null ? List.of() : scopeRows;
                    String aggField = cell.fieldName();
                    if (cell.expression() != null && !cell.expression().isBlank()) {
                        FormPredicateEvaluator.CompiledPredicate pred = compiled.get(cell.expression());
                        if (pred != null) {
                            List<Map<String, Object>> derived = new ArrayList<>(aggRows.size());
                            for (Map<String, Object> r : aggRows) {
                                Map<String, Object> copy = new LinkedHashMap<>();
                                copy.put("__expr", pred.evaluate(r, safeParams));
                                derived.add(copy);
                            }
                            aggRows = derived;
                            aggField = "__expr";
                        }
                    }
                    Object rawAgg = ReportExpressionEvaluator.computeAggregate(aggRows, aggField, aggType);
                    ReportValueFormat fmt = cell.effectiveFormat();
                    if (fmt == ReportValueFormat.AUTO
                            && (aggType == ReportAggregateType.COUNT || aggType == ReportAggregateType.DISTINCT_COUNT)) {
                        fmt = ReportValueFormat.INTEGER;
                    }
                    formatted = applyPrefixSuffix(
                            ReportExpressionEvaluator.formatValue(rawAgg, fmt, cell.currencySymbol(), cell.decimals()),
                            cell.prefix(),
                            cell.suffix());
                    rawText = rawAgg == null ? null : String.valueOf(rawAgg);
                }
                case CHART -> {
                    if (cell.chartId() != null && chartMap != null) {
                        evalChart = chartMap.get(cell.chartId());
                    }
                }
                case IMAGE -> {
                    if (imageSrc != null) {
                        imageSrc = ReportExpressionEvaluator.interpolate(imageSrc, report, safeParams, scopeRows, safeExtras, now);
                    }
                }
                case DIVIDER, EMPTY -> { }
            }

            evalCells.add(new EvaluatedGridReport.EvaluatedGridCell(
                    cell.row(), cell.column(), cell.effectiveRowSpan(), cell.effectiveColSpan(),
                    cell.cellType(), label, formatted, rawText, cell.chartId(), evalChart, imageSrc,
                    cell.effectiveAlign(), cell.effectiveVerticalAlign(),
                    cell.fontSizePt(), cell.fontWeight(), cell.fontStyle(),
                    cell.textColor(), cell.backgroundColor(), cell.effectiveBorderStyle(),
                    cell.borderColor(), cell.paddingPx()));
        }
        return new EvaluatedGridReport.EvaluatedGridBand(
                band.id(), true, band.columns(), band.rows(), evalCells,
                band.backgroundColor(), band.borderColor(), band.isShowGridLines(), band.alternateRowColor(),
                band.isPageBreakBefore(), band.isPageBreakAfter(), band.isKeepTogether(),
                band.isRepeatOnEveryPage(), band.effectiveGapPx(), band.paddingPx());
    }

    private static String applyPrefixSuffix(String formatted, String prefix, String suffix) {
        if (formatted == null || formatted.isEmpty()) {
            return "";
        }
        String p = prefix == null ? "" : prefix;
        String s = suffix == null ? "" : suffix;
        return p + formatted + s;
    }

    private static String formatAggregateValue(ReportColumn col, Object rawAgg) {
        ReportValueFormat fmt = col.effectiveFormat();
        if (fmt == ReportValueFormat.AUTO
                && (col.effectiveAggregate() == ReportAggregateType.COUNT
                || col.effectiveAggregate() == ReportAggregateType.DISTINCT_COUNT)) {
            fmt = ReportValueFormat.INTEGER;
        }
        return ReportExpressionEvaluator.formatValue(rawAgg, fmt, col.currencySymbol(), col.decimals());
    }

    private static int compareValues(Object a, Object b) {
        if (a == null && b == null) return 0;
        if (a == null) return 1;
        if (b == null) return -1;
        BigDecimal ba = ReportExpressionEvaluator.toNumericOrNull(a);
        BigDecimal bb = ReportExpressionEvaluator.toNumericOrNull(b);
        if (ba != null && bb != null) {
            return ba.compareTo(bb);
        }
        return String.valueOf(a).compareToIgnoreCase(String.valueOf(b));
    }

    private static String nonBlankOrDefault(Object raw, String fallback) {
        if (raw == null) return fallback;
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? fallback : s;
    }

    private static double asDouble(Object raw, double fallback) {
        BigDecimal bd = ReportExpressionEvaluator.toNumericOrNull(raw);
        return bd == null ? fallback : bd.doubleValue();
    }
}
