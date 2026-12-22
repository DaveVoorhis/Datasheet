package org.reldb.datasheet.report;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Immutable intermediate representation produced by {@link ReportExecutionEngine} and consumed
 * uniformly by HTML, PDF, DOCX, DOC, and JSON exporters as well as chart renderers.
 */
public record EvaluatedReport(
        ReportDefinition report,
        Instant generatedAt,
        Map<String, String> resolvedViewParameters,
        List<ReportColumn> columns,
        int totalRowCount,
        boolean truncated,
        List<EvaluatedGroup> groups,
        List<Map<String, Object>> flatRows,
        EvaluatedSummaryBar summaryBar,
        List<EvaluatedSection> sections,
        Map<String, EvaluatedChart> charts,
        EvaluatedBand resolvedHeader,
        EvaluatedBand resolvedFooter,
        List<FilterableField> filterFields,
        EvaluatedGridReport evaluatedGrid) {

    public EvaluatedReport {
        filterFields = filterFields == null ? List.of() : List.copyOf(filterFields);
    }

    public EvaluatedReport(
            ReportDefinition report,
            Instant generatedAt,
            Map<String, String> resolvedViewParameters,
            List<ReportColumn> columns,
            int totalRowCount,
            boolean truncated,
            List<EvaluatedGroup> groups,
            List<Map<String, Object>> flatRows,
            EvaluatedSummaryBar summaryBar,
            List<EvaluatedSection> sections,
            Map<String, EvaluatedChart> charts,
            EvaluatedBand resolvedHeader,
            EvaluatedBand resolvedFooter,
            List<FilterableField> filterFields) {
        this(report, generatedAt, resolvedViewParameters, columns, totalRowCount, truncated,
                groups, flatRows, summaryBar, sections, charts, resolvedHeader, resolvedFooter, filterFields, null);
    }

    public EvaluatedReport(
            ReportDefinition report,
            Instant generatedAt,
            Map<String, String> resolvedViewParameters,
            List<ReportColumn> columns,
            int totalRowCount,
            boolean truncated,
            List<EvaluatedGroup> groups,
            List<Map<String, Object>> flatRows,
            EvaluatedSummaryBar summaryBar,
            List<EvaluatedSection> sections,
            Map<String, EvaluatedChart> charts,
            EvaluatedBand resolvedHeader,
            EvaluatedBand resolvedFooter) {
        this(report, generatedAt, resolvedViewParameters, columns, totalRowCount, truncated,
                groups, flatRows, summaryBar, sections, charts, resolvedHeader, resolvedFooter, List.of());
    }

    public record FilterableField(
            String name,
            String label,
            String dataType,
            List<String> sampleValues) {
        public FilterableField {
            sampleValues = sampleValues == null ? List.of() : List.copyOf(sampleValues);
        }
    }

    public record EvaluatedBand(
            boolean visible,
            String title,
            String subtitle,
            String leftText,
            String centerText,
            String rightText,
            String richContentHtml,
            String richContentText,
            boolean showGeneratedDate,
            boolean showPageNumber,
            boolean showPageCount,
            boolean showLogo,
            String backgroundColor,
            String textColor) {
    }

    public record EvaluatedMetric(
            String id,
            String label,
            String fieldName,
            ReportAggregateType aggregate,
            Object rawValue,
            String formattedValue,
            String accentColor) {
    }

    public record EvaluatedSummaryBar(
            boolean enabled,
            String label,
            String position,
            boolean showRowCount,
            int totalRowCount,
            List<EvaluatedMetric> metrics,
            Map<String, String> formattedColumnAggregates,
            String backgroundColor) {
    }

    public record EvaluatedGroup(
            int level,
            ReportBreakpoint breakpoint,
            Object rawValue,
            String displayValue,
            String headerText,
            String subtotalLabel,
            int rowCount,
            List<Map<String, Object>> rows,
            List<EvaluatedGroup> subgroups,
            Map<String, Object> rawColumnAggregates,
            Map<String, String> formattedColumnAggregates,
            List<EvaluatedMetric> metrics) {
    }

    public record EvaluatedSection(
            ReportSection section,
            String resolvedTitle,
            String resolvedSubtitle,
            String resolvedContentMarkdown,
            String resolvedContentHtml,
            List<EvaluatedMetric> metrics,
            List<ReportColumn> columns,
            List<Map<String, Object>> rows,
            Map<String, String> formattedSummaryTotals,
            List<EvaluatedChart> charts) {
    }

    public record ChartSeriesData(
            String name,
            List<Double> values) {
    }

    public record EvaluatedPoint3D(
            String label,
            String series,
            double x,
            double y,
            double z) {
    }

    public record EvaluatedChart(
            ReportChart chart,
            String resolvedTitle,
            String resolvedSubtitle,
            List<String> categories,
            List<ChartSeriesData> series,
            List<EvaluatedPoint3D> points3D,
            List<List<Double>> zMatrix,
            List<String> xLabels,
            List<String> yLabels,
            double minZ,
            double maxZ,
            double gaugeValue,
            double gaugeMin,
            double gaugeMax,
            Map<String, Object> plotlySpec) {
    }
}
