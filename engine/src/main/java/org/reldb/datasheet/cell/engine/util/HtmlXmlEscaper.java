package org.reldb.datasheet.cell.engine.util;

import java.util.regex.Pattern;

/**
 * Shared HTML/XML escaping (stripping XML 1.0 illegal control characters) and CSS hex-color validation.
 */
public final class HtmlXmlEscaper {

    private static final Pattern HEX_COLOR_PATTERN = Pattern.compile("^#[0-9a-fA-F]{6}$");

    private HtmlXmlEscaper() {
    }

    public static String stripIllegalXmlChars(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = null;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean legal = c == 0x9 || c == 0xA || c == 0xD || (c >= 0x20 && c <= 0xD7FF) || (c >= 0xE000 && c <= 0xFFFD);
            if (!legal) {
                if (out == null) {
                    out = new StringBuilder(raw.length());
                    out.append(raw, 0, i);
                }
            } else if (out != null) {
                out.append(c);
            }
        }
        return out == null ? raw : out.toString();
    }

    public static String escapeHtml(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String clean = stripIllegalXmlChars(raw);
        StringBuilder sb = new StringBuilder(clean.length() + 16);
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String escapeXml(String raw) {
        return escapeHtml(raw);
    }

    public static String sanitizeHexColor(String color, String fallback) {
        if (color != null) {
            String trimmed = color.trim();
            if (HEX_COLOR_PATTERN.matcher(trimmed).matches()) {
                return trimmed;
            }
        }
        return fallback;
    }

    public static boolean isValidHexColor(String color) {
        return color != null && HEX_COLOR_PATTERN.matcher(color.trim()).matches();
    }
}
