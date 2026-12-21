package org.reldb.datasheet.report;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Unified facade executing {@link ReportDefinition}s and exporting them to
 * {@code HTML}, {@code PDF}, {@code DOCX}, {@code DOC}, or {@code JSON}.
 */
@RequiredArgsConstructor
public class ReportExportService {

    private final ReportExecutionEngine executionEngine;

    public record ExportOptions(
            boolean interactive,
            boolean embedPlotlyScript,
            String plotlyScriptUrl,
            boolean darkThemeCharts) {

        public static ExportOptions defaultFor(ReportOutputFormat format) {
            return new ExportOptions(
                    format == ReportOutputFormat.HTML,
                    format == ReportOutputFormat.HTML,
                    "/vendor/plotly.min.js",
                    false);
        }
    }

    public record RenderedReport(
            byte[] bytes,
            String contentType,
            String filename,
            ReportOutputFormat format,
            EvaluatedReport evaluated) {
    }

    public EvaluatedReport preview(
            ReportDefinition report,
            Map<String, String> runtimeViewParams,
            String runtimeFilter,
            boolean darkThemeCharts) throws Exception {
        return executionEngine.execute(report, runtimeViewParams, runtimeFilter, darkThemeCharts);
    }

    public RenderedReport executeAndRender(
            ReportDefinition report,
            ReportOutputFormat format,
            Map<String, String> runtimeViewParams,
            String runtimeFilter,
            ExportOptions options) throws Exception {
        ExportOptions effOpts = options == null ? ExportOptions.defaultFor(format) : options;
        EvaluatedReport evaluated = executionEngine.execute(
                report, runtimeViewParams, runtimeFilter, effOpts.darkThemeCharts(),
                format == null ? "HTML" : format.name());
        return render(evaluated, format, effOpts);
    }

    public RenderedReport render(
            EvaluatedReport evaluated,
            ReportOutputFormat format,
            ExportOptions options) throws IOException {
        ReportOutputFormat fmt = format == null ? ReportOutputFormat.HTML : format;
        ExportOptions opts = options == null ? ExportOptions.defaultFor(fmt) : options;
        String safeName = sanitizeFilename(evaluated.report().id()) + "." + fmt.fileExtension();

        byte[] bytes = switch (fmt) {
            case HTML -> ReportHtmlExporter.renderHtmlBytes(
                    evaluated, opts.interactive(), opts.embedPlotlyScript(), opts.plotlyScriptUrl());
            case PDF -> ReportPdfExporter.renderPdf(evaluated);
            case DOCX -> ReportDocxExporter.renderDocx(evaluated);
            case DOC -> ReportDocExporter.renderDoc(evaluated);
            case JSON -> JsonSupport.MAPPER.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(evaluated)
                    .getBytes(StandardCharsets.UTF_8);
        };
        return new RenderedReport(bytes, fmt.mimeType(), safeName, fmt, evaluated);
    }

    public byte[] renderChartPng(
            ReportDefinition report,
            String chartId,
            Map<String, String> runtimeViewParams,
            String runtimeFilter,
            boolean darkTheme) throws Exception {
        EvaluatedReport evaluated = executionEngine.execute(report, runtimeViewParams, runtimeFilter, darkTheme);
        EvaluatedReport.EvaluatedChart ch = evaluated.charts().get(chartId);
        if (ch == null) {
            for (EvaluatedReport.EvaluatedChart candidate : evaluated.charts().values()) {
                if (candidate.chart().id().equalsIgnoreCase(chartId)) {
                    ch = candidate;
                    break;
                }
            }
        }
        if (ch == null) {
            throw new IllegalArgumentException("Unknown chart '" + chartId + "' in report '" + report.id() + "'");
        }
        return ReportChartRenderer.renderPng(ch, darkTheme);
    }

    private static String sanitizeFilename(String id) {
        String s = id == null ? "report" : id.replaceAll("[^A-Za-z0-9._-]+", "-");
        return s.isBlank() ? "report" : s;
    }
}
