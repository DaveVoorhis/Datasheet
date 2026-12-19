package org.reldb.datasheet.cell.engine.report;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Shared palette, color, numeric formatting, and sanitization helpers for 2D/3D report chart renderers.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReportChartSupport {

    public static final List<String> DEFAULT_PALETTE_HEX = List.of(
            "#2563eb", "#0d9488", "#f59e0b", "#e11d48",
            "#7c3aed", "#0284c7", "#16a34a", "#ea580c");

    public static final List<Color> DEFAULT_PALETTE_COLORS = DEFAULT_PALETTE_HEX.stream()
            .map(Color::decode)
            .toList();

    public static List<String> resolvePaletteHex(List<String> hexColors) {
        if (hexColors == null || hexColors.isEmpty()) {
            return DEFAULT_PALETTE_HEX;
        }
        List<String> out = new ArrayList<>();
        for (String h : hexColors) {
            if (h == null || h.isBlank()) {
                continue;
            }
            String candidate = h.trim().startsWith("#") ? h.trim() : "#" + h.trim();
            if (candidate.matches("^#[0-9A-Fa-f]{6}$")) {
                out.add(candidate.toLowerCase(Locale.ROOT));
            }
        }
        return out.isEmpty() ? DEFAULT_PALETTE_HEX : out;
    }

    public static List<Color> resolvePaletteColors(List<String> hexColors) {
        if (hexColors == null || hexColors.isEmpty()) {
            return DEFAULT_PALETTE_COLORS;
        }
        List<Color> out = new ArrayList<>();
        for (String h : resolvePaletteHex(hexColors)) {
            try {
                out.add(Color.decode(h));
            } catch (NumberFormatException ignored) {
            }
        }
        return out.isEmpty() ? DEFAULT_PALETTE_COLORS : out;
    }

    public static double finiteOrDefault(Double value, double fallback) {
        return (value != null && Double.isFinite(value)) ? value : fallback;
    }

    public static String escapePlotlyText(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("%", "%%");
    }

    public static String sanitizeChartArtifactId(String id) {
        if (id == null || id.isBlank()) {
            return "chart";
        }
        String safe = id.trim().replaceAll("[^A-Za-z0-9._-]+", "_").replaceAll("^\\.+|\\.+$", "");
        return safe.isEmpty() ? "chart" : safe;
    }

    public static String formatShortNumber(double val) {
        if (!Double.isFinite(val)) {
            return "0";
        }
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

    public static Color viridisColor(double t) {
        double clamped = Math.clamp(Double.isFinite(t) ? t : 0.0, 0.0, 1.0);
        int r = (int) (68 + clamped * (253 - 68));
        int g = (int) (1 + clamped * (231 - 1));
        int b = (int) (84 + Math.sin(clamped * Math.PI) * 110);
        return new Color(Math.clamp(r, 0, 255), Math.clamp(g, 0, 255), Math.clamp(b, 0, 255));
    }
}
