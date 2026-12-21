package org.reldb.datasheet.erd;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Headless Java2D HiDPI PNG renderer for {@link ErdModel} diagrams, sharing exact
 * coordinates and Crow's Foot notation with {@link ErdSvgRenderer} for PDF, DOCX, and DOC exports.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ErdCanvasRenderer {

    private static final double DEFAULT_SCALE = 2.0;
    private static final double MAX_PIXEL_DIM = 4096.0;

    static {
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true");
        }
    }

    public record RenderedImage(
            byte[] pngBytes,
            int logicalWidth,
            int logicalHeight,
            int pixelWidth,
            int pixelHeight) {
    }

    public static RenderedImage renderPng(
            ErdModel model,
            ErdModel.ErdLayout layout,
            ErdMode mode,
            boolean darkTheme) throws IOException {
        ErdMode effMode = mode == null ? ErdMode.DETAILED : mode;
        ErdModel.ErdLayout effLayout = layout == null ? model.layoutFor(effMode) : layout;
        ErdVisualTheme t = ErdVisualTheme.of(darkTheme);

        int logicalW = Math.max(480, (int) Math.ceil(effLayout.width()));
        int logicalH = Math.max(240, (int) Math.ceil(effLayout.height()));
        double scale = DEFAULT_SCALE;
        double maxLogical = Math.max(logicalW, logicalH);
        if (maxLogical * scale > MAX_PIXEL_DIM) {
            scale = Math.max(0.5, MAX_PIXEL_DIM / maxLogical);
        }
        int pixelW = Math.max(1, (int) Math.round(logicalW * scale));
        int pixelH = Math.max(1, (int) Math.round(logicalH * scale));

        BufferedImage img = new BufferedImage(pixelW, pixelH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = img.createGraphics();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.scale(scale, scale);

            // Background + subtle dot grid
            g2.setColor(ErdVisualTheme.awt(t.canvasBgHex));
            g2.fillRect(0, 0, logicalW, logicalH);
            g2.setColor(ErdVisualTheme.awt(t.gridDotHex));
            for (int gx = 2; gx < logicalW; gx += 24) {
                for (int gy = 2; gy < logicalH; gy += 24) {
                    g2.fillOval(gx - 1, gy - 1, 2, 2);
                }
            }

            if (model.entities().isEmpty()) {
                g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
                g2.setColor(ErdVisualTheme.awt(t.textSecondaryHex));
                drawCenteredString(g2, "No tables or views found in " + model.datasourceId(),
                        logicalW / 2.0, logicalH / 2.0 - 8.0);
                g2.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
                g2.setColor(ErdVisualTheme.awt(t.textMutedHex));
                drawCenteredString(g2, "Create a table to generate an entity-relationship diagram.",
                        logicalW / 2.0, logicalH / 2.0 + 16.0);
            } else {
                drawDiagram(g2, model, effLayout, effMode, t);
            }
        } finally {
            g2.dispose();
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream(32_768);
        ImageIO.write(img, "png", baos);
        return new RenderedImage(baos.toByteArray(), logicalW, logicalH, pixelW, pixelH);
    }

    private static void drawDiagram(
            Graphics2D g2,
            ErdModel model,
            ErdModel.ErdLayout layout,
            ErdMode mode,
            ErdVisualTheme t) {
        Map<String, ErdModel.ErdEntity> entityMap = new LinkedHashMap<>();
        for (ErdModel.ErdEntity e : model.entities()) {
            entityMap.put(e.name(), e);
        }
        Map<String, ErdModel.ErdRelationship> relMap = new LinkedHashMap<>();
        for (ErdModel.ErdRelationship r : model.relationships()) {
            relMap.put(r.id(), r);
        }

        Color edgeCol = ErdVisualTheme.awt(t.edgeHex);
        Color canvasBg = ErdVisualTheme.awt(t.canvasBgHex);
        BasicStroke solidEdge = new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
        BasicStroke dashedEdge = new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                10.0f, new float[]{6.0f, 4.0f}, 0.0f);

        // 1. Relationship polylines and Crow's Foot end markers
        for (ErdModel.EdgeRoute edge : layout.edges()) {
            ErdModel.ErdRelationship rel = relMap.get(edge.relationshipId());
            if (rel == null || edge.points().size() < 2) {
                continue;
            }
            Path2D path = new Path2D.Double();
            path.moveTo(edge.points().getFirst().x(), edge.points().getFirst().y());
            for (int i = 1; i < edge.points().size(); i++) {
                path.lineTo(edge.points().get(i).x(), edge.points().get(i).y());
            }
            g2.setColor(edgeCol);
            g2.setStroke(rel.identifying() ? solidEdge : dashedEdge);
            g2.draw(path);

            g2.setStroke(solidEdge);
            ErdModel.Point fromPt = edge.points().getFirst();
            ErdModel.Point toPt = edge.points().getLast();
            drawCrowsFootMarker(g2, fromPt.x(), fromPt.y(), edge.fromAngleDeg(),
                    rel.oneToOne() ? "ZERO_ONE" : "ZERO_MANY", edgeCol, canvasBg);
            drawCrowsFootMarker(g2, toPt.x(), toPt.y(), edge.toAngleDeg(),
                    rel.optionalParent() ? "ZERO_ONE" : "ONE_ONLY", edgeCol, canvasBg);
        }

        // 2. Entity cards
        Font titleFont = new Font(Font.SANS_SERIF, Font.BOLD, 13);
        Font viewBadgeFont = new Font(Font.SANS_SERIF, Font.BOLD, 9);
        Font pillFont = new Font(Font.SANS_SERIF, Font.BOLD, 8);
        Font colBoldFont = new Font(Font.SANS_SERIF, Font.BOLD, 11);
        Font colPlainFont = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
        Font typeFont = new Font(Font.MONOSPACED, Font.PLAIN, 10);
        Font nnFont = new Font(Font.MONOSPACED, Font.BOLD, 8);

        Color cardBg = ErdVisualTheme.awt(t.cardBgHex);
        Color cardBorder = ErdVisualTheme.awt(t.cardBorderHex);
        Color stripeBg = ErdVisualTheme.awt(t.rowStripeHex);
        Color textPrimary = ErdVisualTheme.awt(t.textPrimaryHex);
        Color textSecondary = ErdVisualTheme.awt(t.textSecondaryHex);
        Color textMuted = ErdVisualTheme.awt(t.textMutedHex);
        Color nnCol = ErdVisualTheme.awt(t.nnFgHex);

        for (ErdModel.EntityBox box : layout.boxes()) {
            ErdModel.ErdEntity entity = entityMap.get(box.entityName());
            if (entity == null) {
                continue;
            }
            boolean isView = entity.isView();
            Color hdrBg = ErdVisualTheme.awt(isView ? t.headerViewBgHex : t.headerTableBgHex);
            Color hdrFg = ErdVisualTheme.awt(isView ? t.headerViewTextHex : t.headerTableTextHex);

            RoundRectangle2D card = new RoundRectangle2D.Double(box.x(), box.y(), box.width(), box.height(), 14, 14);
            g2.setColor(cardBg);
            g2.fill(card);

            var prevClip = g2.getClip();
            g2.clip(card);

            // Header band
            g2.setColor(hdrBg);
            g2.fillRect((int) Math.floor(box.x()), (int) Math.floor(box.y()),
                    (int) Math.ceil(box.width()), (int) Math.ceil(box.headerHeight()));

            if (mode == ErdMode.DETAILED) {
                g2.setColor(ErdVisualTheme.awt(isView ? t.headerViewBorderHex : t.cardBorderHex));
                g2.setStroke(new BasicStroke(1.0f));
                g2.draw(new Line2D.Double(box.x(), box.y() + box.headerHeight(),
                        box.x() + box.width(), box.y() + box.headerHeight()));
            }

            g2.setFont(titleFont);
            FontMetrics titleFm = g2.getFontMetrics();
            double titleY = box.y() + (box.headerHeight() + titleFm.getAscent() - titleFm.getDescent()) / 2.0;
            double maxTitleW = box.width() - (isView ? 68.0 : 28.0);
            g2.setColor(hdrFg);
            g2.drawString(ellipsize(entity.name(), titleFm, maxTitleW), (float) (box.x() + 14.0), (float) titleY);

            if (isView) {
                double bw = 38.0;
                double bx = box.x() + box.width() - bw - 10.0;
                double by = box.y() + (box.headerHeight() - 16.0) / 2.0;
                g2.setColor(ErdVisualTheme.awt(t.viewBadgeBgHex));
                g2.fill(new RoundRectangle2D.Double(bx, by, bw, 16.0, 6, 6));
                g2.setFont(viewBadgeFont);
                g2.setColor(ErdVisualTheme.awt(t.viewBadgeFgHex));
                drawCenteredString(g2, "VIEW", bx + bw / 2.0, by + 11.5);
            }

            if (mode == ErdMode.DETAILED) {
                double rowTop = box.y() + box.headerHeight() + 5.0;
                List<ErdModel.ErdColumn> cols = entity.columns();
                g2.setFont(pillFont);
                double badgeGutter = entityBadgeGutter(g2.getFontMetrics(), cols);
                double nameX = box.x() + ErdLayoutEngine.ROW_LEFT_PAD + badgeGutter;
                for (int i = 0; i < cols.size(); i++) {
                    ErdModel.ErdColumn col = cols.get(i);
                    double ry = rowTop + i * box.rowHeight();
                    if (i % 2 == 1) {
                        g2.setColor(stripeBg);
                        g2.fillRect((int) Math.floor(box.x() + 1), (int) Math.floor(ry),
                                (int) Math.ceil(box.width() - 2), (int) Math.ceil(box.rowHeight()));
                    }
                    double cursorX = box.x() + ErdLayoutEngine.ROW_LEFT_PAD;
                    if (col.primaryKey() && col.foreignKey()) {
                        drawBadge(g2, pillFont, cursorX, ry + 4.5, "PFK", t.pfkBgHex, t.pfkFgHex);
                    } else if (col.primaryKey()) {
                        drawBadge(g2, pillFont, cursorX, ry + 4.5, "PK", t.pkBgHex, t.pkFgHex);
                    } else {
                        if (col.foreignKey()) {
                            cursorX += drawBadge(g2, pillFont, cursorX, ry + 4.5, "FK", t.fkBgHex, t.fkFgHex) + ErdLayoutEngine.BADGE_GAP;
                        }
                        if (col.unique()) {
                            drawBadge(g2, pillFont, cursorX, ry + 4.5, "UQ", t.uqBgHex, t.uqFgHex);
                        }
                    }

                    String typeLabel = col.dataType() == null ? "" : col.dataType();
                    g2.setFont(typeFont);
                    FontMetrics typeFm = g2.getFontMetrics();
                    double nnReserve = !col.nullable() ? 18.0 : 0.0;
                    double maxTypeW = Math.min(box.width() * 0.42, 130.0);
                    String truncType = ellipsize(typeLabel, typeFm, maxTypeW);
                    double actualTypeW = typeFm.stringWidth(truncType);
                    double textY = ry + (box.rowHeight() + typeFm.getAscent() - typeFm.getDescent()) / 2.0;

                    g2.setFont(col.primaryKey() ? colBoldFont : colPlainFont);
                    FontMetrics colFm = g2.getFontMetrics();
                    double colY = ry + (box.rowHeight() + colFm.getAscent() - colFm.getDescent()) / 2.0;
                    double maxNameW = Math.max(40.0, (box.x() + box.width() - actualTypeW - nnReserve - 16.0) - nameX);
                    g2.setColor(col.primaryKey() ? textPrimary : textSecondary);
                    g2.drawString(ellipsize(col.name(), colFm, maxNameW), (float) nameX, (float) colY);

                    g2.setFont(typeFont);
                    g2.setColor(textMuted);
                    g2.drawString(truncType, (float) (box.x() + box.width() - 10.0 - nnReserve - actualTypeW), (float) textY);

                    if (!col.nullable()) {
                        g2.setFont(nnFont);
                        FontMetrics nnFm = g2.getFontMetrics();
                        g2.setColor(nnCol);
                        g2.drawString("NN", (float) (box.x() + box.width() - 10.0 - nnFm.stringWidth("NN")), (float) colY);
                    }
                }
            }

            g2.setClip(prevClip);
            g2.setColor(cardBorder);
            g2.setStroke(new BasicStroke(1.2f));
            g2.draw(card);
        }

        // 3. Label pills rendered on top
        Font labelFont = new Font(Font.MONOSPACED, Font.PLAIN, 9);
        g2.setFont(labelFont);
        FontMetrics labelFm = g2.getFontMetrics();
        Color lblBg = ErdVisualTheme.awt(t.labelBgHex);
        Color lblBorder = ErdVisualTheme.awt(t.labelBorderHex);
        Color lblFg = ErdVisualTheme.awt(t.labelTextHex);
        for (ErdModel.EdgeRoute edge : layout.edges()) {
            if (edge.label() == null || edge.label().isBlank()) {
                continue;
            }
            double lw = Math.max(36.0, labelFm.stringWidth(edge.label()) + 12.0);
            double lh = 16.0;
            RoundRectangle2D pill = new RoundRectangle2D.Double(
                    edge.labelX() - lw / 2.0, edge.labelY() - lh / 2.0, lw, lh, 6, 6);
            g2.setColor(lblBg);
            g2.fill(pill);
            g2.setColor(lblBorder);
            g2.setStroke(new BasicStroke(0.9f));
            g2.draw(pill);
            g2.setColor(lblFg);
            double ty = edge.labelY() + (labelFm.getAscent() - labelFm.getDescent()) / 2.0;
            g2.drawString(edge.label(), (float) (edge.labelX() - labelFm.stringWidth(edge.label()) / 2.0), (float) ty);
        }
    }

    private static double badgeWidth(FontMetrics fm, String text) {
        return Math.max(20.0, fm.stringWidth(text) + 8.0);
    }

    private static double entityBadgeGutter(FontMetrics pillFm, List<ErdModel.ErdColumn> cols) {
        double maxGutter = 0.0;
        for (ErdModel.ErdColumn col : cols) {
            double gutter = 0.0;
            if (col.primaryKey() && col.foreignKey()) {
                gutter += badgeWidth(pillFm, "PFK") + ErdLayoutEngine.BADGE_GAP;
            } else if (col.primaryKey()) {
                gutter += badgeWidth(pillFm, "PK") + ErdLayoutEngine.BADGE_GAP;
            } else if (col.foreignKey()) {
                gutter += badgeWidth(pillFm, "FK") + ErdLayoutEngine.BADGE_GAP;
            }
            if (col.unique() && !col.primaryKey()) {
                gutter += badgeWidth(pillFm, "UQ") + ErdLayoutEngine.BADGE_GAP;
            }
            maxGutter = Math.max(maxGutter, gutter);
        }
        return maxGutter;
    }

    private static double drawBadge(
            Graphics2D g2,
            Font font,
            double x,
            double y,
            String text,
            String bgHex,
            String fgHex) {
        g2.setFont(font);
        FontMetrics fm = g2.getFontMetrics();
        double bw = badgeWidth(fm, text);
        g2.setColor(ErdVisualTheme.awt(bgHex));
        g2.fill(new RoundRectangle2D.Double(x, y, bw, 15.0, 5, 5));
        g2.setColor(ErdVisualTheme.awt(fgHex));
        double ty = y + (15.0 + fm.getAscent() - fm.getDescent()) / 2.0;
        g2.drawString(text, (float) (x + (bw - fm.stringWidth(text)) / 2.0), (float) ty);
        return bw;
    }

    private static void drawCrowsFootMarker(
            Graphics2D g2,
            double x,
            double y,
            double angleDeg,
            String kind,
            Color edgeCol,
            Color fillBg) {
        AffineTransform saved = g2.getTransform();
        g2.translate(x, y);
        g2.rotate(Math.toRadians(angleDeg));
        g2.setColor(edgeCol);
        switch (kind) {
            case "ONE_ONLY" -> {
                g2.draw(new Line2D.Double(6, -5.5, 6, 5.5));
                g2.draw(new Line2D.Double(11, -5.5, 11, 5.5));
            }
            case "ZERO_ONE" -> {
                g2.draw(new Line2D.Double(6, -5.5, 6, 5.5));
                Ellipse2D c = new Ellipse2D.Double(9.2, -3.8, 7.6, 7.6);
                g2.setColor(fillBg);
                g2.fill(c);
                g2.setColor(edgeCol);
                g2.draw(c);
            }
            default -> {
                g2.draw(new Line2D.Double(10, 0, 0.5, -5.5));
                g2.draw(new Line2D.Double(10, 0, 0.5, 5.5));
                Ellipse2D c = new Ellipse2D.Double(10.9, -3.6, 7.2, 7.2);
                g2.setColor(fillBg);
                g2.fill(c);
                g2.setColor(edgeCol);
                g2.draw(c);
            }
        }
        g2.setTransform(saved);
    }

    private static void drawCenteredString(Graphics2D g2, String text, double cx, double cy) {
        FontMetrics fm = g2.getFontMetrics();
        g2.drawString(text, (float) (cx - fm.stringWidth(text) / 2.0), (float) cy);
    }

    private static String ellipsize(String s, FontMetrics fm, double maxW) {
        if (s == null) {
            return "";
        }
        if (fm.stringWidth(s) <= maxW) {
            return s;
        }
        String ellipsis = "…";
        int len = s.length();
        while (len > 1 && fm.stringWidth(s.substring(0, len) + ellipsis) > maxW) {
            len--;
        }
        return s.substring(0, Math.max(1, len)) + ellipsis;
    }
}
