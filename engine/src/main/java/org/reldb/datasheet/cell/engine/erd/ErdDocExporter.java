package org.reldb.datasheet.cell.engine.erd;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/**
 * Generates Microsoft Word-compatible MHTML ({@code .doc}, RFC 2557 {@code multipart/related})
 * ERD documents with Office XML print metadata and an embedded HiDPI PNG diagram part.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ErdDocExporter {

    private static final String DIAGRAM_IMAGE_NAME = "erd-diagram.png";

    public static byte[] renderDoc(
            ErdModel model,
            ErdModel.ErdLayout layout,
            ErdMode mode) throws IOException {
        ErdMode effMode = mode == null ? ErdMode.DETAILED : mode;
        ErdModel.ErdLayout effLayout = layout == null ? model.layoutFor(effMode) : layout;
        ErdCanvasRenderer.RenderedImage img = ErdCanvasRenderer.renderPng(model, effLayout, effMode, false);
        String wordHtml = ErdHtmlExporter.renderWordHtml(model, effMode, img, DIAGRAM_IMAGE_NAME);
        String boundary = "----=_NextPart_Datasheet_ERD_" + UUID.randomUUID().toString().replace("-", "");

        StringBuilder mht = new StringBuilder(32_768);
        mht.append("MIME-Version: 1.0\r\n");
        mht.append("Content-Type: multipart/related; boundary=\"").append(boundary).append("\"; type=\"text/html\"\r\n");
        mht.append("\r\n");

        // Part 1: Word-compatible HTML
        mht.append("--").append(boundary).append("\r\n");
        mht.append("Content-Type: text/html; charset=\"utf-8\"\r\n");
        mht.append("Content-Transfer-Encoding: 8bit\r\n");
        mht.append("Content-Location: erd.htm\r\n");
        mht.append("\r\n");
        mht.append(wordHtml).append("\r\n");

        // Part 2: Embedded HiDPI PNG diagram
        mht.append("--").append(boundary).append("\r\n");
        mht.append("Content-Type: image/png\r\n");
        mht.append("Content-Transfer-Encoding: base64\r\n");
        mht.append("Content-Location: ").append(DIAGRAM_IMAGE_NAME).append("\r\n");
        mht.append("Content-ID: <erd-diagram>\r\n");
        mht.append("\r\n");
        String b64 = Base64.getMimeEncoder(76, new byte[]{'\r', '\n'}).encodeToString(img.pngBytes());
        mht.append(b64).append("\r\n");

        mht.append("--").append(boundary).append("--\r\n");
        return mht.toString().getBytes(StandardCharsets.UTF_8);
    }
}
