package org.reldb.datasheet.cell.engine.report;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jfree.chart.ChartFactory;
import org.jfree.chart.ChartUtils;
import org.jfree.chart.JFreeChart;
import org.jfree.chart.axis.AxisLocation;
import org.jfree.chart.axis.CategoryAxis;
import org.jfree.chart.axis.CategoryLabelPositions;
import org.jfree.chart.axis.NumberAxis;
import org.jfree.chart.axis.SymbolAxis;
import org.jfree.chart.labels.StandardCategoryItemLabelGenerator;
import org.jfree.chart.labels.StandardPieSectionLabelGenerator;
import org.jfree.chart.plot.CategoryPlot;
import org.jfree.chart.plot.PiePlot;
import org.jfree.chart.plot.PlotOrientation;
import org.jfree.chart.plot.RingPlot;
import org.jfree.chart.plot.SpiderWebPlot;
import org.jfree.chart.plot.XYPlot;
import org.jfree.chart.plot.dial.DialCap;
import org.jfree.chart.plot.dial.DialPlot;
import org.jfree.chart.plot.dial.DialPointer;
import org.jfree.chart.plot.dial.DialTextAnnotation;
import org.jfree.chart.plot.dial.DialValueIndicator;
import org.jfree.chart.plot.dial.StandardDialFrame;
import org.jfree.chart.plot.dial.StandardDialRange;
import org.jfree.chart.plot.dial.StandardDialScale;
import org.jfree.chart.renderer.LookupPaintScale;
import org.jfree.chart.renderer.category.AreaRenderer;
import org.jfree.chart.renderer.category.BarRenderer;
import org.jfree.chart.renderer.category.BoxAndWhiskerRenderer;
import org.jfree.chart.renderer.category.LineAndShapeRenderer;
import org.jfree.chart.renderer.category.StandardBarPainter;
import org.jfree.chart.renderer.category.WaterfallBarRenderer;
import org.jfree.chart.renderer.xy.XYBlockRenderer;
import org.jfree.chart.renderer.xy.XYBubbleRenderer;
import org.jfree.chart.renderer.xy.XYLineAndShapeRenderer;
import org.jfree.chart.title.PaintScaleLegend;
import org.jfree.chart.title.TextTitle;
import org.jfree.chart.ui.RectangleEdge;
import org.jfree.chart.ui.RectangleInsets;
import org.jfree.data.category.DefaultCategoryDataset;
import org.jfree.data.general.DefaultPieDataset;
import org.jfree.data.general.DefaultValueDataset;
import org.jfree.data.statistics.BoxAndWhiskerCalculator;
import org.jfree.data.statistics.DefaultBoxAndWhiskerCategoryDataset;
import org.jfree.data.xy.DefaultXYZDataset;
import org.jfree.data.xy.XYSeries;
import org.jfree.data.xy.XYSeriesCollection;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders 2D charts via JFreeChart (with 3D charts delegated to {@link Report3DChartRenderer})
 * and builds interactive Plotly.js trace/layout specifications for all 22 chart types.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReportChartRenderer {

    static {
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true");
        }
    }

    // ==================== PNG Rendering (JFreeChart 2D + Java2D 3D) ====================

    public static byte[] renderPng(EvaluatedReport.EvaluatedChart evalChart, boolean darkTheme) throws IOException {
        ReportChart cfg = evalChart.chart();
        if (cfg.is3D()) {
            return Report3DChartRenderer.renderPng(evalChart, darkTheme);
        }
        JFreeChart chart = buildJFreeChart(evalChart, darkTheme);
        styleChart(chart, evalChart, darkTheme);
        int width = cfg.effectiveWidth() * 2;
        int height = cfg.effectiveHeight() * 2;
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = img.createGraphics();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Color bg = darkTheme ? new Color(0x11, 0x18, 0x27) : Color.WHITE;
            g2.setColor(bg);
            g2.fillRect(0, 0, width, height);
            g2.scale(2.0, 2.0);
            chart.draw(g2, new java.awt.geom.Rectangle2D.Double(0, 0, cfg.effectiveWidth(), cfg.effectiveHeight()));
        } finally {
            g2.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ChartUtils.writeBufferedImageAsPNG(out, img);
        return out.toByteArray();
    }

    private static JFreeChart buildJFreeChart(EvaluatedReport.EvaluatedChart evalChart, boolean darkTheme) {
        ReportChart cfg = evalChart.chart();
        String title = evalChart.resolvedTitle();
        String xLabel = cfg.xAxisLabel() != null ? cfg.xAxisLabel() : (cfg.categoryField() != null ? cfg.categoryField() : "");
        String yLabel = cfg.yAxisLabel() != null ? cfg.yAxisLabel()
                : (!cfg.valueFields().isEmpty() ? cfg.valueFields().getFirst() : "Value");
        boolean legend = cfg.isShowLegend();

        return switch (cfg.chartType()) {
            case BAR -> ChartFactory.createBarChart(title, xLabel, yLabel, toCategoryDataset(evalChart),
                    PlotOrientation.VERTICAL, legend, false, false);
            case HORIZONTAL_BAR -> ChartFactory.createBarChart(title, xLabel, yLabel, toCategoryDataset(evalChart),
                    PlotOrientation.HORIZONTAL, legend, false, false);
            case STACKED_BAR -> ChartFactory.createStackedBarChart(title, xLabel, yLabel, toCategoryDataset(evalChart),
                    PlotOrientation.VERTICAL, legend, false, false);
            case LINE -> ChartFactory.createLineChart(title, xLabel, yLabel, toCategoryDataset(evalChart),
                    PlotOrientation.VERTICAL, legend, false, false);
            case AREA -> ChartFactory.createAreaChart(title, xLabel, yLabel, toCategoryDataset(evalChart),
                    PlotOrientation.VERTICAL, legend, false, false);
            case STACKED_AREA -> ChartFactory.createStackedAreaChart(title, xLabel, yLabel, toCategoryDataset(evalChart),
                    PlotOrientation.VERTICAL, legend, false, false);
            case PIE -> ChartFactory.createPieChart(title, toPieDataset(evalChart), legend, false, false);
            case DONUT -> ChartFactory.createRingChart(title, toPieDataset(evalChart), legend, false, false);
            case SCATTER -> ChartFactory.createScatterPlot(title, xLabel, yLabel, toXySeriesCollection(evalChart),
                    PlotOrientation.VERTICAL, legend, false, false);
            case BUBBLE -> buildBubbleChart(title, xLabel, yLabel, evalChart, legend);
            case HISTOGRAM -> ChartFactory.createBarChart(title, xLabel.isBlank() ? "Bin" : xLabel, "Frequency",
                    toCategoryDataset(evalChart), PlotOrientation.VERTICAL, false, false, false);
            case RADAR -> buildRadarChart(title, evalChart, legend);
            case WATERFALL -> ChartFactory.createWaterfallChart(title, xLabel, yLabel, toCategoryDataset(evalChart),
                    PlotOrientation.VERTICAL, legend, false, false);
            case BOX -> ChartFactory.createBoxAndWhiskerChart(title, xLabel, yLabel, toBoxDataset(evalChart), legend);
            case HEATMAP -> buildHeatmapChart(title, xLabel, yLabel, evalChart, darkTheme);
            case GAUGE -> buildGaugeChart(title, evalChart, darkTheme);
            default -> ChartFactory.createBarChart(title, xLabel, yLabel, toCategoryDataset(evalChart),
                    PlotOrientation.VERTICAL, legend, false, false);
        };
    }

    private static JFreeChart buildBubbleChart(
            String title,
            String xLabel,
            String yLabel,
            EvaluatedReport.EvaluatedChart evalChart,
            boolean legend) {
        NumberAxis xAxis = new NumberAxis(xLabel);
        xAxis.setAutoRangeIncludesZero(false);
        NumberAxis yAxis = new NumberAxis(yLabel);
        yAxis.setAutoRangeIncludesZero(false);
        XYBubbleRenderer renderer = new XYBubbleRenderer(XYBubbleRenderer.SCALE_ON_RANGE_AXIS);
        XYPlot plot = new XYPlot(toBubbleDataset(evalChart), xAxis, yAxis, renderer);
        plot.setOrientation(PlotOrientation.VERTICAL);
        return new JFreeChart(title, JFreeChart.DEFAULT_TITLE_FONT, plot, legend);
    }

    private static JFreeChart buildRadarChart(String title, EvaluatedReport.EvaluatedChart evalChart, boolean legend) {
        SpiderWebPlot plot = new SpiderWebPlot(toCategoryDataset(evalChart));
        plot.setStartAngle(90);
        plot.setInteriorGap(0.30);
        return new JFreeChart(title, JFreeChart.DEFAULT_TITLE_FONT, plot, legend);
    }

    private static JFreeChart buildHeatmapChart(
            String title,
            String xLabel,
            String yLabel,
            EvaluatedReport.EvaluatedChart evalChart,
            boolean darkTheme) {
        List<String> xs = evalChart.xLabels();
        List<String> ys = evalChart.yLabels();
        List<List<Double>> zMat = evalChart.zMatrix();
        DefaultXYZDataset dataset = new DefaultXYZDataset();
        if (!xs.isEmpty() && !ys.isEmpty() && !zMat.isEmpty()) {
            int count = xs.size() * ys.size();
            double[] xArr = new double[count];
            double[] yArr = new double[count];
            double[] zArr = new double[count];
            int idx = 0;
            for (int r = 0; r < ys.size(); r++) {
                List<Double> row = r < zMat.size() ? zMat.get(r) : List.of();
                for (int c = 0; c < xs.size(); c++) {
                    xArr[idx] = c;
                    yArr[idx] = r;
                    zArr[idx] = c < row.size() ? row.get(c) : 0.0;
                    idx++;
                }
            }
            dataset.addSeries("Heat", new double[][]{xArr, yArr, zArr});
        }
        SymbolAxis xAxis = new SymbolAxis(xLabel, xs.isEmpty() ? new String[]{"X"} : xs.toArray(String[]::new));
        SymbolAxis yAxis = new SymbolAxis(yLabel, ys.isEmpty() ? new String[]{"Y"} : ys.toArray(String[]::new));
        xAxis.setGridBandsVisible(false);
        yAxis.setGridBandsVisible(false);

        double minZ = evalChart.minZ();
        double maxZ = evalChart.maxZ();
        if (maxZ <= minZ) {
            maxZ = minZ + 1.0;
        }
        LookupPaintScale paintScale = new LookupPaintScale(minZ, maxZ, Color.LIGHT_GRAY);
        int steps = 32;
        for (int i = 0; i <= steps; i++) {
            double frac = (double) i / steps;
            double v = minZ + frac * (maxZ - minZ);
            paintScale.add(v, heatmapGradientColor(frac));
        }

        XYBlockRenderer renderer = new XYBlockRenderer();
        renderer.setPaintScale(paintScale);
        renderer.setBlockWidth(0.95);
        renderer.setBlockHeight(0.95);

        XYPlot plot = new XYPlot(dataset, xAxis, yAxis, renderer);
        JFreeChart chart = new JFreeChart(title, JFreeChart.DEFAULT_TITLE_FONT, plot, false);

        NumberAxis scaleAxis = new NumberAxis();
        scaleAxis.setRange(minZ, maxZ);
        scaleAxis.setTickLabelPaint(darkTheme ? new Color(0xcb, 0xd5, 0xe1) : new Color(0x47, 0x55, 0x69));
        PaintScaleLegend psl = new PaintScaleLegend(paintScale, scaleAxis);
        psl.setAxisLocation(AxisLocation.BOTTOM_OR_LEFT);
        psl.setAxisOffset(4.0);
        psl.setPosition(RectangleEdge.RIGHT);
        psl.setMargin(new RectangleInsets(10, 4, 10, 8));
        psl.setBackgroundPaint(darkTheme ? new Color(0x11, 0x18, 0x27) : Color.WHITE);
        chart.addSubtitle(psl);
        return chart;
    }

    private static JFreeChart buildGaugeChart(String title, EvaluatedReport.EvaluatedChart evalChart, boolean darkTheme) {
        double min = ReportChartSupport.finiteOrDefault(evalChart.gaugeMin(), 0.0);
        double rawMax = ReportChartSupport.finiteOrDefault(evalChart.gaugeMax(), min + 100.0);
        double max = rawMax <= min ? min + 100.0 : rawMax;
        double val = Math.clamp(ReportChartSupport.finiteOrDefault(evalChart.gaugeValue(), min), min, max);

        DefaultValueDataset dataset = new DefaultValueDataset(val);
        DialPlot plot = new DialPlot(dataset);
        plot.setView(0.0, 0.0, 1.0, 1.0);
        StandardDialFrame frame = new StandardDialFrame();
        frame.setBackgroundPaint(darkTheme ? new Color(0x1e, 0x29, 0x3b) : new Color(0xf8, 0xfa, 0xfc));
        frame.setForegroundPaint(darkTheme ? new Color(0x47, 0x55, 0x69) : new Color(0xcb, 0xd5, 0xe1));
        plot.setDialFrame(frame);

        double inc = (max - min) / 5.0;
        StandardDialScale scale = new StandardDialScale(min, max, -135, -270, inc, 4);
        scale.setTickRadius(0.86);
        scale.setTickLabelOffset(0.15);
        scale.setTickLabelFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        scale.setTickLabelPaint(darkTheme ? new Color(0xf1, 0xf5, 0xf9) : new Color(0x1e, 0x29, 0x3b));
        scale.setMajorTickPaint(darkTheme ? new Color(0x94, 0xa3, 0xb8) : new Color(0x64, 0x74, 0x8b));
        plot.addScale(0, scale);

        double mid1 = min + (max - min) * 0.55;
        double mid2 = min + (max - min) * 0.85;
        StandardDialRange r1 = new StandardDialRange(min, mid1, new Color(0x16, 0xa3, 0x4a));
        r1.setInnerRadius(0.56);
        r1.setOuterRadius(0.60);
        StandardDialRange r2 = new StandardDialRange(mid1, mid2, new Color(0xf5, 0x9e, 0x0b));
        r2.setInnerRadius(0.56);
        r2.setOuterRadius(0.60);
        StandardDialRange r3 = new StandardDialRange(mid2, max, new Color(0xe1, 0x1d, 0x48));
        r3.setInnerRadius(0.56);
        r3.setOuterRadius(0.60);
        plot.addLayer(r1);
        plot.addLayer(r2);
        plot.addLayer(r3);

        DialPointer.Pointer needle = new DialPointer.Pointer();
        needle.setFillPaint(new Color(0x25, 0x63, 0xeb));
        plot.addPointer(needle);

        DialCap cap = new DialCap();
        cap.setRadius(0.07);
        cap.setFillPaint(darkTheme ? Color.WHITE : new Color(0x0f, 0x17, 0x2a));
        plot.addLayer(cap);

        DialValueIndicator indicator = new DialValueIndicator(0);
        indicator.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
        indicator.setPaint(darkTheme ? Color.WHITE : new Color(0x0f, 0x17, 0x2a));
        indicator.setBackgroundPaint(darkTheme ? new Color(0x1e, 0x29, 0x3b) : Color.WHITE);
        indicator.setOutlinePaint(darkTheme ? new Color(0x47, 0x55, 0x69) : new Color(0xcb, 0xd5, 0xe1));
        indicator.setRadius(0.42);
        indicator.setAngle(-90);
        indicator.setNumberFormat(new DecimalFormat("#,##0.##"));
        plot.addLayer(indicator);

        if (!evalChart.categories().isEmpty()) {
            DialTextAnnotation label = new DialTextAnnotation(evalChart.categories().getFirst());
            label.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
            label.setRadius(0.68);
            label.setAngle(-90);
            label.setPaint(darkTheme ? new Color(0xcb, 0xd5, 0xe1) : new Color(0x47, 0x55, 0x69));
            plot.addLayer(label);
        }

        return new JFreeChart(title, JFreeChart.DEFAULT_TITLE_FONT, plot, false);
    }

    private static void styleChart(JFreeChart chart, EvaluatedReport.EvaluatedChart evalChart, boolean darkTheme) {
        ReportChart cfg = evalChart.chart();
        List<Color> palette = resolvePaletteColors(cfg.palette());
        Color bg = darkTheme ? new Color(0x11, 0x18, 0x27) : Color.WHITE;
        Color plotBg = darkTheme ? new Color(0x17, 0x21, 0x33) : new Color(0xf8, 0xfa, 0xfc);
        Color fg = darkTheme ? new Color(0xf1, 0xf5, 0xf9) : new Color(0x0f, 0x17, 0x2a);
        Color muted = darkTheme ? new Color(0x94, 0xa3, 0xb8) : new Color(0x64, 0x74, 0x8b);
        Color grid = darkTheme ? new Color(0x33, 0x41, 0x55) : new Color(0xe2, 0xe8, 0xf0);

        chart.setBackgroundPaint(bg);
        chart.setPadding(new RectangleInsets(10, 12, 10, 16));
        if (chart.getTitle() != null) {
            chart.getTitle().setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
            chart.getTitle().setPaint(fg);
        }
        if (evalChart.resolvedSubtitle() != null && !evalChart.resolvedSubtitle().isBlank()) {
            TextTitle sub = new TextTitle(evalChart.resolvedSubtitle(), new Font(Font.SANS_SERIF, Font.PLAIN, 11));
            sub.setPaint(muted);
            chart.addSubtitle(sub);
        }
        if (chart.getLegend() != null) {
            chart.getLegend().setBackgroundPaint(bg);
            chart.getLegend().setItemPaint(fg);
            chart.getLegend().setFrame(org.jfree.chart.block.BlockBorder.NONE);
            chart.getLegend().setItemFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        }

        if (chart.getPlot() instanceof CategoryPlot cp) {
            cp.setBackgroundPaint(plotBg);
            cp.setOutlineVisible(false);
            cp.setInsets(new RectangleInsets(6, 6, 6, 12));
            cp.setRangeGridlinePaint(grid);
            cp.setDomainGridlinePaint(grid);
            CategoryAxis domain = cp.getDomainAxis();
            domain.setTickLabelPaint(muted);
            domain.setLabelPaint(fg);
            domain.setTickLabelFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
            if (evalChart.categories().size() > 6 && cfg.chartType() != ReportChartType.HORIZONTAL_BAR) {
                domain.setCategoryLabelPositions(CategoryLabelPositions.UP_45);
            }
            if (cp.getRangeAxis() != null) {
                cp.getRangeAxis().setTickLabelPaint(muted);
                cp.getRangeAxis().setLabelPaint(fg);
                cp.getRangeAxis().setTickLabelFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
                if (cfg.chartType() == ReportChartType.BOX) {
                    cp.getRangeAxis().setLowerMargin(0.14);
                    cp.getRangeAxis().setUpperMargin(0.14);
                } else {
                    cp.getRangeAxis().setUpperMargin(cfg.chartType() == ReportChartType.HORIZONTAL_BAR ? 0.22 : 0.18);
                }
            }
            if (cp.getRenderer() instanceof BarRenderer br) {
                br.setBarPainter(new StandardBarPainter());
                br.setShadowVisible(false);
                br.setDrawBarOutline(false);
                if (br instanceof WaterfallBarRenderer wbr) {
                    wbr.setFirstBarPaint(palette.getFirst());
                    wbr.setPositiveBarPaint(new Color(0x16, 0xa3, 0x4a));
                    wbr.setNegativeBarPaint(new Color(0xe1, 0x1d, 0x48));
                    wbr.setLastBarPaint(palette.get(1 % palette.size()));
                } else {
                    for (int i = 0; i < Math.max(1, evalChart.series().size()); i++) {
                        br.setSeriesPaint(i, palette.get(i % palette.size()));
                    }
                }
                if (cfg.isShowDataLabels()) {
                    br.setDefaultItemLabelGenerator(new StandardCategoryItemLabelGenerator());
                    br.setDefaultItemLabelsVisible(true);
                    br.setDefaultItemLabelPaint(fg);
                }
            } else if (cp.getRenderer() instanceof LineAndShapeRenderer lr) {
                for (int i = 0; i < Math.max(1, evalChart.series().size()); i++) {
                    lr.setSeriesPaint(i, palette.get(i % palette.size()));
                    lr.setSeriesStroke(i, new BasicStroke(2.4f));
                    lr.setSeriesShapesVisible(i, true);
                }
            } else if (cp.getRenderer() instanceof AreaRenderer ar) {
                for (int i = 0; i < Math.max(1, evalChart.series().size()); i++) {
                    Color c = palette.get(i % palette.size());
                    ar.setSeriesPaint(i, new Color(c.getRed(), c.getGreen(), c.getBlue(), 175));
                }
            } else if (cp.getRenderer() instanceof BoxAndWhiskerRenderer bwr) {
                bwr.setFillBox(true);
                bwr.setMeanVisible(false);
                bwr.setMedianVisible(true);
                bwr.setMaximumBarWidth(0.18);
                bwr.setWhiskerWidth(0.55);
                bwr.setUseOutlinePaintForWhiskers(true);
                bwr.setArtifactPaint(fg);
                for (int i = 0; i < Math.max(1, evalChart.series().size()); i++) {
                    Color c = palette.get(i % palette.size());
                    bwr.setSeriesPaint(i, new Color(c.getRed(), c.getGreen(), c.getBlue(), 190));
                    bwr.setSeriesOutlinePaint(i, c.darker());
                    bwr.setSeriesStroke(i, new BasicStroke(1.8f));
                }
            }
        } else if (chart.getPlot() instanceof PiePlot<?> pp) {
            pp.setBackgroundPaint(bg);
            pp.setOutlineVisible(false);
            pp.setShadowPaint(null);
            pp.setMaximumLabelWidth(0.24);
            pp.setInteriorGap(0.06);
            pp.setLabelBackgroundPaint(bg);
            pp.setLabelOutlinePaint(grid);
            pp.setLabelShadowPaint(null);
            pp.setLabelPaint(fg);
            pp.setLabelFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
            if (cfg.isShowDataLabels()) {
                pp.setLabelGenerator(new StandardPieSectionLabelGenerator("{0}: {1} ({2})"));
            } else {
                pp.setLabelGenerator(new StandardPieSectionLabelGenerator("{0} ({2})"));
            }
            if (pp instanceof RingPlot rp) {
                rp.setSectionDepth(0.38);
                rp.setSeparatorsVisible(true);
                rp.setSeparatorPaint(bg);
            }
            @SuppressWarnings("unchecked")
            PiePlot<String> typedPie = (PiePlot<String>) pp;
            for (int i = 0; i < evalChart.categories().size(); i++) {
                typedPie.setSectionPaint(evalChart.categories().get(i), palette.get(i % palette.size()));
            }
        } else if (chart.getPlot() instanceof SpiderWebPlot swp) {
            swp.setBackgroundPaint(plotBg);
            swp.setOutlineVisible(false);
            swp.setLabelPaint(fg);
            swp.setAxisLinePaint(grid);
            swp.setWebFilled(true);
            for (int i = 0; i < Math.max(1, evalChart.series().size()); i++) {
                swp.setSeriesPaint(i, palette.get(i % palette.size()));
            }
        } else if (chart.getPlot() instanceof XYPlot xyp) {
            xyp.setBackgroundPaint(plotBg);
            xyp.setOutlineVisible(false);
            xyp.setInsets(new RectangleInsets(6, 6, 6, 12));
            xyp.setRangeGridlinePaint(grid);
            xyp.setDomainGridlinePaint(grid);
            xyp.getDomainAxis().setTickLabelPaint(muted);
            xyp.getDomainAxis().setLabelPaint(fg);
            xyp.getDomainAxis().setLowerMargin(0.14);
            xyp.getDomainAxis().setUpperMargin(0.14);
            xyp.getRangeAxis().setTickLabelPaint(muted);
            xyp.getRangeAxis().setLabelPaint(fg);
            xyp.getRangeAxis().setLowerMargin(cfg.chartType() == ReportChartType.BUBBLE ? 0.16 : 0.14);
            xyp.getRangeAxis().setUpperMargin(cfg.chartType() == ReportChartType.BUBBLE ? 0.16 : 0.14);
            if (xyp.getRenderer() instanceof XYBubbleRenderer xbr) {
                for (int i = 0; i < Math.max(1, evalChart.series().size()); i++) {
                    Color c = palette.get(i % palette.size());
                    xbr.setSeriesPaint(i, new Color(c.getRed(), c.getGreen(), c.getBlue(), 165));
                    xbr.setSeriesOutlinePaint(i, c.darker());
                    xbr.setSeriesOutlineStroke(i, new BasicStroke(1.6f));
                }
            } else if (xyp.getRenderer() instanceof XYLineAndShapeRenderer xlr) {
                for (int i = 0; i < Math.max(1, evalChart.series().size()); i++) {
                    xlr.setSeriesPaint(i, palette.get(i % palette.size()));
                    xlr.setSeriesShape(i, new Ellipse2D.Double(-5, -5, 10, 10));
                }
            }
        } else if (chart.getPlot() instanceof DialPlot dp) {
            dp.setBackgroundPaint(bg);
            dp.setOutlineVisible(false);
        }
    }

    // ==================== JFreeChart Dataset Builders ====================

    private static DefaultCategoryDataset toCategoryDataset(EvaluatedReport.EvaluatedChart evalChart) {
        DefaultCategoryDataset ds = new DefaultCategoryDataset();
        List<String> cats = evalChart.categories();
        for (EvaluatedReport.ChartSeriesData s : evalChart.series()) {
            for (int i = 0; i < Math.min(cats.size(), s.values().size()); i++) {
                ds.addValue(s.values().get(i), s.name(), cats.get(i));
            }
        }
        return ds;
    }

    private static DefaultPieDataset<String> toPieDataset(EvaluatedReport.EvaluatedChart evalChart) {
        DefaultPieDataset<String> ds = new DefaultPieDataset<>();
        List<String> cats = evalChart.categories();
        List<Double> vals = evalChart.series().isEmpty() ? List.of() : evalChart.series().getFirst().values();
        for (int i = 0; i < Math.min(cats.size(), vals.size()); i++) {
            double v = vals.get(i);
            if (v > 0) {
                ds.setValue(cats.get(i), v);
            }
        }
        return ds;
    }

    private static XYSeriesCollection toXySeriesCollection(EvaluatedReport.EvaluatedChart evalChart) {
        XYSeriesCollection col = new XYSeriesCollection();
        Map<String, XYSeries> map = new LinkedHashMap<>();
        for (EvaluatedReport.EvaluatedPoint3D pt : evalChart.points3D()) {
            XYSeries s = map.computeIfAbsent(pt.series(), name -> new XYSeries(name, false, true));
            s.add(pt.x(), pt.y());
        }
        map.values().forEach(col::addSeries);
        return col;
    }

    private static DefaultXYZDataset toBubbleDataset(EvaluatedReport.EvaluatedChart evalChart) {
        DefaultXYZDataset ds = new DefaultXYZDataset();
        if (evalChart.points3D().isEmpty()) {
            return ds;
        }
        Map<String, List<EvaluatedReport.EvaluatedPoint3D>> bySeries = new LinkedHashMap<>();
        double minY = Double.POSITIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = 0.0;
        for (EvaluatedReport.EvaluatedPoint3D pt : evalChart.points3D()) {
            bySeries.computeIfAbsent(pt.series(), k -> new ArrayList<>()).add(pt);
            minY = Math.min(minY, pt.y());
            maxY = Math.max(maxY, pt.y());
            maxZ = Math.max(maxZ, Math.abs(pt.z()));
        }
        if (maxZ <= 0.0) {
            maxZ = 1.0;
        }
        double ySpan = (maxY > minY) ? (maxY - minY) : Math.max(1.0, Math.abs(maxY) * 0.5);
        for (Map.Entry<String, List<EvaluatedReport.EvaluatedPoint3D>> e : bySeries.entrySet()) {
            List<EvaluatedReport.EvaluatedPoint3D> list = e.getValue();
            double[] x = new double[list.size()];
            double[] y = new double[list.size()];
            double[] z = new double[list.size()];
            for (int i = 0; i < list.size(); i++) {
                x[i] = list.get(i).x();
                y[i] = list.get(i).y();
                double frac = Math.sqrt(Math.max(0.0, Math.abs(list.get(i).z())) / maxZ);
                z[i] = ySpan * (0.055 + frac * 0.135);
            }
            ds.addSeries(e.getKey(), new double[][]{x, y, z});
        }
        return ds;
    }

    private static DefaultBoxAndWhiskerCategoryDataset toBoxDataset(EvaluatedReport.EvaluatedChart evalChart) {
        DefaultBoxAndWhiskerCategoryDataset ds = new DefaultBoxAndWhiskerCategoryDataset();
        Map<String, Map<String, List<Double>>> grouped = new LinkedHashMap<>();
        for (EvaluatedReport.EvaluatedPoint3D pt : evalChart.points3D()) {
            grouped.computeIfAbsent(pt.series(), k -> new LinkedHashMap<>())
                    .computeIfAbsent(pt.label(), k -> new ArrayList<>())
                    .add(pt.y());
        }
        for (Map.Entry<String, Map<String, List<Double>>> ser : grouped.entrySet()) {
            for (Map.Entry<String, List<Double>> cat : ser.getValue().entrySet()) {
                ds.add(BoxAndWhiskerCalculator.calculateBoxAndWhiskerStatistics(cat.getValue()), ser.getKey(), cat.getKey());
            }
        }
        return ds;
    }

    // ==================== Interactive Plotly.js Spec Builder ====================

    public static Map<String, Object> buildPlotlySpec(
            EvaluatedReport.EvaluatedChart evalChart,
            boolean darkTheme) {
        ReportChart cfg = evalChart.chart();
        List<String> palette = ReportChartSupport.resolvePaletteHex(cfg.palette());
        List<Map<String, Object>> traces = new ArrayList<>();
        String paperBg = darkTheme ? "#111827" : "#ffffff";
        String plotBg = darkTheme ? "#172133" : "#f8fafc";
        String fg = darkTheme ? "#f1f5f9" : "#0f172a";
        String gridColor = darkTheme ? "#334155" : "#e2e8f0";

        Map<String, Object> layout = new LinkedHashMap<>();
        layout.put("title", Map.of("text", evalChart.resolvedTitle(), "font", Map.of("size", 15, "color", fg)));
        layout.put("paper_bgcolor", paperBg);
        layout.put("plot_bgcolor", plotBg);
        layout.put("font", Map.of("color", fg, "family", "Inter, system-ui, sans-serif", "size", 12));
        layout.put("showlegend", cfg.isShowLegend());
        layout.put("autosize", true);
        layout.put("margin", cfg.is3D()
                ? Map.of("l", 16, "r", 16, "t", 48, "b", 32)
                : Map.of("l", 56, "r", 28, "t", 52, "b", 52));

        ReportChartType type = cfg.chartType();
        List<String> cats = evalChart.categories();
        List<EvaluatedReport.ChartSeriesData> seriesList = evalChart.series();

        switch (type) {
            case BAR, HORIZONTAL_BAR, STACKED_BAR, HISTOGRAM -> {
                if (type == ReportChartType.STACKED_BAR) {
                    layout.put("barmode", "stack");
                } else if (seriesList.size() > 1) {
                    layout.put("barmode", "group");
                }
                for (int i = 0; i < seriesList.size(); i++) {
                    EvaluatedReport.ChartSeriesData s = seriesList.get(i);
                    Map<String, Object> t = new LinkedHashMap<>();
                    t.put("type", "bar");
                    t.put("name", s.name());
                    if (type == ReportChartType.HORIZONTAL_BAR) {
                        t.put("y", cats);
                        t.put("x", s.values());
                        t.put("orientation", "h");
                    } else {
                        t.put("x", cats);
                        t.put("y", s.values());
                    }
                    t.put("marker", Map.of("color", palette.get(i % palette.size())));
                    traces.add(t);
                }
                layout.put("xaxis", axisMap(cfg.xAxisLabel(), gridColor, fg));
                layout.put("yaxis", axisMap(cfg.yAxisLabel(), gridColor, fg));
            }
            case LINE, AREA, STACKED_AREA -> {
                for (int i = 0; i < seriesList.size(); i++) {
                    EvaluatedReport.ChartSeriesData s = seriesList.get(i);
                    Map<String, Object> t = new LinkedHashMap<>();
                    t.put("type", "scatter");
                    t.put("mode", "lines+markers");
                    t.put("name", s.name());
                    t.put("x", cats);
                    t.put("y", s.values());
                    t.put("line", Map.of("color", palette.get(i % palette.size()), "width", 2.5));
                    if (type == ReportChartType.AREA || type == ReportChartType.STACKED_AREA) {
                        t.put("fill", (type == ReportChartType.STACKED_AREA && i > 0) ? "tonexty" : "tozeroy");
                        if (type == ReportChartType.STACKED_AREA) {
                            t.put("stackgroup", "one");
                        }
                    }
                    traces.add(t);
                }
                layout.put("xaxis", axisMap(cfg.xAxisLabel(), gridColor, fg));
                layout.put("yaxis", axisMap(cfg.yAxisLabel(), gridColor, fg));
            }
            case PIE, DONUT -> {
                List<Double> vals = seriesList.isEmpty() ? List.of() : seriesList.getFirst().values();
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("type", "pie");
                t.put("labels", cats);
                t.put("values", vals);
                t.put("hole", type == ReportChartType.DONUT ? 0.45 : 0.0);
                t.put("marker", Map.of("colors", palette));
                t.put("textinfo", cfg.isShowDataLabels() ? "label+value+percent" : "label+percent");
                traces.add(t);
            }
            case WATERFALL -> {
                List<Double> vals = seriesList.isEmpty() ? List.of() : seriesList.getFirst().values();
                List<String> measures = new ArrayList<>(vals.size());
                for (int i = 0; i < vals.size(); i++) {
                    measures.add(i == 0 ? "absolute" : "relative");
                }
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("type", "waterfall");
                t.put("x", cats);
                t.put("y", vals);
                t.put("measure", measures);
                t.put("connector", Map.of("line", Map.of("color", gridColor)));
                traces.add(t);
                layout.put("xaxis", axisMap(cfg.xAxisLabel(), gridColor, fg));
                layout.put("yaxis", axisMap(cfg.yAxisLabel(), gridColor, fg));
            }
            case RADAR -> {
                for (int i = 0; i < seriesList.size(); i++) {
                    EvaluatedReport.ChartSeriesData s = seriesList.get(i);
                    List<String> closedCats = new ArrayList<>(cats);
                    List<Double> closedVals = new ArrayList<>(s.values());
                    if (!closedCats.isEmpty() && !closedVals.isEmpty()) {
                        closedCats.add(closedCats.getFirst());
                        closedVals.add(closedVals.getFirst());
                    }
                    Map<String, Object> t = new LinkedHashMap<>();
                    t.put("type", "scatterpolar");
                    t.put("name", s.name());
                    t.put("theta", closedCats);
                    t.put("r", closedVals);
                    t.put("fill", "toself");
                    t.put("line", Map.of("color", palette.get(i % palette.size())));
                    traces.add(t);
                }
                layout.put("polar", Map.of("bgcolor", plotBg));
            }
            case SCATTER, BUBBLE -> {
                Map<String, List<EvaluatedReport.EvaluatedPoint3D>> bySeries = groupPointsBySeries(evalChart.points3D());
                double maxZ = evalChart.points3D().stream().mapToDouble(p -> Math.abs(p.z())).max().orElse(1.0);
                if (maxZ <= 0.0) maxZ = 1.0;
                int si = 0;
                for (Map.Entry<String, List<EvaluatedReport.EvaluatedPoint3D>> e : bySeries.entrySet()) {
                    Map<String, Object> t = new LinkedHashMap<>();
                    t.put("type", "scatter");
                    t.put("mode", "markers");
                    t.put("name", e.getKey());
                    t.put("x", e.getValue().stream().map(EvaluatedReport.EvaluatedPoint3D::x).toList());
                    t.put("y", e.getValue().stream().map(EvaluatedReport.EvaluatedPoint3D::y).toList());
                    t.put("text", e.getValue().stream().map(EvaluatedReport.EvaluatedPoint3D::label).toList());
                    Map<String, Object> marker = new LinkedHashMap<>();
                    marker.put("color", palette.get(si % palette.size()));
                    if (type == ReportChartType.BUBBLE) {
                        double denom = maxZ;
                        marker.put("size", e.getValue().stream()
                                .map(p -> Math.clamp((Math.abs(p.z()) / denom) * 44.0, 10.0, 48.0))
                                .toList());
                    } else {
                        marker.put("size", 10);
                    }
                    t.put("marker", marker);
                    traces.add(t);
                    si++;
                }
                layout.put("xaxis", axisMap(cfg.xAxisLabel(), gridColor, fg));
                layout.put("yaxis", axisMap(cfg.yAxisLabel(), gridColor, fg));
            }
            case BOX -> {
                Map<String, List<EvaluatedReport.EvaluatedPoint3D>> bySeries = groupPointsBySeries(evalChart.points3D());
                int si = 0;
                for (Map.Entry<String, List<EvaluatedReport.EvaluatedPoint3D>> e : bySeries.entrySet()) {
                    Map<String, Object> t = new LinkedHashMap<>();
                    t.put("type", "box");
                    t.put("name", e.getKey());
                    t.put("x", e.getValue().stream().map(EvaluatedReport.EvaluatedPoint3D::label).toList());
                    t.put("y", e.getValue().stream().map(EvaluatedReport.EvaluatedPoint3D::y).toList());
                    t.put("marker", Map.of("color", palette.get(si % palette.size())));
                    traces.add(t);
                    si++;
                }
                layout.put("xaxis", axisMap(cfg.xAxisLabel(), gridColor, fg));
                layout.put("yaxis", axisMap(cfg.yAxisLabel(), gridColor, fg));
            }
            case HEATMAP -> {
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("type", "heatmap");
                t.put("x", evalChart.xLabels());
                t.put("y", evalChart.yLabels());
                t.put("z", evalChart.zMatrix());
                t.put("colorscale", "Viridis");
                traces.add(t);
                layout.put("xaxis", axisMap(cfg.xAxisLabel(), gridColor, fg));
                layout.put("yaxis", axisMap(cfg.yAxisLabel(), gridColor, fg));
            }
            case GAUGE -> {
                double min = ReportChartSupport.finiteOrDefault(evalChart.gaugeMin(), 0.0);
                double rawMax = ReportChartSupport.finiteOrDefault(evalChart.gaugeMax(), min + 100.0);
                double max = rawMax <= min ? min + 100.0 : rawMax;
                double val = ReportChartSupport.finiteOrDefault(evalChart.gaugeValue(), min);
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("type", "indicator");
                t.put("mode", "gauge+number");
                t.put("value", val);
                t.put("title", Map.of("text", cats.isEmpty() ? evalChart.resolvedTitle() : cats.getFirst()));
                t.put("gauge", Map.of(
                        "axis", Map.of("range", List.of(min, max)),
                        "bar", Map.of("color", palette.getFirst())));
                traces.add(t);
            }
            case SURFACE_3D -> {
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("type", "surface");
                t.put("x", evalChart.xLabels());
                t.put("y", evalChart.yLabels());
                t.put("z", evalChart.zMatrix());
                t.put("colorscale", "Viridis");
                traces.add(t);
                Map<String, Object> scene = buildScene3D(cfg, gridColor, fg);
                scene.put("xaxis", sceneAxisMap(cfg.xAxisLabel() == null ? "X" : cfg.xAxisLabel(), gridColor, fg));
                scene.put("yaxis", sceneAxisMap(cfg.yAxisLabel() == null ? "Y" : cfg.yAxisLabel(), gridColor, fg));
                scene.put("zaxis", sceneAxisMap(cfg.zAxisLabel() == null ? "Value" : cfg.zAxisLabel(), gridColor, fg));
                layout.put("scene", scene);
            }
            case SCATTER_3D, LINE_3D -> {
                String xLbl = cfg.xAxisLabel() == null ? "X" : cfg.xAxisLabel();
                String yLbl = cfg.yAxisLabel() == null ? "Y" : cfg.yAxisLabel();
                String zLbl = cfg.zAxisLabel() == null ? "Z" : cfg.zAxisLabel();
                Map<String, List<EvaluatedReport.EvaluatedPoint3D>> bySeries = groupPointsBySeries(evalChart.points3D());
                int si = 0;
                for (Map.Entry<String, List<EvaluatedReport.EvaluatedPoint3D>> e : bySeries.entrySet()) {
                    Map<String, Object> t = new LinkedHashMap<>();
                    t.put("type", "scatter3d");
                    t.put("mode", type == ReportChartType.LINE_3D ? "lines+markers" : "markers");
                    t.put("name", e.getKey());
                    // Match Java2D projector: x -> Plotly x, z (depth) -> Plotly y, y (vertical) -> Plotly z
                    t.put("x", e.getValue().stream().map(EvaluatedReport.EvaluatedPoint3D::x).toList());
                    t.put("y", e.getValue().stream().map(EvaluatedReport.EvaluatedPoint3D::z).toList());
                    t.put("z", e.getValue().stream().map(EvaluatedReport.EvaluatedPoint3D::y).toList());
                    t.put("text", e.getValue().stream().map(EvaluatedReport.EvaluatedPoint3D::label).toList());
                    t.put("hovertemplate", "%{text}<br>" + ReportChartSupport.escapePlotlyText(xLbl) + ": %{x}<br>"
                            + ReportChartSupport.escapePlotlyText(yLbl) + ": %{z}<br>"
                            + ReportChartSupport.escapePlotlyText(zLbl) + ": %{y}<extra>%{fullData.name}</extra>");
                    t.put("marker", Map.of("size", type == ReportChartType.LINE_3D ? 4 : 6,
                            "color", palette.get(si % palette.size())));
                    if (type == ReportChartType.LINE_3D) {
                        t.put("line", Map.of("width", 4, "color", palette.get(si % palette.size())));
                    }
                    traces.add(t);
                    si++;
                }
                Map<String, Object> scene = buildScene3D(cfg, gridColor, fg);
                scene.put("xaxis", sceneAxisMap(xLbl, gridColor, fg));
                scene.put("yaxis", sceneAxisMap(zLbl, gridColor, fg));
                scene.put("zaxis", sceneAxisMap(yLbl, gridColor, fg));
                layout.put("scene", scene);
            }
            case BAR_3D, STACKED_BAR_3D -> {
                boolean stacked = type == ReportChartType.STACKED_BAR_3D;
                traces.addAll(build3DBarMeshes(evalChart, palette, stacked));
                Map<String, Object> scene = buildScene3D(cfg, gridColor, fg);
                List<Integer> xTickVals = new ArrayList<>();
                for (int i = 0; i < cats.size(); i++) xTickVals.add(i);
                Map<String, Object> xAxis = sceneAxisMap(
                        cfg.xAxisLabel() == null ? "Category" : cfg.xAxisLabel(), gridColor, fg);
                xAxis.put("tickvals", xTickVals);
                xAxis.put("ticktext", cats);
                xAxis.put("range", List.of(-0.55, Math.max(0.55, cats.size() - 1 + 0.55)));
                scene.put("xaxis", xAxis);

                Map<String, Object> yAxis = sceneAxisMap(
                        cfg.zAxisLabel() == null ? (stacked ? "" : "Series") : cfg.zAxisLabel(), gridColor, fg);
                if (stacked) {
                    yAxis.put("tickvals", List.of(0.0));
                    yAxis.put("ticktext", List.of(""));
                    yAxis.put("showticklabels", false);
                    yAxis.put("range", List.of(-0.90, 0.90));
                } else {
                    List<Double> yTickVals = new ArrayList<>();
                    List<String> yTickText = new ArrayList<>();
                    for (int si = 0; si < seriesList.size(); si++) {
                        yTickVals.add(si * 0.9);
                        yTickText.add(seriesList.get(si).name());
                    }
                    yAxis.put("tickvals", yTickVals);
                    yAxis.put("ticktext", yTickText);
                    yAxis.put("range", List.of(-0.55, Math.max(0.55, (seriesList.size() - 1) * 0.9 + 0.55)));
                }
                scene.put("yaxis", yAxis);
                traces.add(build3DAxisDummyTrace(cats, seriesList, stacked));
                layout.put("scene", scene);
            }
            case PIE_3D -> {
                traces.addAll(build3DPieMeshes(evalChart, palette));
                Map<String, Object> scene = buildScene3D(cfg, gridColor, fg);
                scene.put("xaxis", Map.of("visible", false));
                scene.put("yaxis", Map.of("visible", false));
                scene.put("zaxis", Map.of("visible", false));
                scene.put("aspectmode", "manual");
                scene.put("aspectratio", Map.of("x", 1.15, "y", 1.15, "z", 0.34));
                double pieElDeg = Math.clamp(ReportChartSupport.finiteOrDefault(cfg.cameraElevation(), 32.0), 18.0, 60.0);
                double pieEl = Math.toRadians(pieElDeg);
                double pieDist = 2.25;
                scene.put("camera", Map.of("eye", Map.of(
                        "x", 0.0,
                        "y", -pieDist * Math.cos(pieEl),
                        "z", pieDist * Math.sin(pieEl))));
                layout.put("scene", scene);
            }
        }

        Map<String, Object> config = Map.of("responsive", true, "displaylogo", false);
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("data", traces);
        spec.put("layout", layout);
        spec.put("config", config);
        return spec;
    }

    private static Map<String, Object> buildScene3D(ReportChart cfg, String gridColor, String fg) {
        double elDeg = Math.clamp(ReportChartSupport.finiteOrDefault(cfg.cameraElevation(), 24.0), 15.0, 55.0);
        double azDeg = Math.clamp(ReportChartSupport.finiteOrDefault(cfg.cameraAzimuth(), 36.0), 18.0, 58.0);
        double el = Math.toRadians(elDeg);
        double az = Math.toRadians(azDeg);
        double dist = 2.65;
        // Front-right camera (+X, -Y, +Z) matching Report3DChartRenderer's orthographic view vector
        double cx = dist * Math.cos(el) * Math.sin(az);
        double cy = -dist * Math.cos(el) * Math.cos(az);
        double cz = dist * Math.sin(el);

        Map<String, Object> scene = new LinkedHashMap<>();
        scene.put("xaxis", sceneAxisMap(cfg.xAxisLabel() == null ? "X" : cfg.xAxisLabel(), gridColor, fg));
        scene.put("yaxis", sceneAxisMap(cfg.zAxisLabel() == null ? "Series" : cfg.zAxisLabel(), gridColor, fg));
        scene.put("zaxis", sceneAxisMap(cfg.yAxisLabel() == null ? "Value" : cfg.yAxisLabel(), gridColor, fg));
        scene.put("aspectmode", "manual");
        scene.put("aspectratio", Map.of("x", 1.05, "y", 0.72, "z", 0.78));
        scene.put("camera", Map.of("eye", Map.of("x", cx, "y", cy, "z", cz)));
        return scene;
    }

    private static Map<String, Object> sceneAxisMap(String title, String gridColor, String fg) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (title != null && !title.isBlank()) {
            m.put("title", Map.of("text", title, "font", Map.of("color", fg)));
        } else {
            m.put("title", Map.of("text", ""));
        }
        m.put("gridcolor", gridColor);
        m.put("color", fg);
        return m;
    }

    private static List<Map<String, Object>> build3DBarMeshes(
            EvaluatedReport.EvaluatedChart evalChart,
            List<String> palette,
            boolean stacked) {
        List<Map<String, Object>> meshes = new ArrayList<>();
        List<String> cats = evalChart.categories();
        List<EvaluatedReport.ChartSeriesData> seriesList = evalChart.series();
        if (cats.isEmpty() || seriesList.isEmpty()) return meshes;

        double[] stackedBases = new double[cats.size()];
        for (int si = 0; si < seriesList.size(); si++) {
            EvaluatedReport.ChartSeriesData s = seriesList.get(si);
            List<Double> vx = new ArrayList<>();
            List<Double> vy = new ArrayList<>();
            List<Double> vz = new ArrayList<>();
            List<Integer> ti = new ArrayList<>();
            List<Integer> tj = new ArrayList<>();
            List<Integer> tk = new ArrayList<>();
            int vOff = 0;
            for (int ci = 0; ci < cats.size(); ci++) {
                double val = (ci < s.values().size() && s.values().get(ci) != null && Double.isFinite(s.values().get(ci)))
                        ? Math.max(0.0, s.values().get(ci)) : 0.0;
                double z0 = stacked ? stackedBases[ci] : 0.0;
                double z1 = z0 + val;
                if (stacked) stackedBases[ci] = z1;
                if (val <= 0.0) continue;
                double x0 = ci - 0.34;
                double x1 = ci + 0.34;
                double y0 = stacked ? -0.32 : (si * 0.9 - 0.32);
                double y1 = stacked ? 0.32 : (si * 0.9 + 0.32);
                appendCuboid(vx, vy, vz, ti, tj, tk, vOff, x0, x1, y0, y1, z0, z1);
                vOff += 8;
            }
            if (!vx.isEmpty()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("type", "mesh3d");
                m.put("name", s.name());
                m.put("showlegend", true);
                m.put("x", vx);
                m.put("y", vy);
                m.put("z", vz);
                m.put("i", ti);
                m.put("j", tj);
                m.put("k", tk);
                m.put("color", palette.get(si % palette.size()));
                m.put("flatshading", true);
                m.put("opacity", 1.0);
                m.put("lighting", Map.of("ambient", 0.62, "diffuse", 0.85, "roughness", 0.5, "specular", 0.25));
                meshes.add(m);
            }
        }
        return meshes;
    }

    private static Map<String, Object> build3DAxisDummyTrace(
            List<String> cats,
            List<EvaluatedReport.ChartSeriesData> seriesList,
            boolean stacked) {
        List<Double> xs = new ArrayList<>();
        List<Double> ys = new ArrayList<>();
        List<Double> zs = new ArrayList<>();
        List<String> text = new ArrayList<>();
        double[] stackedAcc = new double[cats.size()];
        for (int si = 0; si < seriesList.size(); si++) {
            EvaluatedReport.ChartSeriesData s = seriesList.get(si);
            for (int ci = 0; ci < cats.size(); ci++) {
                double val = (ci < s.values().size() && s.values().get(ci) != null && Double.isFinite(s.values().get(ci)))
                        ? Math.max(0.0, s.values().get(ci)) : 0.0;
                double z = stacked ? (stackedAcc[ci] += val) : val;
                xs.add((double) ci);
                ys.add(stacked ? 0.0 : si * 0.9);
                zs.add(z);
                text.add(cats.get(ci) + " · " + s.name() + ": " + String.format(Locale.US, "%.2f", val));
            }
        }
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("type", "scatter3d");
        t.put("mode", "markers");
        t.put("showlegend", false);
        t.put("x", xs);
        t.put("y", ys);
        t.put("z", zs);
        t.put("text", text);
        t.put("hoverinfo", "text");
        t.put("marker", Map.of("size", 2, "opacity", 0.01));
        return t;
    }

    private static List<Map<String, Object>> build3DPieMeshes(
            EvaluatedReport.EvaluatedChart evalChart,
            List<String> palette) {
        List<Map<String, Object>> out = new ArrayList<>();
        List<String> cats = evalChart.categories();
        List<Double> vals = evalChart.series().isEmpty() ? List.of() : evalChart.series().getFirst().values();
        double total = vals.stream().filter(v -> v != null && v > 0).mapToDouble(Double::doubleValue).sum();
        if (cats.isEmpty() || total <= 0.0) return out;

        double angle = 0.0;
        double radius = 1.0;
        double height = 0.32;
        for (int idx = 0; idx < Math.min(cats.size(), vals.size()); idx++) {
            double v = vals.get(idx) == null || !Double.isFinite(vals.get(idx)) ? 0.0 : Math.max(0.0, vals.get(idx));
            if (v <= 0.0) continue;
            double span = (v / total) * Math.PI * 2.0;
            int segs = Math.max(6, (int) Math.ceil((span / (Math.PI * 2.0)) * 48));

            List<Double> vx = new ArrayList<>();
            List<Double> vy = new ArrayList<>();
            List<Double> vz = new ArrayList<>();
            List<Integer> ti = new ArrayList<>();
            List<Integer> tj = new ArrayList<>();
            List<Integer> tk = new ArrayList<>();
            // 0 = bottom center, 1 = top center
            vx.add(0.0); vy.add(0.0); vz.add(0.0);
            vx.add(0.0); vy.add(0.0); vz.add(height);
            for (int s = 0; s <= segs; s++) {
                double a = angle + span * ((double) s / segs);
                double px = Math.cos(a) * radius;
                double py = Math.sin(a) * radius;
                vx.add(px); vy.add(py); vz.add(0.0);
                vx.add(px); vy.add(py); vz.add(height);
            }
            for (int s = 0; s < segs; s++) {
                int b0 = 2 + s * 2;
                int t0 = b0 + 1;
                int b1 = 2 + (s + 1) * 2;
                int t1 = b1 + 1;
                // Top fan
                ti.add(1); tj.add(t0); tk.add(t1);
                // Bottom fan
                ti.add(0); tj.add(b1); tk.add(b0);
                // Outer rim quad
                ti.add(b0); tj.add(b1); tk.add(t1);
                ti.add(b0); tj.add(t1); tk.add(t0);
            }
            if (span < Math.PI * 2.0 - 1e-6) {
                int bStart = 2;
                int tStart = 3;
                ti.add(0); tj.add(bStart); tk.add(tStart);
                ti.add(0); tj.add(tStart); tk.add(1);

                int bEnd = 2 + segs * 2;
                int tEnd = bEnd + 1;
                ti.add(0); tj.add(1); tk.add(tEnd);
                ti.add(0); tj.add(tEnd); tk.add(bEnd);
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", "mesh3d");
            m.put("name", String.format(Locale.US, "%s (%.1f%%)", cats.get(idx), (v / total) * 100.0));
            m.put("showlegend", true);
            m.put("x", vx);
            m.put("y", vy);
            m.put("z", vz);
            m.put("i", ti);
            m.put("j", tj);
            m.put("k", tk);
            m.put("color", palette.get(idx % palette.size()));
            m.put("flatshading", true);
            m.put("opacity", 1.0);
            m.put("lighting", Map.of("ambient", 0.65, "diffuse", 0.85, "roughness", 0.5, "specular", 0.25));
            out.add(m);
            angle += span;
        }
        return out;
    }

    private static void appendCuboid(
            List<Double> vx, List<Double> vy, List<Double> vz,
            List<Integer> ti, List<Integer> tj, List<Integer> tk,
            int o, double x0, double x1, double y0, double y1, double z0, double z1) {
        vx.addAll(List.of(x0, x1, x1, x0, x0, x1, x1, x0));
        vy.addAll(List.of(y0, y0, y1, y1, y0, y0, y1, y1));
        vz.addAll(List.of(z0, z0, z0, z0, z1, z1, z1, z1));
        int[][] tris = {
                {0, 2, 1}, {0, 3, 2},
                {4, 5, 6}, {4, 6, 7},
                {0, 1, 5}, {0, 5, 4},
                {1, 2, 6}, {1, 6, 5},
                {2, 3, 7}, {2, 7, 6},
                {3, 0, 4}, {3, 4, 7}
        };
        for (int[] f : tris) {
            ti.add(o + f[0]);
            tj.add(o + f[1]);
            tk.add(o + f[2]);
        }
    }

    private static Map<String, Object> axisMap(String title, String gridColor, String fg) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (title != null && !title.isBlank()) {
            m.put("title", Map.of("text", title, "font", Map.of("color", fg)));
        }
        m.put("gridcolor", gridColor);
        m.put("tickfont", Map.of("color", fg));
        return m;
    }

    private static Map<String, List<EvaluatedReport.EvaluatedPoint3D>> groupPointsBySeries(
            List<EvaluatedReport.EvaluatedPoint3D> pts) {
        Map<String, List<EvaluatedReport.EvaluatedPoint3D>> map = new LinkedHashMap<>();
        for (EvaluatedReport.EvaluatedPoint3D p : pts) {
            map.computeIfAbsent(p.series(), k -> new ArrayList<>()).add(p);
        }
        return map;
    }

    private static List<Color> resolvePaletteColors(List<String> hexColors) {
        return ReportChartSupport.resolvePaletteColors(hexColors);
    }

    private static Color heatmapGradientColor(double frac) {
        double c = Math.clamp(frac, 0.0, 1.0);
        int r = (int) (30 + c * 215);
        int g = (int) (60 + Math.sin(c * Math.PI) * 165);
        int b = (int) (180 - c * 140);
        return new Color(Math.clamp(r, 0, 255), Math.clamp(g, 0, 255), Math.clamp(b, 0, 255));
    }
}
