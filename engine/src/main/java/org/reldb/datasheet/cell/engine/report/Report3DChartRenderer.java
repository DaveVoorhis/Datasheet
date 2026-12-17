package org.reldb.datasheet.cell.engine.report;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Headless Java2D perspective/oblique 3D chart renderer producing HiDPI PNG images for
 * {@code BAR_3D}, {@code STACKED_BAR_3D}, {@code PIE_3D}, {@code SURFACE_3D}, {@code SCATTER_3D},
 * and {@code LINE_3D} charts across PDF, DOCX, DOC, and static HTML reports.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Report3DChartRenderer {

    static {
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true");
        }
    }

    private static final List<Color> DEFAULT_PALETTE = List.of(
            new Color(0x25, 0x63, 0xeb),
            new Color(0x0d, 0x94, 0x88),
            new Color(0xf5, 0x9e, 0x0b),
            new Color(0xe1, 0x1d, 0x48),
            new Color(0x7c, 0x3a, 0xed),
            new Color(0x02, 0x84, 0xc7),
            new Color(0x16, 0xa3, 0x4a),
            new Color(0xea, 0x58, 0x0c));

    public static byte[] renderPng(EvaluatedReport.EvaluatedChart evalChart, boolean darkTheme) throws IOException {
        ReportChart cfg = evalChart.chart();
        int logicalW = cfg.effectiveWidth();
        int logicalH = cfg.effectiveHeight();
        int scale = 2;
        BufferedImage img = new BufferedImage(logicalW * scale, logicalH * scale, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.scale(scale, scale);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

            Color bg = darkTheme ? new Color(0x11, 0x18, 0x27) : Color.WHITE;
            Color fg = darkTheme ? new Color(0xf1, 0xf5, 0xf9) : new Color(0x0f, 0x17, 0x2a);
            Color muted = darkTheme ? new Color(0x94, 0xa3, 0xb8) : new Color(0x64, 0x74, 0x8b);
            Color wallBg = darkTheme ? new Color(0x1e, 0x29, 0x3b) : new Color(0xf8, 0xfa, 0xfc);
            Color floorBg = darkTheme ? new Color(0x17, 0x21, 0x33) : new Color(0xf1, 0xf5, 0xf9);
            Color gridCol = darkTheme ? new Color(0x33, 0x41, 0x55) : new Color(0xe2, 0xe8, 0xf0);
            List<Color> palette = resolvePalette(cfg.palette());

            g.setColor(bg);
            g.fillRect(0, 0, logicalW, logicalH);

            int topPad = 46;
            if (evalChart.resolvedSubtitle() != null && !evalChart.resolvedSubtitle().isBlank()) {
                topPad = 64;
            }
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
            g.setColor(fg);
            drawCenteredString(g, evalChart.resolvedTitle(), logicalW / 2.0, 24);
            if (evalChart.resolvedSubtitle() != null && !evalChart.resolvedSubtitle().isBlank()) {
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
                g.setColor(muted);
                drawCenteredString(g, evalChart.resolvedSubtitle(), logicalW / 2.0, 42);
            }

            switch (cfg.chartType()) {
                case BAR_3D -> renderBars3D(g, evalChart, logicalW, logicalH, topPad, false, fg, muted, wallBg, floorBg, gridCol, palette);
                case STACKED_BAR_3D -> renderBars3D(g, evalChart, logicalW, logicalH, topPad, true, fg, muted, wallBg, floorBg, gridCol, palette);
                case PIE_3D -> renderPie3D(g, evalChart, logicalW, logicalH, topPad, fg, muted, palette);
                case SURFACE_3D -> renderSurface3D(g, evalChart, logicalW, logicalH, topPad, fg, muted, wallBg, floorBg, gridCol, palette);
                case SCATTER_3D -> renderScatterOrLine3D(g, evalChart, logicalW, logicalH, topPad, false, fg, muted, wallBg, floorBg, gridCol, palette);
                case LINE_3D -> renderScatterOrLine3D(g, evalChart, logicalW, logicalH, topPad, true, fg, muted, wallBg, floorBg, gridCol, palette);
                default -> renderBars3D(g, evalChart, logicalW, logicalH, topPad, false, fg, muted, wallBg, floorBg, gridCol, palette);
            }
        } finally {
            g.dispose();
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "PNG", out);
        return out.toByteArray();
    }

    // ==================== 3D Projection Math ====================

    private record Projector(
            double originX,
            double originY,
            double scaleX,
            double scaleY,
            double scaleZ,
            double cosAz,
            double sinAz,
            double sinEl,
            double cosEl) {

        /**
         * Fits the entire normalized [0, 1]^3 bounding stage analytically inside the target screen rectangle
         * [74, right] x [top, bottom] so no corner, bar, surface, or axis wall ever leaves the canvas.
         */
        static Projector fitToBox(
                double top,
                double right,
                double bottom,
                double elevDeg,
                double azimDeg,
                double heightRatio,
                double depthRatio) {
            double left = 74.0;
            double el = Math.toRadians(Math.clamp(elevDeg, 15.0, 55.0));
            double az = Math.toRadians(Math.clamp(azimDeg, 18.0, 58.0));
            double cosAz = Math.cos(az);
            double sinAz = Math.sin(az);
            double sinEl = Math.sin(el);
            double cosEl = Math.cos(el);

            double unitW = cosAz + depthRatio * sinAz;
            double unitH = heightRatio * cosEl + (sinAz + depthRatio * cosAz) * sinEl;
            double boxW = Math.max(40.0, right - left);
            double boxH = Math.max(40.0, bottom - top);
            double fitScale = Math.min(boxW / unitW, boxH / unitH);
            double s = Math.max(10.0, fitScale);

            double sy = s * heightRatio;
            double sz = s * depthRatio;
            double projW = s * cosAz + sz * sinAz;
            double projH = sy * cosEl + (s * sinAz + sz * cosAz) * sinEl;

            double originX = left + (boxW - projW) / 2.0 + sz * sinAz;
            double originY = top + (boxH - projH) / 2.0 + sy * cosEl;
            return new Projector(originX, originY, s, sy, sz, cosAz, sinAz, sinEl, cosEl);
        }

        Point2D.Double project(double x, double y, double z) {
            double nx = x * scaleX;
            double ny = y * scaleY;
            double nz = z * scaleZ;
            double rx = nx * cosAz - nz * sinAz;
            double rz = nx * sinAz + nz * cosAz;
            double px = originX + rx;
            double py = originY - (ny * cosEl - rz * sinEl);
            return new Point2D.Double(px, py);
        }

        double depth(double x, double y, double z) {
            double nx = x * scaleX;
            double ny = y * scaleY;
            double nz = z * scaleZ;
            double rz = nx * sinAz + nz * cosAz;
            return rz * cosEl + ny * sinEl;
        }
    }

    // ==================== 3D Clustered & Stacked Bars ====================

    private record Prism3D(
            double x0, double x1,
            double y0, double y1,
            double z0, double z1,
            Color baseColor,
            String valueLabel) {
    }

    private static void renderBars3D(
            Graphics2D g,
            EvaluatedReport.EvaluatedChart chart,
            int w,
            int h,
            int topPad,
            boolean stacked,
            Color fg,
            Color muted,
            Color wallBg,
            Color floorBg,
            Color gridCol,
            List<Color> palette) {
        List<String> cats = chart.categories();
        List<EvaluatedReport.ChartSeriesData> seriesList = chart.series();
        if (cats.isEmpty() || seriesList.isEmpty()) {
            drawCenteredString(g, "No data available for 3D bar chart", w / 2.0, h / 2.0);
            return;
        }

        double maxVal = 0.0;
        if (stacked) {
            for (int c = 0; c < cats.size(); c++) {
                double sum = 0.0;
                for (EvaluatedReport.ChartSeriesData s : seriesList) {
                    if (c < s.values().size()) sum += Math.max(0.0, s.values().get(c));
                }
                maxVal = Math.max(maxVal, sum);
            }
        } else {
            for (EvaluatedReport.ChartSeriesData s : seriesList) {
                for (Double v : s.values()) {
                    if (v != null) maxVal = Math.max(maxVal, v);
                }
            }
        }
        if (maxVal <= 0.0) maxVal = 10.0;

        int legendH = chart.chart().isShowLegend() ? 28 : 8;
        double elev = chart.chart().cameraElevation() == null ? 24.0 : chart.chart().cameraElevation();
        double azim = chart.chart().cameraAzimuth() == null ? 36.0 : chart.chart().cameraAzimuth();
        double stageTop = topPad + 22.0;
        double stageBottom = Math.max(stageTop + 60.0, h - legendH - 44.0);
        Projector proj = Projector.fitToBox(
                stageTop, w - 26.0, stageBottom,
                elev, azim, 0.72, 0.52);

        // Back wall & floor planes
        drawBoxStage(g, proj, wallBg, floorBg, gridCol, fg, muted, 0.0, maxVal,
                chart.chart().yAxisLabel(), chart.chart().xAxisLabel(), w, h - legendH - 10.0);

        int numCats = cats.size();
        int numSeries = seriesList.size();
        List<Prism3D> prisms = new ArrayList<>();
        double catSlot = 1.0 / numCats;
        for (int c = 0; c < numCats; c++) {
            double xBase = c * catSlot + catSlot * 0.16;
            double xWidth = catSlot * 0.68;
            if (stacked) {
                double yAcc = 0.0;
                for (int s = 0; s < numSeries; s++) {
                    double v = c < seriesList.get(s).values().size() ? Math.max(0.0, seriesList.get(s).values().get(c)) : 0.0;
                    double y0 = yAcc / maxVal;
                    double y1 = (yAcc + v) / maxVal;
                    yAcc += v;
                    Color col = palette.get(s % palette.size());
                    prisms.add(new Prism3D(xBase, xBase + xWidth, y0, y1, 0.25, 0.75, col,
                            chart.chart().isShowDataLabels() ? formatShortNumber(v) : null));
                }
            } else {
                double zSlot = 1.0 / numSeries;
                for (int s = 0; s < numSeries; s++) {
                    double v = c < seriesList.get(s).values().size() ? Math.max(0.0, seriesList.get(s).values().get(c)) : 0.0;
                    // Place series 0 in front (near z = 1.0) and subsequent series further back (toward z = 0.0)
                    // to match Plotly's front-right camera convention where y = 0 is in front and +y recedes.
                    double z1 = 1.0 - (s * zSlot + zSlot * 0.16);
                    double z0 = z1 - zSlot * 0.68;
                    Color col = palette.get(s % palette.size());
                    prisms.add(new Prism3D(xBase, xBase + xWidth, 0.0, v / maxVal, z0, z1, col,
                            chart.chart().isShowDataLabels() ? formatShortNumber(v) : null));
                }
            }
        }

        // Strict back-to-front painter's order for (+X, +Y_up, +Z_front) projection
        prisms.sort(Comparator.comparingDouble(Prism3D::z0)
                .thenComparingDouble(Prism3D::x0)
                .thenComparingDouble(Prism3D::y0));
        for (Prism3D p : prisms) {
            drawPrism(g, proj, p, fg);
        }

        // Category labels along front edge
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        g.setColor(fg);
        for (int c = 0; c < numCats; c++) {
            Point2D.Double pt = proj.project((c + 0.5) * catSlot, 0.0, 1.0);
            String label = truncateLabel(cats.get(c), 14);
            double lx = Math.clamp(pt.x, 24.0, Math.max(24.0, w - 24.0));
            double ly = Math.min(h - legendH - 24.0, pt.y + 13.0);
            drawCenteredString(g, label, lx, ly);
        }

        if (chart.chart().isShowLegend()) {
            drawLegend(g, seriesList.stream().map(EvaluatedReport.ChartSeriesData::name).toList(), palette, w, h - 10, fg);
        }
    }

    private static void drawBoxStage(
            Graphics2D g,
            Projector proj,
            Color wallBg,
            Color floorBg,
            Color gridCol,
            Color fg,
            Color muted,
            double minVal,
            double maxVal,
            String yAxisLabel,
            String xAxisLabel,
            double canvasW,
            double maxLabelBottomY) {
        // Back wall (z = 0)
        Path2D.Double backWall = pathFromPoints(
                proj.project(0, 0, 0), proj.project(1, 0, 0),
                proj.project(1, 1, 0), proj.project(0, 1, 0));
        g.setColor(wallBg);
        g.fill(backWall);
        g.setColor(gridCol);
        g.setStroke(new BasicStroke(1f));
        g.draw(backWall);

        // Left wall (x = 0)
        Path2D.Double leftWall = pathFromPoints(
                proj.project(0, 0, 0), proj.project(0, 0, 1),
                proj.project(0, 1, 1), proj.project(0, 1, 0));
        g.setColor(darken(wallBg, 0.04));
        g.fill(leftWall);
        g.setColor(gridCol);
        g.draw(leftWall);

        // Floor (y = 0)
        Path2D.Double floor = pathFromPoints(
                proj.project(0, 0, 0), proj.project(1, 0, 0),
                proj.project(1, 0, 1), proj.project(0, 0, 1));
        g.setColor(floorBg);
        g.fill(floor);
        g.setColor(gridCol);
        g.draw(floor);

        // Horizontal Y grid lines & axis ticks
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        FontMetrics fm = g.getFontMetrics();
        double valSpan = (maxVal - minVal) <= 0.0 ? 1.0 : (maxVal - minVal);
        for (int t = 0; t <= 4; t++) {
            double frac = t / 4.0;
            Point2D.Double p0 = proj.project(0, frac, 1);
            Point2D.Double p1 = proj.project(0, frac, 0);
            Point2D.Double p2 = proj.project(1, frac, 0);
            g.setColor(gridCol);
            g.drawLine((int) p0.x, (int) p0.y, (int) p1.x, (int) p1.y);
            g.drawLine((int) p1.x, (int) p1.y, (int) p2.x, (int) p2.y);

            g.setColor(muted);
            String tick = formatShortNumber(minVal + valSpan * frac);
            float tx = (float) Math.max(4.0, p0.x - fm.stringWidth(tick) - 8.0);
            g.drawString(tick, tx, (float) (p0.y + 4.0));
        }

        if (yAxisLabel != null && !yAxisLabel.isBlank()) {
            Point2D.Double topLeft = proj.project(0, 1.0, 1);
            g.setColor(fg);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
            FontMetrics yfm = g.getFontMetrics();
            String truncated = truncateLabel(yAxisLabel, 24);
            double maxX = Math.max(6.0, canvasW - yfm.stringWidth(truncated) - 8.0);
            float yx = (float) Math.clamp(topLeft.x - 10.0, 6.0, maxX);
            g.drawString(truncated, yx, (float) Math.max(36.0, topLeft.y - 8.0));
        }
        if (xAxisLabel != null && !xAxisLabel.isBlank()) {
            Point2D.Double midFront = proj.project(0.5, 0.0, 1.0);
            Point2D.Double frontCorner = proj.project(1.0, 0.0, 1.0);
            g.setColor(fg);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
            double preferredY = Math.max(midFront.y + 28.0, frontCorner.y + 22.0);
            double ly = Math.min(maxLabelBottomY, preferredY);
            drawCenteredString(g, truncateLabel(xAxisLabel, 28), midFront.x, ly);
        }
    }

    private static void drawPrism(Graphics2D g, Projector proj, Prism3D p, Color fg) {
        if (p.y1() <= p.y0() + 1e-6) {
            return;
        }
        Point2D.Double b10 = proj.project(p.x1(), p.y0(), p.z0());
        Point2D.Double b11 = proj.project(p.x1(), p.y0(), p.z1());
        Point2D.Double b01 = proj.project(p.x0(), p.y0(), p.z1());

        Point2D.Double t00 = proj.project(p.x0(), p.y1(), p.z0());
        Point2D.Double t10 = proj.project(p.x1(), p.y1(), p.z0());
        Point2D.Double t11 = proj.project(p.x1(), p.y1(), p.z1());
        Point2D.Double t01 = proj.project(p.x0(), p.y1(), p.z1());

        Color frontColor = p.baseColor();
        Color topColor = lighten(frontColor, 0.24);
        Color sideColor = darken(frontColor, 0.22);
        Color edgeColor = darken(frontColor, 0.34);

        // Right side face (x = x1)
        Path2D.Double rightFace = pathFromPoints(b10, b11, t11, t10);
        g.setColor(sideColor);
        g.fill(rightFace);
        g.setColor(edgeColor);
        g.setStroke(new BasicStroke(0.9f));
        g.draw(rightFace);

        // Front face (z = z1)
        Path2D.Double frontFace = pathFromPoints(b01, b11, t11, t01);
        g.setPaint(new GradientPaint(
                (float) t01.x, (float) t01.y, lighten(frontColor, 0.08),
                (float) b11.x, (float) b11.y, darken(frontColor, 0.08)));
        g.fill(frontFace);
        g.setColor(edgeColor);
        g.draw(frontFace);

        // Top face (y = y1)
        Path2D.Double topFace = pathFromPoints(t00, t10, t11, t01);
        g.setColor(topColor);
        g.fill(topFace);
        g.setColor(edgeColor);
        g.draw(topFace);

        if (p.valueLabel() != null && !p.valueLabel().isBlank()) {
            Point2D.Double centerTop = proj.project((p.x0() + p.x1()) * 0.5, p.y1(), (p.z0() + p.z1()) * 0.5);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 9));
            g.setColor(fg);
            drawCenteredString(g, p.valueLabel(), centerTop.x, centerTop.y - 6);
        }
    }

    // ==================== 3D Pie ====================

    private static void renderPie3D(
            Graphics2D g,
            EvaluatedReport.EvaluatedChart chart,
            int w,
            int h,
            int topPad,
            Color fg,
            Color muted,
            List<Color> palette) {
        List<String> cats = chart.categories();
        List<Double> vals = chart.series().isEmpty() ? List.of() : chart.series().getFirst().values();
        double total = 0.0;
        for (Double v : vals) {
            if (v != null && v > 0) total += v;
        }
        if (cats.isEmpty() || total <= 0.0) {
            drawCenteredString(g, "No positive data for 3D pie chart", w / 2.0, h / 2.0);
            return;
        }

        double legW = Math.clamp(w * 0.34, 150.0, 200.0);
        double pieAreaW = Math.max(120.0, w - legW - 28.0);
        double cx = 16.0 + pieAreaW * 0.5;
        double elDeg = Math.clamp(
                chart.chart().cameraElevation() == null ? 32.0 : chart.chart().cameraElevation(),
                18.0, 60.0);
        double rx = Math.min(pieAreaW * 0.44, (h - topPad - 58.0) * 0.72);
        double ry = rx * Math.sin(Math.toRadians(elDeg));
        double cy = topPad + (h - topPad - 32.0) * 0.46;
        double depth = Math.min(24.0, ry * 0.30);

        List<double[]> slices = new ArrayList<>();
        double angle = 0.0;
        for (int i = 0; i < Math.min(cats.size(), vals.size()); i++) {
            double v = Math.max(0.0, vals.get(i));
            double span = (v / total) * 360.0;
            slices.add(new double[]{i, angle, span, v});
            angle += span;
        }

        // Draw extruded lower side wall slices back-to-front by screen depth (+sin = top/back, -sin = bottom/front)
        List<double[]> depthSortedSlices = new ArrayList<>(slices);
        depthSortedSlices.sort((a, b) -> {
            double midA = Math.toRadians(a[1] + a[2] * 0.5);
            double midB = Math.toRadians(b[1] + b[2] * 0.5);
            return Double.compare(Math.sin(midB), Math.sin(midA));
        });
        for (int step = (int) depth; step >= 1; step--) {
            for (double[] s : depthSortedSlices) {
                if (s[2] <= 0.0) continue;
                Color c = darken(palette.get((int) s[0] % palette.size()), 0.25);
                g.setColor(c);
                Arc2D.Double arc = new Arc2D.Double(cx - rx, cy - ry + step, rx * 2, ry * 2, s[1], s[2], Arc2D.PIE);
                g.fill(arc);
            }
        }

        // Draw top faces
        for (double[] s : slices) {
            if (s[2] <= 0.0) continue;
            int idx = (int) s[0];
            Color c = palette.get(idx % palette.size());
            Arc2D.Double arc = new Arc2D.Double(cx - rx, cy - ry, rx * 2, ry * 2, s[1], s[2], Arc2D.PIE);
            g.setPaint(new GradientPaint(
                    (float) (cx - rx), (float) (cy - ry), lighten(c, 0.16),
                    (float) (cx + rx), (float) (cy + ry), darken(c, 0.08)));
            g.fill(arc);
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(1.3f));
            g.draw(arc);
        }

        // Right-side clean legend dynamically bounded inside [w - legW + 6, w - 10]
        int legX = (int) (w - legW + 6);
        int maxTextW = Math.max(40, w - legX - 24);
        int legY = topPad + 24;
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        FontMetrics lfm = g.getFontMetrics();
        for (int i = 0; i < Math.min(cats.size(), vals.size()); i++) {
            double v = Math.max(0.0, vals.get(i));
            double pct = (v / total) * 100.0;
            Color c = palette.get(i % palette.size());
            g.setColor(c);
            g.fillRoundRect(legX, legY + i * 22, 12, 12, 3, 3);
            g.setColor(fg);
            String label = String.format(Locale.US, "%s (%.1f%%)", cats.get(i), pct);
            label = fitLabelToWidth(label, lfm, maxTextW);
            g.drawString(label, legX + 18, legY + i * 22 + 10);
            if (legY + (i + 2) * 22 > h - 14) break;
        }
        g.setColor(muted);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        drawCenteredString(g, "Total: " + formatShortNumber(total), cx, Math.min(h - 10.0, cy + ry + depth + 20.0));
    }

    // ==================== 3D Surface ====================

    private record SurfaceQuad(Path2D.Double poly, double zMid, double uMid, Color fill, Color stroke, float strokeWidth) {
    }

    private static void renderSurface3D(
            Graphics2D g,
            EvaluatedReport.EvaluatedChart chart,
            int w,
            int h,
            int topPad,
            Color fg,
            Color muted,
            Color wallBg,
            Color floorBg,
            Color gridCol,
            List<Color> palette) {
        List<List<Double>> zMat = chart.zMatrix();
        if (zMat.isEmpty() || zMat.getFirst().isEmpty()) {
            drawCenteredString(g, "No matrix data for 3D surface", w / 2.0, h / 2.0);
            return;
        }
        int rows = zMat.size();
        int cols = zMat.getFirst().size();
        if (rows < 2 || cols < 2) {
            renderBars3D(g, chart, w, h, topPad, false, fg, muted, wallBg, floorBg, gridCol, palette);
            return;
        }
        double minZ = chart.minZ();
        double maxZ = chart.maxZ();
        double rangeZ = (maxZ - minZ) <= 0 ? 1.0 : (maxZ - minZ);
        double tickMax = (maxZ - minZ) <= 0 ? (minZ + 1.0) : maxZ;

        double stageTop = topPad + 22.0;
        double stageBottom = Math.max(stageTop + 60.0, h - 46.0);
        double stageRight = Math.max(150.0, w - 98.0);
        Projector proj = Projector.fitToBox(
                stageTop, stageRight, stageBottom,
                chart.chart().cameraElevation() == null ? 26.0 : chart.chart().cameraElevation(),
                chart.chart().cameraAzimuth() == null ? 36.0 : chart.chart().cameraAzimuth(),
                0.72, 0.56);

        drawBoxStage(g, proj, wallBg, floorBg, gridCol, fg, muted, minZ, tickMax,
                chart.chart().zAxisLabel() != null ? chart.chart().zAxisLabel() : chart.chart().yAxisLabel(),
                chart.chart().xAxisLabel(), w - 90.0, h - 10.0);

        int subdivR = Math.clamp((int) Math.ceil(14.0 / (rows - 1)), 1, 8);
        int subdivC = Math.clamp((int) Math.ceil(16.0 / (cols - 1)), 1, 8);
        int gridR = (rows - 1) * subdivR;
        int gridC = (cols - 1) * subdivC;

        List<SurfaceQuad> quads = new ArrayList<>(gridR * gridC);
        for (int ir = 0; ir < gridR; ir++) {
            double v0 = (double) ir / gridR;
            double v1 = (double) (ir + 1) / gridR;
            // Place yLabels[0] at front (z = 1.0) and yLabels[last] at back (z = 0.0) to match Plotly
            double zFront0 = 1.0 - v0;
            double zFront1 = 1.0 - v1;
            boolean majorR = (ir % subdivR == 0) || ((ir + 1) % subdivR == 0);
            for (int ic = 0; ic < gridC; ic++) {
                double u0 = (double) ic / gridC;
                double u1 = (double) (ic + 1) / gridC;
                boolean majorC = (ic % subdivC == 0) || ((ic + 1) % subdivC == 0);

                double z00 = (bilinearSample(zMat, v0, u0) - minZ) / rangeZ;
                double z10 = (bilinearSample(zMat, v0, u1) - minZ) / rangeZ;
                double z11 = (bilinearSample(zMat, v1, u1) - minZ) / rangeZ;
                double z01 = (bilinearSample(zMat, v1, u0) - minZ) / rangeZ;

                Path2D.Double poly = pathFromPoints(
                        proj.project(u0, z00, zFront0),
                        proj.project(u1, z10, zFront0),
                        proj.project(u1, z11, zFront1),
                        proj.project(u0, z01, zFront1));
                double avgZ = (z00 + z10 + z11 + z01) * 0.25;
                Color fill = viridisColor(avgZ);
                boolean majorEdge = majorR || majorC;
                quads.add(new SurfaceQuad(
                        poly, (zFront0 + zFront1) * 0.5, (u0 + u1) * 0.5, fill,
                        darken(fill, majorEdge ? 0.30 : 0.12),
                        majorEdge ? 0.85f : 0.45f));
            }
        }
        // Paint strictly back-to-front along heightfield grid (back z -> front z, back u -> front u)
        quads.sort(Comparator.comparingDouble(SurfaceQuad::zMid).thenComparingDouble(SurfaceQuad::uMid));
        for (SurfaceQuad q : quads) {
            g.setColor(q.fill());
            g.fill(q.poly());
            g.setStroke(new BasicStroke(q.strokeWidth()));
            g.setColor(q.stroke());
            g.draw(q.poly());
        }

        // Axis category tick labels along front X edge and right Y/depth edge
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        g.setColor(fg);
        List<String> xLabels = chart.xLabels();
        for (int c = 0; c < Math.min(cols, xLabels.size()); c++) {
            double u = (double) c / (cols - 1);
            Point2D.Double pt = proj.project(u, 0.0, 1.0);
            drawCenteredString(g, truncateLabel(xLabels.get(c), 12), pt.x, Math.min(h - 24.0, pt.y + 15.0));
        }
        List<String> yLabels = chart.yLabels();
        for (int r = 0; r < Math.min(rows, yLabels.size()); r++) {
            double v = (double) r / (rows - 1);
            Point2D.Double pt = proj.project(1.0, 0.0, 1.0 - v);
            String lbl = truncateLabel(yLabels.get(r), 10);
            g.drawString(lbl, (float) Math.min(w - 92.0, pt.x + 12.0), (float) (pt.y + 2.0));
        }

        // Color scale bar on right
        int barX = w - 80;
        int barY = topPad + 20;
        int barH = Math.max(90, h - topPad - 64);
        for (int py = 0; py < barH; py++) {
            double t = 1.0 - (double) py / barH;
            g.setColor(viridisColor(t));
            g.drawLine(barX, barY + py, barX + 14, barY + py);
        }
        g.setColor(gridCol);
        g.setStroke(new BasicStroke(1f));
        g.drawRect(barX, barY, 14, barH);
        g.setColor(muted);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        g.drawString(formatShortNumber(maxZ), barX + 18, barY + 10);
        g.drawString(formatShortNumber(minZ), barX + 18, barY + barH);
    }

    private static double bilinearSample(List<List<Double>> zMat, double rowFrac, double colFrac) {
        int rows = zMat.size();
        int cols = zMat.getFirst().size();
        double rf = Math.clamp(rowFrac * (rows - 1), 0.0, rows - 1.0);
        double cf = Math.clamp(colFrac * (cols - 1), 0.0, cols - 1.0);
        int r0 = (int) Math.floor(rf);
        int c0 = (int) Math.floor(cf);
        int r1 = Math.min(rows - 1, r0 + 1);
        int c1 = Math.min(cols - 1, c0 + 1);
        double dr = rf - r0;
        double dc = cf - c0;
        double v00 = safeMatVal(zMat, r0, c0);
        double v10 = safeMatVal(zMat, r0, c1);
        double v01 = safeMatVal(zMat, r1, c0);
        double v11 = safeMatVal(zMat, r1, c1);
        double top = v00 + (v10 - v00) * dc;
        double bot = v01 + (v11 - v01) * dc;
        return top + (bot - top) * dr;
    }

    private static double safeMatVal(List<List<Double>> zMat, int r, int c) {
        if (r < 0 || r >= zMat.size()) return 0.0;
        List<Double> row = zMat.get(r);
        if (c < 0 || c >= row.size() || row.get(c) == null) return 0.0;
        return row.get(c);
    }

    // ==================== 3D Scatter & Line ====================

    private static void renderScatterOrLine3D(
            Graphics2D g,
            EvaluatedReport.EvaluatedChart chart,
            int w,
            int h,
            int topPad,
            boolean lineMode,
            Color fg,
            Color muted,
            Color wallBg,
            Color floorBg,
            Color gridCol,
            List<Color> palette) {
        List<EvaluatedReport.EvaluatedPoint3D> pts = chart.points3D();
        if (pts.isEmpty()) {
            drawCenteredString(g, "No 3D coordinates available", w / 2.0, h / 2.0);
            return;
        }
        double minX = pts.stream().mapToDouble(EvaluatedReport.EvaluatedPoint3D::x).min().orElse(0);
        double maxX = pts.stream().mapToDouble(EvaluatedReport.EvaluatedPoint3D::x).max().orElse(1);
        double minY = pts.stream().mapToDouble(EvaluatedReport.EvaluatedPoint3D::y).min().orElse(0);
        double maxY = pts.stream().mapToDouble(EvaluatedReport.EvaluatedPoint3D::y).max().orElse(1);
        double minZ = pts.stream().mapToDouble(EvaluatedReport.EvaluatedPoint3D::z).min().orElse(0);
        double maxZ = pts.stream().mapToDouble(EvaluatedReport.EvaluatedPoint3D::z).max().orElse(1);
        double rx = maxX == minX ? 1.0 : maxX - minX;
        double ry = maxY == minY ? 1.0 : maxY - minY;
        double rz = maxZ == minZ ? 1.0 : maxZ - minZ;
        double tickMaxY = maxY == minY ? minY + 1.0 : maxY;

        int legendH = chart.chart().isShowLegend() ? 28 : 8;
        double stageTop = topPad + 22.0;
        double stageBottom = Math.max(stageTop + 60.0, h - legendH - 42.0);
        Projector proj = Projector.fitToBox(
                stageTop, w - 28.0, stageBottom,
                chart.chart().cameraElevation() == null ? 24.0 : chart.chart().cameraElevation(),
                chart.chart().cameraAzimuth() == null ? 36.0 : chart.chart().cameraAzimuth(),
                0.74, 0.55);

        drawBoxStage(g, proj, wallBg, floorBg, gridCol, fg, muted, minY, tickMaxY,
                chart.chart().yAxisLabel(), chart.chart().xAxisLabel(), w, h - legendH - 10.0);

        List<String> seriesNames = new ArrayList<>();
        for (EvaluatedReport.EvaluatedPoint3D p : pts) {
            if (!seriesNames.contains(p.series())) seriesNames.add(p.series());
        }

        if (lineMode) {
            g.setStroke(new BasicStroke(2.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (int si = 0; si < seriesNames.size(); si++) {
                String sName = seriesNames.get(si);
                Color c = palette.get(si % palette.size());
                g.setColor(c);
                Point2D.Double prev = null;
                for (EvaluatedReport.EvaluatedPoint3D p : pts) {
                    if (!sName.equals(p.series())) continue;
                    // Match Plotly depth direction: minZ at front (z = 1.0), maxZ at back (z = 0.0)
                    double nz = 1.0 - (p.z() - minZ) / rz;
                    Point2D.Double curr = proj.project((p.x() - minX) / rx, (p.y() - minY) / ry, nz);
                    if (prev != null) {
                        g.drawLine((int) prev.x, (int) prev.y, (int) curr.x, (int) curr.y);
                    }
                    prev = curr;
                }
            }
        }

        record DrawnPoint(EvaluatedReport.EvaluatedPoint3D pt, Point2D.Double screen, Point2D.Double floorPt, double depth, Color col) {}
        List<DrawnPoint> drawn = new ArrayList<>(pts.size());
        for (EvaluatedReport.EvaluatedPoint3D p : pts) {
            double nx = (p.x() - minX) / rx;
            double ny = (p.y() - minY) / ry;
            double nz = 1.0 - (p.z() - minZ) / rz;
            int si = Math.max(0, seriesNames.indexOf(p.series()));
            drawn.add(new DrawnPoint(p, proj.project(nx, ny, nz), proj.project(nx, 0, nz), proj.depth(nx, ny, nz), palette.get(si % palette.size())));
        }
        // Ascending Projector.depth = back-to-front (smaller depth is farther from viewer)
        drawn.sort(Comparator.comparingDouble(DrawnPoint::depth));

        for (DrawnPoint d : drawn) {
            if (!lineMode) {
                g.setColor(new Color(d.col().getRed(), d.col().getGreen(), d.col().getBlue(), 85));
                g.setStroke(new BasicStroke(1.1f));
                g.drawLine((int) d.screen().x, (int) d.screen().y, (int) d.floorPt().x, (int) d.floorPt().y);
            }
            int radius = lineMode ? 4 : 6;
            int highlight = radius / 2;
            g.setColor(d.col());
            g.fillOval((int) d.screen().x - radius, (int) d.screen().y - radius, radius * 2, radius * 2);
            g.setColor(Color.WHITE);
            g.fillOval((int) d.screen().x - highlight, (int) d.screen().y - highlight, highlight, highlight);
        }

        // X bounds ticks along front floor edge and Z axis label on right floor edge
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 9));
        g.setColor(muted);
        Point2D.Double xLoPt = proj.project(0.0, 0.0, 1.0);
        Point2D.Double xHiPt = proj.project(1.0, 0.0, 1.0);
        drawCenteredString(g, formatShortNumber(minX), xLoPt.x, Math.min(h - legendH - 22.0, xLoPt.y + 13.0));
        drawCenteredString(g, formatShortNumber(maxX), xHiPt.x, Math.min(h - legendH - 22.0, xHiPt.y + 13.0));
        if (chart.chart().zAxisLabel() != null && !chart.chart().zAxisLabel().isBlank()) {
            Point2D.Double zMid = proj.project(1.0, 0.0, 0.5);
            g.drawString(truncateLabel(chart.chart().zAxisLabel(), 16),
                    (float) Math.min(w - 72.0, zMid.x + 8.0), (float) (zMid.y + 4.0));
        }

        if (chart.chart().isShowLegend()) {
            drawLegend(g, seriesNames, palette, w, h - 10, fg);
        }
    }

    // ==================== Helpers ====================

    private static Path2D.Double pathFromPoints(Point2D.Double... pts) {
        Path2D.Double p = new Path2D.Double();
        p.moveTo(pts[0].x, pts[0].y);
        for (int i = 1; i < pts.length; i++) {
            p.lineTo(pts[i].x, pts[i].y);
        }
        p.closePath();
        return p;
    }

    private static void drawLegend(Graphics2D g, List<String> names, List<Color> palette, int w, int y, Color fg) {
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        FontMetrics fm = g.getFontMetrics();
        int totalW = 0;
        for (String n : names) {
            totalW += 22 + fm.stringWidth(truncateLabel(n, 20)) + 14;
        }
        int x = Math.max(16, (w - totalW) / 2);
        for (int i = 0; i < names.size(); i++) {
            String label = truncateLabel(names.get(i), 20);
            g.setColor(palette.get(i % palette.size()));
            g.fillRoundRect(x, y - 9, 10, 10, 2, 2);
            g.setColor(fg);
            g.drawString(label, x + 14, y);
            x += 22 + fm.stringWidth(label) + 14;
            if (x > w - 40) break;
        }
    }

    private static void drawCenteredString(Graphics2D g, String text, double x, double y) {
        if (text == null) return;
        FontMetrics fm = g.getFontMetrics();
        g.drawString(text, (float) (x - fm.stringWidth(text) / 2.0), (float) y);
    }

    private static List<Color> resolvePalette(List<String> hexColors) {
        if (hexColors == null || hexColors.isEmpty()) {
            return DEFAULT_PALETTE;
        }
        List<Color> out = new ArrayList<>();
        for (String hex : hexColors) {
            try {
                out.add(Color.decode(hex.startsWith("#") ? hex : "#" + hex));
            } catch (Exception ignored) {
            }
        }
        return out.isEmpty() ? DEFAULT_PALETTE : out;
    }

    private static Color lighten(Color c, double factor) {
        int r = (int) Math.min(255, c.getRed() + (255 - c.getRed()) * factor);
        int g = (int) Math.min(255, c.getGreen() + (255 - c.getGreen()) * factor);
        int b = (int) Math.min(255, c.getBlue() + (255 - c.getBlue()) * factor);
        return new Color(r, g, b);
    }

    private static Color darken(Color c, double factor) {
        int r = (int) Math.max(0, c.getRed() * (1.0 - factor));
        int g = (int) Math.max(0, c.getGreen() * (1.0 - factor));
        int b = (int) Math.max(0, c.getBlue() * (1.0 - factor));
        return new Color(r, g, b);
    }

    private static Color viridisColor(double t) {
        double clamped = Math.clamp(t, 0.0, 1.0);
        int r = (int) (68 + clamped * (253 - 68));
        int g = (int) (1 + clamped * (231 - 1));
        int b = (int) (84 + Math.sin(clamped * Math.PI) * 110);
        return new Color(Math.clamp(r, 0, 255), Math.clamp(g, 0, 255), Math.clamp(b, 0, 255));
    }

    private static String truncateLabel(String raw, int maxLen) {
        if (raw == null) return "";
        return raw.length() <= maxLen ? raw : raw.substring(0, maxLen - 1) + "…";
    }

    private static String fitLabelToWidth(String raw, FontMetrics fm, int maxWidthPx) {
        if (raw == null || fm.stringWidth(raw) <= maxWidthPx) {
            return raw == null ? "" : raw;
        }
        String ell = "…";
        int lo = 0;
        int hi = raw.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (fm.stringWidth(raw.substring(0, mid) + ell) <= maxWidthPx) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return raw.substring(0, Math.max(1, lo)) + ell;
    }

    private static String formatShortNumber(double val) {
        if (Math.abs(val) >= 1_000_000) {
            return String.format(Locale.US, "%.1fM", val / 1_000_000.0);
        }
        if (Math.abs(val) >= 1_000) {
            return String.format(Locale.US, "%.1fk", val / 1_000.0);
        }
        if (Math.abs(val - Math.rint(val)) < 1e-6) {
            return String.format(Locale.US, "%.0f", val);
        }
        return String.format(Locale.US, "%.1f", val);
    }
}
