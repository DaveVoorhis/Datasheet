package org.reldb.datasheet.cell.engine.report;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Generates Microsoft Word-compatible MHTML ({@code .doc}, RFC 2557 {@code multipart/related})
 * summary reports with Office XML headers/footers ({@code PAGE}/{@code NUMPAGES}), page breaks,
 * breakpoints, summary bars, and CID-embedded HiDPI PNG chart attachments.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReportDocExporter {

    public static byte[] renderDoc(EvaluatedReport evaluated) throws IOException {
        String boundary = "----=_NextPart_Datasheet_" + UUID.randomUUID().toString().replace("-", "");
        Map<String, byte[]> chartImages = new LinkedHashMap<>();
        for (EvaluatedReport.EvaluatedChart ch : evaluated.charts().values()) {
            chartImages.put(ch.chart().id(), ReportChartRenderer.renderPng(ch, false));
        }

        String rawHtml = ReportHtmlExporter.renderWordHtml(evaluated);
        // Enhance HTML with Microsoft Office XML namespaces and print view metadata
        String wordHtml = rawHtml
                .replace("<html lang=\"en\">",
                        "<html xmlns:o=\"urn:schemas-microsoft-com:office:office\" "
                                + "xmlns:w=\"urn:schemas-microsoft-com:office:word\" "
                                + "xmlns=\"http://www.w3.org/TR/REC-html40\">")
                .replace("</head>",
                        "<!--[if gte mso 9]><xml><w:WordDocument><w:View>Print</w:View><w:Zoom>100</w:Zoom></w:WordDocument></xml><![endif]-->\n</head>");

        // Replace inline base64 chart images with MHTML Content-Location references
        for (Map.Entry<String, byte[]> entry : chartImages.entrySet()) {
            String chartId = entry.getKey();
            String b64 = Base64.getEncoder().encodeToString(entry.getValue());
            String dataUri = "data:image/png;base64," + b64;
            wordHtml = wordHtml.replace(dataUri, "chart-" + chartId + ".png");
        }

        StringBuilder mht = new StringBuilder(32_768);
        mht.append("MIME-Version: 1.0\r\n");
        mht.append("Content-Type: multipart/related; boundary=\"").append(boundary).append("\"; type=\"text/html\"\r\n");
        mht.append("\r\n");

        // Part 1: Word HTML document
        mht.append("--").append(boundary).append("\r\n");
        mht.append("Content-Type: text/html; charset=\"utf-8\"\r\n");
        mht.append("Content-Transfer-Encoding: 8bit\r\n");
        mht.append("Content-Location: report.htm\r\n");
        mht.append("\r\n");
        mht.append(wordHtml).append("\r\n");

        // Part 2..N: Embedded PNG charts referenced by Content-Location
        for (Map.Entry<String, byte[]> entry : chartImages.entrySet()) {
            String filename = "chart-" + entry.getKey() + ".png";
            mht.append("--").append(boundary).append("\r\n");
            mht.append("Content-Type: image/png\r\n");
            mht.append("Content-Transfer-Encoding: base64\r\n");
            mht.append("Content-Location: ").append(filename).append("\r\n");
            mht.append("Content-ID: <chart-").append(entry.getKey()).append(">\r\n");
            mht.append("\r\n");
            String b64 = Base64.getMimeEncoder(76, new byte[]{'\r', '\n'}).encodeToString(entry.getValue());
            mht.append(b64).append("\r\n");
        }

        mht.append("--").append(boundary).append("--\r\n");
        return mht.toString().getBytes(StandardCharsets.UTF_8);
    }
}
