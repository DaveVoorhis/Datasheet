package org.reldb.datasheet.cell.engine.report;

import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import com.openhtmltopdf.slf4j.Slf4jLogger;
import com.openhtmltopdf.util.XRLog;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Renders an {@link EvaluatedReport} to PDF via OpenHTMLToPDF + Apache PDFBox 3,
 * routing OpenHTMLToPDF diagnostics cleanly through SLF4J.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReportPdfExporter {

    static {
        XRLog.setLoggerImpl(new Slf4jLogger());
    }

    public static byte[] renderPdf(EvaluatedReport evaluated) throws IOException {
        String xhtml = ReportHtmlExporter.renderPrintXhtml(evaluated);
        ByteArrayOutputStream out = new ByteArrayOutputStream(32_768);
        PdfRendererBuilder builder = new PdfRendererBuilder();
        builder.useUriResolver((baseUri, uri) -> {
            if (uri != null && uri.startsWith("data:image/png;base64,")) {
                return uri;
            }
            return null;
        });
        builder.withHtmlContent(xhtml, null);
        builder.withProducer("The Datasheet Report Engine");
        builder.toStream(out);
        builder.run();
        return out.toByteArray();
    }
}
