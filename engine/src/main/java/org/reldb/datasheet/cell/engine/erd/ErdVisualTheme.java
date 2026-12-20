package org.reldb.datasheet.cell.engine.erd;

import java.awt.Color;

/**
 * Shared light and dark visual palette for SVG and Java2D ERD renderers.
 */
final class ErdVisualTheme {

    final String canvasBgHex;
    final String gridDotHex;
    final String cardBgHex;
    final String cardBorderHex;
    final String headerTableBgHex;
    final String headerViewBgHex;
    final String headerTableTextHex;
    final String headerViewTextHex;
    final String headerViewBorderHex;
    final String rowStripeHex;
    final String rowDividerHex;
    final String textPrimaryHex;
    final String textSecondaryHex;
    final String textMutedHex;
    final String pkBgHex;
    final String pkFgHex;
    final String fkBgHex;
    final String fkFgHex;
    final String pfkBgHex;
    final String pfkFgHex;
    final String uqBgHex;
    final String uqFgHex;
    final String nnFgHex;
    final String edgeHex;
    final String labelBgHex;
    final String labelBorderHex;
    final String labelTextHex;
    final String viewBadgeBgHex;
    final String viewBadgeFgHex;
    final String accentHex;

    private ErdVisualTheme(
            String canvasBgHex, String gridDotHex,
            String cardBgHex, String cardBorderHex,
            String headerTableBgHex, String headerViewBgHex,
            String headerTableTextHex, String headerViewTextHex, String headerViewBorderHex,
            String rowStripeHex, String rowDividerHex,
            String textPrimaryHex, String textSecondaryHex, String textMutedHex,
            String pkBgHex, String pkFgHex,
            String fkBgHex, String fkFgHex,
            String pfkBgHex, String pfkFgHex,
            String uqBgHex, String uqFgHex,
            String nnFgHex,
            String edgeHex,
            String labelBgHex, String labelBorderHex, String labelTextHex,
            String viewBadgeBgHex, String viewBadgeFgHex,
            String accentHex) {
        this.canvasBgHex = canvasBgHex;
        this.gridDotHex = gridDotHex;
        this.cardBgHex = cardBgHex;
        this.cardBorderHex = cardBorderHex;
        this.headerTableBgHex = headerTableBgHex;
        this.headerViewBgHex = headerViewBgHex;
        this.headerTableTextHex = headerTableTextHex;
        this.headerViewTextHex = headerViewTextHex;
        this.headerViewBorderHex = headerViewBorderHex;
        this.rowStripeHex = rowStripeHex;
        this.rowDividerHex = rowDividerHex;
        this.textPrimaryHex = textPrimaryHex;
        this.textSecondaryHex = textSecondaryHex;
        this.textMutedHex = textMutedHex;
        this.pkBgHex = pkBgHex;
        this.pkFgHex = pkFgHex;
        this.fkBgHex = fkBgHex;
        this.fkFgHex = fkFgHex;
        this.pfkBgHex = pfkBgHex;
        this.pfkFgHex = pfkFgHex;
        this.uqBgHex = uqBgHex;
        this.uqFgHex = uqFgHex;
        this.nnFgHex = nnFgHex;
        this.edgeHex = edgeHex;
        this.labelBgHex = labelBgHex;
        this.labelBorderHex = labelBorderHex;
        this.labelTextHex = labelTextHex;
        this.viewBadgeBgHex = viewBadgeBgHex;
        this.viewBadgeFgHex = viewBadgeFgHex;
        this.accentHex = accentHex;
    }

    static final ErdVisualTheme LIGHT = new ErdVisualTheme(
            "#F8FAFC", "#CBD5E1",
            "#FFFFFF", "#CBD5E1",
            "#0F172A", "#0F766E",
            "#FFFFFF", "#FFFFFF", "#115E59",
            "#F8FAFC", "#E2E8F0",
            "#0F172A", "#334155", "#64748B",
            "#FEF3C7", "#92400E",
            "#E0F2FE", "#075985",
            "#EDE9FE", "#5B21B6",
            "#DCFCE7", "#166534",
            "#DC2626",
            "#475569",
            "#FFFFFF", "#CBD5E1", "#334155",
            "#CCFBF1", "#115E59",
            "#0284C7");

    static final ErdVisualTheme DARK = new ErdVisualTheme(
            "#0B1220", "#1E293B",
            "#162033", "#334155",
            "#1E3A5F", "#115E59",
            "#F8FAFC", "#F0FDFA", "#0D9488",
            "#111A2B", "#263449",
            "#E2E8F0", "#CBD5E1", "#94A3B8",
            "#451A03", "#FCD34D",
            "#082F49", "#7DD3FC",
            "#2E1065", "#DDD6FE",
            "#052E16", "#86EFAC",
            "#F87171",
            "#94A3B8",
            "#0F172A", "#334155", "#CBD5E1",
            "#042F2E", "#5EEAD4",
            "#38BDF8");

    static ErdVisualTheme of(boolean darkTheme) {
        return darkTheme ? DARK : LIGHT;
    }

    static Color awt(String hex) {
        return Color.decode(hex);
    }
}
