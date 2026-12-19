package org.reldb.datasheet.cell.engine.app;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.util.HtmlXmlEscaper;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.GeneralPath;
import java.awt.geom.Line2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Validates, sanitizes, auto-generates, and rasterizes Datasheet application icons.
 *
 * <p>Supported formats are SVG (strictly sanitized against active/script content),
 * PNG, JPEG, WebP, GIF, and ICO encoded as canonical {@code data:<mime>;base64,...} URIs
 * up to {@value #MAX_ICON_BYTES} decoded bytes.</p>
 */
public final class ApplicationIconSupport {

    public static final int MAX_ICON_BYTES = 512 * 1024;
    private static final int MAX_RASTER_DIMENSION = 4096;
    private static final int MAX_BASE64_LENGTH = ((MAX_ICON_BYTES + 2) / 3) * 4 + 4096;
    public static final int DEFAULT_PNG_SIZE = 512;

    public static final String MIME_SVG = "image/svg+xml";
    public static final String MIME_PNG = "image/png";
    public static final String MIME_JPEG = "image/jpeg";
    public static final String MIME_WEBP = "image/webp";
    public static final String MIME_GIF = "image/gif";
    public static final String MIME_ICO = "image/x-icon";

    private static final Set<String> ALLOWED_MIME_TYPES = Set.of(
            MIME_SVG, MIME_PNG, MIME_JPEG, MIME_WEBP, MIME_GIF, MIME_ICO);

    private static final Set<String> DISALLOWED_SVG_ELEMENTS = Set.of(
            "script", "foreignobject", "iframe", "object", "embed",
            "applet", "audio", "video", "handler", "listener", "link",
            "style", "animate", "animatetransform", "animatemotion", "set");

    private static final List<String> VALID_STYLES = List.of("monogram", "glyph", "geometric", "badge");
    private static final List<String> VALID_SHAPES = List.of("rounded", "circle", "square");
    private static final List<String> VALID_SYMBOLS = List.of(
            "grid", "boxes", "chart", "clipboard", "calculator", "users",
            "gauge", "calendar", "shield", "rocket", "database", "layers");

    private static final String[][] GRADIENT_PALETTE = {
            {"#2563EB", "#06B6D4"},
            {"#059669", "#14B8A6"},
            {"#7C3AED", "#EC4899"},
            {"#EA580C", "#F59E0B"},
            {"#DC2626", "#F43F5E"},
            {"#0284C7", "#6366F1"},
            {"#0F766E", "#10B981"},
            {"#9333EA", "#6366F1"},
            {"#B45309", "#D97706"},
            {"#1D4ED8", "#3B82F6"},
            {"#BE185D", "#F43F5E"},
            {"#334155", "#0EA5E9"}
    };

    private static final Pattern METADATA_SPEC_PATTERN = Pattern.compile(
            "<metadata[^>]*>(.*?)</metadata>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private ApplicationIconSupport() {
    }

    public record ParsedIcon(
            String mimeType,
            byte[] bytes,
            String dataUri) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record IconSpec(
            String style,
            String shape,
            String symbol,
            String initials,
            String primaryColor,
            String secondaryColor,
            String seed) {
    }

    public record GeneratedIcon(
            String dataUri,
            String mimeType,
            byte[] bytes,
            IconSpec resolvedSpec) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record IconMetadataEnvelope(IconSpec datasheetIconSpec) {
    }

    // ==================== Parsing & Validation ====================

    /**
     * Validates and canonicalizes a {@code data:<mime>;base64,...} icon string.
     *
     * @return canonical data URI, or {@code null} when input is null/blank
     */
    public static String normalizeAndValidateIconDataUri(String rawDataUri) {
        if (rawDataUri == null || rawDataUri.isBlank()) {
            return null;
        }
        ParsedIcon parsed = parseDataUri(rawDataUri);
        return parsed.dataUri();
    }

    public static ParsedIcon parseDataUri(String rawDataUri) {
        if (rawDataUri == null || rawDataUri.isBlank()) {
            throw new IllegalArgumentException("Icon data URI must not be blank");
        }
        String trimmed = rawDataUri.trim();
        if (!trimmed.regionMatches(true, 0, "data:", 0, 5)) {
            throw new IllegalArgumentException("Icon must be encoded as a base64 data: URI");
        }
        int comma = trimmed.indexOf(',');
        if (comma < 0) {
            throw new IllegalArgumentException("Invalid icon data URI: missing comma separator");
        }
        String header = trimmed.substring(5, comma).trim();
        String base64Part = trimmed.substring(comma + 1).trim();
        if (!header.toLowerCase(Locale.ROOT).endsWith(";base64")) {
            throw new IllegalArgumentException("Icon data URI must specify ';base64'");
        }
        String rawMime = header.substring(0, header.length() - ";base64".length()).trim();
        String mimeType = normalizeMimeType(rawMime);
        if (!ALLOWED_MIME_TYPES.contains(mimeType)) {
            throw new IllegalArgumentException(
                    "Unsupported icon MIME type '" + rawMime + "' (allowed: SVG, PNG, JPEG, WebP, GIF, ICO)");
        }
        if (base64Part.isEmpty()) {
            throw new IllegalArgumentException("Icon payload must not be empty");
        }
        if (base64Part.length() > MAX_BASE64_LENGTH) {
            throw new IllegalArgumentException(
                    "Icon exceeds maximum allowed size of " + (MAX_ICON_BYTES / 1024) + " KB");
        }

        byte[] decoded;
        try {
            decoded = Base64.getMimeDecoder().decode(base64Part);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid base64 encoding in icon payload", e);
        }
        validateDecodedBytes(mimeType, decoded);
        String canonical = "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(decoded);
        return new ParsedIcon(mimeType, decoded, canonical);
    }

    public static ParsedIcon fromRawBytes(byte[] bytes, String declaredMimeType) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("Icon bytes must not be empty");
        }
        if (bytes.length > MAX_ICON_BYTES) {
            throw new IllegalArgumentException(
                    "Icon exceeds maximum allowed size of " + (MAX_ICON_BYTES / 1024) + " KB");
        }
        String mimeType = resolveMimeFromDeclaredOrBytes(declaredMimeType, bytes);
        validateDecodedBytes(mimeType, bytes);
        String dataUri = "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes);
        return new ParsedIcon(mimeType, bytes.clone(), dataUri);
    }

    public static String shortHash(String iconDataUri) {
        if (iconDataUri == null || iconDataUri.isBlank()) {
            return "";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(iconDataUri.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 6);
        } catch (Exception e) {
            return Integer.toHexString(iconDataUri.hashCode());
        }
    }

    public static String extensionForMime(String mimeType) {
        if (mimeType == null) {
            return "bin";
        }
        return switch (normalizeMimeType(mimeType)) {
            case MIME_SVG -> "svg";
            case MIME_PNG -> "png";
            case MIME_JPEG -> "jpg";
            case MIME_WEBP -> "webp";
            case MIME_GIF -> "gif";
            case MIME_ICO -> "ico";
            default -> "bin";
        };
    }

    private static String normalizeMimeType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        int semi = raw.indexOf(';');
        String base = (semi >= 0 ? raw.substring(0, semi) : raw).trim().toLowerCase(Locale.ROOT);
        if ("image/vnd.microsoft.icon".equals(base) || "image/ico".equals(base)) {
            return MIME_ICO;
        }
        if ("image/jpg".equals(base)) {
            return MIME_JPEG;
        }
        return base;
    }

    private static String resolveMimeFromDeclaredOrBytes(String declared, byte[] bytes) {
        String normDeclared = normalizeMimeType(declared);
        if (ALLOWED_MIME_TYPES.contains(normDeclared)) {
            return normDeclared;
        }
        if (isPng(bytes)) {
            return MIME_PNG;
        }
        if (isJpeg(bytes)) {
            return MIME_JPEG;
        }
        if (isGif(bytes)) {
            return MIME_GIF;
        }
        if (isWebp(bytes)) {
            return MIME_WEBP;
        }
        if (isIco(bytes)) {
            return MIME_ICO;
        }
        if (looksLikeSvg(bytes)) {
            return MIME_SVG;
        }
        throw new IllegalArgumentException(
                "Unrecognized or unsupported icon image format (supported: SVG, PNG, JPEG, WebP, GIF, ICO)");
    }

    private static void validateDecodedBytes(String mimeType, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("Icon payload must not be empty");
        }
        if (bytes.length > MAX_ICON_BYTES) {
            throw new IllegalArgumentException(
                    "Icon exceeds maximum allowed size of " + (MAX_ICON_BYTES / 1024) + " KB (" + bytes.length + " bytes)");
        }
        switch (mimeType) {
            case MIME_PNG -> {
                if (!isPng(bytes)) {
                    throw new IllegalArgumentException("Invalid PNG header in icon payload");
                }
            }
            case MIME_JPEG -> {
                if (!isJpeg(bytes)) {
                    throw new IllegalArgumentException("Invalid JPEG header in icon payload");
                }
            }
            case MIME_GIF -> {
                if (!isGif(bytes)) {
                    throw new IllegalArgumentException("Invalid GIF header in icon payload");
                }
            }
            case MIME_WEBP -> {
                if (!isWebp(bytes)) {
                    throw new IllegalArgumentException("Invalid WebP header in icon payload");
                }
            }
            case MIME_ICO -> {
                if (!isIco(bytes)) {
                    throw new IllegalArgumentException("Invalid ICO header in icon payload");
                }
            }
            case MIME_SVG -> validateSafeSvg(bytes);
            default -> throw new IllegalArgumentException("Unsupported icon MIME type: " + mimeType);
        }
    }

    private static boolean isPng(byte[] b) {
        return b.length >= 8
                && (b[0] & 0xFF) == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47
                && b[4] == 0x0D && b[5] == 0x0A && b[6] == 0x1A && b[7] == 0x0A;
    }

    private static boolean isJpeg(byte[] b) {
        return b.length >= 3
                && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF;
    }

    private static boolean isGif(byte[] b) {
        if (b.length < 6) {
            return false;
        }
        String hdr = new String(b, 0, 6, StandardCharsets.US_ASCII);
        return "GIF87a".equals(hdr) || "GIF89a".equals(hdr);
    }

    private static boolean isWebp(byte[] b) {
        if (b.length < 12) {
            return false;
        }
        return b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P';
    }

    private static boolean isIco(byte[] b) {
        if (b.length < 6) {
            return false;
        }
        int reserved = (b[0] & 0xFF) | ((b[1] & 0xFF) << 8);
        int type = (b[2] & 0xFF) | ((b[3] & 0xFF) << 8);
        int count = (b[4] & 0xFF) | ((b[5] & 0xFF) << 8);
        return reserved == 0 && type == 1 && count >= 1;
    }

    private static boolean looksLikeSvg(byte[] b) {
        String prefix = new String(b, 0, Math.min(b.length, 512), StandardCharsets.UTF_8)
                .trim()
                .toLowerCase(Locale.ROOT);
        return prefix.contains("<svg");
    }

    public static void validateSafeSvg(byte[] svgBytes) {
        Document doc;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            doc = factory.newDocumentBuilder().parse(new ByteArrayInputStream(svgBytes));
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid or unsafe SVG icon markup: " + e.getMessage(), e);
        }

        Element root = doc.getDocumentElement();
        if (root == null) {
            throw new IllegalArgumentException("SVG icon must have a root element");
        }
        String rootName = localOrNodeName(root);
        if (!"svg".equalsIgnoreCase(rootName)) {
            throw new IllegalArgumentException("SVG icon root element must be <svg>");
        }
        validateSvgNode(root);
    }

    private static void validateSvgNode(Node node) {
        if (node instanceof Element el) {
            String tag = localOrNodeName(el).toLowerCase(Locale.ROOT);
            if (DISALLOWED_SVG_ELEMENTS.contains(tag)) {
                throw new IllegalArgumentException("Disallowed SVG element '<" + tag + ">'");
            }
            NamedNodeMap attrs = el.getAttributes();
            if (attrs != null) {
                for (int i = 0; i < attrs.getLength(); i++) {
                    Node attr = attrs.item(i);
                    String name = localOrNodeName(attr).toLowerCase(Locale.ROOT);
                    String value = attr.getNodeValue() == null ? "" : attr.getNodeValue().trim();
                    String valLower = value.toLowerCase(Locale.ROOT);
                    if (name.startsWith("on")) {
                        throw new IllegalArgumentException("Disallowed SVG event handler attribute '" + name + "'");
                    }
                    if ("href".equals(name) || "xlink:href".equals(attr.getNodeName().toLowerCase(Locale.ROOT))) {
                        if (!value.startsWith("#")) {
                            throw new IllegalArgumentException("Disallowed external or non-fragment SVG href reference: " + name);
                        }
                    }
                    if ("style".equals(name)) {
                        String compact = valLower.replaceAll("\\s+", "");
                        if (compact.contains("@import")
                                || compact.contains("expression(")
                                || compact.contains("javascript:")) {
                            throw new IllegalArgumentException("Disallowed external or active SVG style directive");
                        }
                        if (compact.contains("url(")) {
                            Matcher urlMatcher = Pattern.compile("url\\(([^)]*)\\)").matcher(compact);
                            while (urlMatcher.find()) {
                                String target = urlMatcher.group(1).replaceAll("^['\"]|['\"]$", "");
                                if (!target.startsWith("#")) {
                                    throw new IllegalArgumentException("Disallowed external SVG url() reference in style");
                                }
                            }
                        }
                    }
                }
            }
        }
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            validateSvgNode(children.item(i));
        }
    }

    private static String localOrNodeName(Node node) {
        String local = node.getLocalName();
        if (local != null && !local.isBlank()) {
            return local;
        }
        String name = node.getNodeName();
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    // ==================== Auto-Generation ====================

    public static GeneratedIcon generateIcon(
            String appId,
            String appName,
            String description,
            IconSpec requested) {
        IconSpec req = requested == null
                ? new IconSpec(null, null, null, null, null, null, null)
                : requested;

        String safeId = (appId == null || appId.isBlank()) ? "app" : appId.trim();
        String safeName = (appName == null || appName.isBlank()) ? safeId : appName.trim();
        String seedText = req.seed() == null ? "" : req.seed().trim();

        int hash = fnvHash(safeId + "|" + safeName + "|" + seedText);
        String[] palettePair = GRADIENT_PALETTE[Math.floorMod(hash, GRADIENT_PALETTE.length)];

        String primaryColor = normalizeHexColor(req.primaryColor(), palettePair[0]);
        String secondaryColor = normalizeHexColor(req.secondaryColor(), palettePair[1]);

        String symbol = resolveSymbol(req.symbol(), safeId, safeName, description, hash);
        String style = resolveStyle(req.style(), symbol, safeId, safeName, description, hash);
        String shape = resolveShape(req.shape());
        String initials = resolveInitials(req.initials(), safeName, safeId);

        IconSpec resolved = new IconSpec(
                style, shape, symbol, initials, primaryColor, secondaryColor,
                seedText.isEmpty() ? null : seedText);

        String svg = buildSvgMarkup(safeName, resolved, hash);
        byte[] svgBytes = svg.getBytes(StandardCharsets.UTF_8);
        validateSafeSvg(svgBytes);
        String dataUri = "data:" + MIME_SVG + ";base64," + Base64.getEncoder().encodeToString(svgBytes);
        return new GeneratedIcon(dataUri, MIME_SVG, svgBytes, resolved);
    }

    private static int fnvHash(String input) {
        int h = 0x811c9dc5;
        for (int i = 0; i < input.length(); i++) {
            h ^= input.charAt(i);
            h *= 0x01000193;
        }
        return h;
    }

    public static boolean isValidHexColor(String value) {
        return HtmlXmlEscaper.isValidHexColor(value);
    }

    private static String normalizeHexColor(String candidate, String fallback) {
        if (isValidHexColor(candidate)) {
            return candidate.trim().toUpperCase(Locale.ROOT);
        }
        return fallback;
    }

    private static String resolveShape(String requested) {
        if (requested != null && !requested.isBlank()) {
            String lower = requested.trim().toLowerCase(Locale.ROOT);
            if (VALID_SHAPES.contains(lower)) {
                return lower;
            }
        }
        return "rounded";
    }

    private static String resolveSymbol(
            String requested,
            String appId,
            String appName,
            String description,
            int hash) {
        if (requested != null && !requested.isBlank()) {
            String lower = requested.trim().toLowerCase(Locale.ROOT);
            if (!"auto".equals(lower) && VALID_SYMBOLS.contains(lower)) {
                return lower;
            }
        }
        String text = (appId + " " + appName + " " + (description == null ? "" : description))
                .toLowerCase(Locale.ROOT);
        if (containsAny(text, "finance", "budget", "invoice", "cost", "tax", "ledger", "revenue")) {
            return "chart";
        }
        if (containsAny(text, "inventory", "stock", "warehouse", "order", "cart", "sales", "supply")) {
            return "boxes";
        }
        if (containsAny(text, "calc", "quote", "pricing", "rate")) {
            return "calculator";
        }
        if (containsAny(text, "user", "hr", "people", "team", "crm", "customer")) {
            return "users";
        }
        if (containsAny(text, "report", "analytics", "dashboard", "metric", "kpi")) {
            return "gauge";
        }
        if (containsAny(text, "task", "note", "work", "ops", "portal", "desk")) {
            return "clipboard";
        }
        if (containsAny(text, "calendar", "schedule", "booking", "event")) {
            return "calendar";
        }
        if (containsAny(text, "security", "audit", "auth", "iam", "policy")) {
            return "shield";
        }
        if (containsAny(text, "deploy", "launch", "ship", "release")) {
            return "rocket";
        }
        if (containsAny(text, "db", "sql", "data", "datasheet")) {
            return "database";
        }
        return VALID_SYMBOLS.get(Math.floorMod(hash >>> 4, VALID_SYMBOLS.size()));
    }

    private static String resolveStyle(
            String requested,
            String symbol,
            String appId,
            String appName,
            String description,
            int hash) {
        if (requested != null && !requested.isBlank()) {
            String lower = requested.trim().toLowerCase(Locale.ROOT);
            if (!"auto".equals(lower) && VALID_STYLES.contains(lower)) {
                return lower;
            }
        }
        String text = (appId + " " + appName + " " + (description == null ? "" : description))
                .toLowerCase(Locale.ROOT);
        boolean keywordMatched = containsAny(text,
                "finance", "budget", "invoice", "cost", "tax", "ledger", "revenue",
                "inventory", "stock", "warehouse", "order", "cart", "sales", "supply",
                "calc", "quote", "pricing", "rate", "user", "hr", "people", "team", "crm",
                "report", "analytics", "dashboard", "metric", "kpi", "task", "note", "work",
                "ops", "portal", "desk", "calendar", "schedule", "booking", "security", "audit",
                "auth", "deploy", "launch", "db", "sql", "data");
        if (keywordMatched && !"grid".equals(symbol)) {
            return Math.floorMod(hash >>> 8, 2) == 0 ? "badge" : "glyph";
        }
        return Math.floorMod(hash >>> 8, 4) == 3 ? "geometric" : "monogram";
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static String resolveInitials(String requested, String appName, String appId) {
        if (requested != null && !requested.isBlank()) {
            String clean = requested.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
            if (!clean.isEmpty()) {
                return clean.substring(0, Math.min(3, clean.length()));
            }
        }
        String source = (appName == null || appName.isBlank()) ? appId : appName;
        String[] words = source.trim().split("[^A-Za-z0-9]+");
        StringBuilder sb = new StringBuilder(3);
        for (String w : words) {
            if (!w.isEmpty()) {
                sb.append(Character.toUpperCase(w.charAt(0)));
                if (sb.length() == 2) {
                    break;
                }
            }
        }
        if (sb.length() == 1) {
            String alnum = source.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
            if (alnum.length() >= 2) {
                return alnum.substring(0, 2);
            }
        }
        return sb.isEmpty() ? "DS" : sb.toString();
    }

    private static String buildSvgMarkup(String title, IconSpec spec, int hash) {
        String gradId = "ds-grad-" + Integer.toUnsignedString(hash, 36);
        String clipId = "ds-clip-" + Integer.toUnsignedString(hash, 36);
        String shapeTag = switch (spec.shape()) {
            case "circle" -> "<circle cx=\"64\" cy=\"64\" r=\"60\"";
            case "square" -> "<rect x=\"4\" y=\"4\" width=\"120\" height=\"120\" rx=\"10\"";
            default -> "<rect x=\"4\" y=\"4\" width=\"120\" height=\"120\" rx=\"28\"";
        };
        String innerStrokeTag = switch (spec.shape()) {
            case "circle" -> "<circle cx=\"64\" cy=\"64\" r=\"58.5\"";
            case "square" -> "<rect x=\"5.5\" y=\"5.5\" width=\"117\" height=\"117\" rx=\"8.5\"";
            default -> "<rect x=\"5.5\" y=\"5.5\" width=\"117\" height=\"117\" rx=\"26.5\"";
        };

        String metadataJson;
        try {
            metadataJson = JsonSupport.MAPPER.writeValueAsString(new IconMetadataEnvelope(spec));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed serializing icon spec metadata", e);
        }

        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 128 128\" width=\"128\" height=\"128\" role=\"img\" aria-label=\""
                + escapeXml(title) + "\">"
                + "<metadata>" + escapeXml(metadataJson) + "</metadata>"
                + "<defs>"
                + "<linearGradient id=\"" + gradId + "\" x1=\"0%\" y1=\"0%\" x2=\"100%\" y2=\"100%\">"
                + "<stop offset=\"0%\" stop-color=\"" + spec.primaryColor() + "\"/>"
                + "<stop offset=\"100%\" stop-color=\"" + spec.secondaryColor() + "\"/>"
                + "</linearGradient>"
                + "<clipPath id=\"" + clipId + "\">" + shapeTag + "/></clipPath>"
                + "</defs>"
                + shapeTag + " fill=\"url(#" + gradId + ")\"/>"
                + "<g clip-path=\"url(#" + clipId + ")\">"
                + buildAmbientAccentSvg(spec, hash)
                + buildForegroundSvg(spec)
                + "</g>"
                + innerStrokeTag + " fill=\"none\" stroke=\"#FFFFFF\" stroke-opacity=\"0.24\" stroke-width=\"2\"/>"
                + "</svg>";
    }

    private static String buildAmbientAccentSvg(IconSpec spec, int hash) {
        if ("geometric".equals(spec.style())) {
            int variant = Math.floorMod(hash >>> 2, 3);
            return switch (variant) {
                case 0 -> """
                        <circle cx="96" cy="30" r="34" fill="#FFFFFF" fill-opacity="0.14"/>
                        <circle cx="28" cy="102" r="28" fill="#FFFFFF" fill-opacity="0.11"/>
                        <polygon points="14,68 64,20 114,68 64,116" fill="none" stroke="#FFFFFF" stroke-opacity="0.22" stroke-width="3"/>
                        <polygon points="64,36 92,64 64,92 36,64" fill="#FFFFFF" fill-opacity="0.92"/>
                        """;
                case 1 -> """
                        <rect x="20" y="20" width="38" height="38" rx="10" fill="#FFFFFF" fill-opacity="0.92"/>
                        <rect x="70" y="20" width="38" height="38" rx="10" fill="#FFFFFF" fill-opacity="0.34"/>
                        <rect x="20" y="70" width="38" height="38" rx="10" fill="#FFFFFF" fill-opacity="0.34"/>
                        <rect x="70" y="70" width="38" height="38" rx="10" fill="#FFFFFF" fill-opacity="0.92"/>
                        """;
                default -> """
                        <circle cx="64" cy="64" r="46" fill="none" stroke="#FFFFFF" stroke-opacity="0.24" stroke-width="3"/>
                        <circle cx="64" cy="64" r="28" fill="none" stroke="#FFFFFF" stroke-opacity="0.45" stroke-width="3"/>
                        <circle cx="64" cy="64" r="14" fill="#FFFFFF" fill-opacity="0.95"/>
                        <circle cx="96" cy="32" r="7" fill="#FFFFFF" fill-opacity="0.88"/>
                        """;
            };
        }
        return "<circle cx=\"98\" cy=\"28\" r=\"36\" fill=\"#FFFFFF\" fill-opacity=\"0.12\"/>"
                + "<circle cx=\"26\" cy=\"104\" r=\"26\" fill=\"#000000\" fill-opacity=\"0.10\"/>";
    }

    private static String buildForegroundSvg(IconSpec spec) {
        return switch (spec.style()) {
            case "geometric" -> "";
            case "glyph" -> "<g transform=\"translate(24,24)\">" + symbolPathSvg(spec.symbol()) + "</g>";
            case "badge" -> "<g transform=\"translate(22,18) scale(0.84)\">" + symbolPathSvg(spec.symbol()) + "</g>"
                    + "<rect x=\"26\" y=\"84\" width=\"76\" height=\"26\" rx=\"13\" fill=\"#FFFFFF\" fill-opacity=\"0.92\"/>"
                    + "<text x=\"64\" y=\"102\" text-anchor=\"middle\" font-family=\"system-ui,-apple-system,Segoe UI,Roboto,sans-serif\" "
                    + "font-size=\"15\" font-weight=\"800\" fill=\"" + spec.primaryColor() + "\">"
                    + escapeXml(spec.initials()) + "</text>";
            default -> "<text x=\"64\" y=\"80\" text-anchor=\"middle\" font-family=\"system-ui,-apple-system,Segoe UI,Roboto,sans-serif\" "
                    + "font-size=\"" + (spec.initials().length() >= 3 ? "42" : "50")
                    + "\" font-weight=\"800\" letter-spacing=\"-1\" fill=\"#FFFFFF\">"
                    + escapeXml(spec.initials()) + "</text>";
        };
    }

    private static String symbolPathSvg(String symbol) {
        // Coordinates within an 80x80 local box with crisp white strokes/fills
        return switch (symbol == null ? "grid" : symbol) {
            case "boxes" -> """
                    <rect x="10" y="10" width="26" height="26" rx="5" fill="#FFFFFF" fill-opacity="0.94"/>
                    <rect x="44" y="10" width="26" height="26" rx="5" fill="#FFFFFF" fill-opacity="0.72"/>
                    <rect x="10" y="44" width="26" height="26" rx="5" fill="#FFFFFF" fill-opacity="0.72"/>
                    <rect x="44" y="44" width="26" height="26" rx="5" fill="#FFFFFF" fill-opacity="0.94"/>
                    """;
            case "chart" -> """
                    <rect x="10" y="44" width="14" height="26" rx="4" fill="#FFFFFF" fill-opacity="0.82"/>
                    <rect x="33" y="28" width="14" height="42" rx="4" fill="#FFFFFF" fill-opacity="0.94"/>
                    <rect x="56" y="14" width="14" height="56" rx="4" fill="#FFFFFF"/>
                    <path d="M12 24 L36 14 L62 6" fill="none" stroke="#FFFFFF" stroke-width="4.5" stroke-linecap="round"/>
                    """;
            case "clipboard" -> """
                    <rect x="16" y="14" width="48" height="58" rx="8" fill="#FFFFFF" fill-opacity="0.22" stroke="#FFFFFF" stroke-width="5"/>
                    <rect x="28" y="6" width="24" height="14" rx="5" fill="#FFFFFF"/>
                    <line x1="26" y1="34" x2="54" y2="34" stroke="#FFFFFF" stroke-width="5" stroke-linecap="round"/>
                    <line x1="26" y1="48" x2="54" y2="48" stroke="#FFFFFF" stroke-width="5" stroke-linecap="round"/>
                    <line x1="26" y1="60" x2="42" y2="60" stroke="#FFFFFF" stroke-width="5" stroke-linecap="round"/>
                    """;
            case "calculator" -> """
                    <rect x="14" y="8" width="52" height="64" rx="9" fill="#FFFFFF" fill-opacity="0.20" stroke="#FFFFFF" stroke-width="5"/>
                    <rect x="22" y="16" width="36" height="14" rx="3" fill="#FFFFFF"/>
                    <circle cx="27" cy="42" r="4" fill="#FFFFFF"/><circle cx="40" cy="42" r="4" fill="#FFFFFF"/><circle cx="53" cy="42" r="4" fill="#FFFFFF"/>
                    <circle cx="27" cy="56" r="4" fill="#FFFFFF"/><circle cx="40" cy="56" r="4" fill="#FFFFFF"/><circle cx="53" cy="56" r="4" fill="#FFFFFF"/>
                    """;
            case "users" -> """
                    <circle cx="32" cy="26" r="11" fill="#FFFFFF"/>
                    <path d="M12 64 C12 49, 52 49, 52 64 Z" fill="#FFFFFF"/>
                    <circle cx="54" cy="30" r="8.5" fill="#FFFFFF" fill-opacity="0.78"/>
                    <path d="M44 64 C46 53, 68 53, 70 64 Z" fill="#FFFFFF" fill-opacity="0.78"/>
                    """;
            case "gauge" -> """
                    <path d="M12 52 A 28 28 0 1 1 68 52" fill="none" stroke="#FFFFFF" stroke-width="7" stroke-linecap="round"/>
                    <line x1="40" y1="50" x2="57" y2="28" stroke="#FFFFFF" stroke-width="6" stroke-linecap="round"/>
                    <circle cx="40" cy="52" r="6" fill="#FFFFFF"/>
                    """;
            case "calendar" -> """
                    <rect x="12" y="16" width="56" height="54" rx="8" fill="#FFFFFF" fill-opacity="0.22" stroke="#FFFFFF" stroke-width="5"/>
                    <line x1="12" y1="32" x2="68" y2="32" stroke="#FFFFFF" stroke-width="5"/>
                    <line x1="26" y1="8" x2="26" y2="22" stroke="#FFFFFF" stroke-width="6" stroke-linecap="round"/>
                    <line x1="54" y1="8" x2="54" y2="22" stroke="#FFFFFF" stroke-width="6" stroke-linecap="round"/>
                    <circle cx="28" cy="46" r="4" fill="#FFFFFF"/><circle cx="40" cy="46" r="4" fill="#FFFFFF"/><circle cx="52" cy="46" r="4" fill="#FFFFFF"/>
                    """;
            case "shield" -> """
                    <path d="M40 8 L66 18 V40 C66 56, 54 66, 40 72 C26 66, 14 56, 14 40 V18 Z" fill="#FFFFFF" fill-opacity="0.24" stroke="#FFFFFF" stroke-width="5" stroke-linejoin="round"/>
                    <path d="M27 40 L37 50 L54 31" fill="none" stroke="#FFFFFF" stroke-width="6" stroke-linecap="round" stroke-linejoin="round"/>
                    """;
            case "rocket" -> """
                    <path d="M40 8 C54 18, 56 40, 48 56 L32 56 C24 40, 26 18, 40 8 Z" fill="#FFFFFF"/>
                    <circle cx="40" cy="30" r="6" fill="#1E293B" fill-opacity="0.35"/>
                    <path d="M26 42 L14 56 L28 54 Z" fill="#FFFFFF" fill-opacity="0.82"/>
                    <path d="M54 42 L66 56 L52 54 Z" fill="#FFFFFF" fill-opacity="0.82"/>
                    <path d="M35 58 L40 72 L45 58 Z" fill="#FFFFFF" fill-opacity="0.9"/>
                    """;
            case "database" -> """
                    <ellipse cx="40" cy="18" rx="24" ry="9" fill="#FFFFFF"/>
                    <path d="M16 18 V40 C16 45, 64 45, 64 40 V18" fill="none" stroke="#FFFFFF" stroke-width="5"/>
                    <path d="M16 40 V60 C16 65, 64 65, 64 60 V40" fill="none" stroke="#FFFFFF" stroke-width="5"/>
                    """;
            case "layers" -> """
                    <polygon points="40,10 70,25 40,40 10,25" fill="#FFFFFF"/>
                    <polyline points="10,41 40,56 70,41" fill="none" stroke="#FFFFFF" stroke-width="5.5" stroke-linecap="round" stroke-linejoin="round"/>
                    <polyline points="10,56 40,71 70,56" fill="none" stroke="#FFFFFF" stroke-width="5.5" stroke-linecap="round" stroke-linejoin="round"/>
                    """;
            default -> """
                    <rect x="10" y="10" width="25" height="25" rx="6" fill="#FFFFFF"/>
                    <rect x="45" y="10" width="25" height="25" rx="6" fill="#FFFFFF" fill-opacity="0.82"/>
                    <rect x="10" y="45" width="25" height="25" rx="6" fill="#FFFFFF" fill-opacity="0.82"/>
                    <rect x="45" y="45" width="25" height="25" rx="6" fill="#FFFFFF"/>
                    """;
        };
    }

    private static String escapeXml(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    // ==================== Headless Pure-Java Rasterization & ICO Export ====================

    public static Optional<byte[]> rasterizeToPng(String iconDataUri, int requestedSize) {
        return rasterizeToPng(iconDataUri, requestedSize, false);
    }

    public static Optional<byte[]> rasterizeToPng(String iconDataUri, int requestedSize, boolean maskable) {
        if (iconDataUri == null || iconDataUri.isBlank()) {
            return Optional.empty();
        }
        ParsedIcon parsed = parseDataUri(iconDataUri);
        int size = Math.clamp(requestedSize <= 0 ? DEFAULT_PNG_SIZE : requestedSize, 16, 1024);
        return rasterizeParsedToPng(parsed, size, maskable);
    }

    private static Optional<byte[]> rasterizeParsedToPng(ParsedIcon parsed, int size, boolean maskable) {
        if (MIME_SVG.equals(parsed.mimeType())) {
            return extractGeneratedSpec(parsed.bytes())
                    .map(spec -> renderGeneratedSpecPng(spec, size, maskable));
        }
        if (MIME_PNG.equals(parsed.mimeType())
                || MIME_JPEG.equals(parsed.mimeType())
                || MIME_GIF.equals(parsed.mimeType())) {
            return readAndRenderRasterPng(parsed.bytes(), size, maskable);
        }
        if (MIME_ICO.equals(parsed.mimeType())) {
            return extractLargestPngFromIco(parsed.bytes())
                    .flatMap(frame -> readAndRenderRasterPng(frame, size, maskable));
        }
        return Optional.empty();
    }

    /**
     * Produces a guaranteed PNG icon for PWA manifests and Apple touch icons.
     *
     * <p>When the application has no custom icon, returns {@code defaultDatasheetIconBytes}
     * (or falls back to an auto-generated icon if none is supplied). When the application has a
     * custom icon that cannot be rasterized directly in pure Java (such as a third-party SVG or
     * WebP/BMP ICO), falls back to a deterministic generated icon derived from the app identity.</p>
     */
    public static byte[] rasterizeAppIconForPwa(
            ApplicationDefinition app,
            int requestedSize,
            boolean maskable,
            byte[] defaultDatasheetIconBytes) {
        int size = Math.clamp(requestedSize <= 0 ? DEFAULT_PNG_SIZE : requestedSize, 16, 1024);
        if (app == null || !app.hasIcon()) {
            if (defaultDatasheetIconBytes != null && defaultDatasheetIconBytes.length > 0) {
                return readAndRenderRasterPng(defaultDatasheetIconBytes, size, maskable)
                        .orElse(defaultDatasheetIconBytes);
            }
            GeneratedIcon fallback = generateIcon(
                    app != null ? app.id() : "datasheet",
                    app != null ? app.name() : "The Datasheet",
                    app != null ? app.description() : null,
                    null);
            return rasterizeToPng(fallback.dataUri(), size, maskable)
                    .orElseThrow(() -> new IllegalStateException("Failed rasterizing generated fallback icon"));
        }
        Optional<byte[]> direct = rasterizeToPng(app.icon(), size, maskable);
        if (direct.isPresent()) {
            return direct.get();
        }
        GeneratedIcon fallback = generateIcon(app.id(), app.name(), app.description(), null);
        return rasterizeToPng(fallback.dataUri(), size, maskable)
                .orElseThrow(() -> new IllegalStateException("Failed rasterizing generated fallback icon"));
    }

    private static Optional<byte[]> readAndRenderRasterPng(byte[] imageBytes, int size, boolean maskable) {
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(imageBytes))) {
            if (iis == null) {
                return Optional.empty();
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                return Optional.empty();
            }
            ImageReader reader = readers.next();
            BufferedImage src;
            try {
                reader.setInput(iis, true, true);
                int imgW = reader.getWidth(0);
                int imgH = reader.getHeight(0);
                if (imgW <= 0 || imgH <= 0 || imgW > MAX_RASTER_DIMENSION || imgH > MAX_RASTER_DIMENSION) {
                    return Optional.empty();
                }
                src = reader.read(0);
            } finally {
                reader.dispose();
            }
            if (src == null) {
                return Optional.empty();
            }
            BufferedImage dst = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = dst.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                if (maskable) {
                    int cornerArgb = src.getRGB(0, 0);
                    int alpha = (cornerArgb >>> 24) & 0xFF;
                    Color backdrop = alpha >= 240
                            ? new Color((cornerArgb >> 16) & 0xFF, (cornerArgb >> 8) & 0xFF, cornerArgb & 0xFF)
                            : new Color(0x0F, 0x17, 0x2A);
                    g.setColor(backdrop);
                    g.fillRect(0, 0, size, size);
                }
                int srcW = Math.max(1, src.getWidth());
                int srcH = Math.max(1, src.getHeight());
                int maxDim = maskable ? Math.max(1, (int) Math.round(size * 0.80)) : size;
                double scale = Math.min((double) maxDim / srcW, (double) maxDim / srcH);
                int drawW = Math.max(1, (int) Math.round(srcW * scale));
                int drawH = Math.max(1, (int) Math.round(srcH * scale));
                int dx = (size - drawW) / 2;
                int dy = (size - drawH) / 2;
                g.drawImage(src, dx, dy, drawW, drawH, null);
            } finally {
                g.dispose();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            ImageIO.write(dst, "png", out);
            return Optional.of(out.toByteArray());
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static Optional<byte[]> extractLargestPngFromIco(byte[] icoBytes) {
        if (!isIco(icoBytes)) {
            return Optional.empty();
        }
        ByteBuffer buf = ByteBuffer.wrap(icoBytes).order(ByteOrder.LITTLE_ENDIAN);
        int count = Short.toUnsignedInt(buf.getShort(4));
        int dirEnd = 6 + count * 16;
        if (count <= 0 || dirEnd > icoBytes.length) {
            return Optional.empty();
        }
        byte[] best = null;
        int bestDim = -1;
        int bestLen = -1;
        for (int i = 0; i < count; i++) {
            int entryPos = 6 + i * 16;
            int w = icoBytes[entryPos] & 0xFF;
            int h = icoBytes[entryPos + 1] & 0xFF;
            int dim = Math.max(w == 0 ? 256 : w, h == 0 ? 256 : h);
            long len = Integer.toUnsignedLong(buf.getInt(entryPos + 8));
            long offset = Integer.toUnsignedLong(buf.getInt(entryPos + 12));
            if (len < 8 || offset < dirEnd || offset + len > icoBytes.length || len > Integer.MAX_VALUE) {
                continue;
            }
            int off = (int) offset;
            int byteLen = (int) len;
            boolean pngMagic = (icoBytes[off] & 0xFF) == 0x89
                    && icoBytes[off + 1] == 0x50
                    && icoBytes[off + 2] == 0x4E
                    && icoBytes[off + 3] == 0x47
                    && icoBytes[off + 4] == 0x0D
                    && icoBytes[off + 5] == 0x0A
                    && icoBytes[off + 6] == 0x1A
                    && icoBytes[off + 7] == 0x0A;
            if (!pngMagic) {
                continue;
            }
            if (dim > bestDim || (dim == bestDim && byteLen > bestLen)) {
                bestDim = dim;
                bestLen = byteLen;
                best = new byte[byteLen];
                System.arraycopy(icoBytes, off, best, 0, byteLen);
            }
        }
        return Optional.ofNullable(best);
    }

    public static Optional<byte[]> rasterizeToIco(String iconDataUri) {
        if (iconDataUri == null || iconDataUri.isBlank()) {
            return Optional.empty();
        }
        ParsedIcon parsed = parseDataUri(iconDataUri);
        if (MIME_ICO.equals(parsed.mimeType())) {
            return Optional.of(parsed.bytes());
        }
        int[] sizes = {16, 32, 48, 256};
        List<byte[]> frames = new ArrayList<>(sizes.length);
        for (int s : sizes) {
            Optional<byte[]> pngOpt = rasterizeParsedToPng(parsed, s, false);
            if (pngOpt.isEmpty()) {
                return Optional.empty();
            }
            frames.add(pngOpt.get());
        }
        try {
            return Optional.of(packPngIco(sizes, frames));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static byte[] packPngIco(int[] sizes, List<byte[]> frames) throws IOException {
        int count = frames.size();
        int offset = 6 + count * 16;
        ByteArrayOutputStream baos = new ByteArrayOutputStream(16384);
        ByteBuffer hdr = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putShort((short) 0);     // reserved
        hdr.putShort((short) 1);     // ICO image type
        hdr.putShort((short) count); // number of images
        baos.write(hdr.array());

        for (int i = 0; i < count; i++) {
            int sz = sizes[i];
            byte[] png = frames.get(i);
            ByteBuffer entry = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            entry.put((byte) (sz >= 256 ? 0 : sz));
            entry.put((byte) (sz >= 256 ? 0 : sz));
            entry.put((byte) 0);         // palette colors
            entry.put((byte) 0);         // reserved
            entry.putShort((short) 1);   // color planes
            entry.putShort((short) 32);  // bits per pixel
            entry.putInt(png.length);    // payload size
            entry.putInt(offset);        // offset in file
            baos.write(entry.array());
            offset += png.length;
        }
        for (byte[] png : frames) {
            baos.write(png);
        }
        return baos.toByteArray();
    }

    private static Optional<IconSpec> extractGeneratedSpec(byte[] svgBytes) {
        String text = new String(svgBytes, StandardCharsets.UTF_8);
        Matcher m = METADATA_SPEC_PATTERN.matcher(text);
        if (!m.find()) {
            return Optional.empty();
        }
        String rawMeta = unescapeXml(m.group(1).trim());
        if (!rawMeta.contains("datasheetIconSpec")) {
            return Optional.empty();
        }
        try {
            IconMetadataEnvelope env = JsonSupport.MAPPER.readValue(rawMeta, IconMetadataEnvelope.class);
            return Optional.ofNullable(env.datasheetIconSpec());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static String unescapeXml(String s) {
        return s.replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
    }

    private static byte[] renderGeneratedSpecPng(IconSpec spec, int size, boolean maskable) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        double scale = size / 128.0;
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

            Color c1 = Color.decode(normalizeHexColor(spec.primaryColor(), GRADIENT_PALETTE[0][0]));
            Color c2 = Color.decode(normalizeHexColor(spec.secondaryColor(), GRADIENT_PALETTE[0][1]));

            Shape prevClip = g.getClip();
            if (maskable) {
                g.setPaint(new GradientPaint(0f, 0f, c1, size, size, c2));
                g.fillRect(0, 0, size, size);
                double offset = size * 0.10;
                double innerScale = (size * 0.80) / 128.0;
                g.translate(offset, offset);
                g.scale(innerScale, innerScale);
            } else {
                Shape bgShape = switch (resolveShape(spec.shape())) {
                    case "circle" -> new Ellipse2D.Double(4 * scale, 4 * scale, 120 * scale, 120 * scale);
                    case "square" -> new RoundRectangle2D.Double(4 * scale, 4 * scale, 120 * scale, 120 * scale, 20 * scale, 20 * scale);
                    default -> new RoundRectangle2D.Double(4 * scale, 4 * scale, 120 * scale, 120 * scale, 56 * scale, 56 * scale);
                };
                g.setPaint(new GradientPaint(0f, 0f, c1, size, size, c2));
                g.fill(bgShape);
                g.setClip(bgShape);
                g.scale(scale, scale);
            }

            String style = spec.style() == null ? "monogram" : spec.style();
            if ("geometric".equals(style)) {
                int hash = fnvHash((spec.seed() == null ? "" : spec.seed()) + "|" + spec.primaryColor() + "|" + spec.secondaryColor());
                int variant = Math.floorMod(hash >>> 2, 3);
                switch (variant) {
                    case 0 -> {
                        g.setColor(new Color(255, 255, 255, 36));
                        g.fill(new Ellipse2D.Double(62, -4, 68, 68));
                        g.setColor(new Color(255, 255, 255, 28));
                        g.fill(new Ellipse2D.Double(0, 74, 56, 56));
                        g.setColor(new Color(255, 255, 255, 56));
                        g.setStroke(new BasicStroke(3f));
                        g.draw(new Polygon(new int[]{14, 64, 114, 64}, new int[]{68, 20, 68, 116}, 4));
                        g.setColor(new Color(255, 255, 255, 235));
                        g.fill(new Polygon(new int[]{64, 92, 64, 36}, new int[]{36, 64, 92, 64}, 4));
                    }
                    case 1 -> {
                        g.setColor(new Color(255, 255, 255, 235));
                        g.fill(new RoundRectangle2D.Double(20, 20, 38, 38, 20, 20));
                        g.fill(new RoundRectangle2D.Double(70, 70, 38, 38, 20, 20));
                        g.setColor(new Color(255, 255, 255, 87));
                        g.fill(new RoundRectangle2D.Double(70, 20, 38, 38, 20, 20));
                        g.fill(new RoundRectangle2D.Double(20, 70, 38, 38, 20, 20));
                    }
                    default -> {
                        g.setColor(new Color(255, 255, 255, 61));
                        g.setStroke(new BasicStroke(3f));
                        g.draw(new Ellipse2D.Double(18, 18, 92, 92));
                        g.setColor(new Color(255, 255, 255, 115));
                        g.draw(new Ellipse2D.Double(36, 36, 56, 56));
                        g.setColor(new Color(255, 255, 255, 242));
                        g.fill(new Ellipse2D.Double(50, 50, 28, 28));
                        g.setColor(new Color(255, 255, 255, 224));
                        g.fill(new Ellipse2D.Double(89, 25, 14, 14));
                    }
                }
            } else {
                g.setColor(new Color(255, 255, 255, 30));
                g.fill(new Ellipse2D.Double(62, -8, 72, 72));
                g.setColor(new Color(0, 0, 0, 26));
                g.fill(new Ellipse2D.Double(0, 78, 52, 52));

                if ("glyph".equals(style)) {
                    g.translate(24, 24);
                    drawJava2dSymbol(g, spec.symbol());
                    g.translate(-24, -24);
                } else if ("badge".equals(style)) {
                    g.translate(22, 18);
                    g.scale(0.84, 0.84);
                    drawJava2dSymbol(g, spec.symbol());
                    g.scale(1.0 / 0.84, 1.0 / 0.84);
                    g.translate(-22, -18);

                    g.setColor(new Color(255, 255, 255, 235));
                    g.fill(new RoundRectangle2D.Double(26, 84, 76, 26, 26, 26));
                    g.setColor(c1);
                    Font badgeFont = new Font(Font.SANS_SERIF, Font.BOLD, 16);
                    g.setFont(badgeFont);
                    drawCenteredText(g, safeInitials(spec.initials()), 97);
                } else {
                    g.setColor(Color.WHITE);
                    String text = safeInitials(spec.initials());
                    Font font = new Font(Font.SANS_SERIF, Font.BOLD, text.length() >= 3 ? 42 : 50);
                    g.setFont(font);
                    drawCenteredText(g, text, 65);
                }
            }

            if (!maskable) {
                g.scale(1.0 / scale, 1.0 / scale);
                g.setClip(prevClip);
                g.setColor(new Color(255, 255, 255, 62));
                g.setStroke(new BasicStroke((float) Math.max(1.0, 2.0 * scale)));
                Shape borderShape = switch (resolveShape(spec.shape())) {
                    case "circle" -> new Ellipse2D.Double(5.5 * scale, 5.5 * scale, 117 * scale, 117 * scale);
                    case "square" -> new RoundRectangle2D.Double(5.5 * scale, 5.5 * scale, 117 * scale, 117 * scale, 17 * scale, 17 * scale);
                    default -> new RoundRectangle2D.Double(5.5 * scale, 5.5 * scale, 117 * scale, 117 * scale, 53 * scale, 53 * scale);
                };
                g.draw(borderShape);
            }
        } finally {
            g.dispose();
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed encoding rasterized icon PNG", e);
        }
    }

    private static String safeInitials(String initials) {
        if (initials == null || initials.isBlank()) {
            return "DS";
        }
        return initials.trim().toUpperCase(Locale.ROOT);
    }

    private static void drawCenteredText(Graphics2D g, String text, double cy) {
        FontMetrics fm = g.getFontMetrics();
        double x = 64.0 - fm.stringWidth(text) / 2.0;
        double y = cy - fm.getHeight() / 2.0 + fm.getAscent();
        g.drawString(text, (float) x, (float) y);
    }

    private static void drawJava2dSymbol(Graphics2D g, String symbol) {
        String sym = symbol == null ? "grid" : symbol;
        switch (sym) {
            case "boxes", "grid" -> {
                g.setColor(Color.WHITE);
                g.fill(new RoundRectangle2D.Double(10, 10, 26, 26, 10, 10));
                g.fill(new RoundRectangle2D.Double(44, 44, 26, 26, 10, 10));
                g.setColor(new Color(255, 255, 255, 200));
                g.fill(new RoundRectangle2D.Double(44, 10, 26, 26, 10, 10));
                g.fill(new RoundRectangle2D.Double(10, 44, 26, 26, 10, 10));
            }
            case "chart" -> {
                g.setColor(new Color(255, 255, 255, 210));
                g.fill(new RoundRectangle2D.Double(10, 44, 14, 26, 6, 6));
                g.setColor(new Color(255, 255, 255, 240));
                g.fill(new RoundRectangle2D.Double(33, 28, 14, 42, 6, 6));
                g.setColor(Color.WHITE);
                g.fill(new RoundRectangle2D.Double(56, 14, 14, 56, 6, 6));
                g.setStroke(new BasicStroke(4.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(12, 24, 36, 14));
                g.draw(new Line2D.Double(36, 14, 62, 6));
            }
            case "clipboard" -> {
                g.setColor(new Color(255, 255, 255, 56));
                g.fill(new RoundRectangle2D.Double(16, 14, 48, 58, 14, 14));
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new RoundRectangle2D.Double(16, 14, 48, 58, 14, 14));
                g.fill(new RoundRectangle2D.Double(28, 6, 24, 14, 8, 8));
                g.draw(new Line2D.Double(26, 34, 54, 34));
                g.draw(new Line2D.Double(26, 48, 54, 48));
                g.draw(new Line2D.Double(26, 60, 42, 60));
            }
            case "calculator" -> {
                g.setColor(new Color(255, 255, 255, 52));
                g.fill(new RoundRectangle2D.Double(14, 8, 52, 64, 14, 14));
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(5f));
                g.draw(new RoundRectangle2D.Double(14, 8, 52, 64, 14, 14));
                g.fill(new RoundRectangle2D.Double(22, 16, 36, 14, 6, 6));
                for (int row = 0; row < 2; row++) {
                    for (int col = 0; col < 3; col++) {
                        g.fill(new Ellipse2D.Double(23 + col * 13.0, 38 + row * 14.0, 8, 8));
                    }
                }
            }
            case "users" -> {
                g.setColor(Color.WHITE);
                g.fill(new Ellipse2D.Double(21, 15, 22, 22));
                g.fill(new Arc2D.Double(12, 46, 40, 36, 0, 180, Arc2D.CHORD));
                g.setColor(new Color(255, 255, 255, 200));
                g.fill(new Ellipse2D.Double(46, 22, 17, 17));
                g.fill(new Arc2D.Double(44, 50, 26, 28, 0, 180, Arc2D.CHORD));
            }
            case "gauge" -> {
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(6.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Arc2D.Double(12, 20, 56, 56, -20, 220, Arc2D.OPEN));
                g.draw(new Line2D.Double(40, 50, 57, 28));
                g.fill(new Ellipse2D.Double(34, 46, 12, 12));
            }
            case "calendar" -> {
                g.setColor(new Color(255, 255, 255, 56));
                g.fill(new RoundRectangle2D.Double(12, 16, 56, 54, 14, 14));
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new RoundRectangle2D.Double(12, 16, 56, 54, 14, 14));
                g.draw(new Line2D.Double(12, 32, 68, 32));
                g.draw(new Line2D.Double(26, 8, 26, 22));
                g.draw(new Line2D.Double(54, 8, 54, 22));
                for (int col = 0; col < 3; col++) {
                    g.fill(new Ellipse2D.Double(24 + col * 12.0, 42, 8, 8));
                }
            }
            case "shield" -> {
                GeneralPath p = new GeneralPath();
                p.moveTo(40, 8);
                p.lineTo(66, 18);
                p.lineTo(66, 40);
                p.quadTo(66, 62, 40, 72);
                p.quadTo(14, 62, 14, 40);
                p.lineTo(14, 18);
                p.closePath();
                g.setColor(new Color(255, 255, 255, 62));
                g.fill(p);
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(p);
                g.setStroke(new BasicStroke(6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(27, 40, 37, 50));
                g.draw(new Line2D.Double(37, 50, 54, 31));
            }
            case "rocket" -> {
                g.setColor(Color.WHITE);
                GeneralPath body = new GeneralPath();
                body.moveTo(40, 8);
                body.quadTo(56, 24, 48, 56);
                body.lineTo(32, 56);
                body.quadTo(24, 24, 40, 8);
                body.closePath();
                g.fill(body);
                g.setColor(new Color(0x1E, 0x29, 0x3B, 89));
                g.fill(new Ellipse2D.Double(34, 24, 12, 12));
                g.setColor(new Color(255, 255, 255, 209));
                g.fill(new Polygon(new int[]{26, 14, 28}, new int[]{42, 56, 54}, 3));
                g.fill(new Polygon(new int[]{54, 66, 52}, new int[]{42, 56, 54}, 3));
                g.setColor(new Color(255, 255, 255, 230));
                g.fill(new Polygon(new int[]{35, 40, 45}, new int[]{58, 72, 58}, 3));
            }
            case "database" -> {
                g.setColor(Color.WHITE);
                g.fill(new Ellipse2D.Double(16, 9, 48, 18));
                g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Arc2D.Double(16, 30, 48, 18, 180, 180, Arc2D.OPEN));
                g.draw(new Arc2D.Double(16, 50, 48, 18, 180, 180, Arc2D.OPEN));
                g.draw(new Line2D.Double(16, 18, 16, 59));
                g.draw(new Line2D.Double(64, 18, 64, 59));
            }
            default -> {
                g.setColor(Color.WHITE);
                g.fill(new Polygon(new int[]{40, 70, 40, 10}, new int[]{10, 25, 40, 25}, 4));
                g.setStroke(new BasicStroke(5.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(10, 41, 40, 56));
                g.draw(new Line2D.Double(40, 56, 70, 41));
                g.draw(new Line2D.Double(10, 56, 40, 71));
                g.draw(new Line2D.Double(40, 71, 70, 56));
            }
        }
    }
}
