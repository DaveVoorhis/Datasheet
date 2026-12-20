package org.reldb.datasheet.cell.engine.erd;

import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Map;

/**
 * Facade building per-database {@link ErdModel} graphs and exporting them to
 * {@code HTML}, {@code PDF}, {@code DOCX}, {@code DOC}, or {@code SVG}.
 */
@RequiredArgsConstructor
public class ErdExportService {

    private final ErdService erdService;

    public record RenderedErd(
            byte[] bytes,
            String contentType,
            String filename,
            ErdOutputFormat format,
            ErdMode mode) {
    }

    public RenderedErd export(
            String datasourceId,
            ErdOutputFormat format,
            ErdMode mode,
            boolean darkTheme,
            Map<String, ErdModel.Point> customPositions) throws SQLException, IOException {
        ErdOutputFormat fmt = format == null ? ErdOutputFormat.HTML : format;
        ErdMode effMode = mode == null ? ErdMode.DETAILED : mode;
        ErdModel model = erdService.buildErd(datasourceId);
        ErdModel.ErdLayout layout = (customPositions != null && !customPositions.isEmpty())
                ? erdService.computeCustomLayout(model, effMode, customPositions)
                : model.layoutFor(effMode);

        byte[] bytes = switch (fmt) {
            case HTML -> ErdHtmlExporter.renderHtmlBytes(model, layout, effMode, darkTheme);
            case PDF -> ErdPdfExporter.renderPdf(model, layout, effMode);
            case DOCX -> ErdDocxExporter.renderDocx(model, layout, effMode);
            case DOC -> ErdDocExporter.renderDoc(model, layout, effMode);
            case SVG -> ErdSvgRenderer.renderSvg(model, layout, effMode, darkTheme).getBytes(StandardCharsets.UTF_8);
        };
        String filename = sanitizeFilename(datasourceId) + "-erd-" + effMode.key() + "." + fmt.fileExtension();
        return new RenderedErd(bytes, fmt.mimeType(), filename, fmt, effMode);
    }

    private static String sanitizeFilename(String raw) {
        String s = raw == null ? "database" : raw.replaceAll("[^A-Za-z0-9._-]+", "-");
        return s.isBlank() ? "database" : s;
    }
}
