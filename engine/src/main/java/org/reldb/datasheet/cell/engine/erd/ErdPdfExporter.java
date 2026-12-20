package org.reldb.datasheet.cell.engine.erd;

import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import com.openhtmltopdf.slf4j.Slf4jLogger;
import com.openhtmltopdf.util.XRLog;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Renders an {@link ErdModel} to PDF via OpenHTMLToPDF + Apache PDFBox 3 using a HiDPI
 * Java2D PNG diagram and strict CSS 2.1 paged XHTML layout.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ErdPdfExporter {

    static {
        XRLog.setLoggerImpl(new Slf4jLogger());
    }

    public static byte[] renderPdf(
            ErdModel model,
            ErdModel.ErdLayout layout,
            ErdMode mode) throws IOException {
        ErdMode effMode = mode == null ? ErdMode.DETAILED : mode;
        ErdModel.ErdLayout effLayout = layout == null ? model.layoutFor(effMode) : layout;
        ErdCanvasRenderer.RenderedImage img = ErdCanvasRenderer.renderPng(model, effLayout, effMode, false);
        String xhtml = ErdHtmlExporter.renderPrintXhtml(model, effMode, img);

        ByteArrayOutputStream out = new ByteArrayOutputStream(32_768);
        PdfRendererBuilder builder = new PdfRendererBuilder();
        builder.useUriResolver((baseUri, uri) -> {
            if (uri != null && uri.startsWith("data:image/png;base64,")) {
                return uri;
            }
            return null;
        });
        builder.withHtmlContent(xhtml, null);
        builder.withProducer("The Datasheet ERD Engine");
        builder.toStream(out);
        builder.run();
        return out.toByteArray();
    }
}
