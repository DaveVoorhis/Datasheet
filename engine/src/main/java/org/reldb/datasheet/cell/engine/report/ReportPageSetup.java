package org.reldb.datasheet.cell.engine.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Locale;

/**
 * Page dimensions, orientation, margins, and visual theme settings for a report.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportPageSetup(
        @JsonProperty("pageSize") String pageSize,
        @JsonProperty("orientation") String orientation,
        @JsonProperty("marginTopMm") Double marginTopMm,
        @JsonProperty("marginRightMm") Double marginRightMm,
        @JsonProperty("marginBottomMm") Double marginBottomMm,
        @JsonProperty("marginLeftMm") Double marginLeftMm,
        @JsonProperty("theme") String theme,
        @JsonProperty("accentColor") String accentColor,
        @JsonProperty("fontFamily") String fontFamily) {

    @JsonCreator
    public ReportPageSetup {
        pageSize = normalizePageSize(pageSize);
        orientation = normalizeOrientation(orientation);
        marginTopMm = normalizeMargin(marginTopMm, 16.0);
        marginRightMm = normalizeMargin(marginRightMm, 14.0);
        marginBottomMm = normalizeMargin(marginBottomMm, 16.0);
        marginLeftMm = normalizeMargin(marginLeftMm, 14.0);
        theme = normalizeTheme(theme);
        accentColor = normalizeHexColor(accentColor, defaultAccentForTheme(theme));
        fontFamily = normalizeFontFamily(fontFamily);
    }

    public static ReportPageSetup defaults() {
        return new ReportPageSetup("A4", "PORTRAIT", 16.0, 14.0, 16.0, 14.0, "EXECUTIVE", "#1d4ed8", "SANS");
    }

    @JsonIgnore
    public String effectivePageSize() {
        return normalizePageSize(pageSize);
    }

    @JsonIgnore
    public String effectiveOrientation() {
        return normalizeOrientation(orientation);
    }

    @JsonIgnore
    public boolean isLandscape() {
        return "LANDSCAPE".equalsIgnoreCase(effectiveOrientation());
    }

    @JsonIgnore
    public String effectiveTheme() {
        return normalizeTheme(theme);
    }

    @JsonIgnore
    public String effectiveAccentColor() {
        return normalizeHexColor(accentColor, defaultAccentForTheme(effectiveTheme()));
    }

    @JsonIgnore
    public String effectiveFontFamily() {
        return normalizeFontFamily(fontFamily);
    }

    @JsonIgnore
    public double marginTopOrDefault() {
        return marginTopMm == null ? 16.0 : marginTopMm;
    }

    @JsonIgnore
    public double marginRightOrDefault() {
        return marginRightMm == null ? 14.0 : marginRightMm;
    }

    @JsonIgnore
    public double marginBottomOrDefault() {
        return marginBottomMm == null ? 16.0 : marginBottomMm;
    }

    @JsonIgnore
    public double marginLeftOrDefault() {
        return marginLeftMm == null ? 14.0 : marginLeftMm;
    }

    private static String normalizePageSize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "A4";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "LETTER", "US_LETTER" -> "LETTER";
            case "LEGAL" -> "LEGAL";
            case "TABLOID", "LEDGER" -> "TABLOID";
            default -> "A4";
        };
    }

    private static String normalizeOrientation(String raw) {
        if (raw != null && "LANDSCAPE".equalsIgnoreCase(raw.trim())) {
            return "LANDSCAPE";
        }
        return "PORTRAIT";
    }

    private static Double normalizeMargin(Double val, double def) {
        if (val == null || Double.isNaN(val) || Double.isInfinite(val)) {
            return def;
        }
        return Math.clamp(val, 4.0, 60.0);
    }

    private static String normalizeTheme(String raw) {
        if (raw == null || raw.isBlank()) {
            return "EXECUTIVE";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "MODERN" -> "MODERN";
            case "CLASSIC" -> "CLASSIC";
            case "MINIMAL" -> "MINIMAL";
            case "SLATE" -> "SLATE";
            default -> "EXECUTIVE";
        };
    }

    private static String normalizeFontFamily(String raw) {
        if (raw == null || raw.isBlank()) {
            return "SANS";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "SERIF" -> "SERIF";
            case "MONO", "MONOSPACE" -> "MONO";
            default -> "SANS";
        };
    }

    private static String normalizeHexColor(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        if (trimmed.matches("^#[0-9a-fA-F]{6}$")) {
            return trimmed.toLowerCase(Locale.ROOT);
        }
        return fallback;
    }

    private static String defaultAccentForTheme(String theme) {
        return switch (theme) {
            case "MODERN" -> "#0f766e";
            case "CLASSIC" -> "#1e3a5f";
            case "MINIMAL" -> "#334155";
            case "SLATE" -> "#4f46e5";
            default -> "#1d4ed8";
        };
    }
}
