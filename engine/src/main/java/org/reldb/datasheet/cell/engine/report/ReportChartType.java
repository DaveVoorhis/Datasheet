package org.reldb.datasheet.cell.engine.report;

/**
 * 2D and 3D chart and graph types supported in reports (rendered via JFreeChart, Java2D 3D projection, and Plotly.js).
 */
public enum ReportChartType {
    BAR(false),
    HORIZONTAL_BAR(false),
    STACKED_BAR(false),
    LINE(false),
    AREA(false),
    STACKED_AREA(false),
    PIE(false),
    DONUT(false),
    SCATTER(false),
    BUBBLE(false),
    HISTOGRAM(false),
    RADAR(false),
    WATERFALL(false),
    BOX(false),
    HEATMAP(false),
    GAUGE(false),
    BAR_3D(true),
    STACKED_BAR_3D(true),
    PIE_3D(true),
    SURFACE_3D(true),
    SCATTER_3D(true),
    LINE_3D(true);

    private final boolean threeDimensional;

    ReportChartType(boolean threeDimensional) {
        this.threeDimensional = threeDimensional;
    }

    public boolean is3D() {
        return threeDimensional;
    }
}
