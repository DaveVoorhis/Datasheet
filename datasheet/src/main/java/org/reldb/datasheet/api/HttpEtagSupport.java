package org.reldb.datasheet.api;

import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.RoutingContext;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * RFC 9110 §8.8.3 / §13.1.1 / §13.1.2 / §15.4.5 ETag generation, parsing,
 * strong/weak comparison, conditional header evaluation, and response helpers.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HttpEtagSupport {

    public record ParsedEtag(boolean weak, String opaqueTag) {
    }

    /**
     * Parses a single HTTP entity-tag per RFC 9110 §8.8.3.
     * The weak indicator {@code W/} is case-sensitive, the opaque-tag must be quoted,
     * and characters inside quotes must match {@code etagc} ({@code %x21 / %x23-7E / %x80-FF}).
     */
    public static Optional<ParsedEtag> parseEntityTag(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String trimmed = raw.trim();
        boolean weak = false;
        if (trimmed.startsWith("W/")) {
            weak = true;
            trimmed = trimmed.substring(2);
        }
        if (trimmed.length() < 2 || trimmed.charAt(0) != '"' || trimmed.charAt(trimmed.length() - 1) != '"') {
            return Optional.empty();
        }
        String opaque = trimmed.substring(1, trimmed.length() - 1);
        for (int i = 0; i < opaque.length(); i++) {
            int c = opaque.charAt(i);
            boolean valid = c == 0x21 || (c >= 0x23 && c <= 0x7E) || (c >= 0x80 && c <= 0xFF);
            if (!valid) {
                return Optional.empty();
            }
        }
        return Optional.of(new ParsedEtag(weak, opaque));
    }

    public static boolean isStrongEtag(String raw) {
        return parseEntityTag(raw).map(p -> !p.weak()).orElse(false);
    }

    public static String strongEtagFromBytes(byte[] bytes) {
        byte[] input = bytes == null ? new byte[0] : bytes;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input);
            return "\"" + HexFormat.of().formatHex(digest, 0, 16) + "\"";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 MessageDigest unavailable", e);
        }
    }

    public static String strongEtagForSha256(String sha256Hex) {
        if (sha256Hex == null || sha256Hex.isBlank()) {
            return null;
        }
        String clean = sha256Hex.trim().toLowerCase(Locale.ROOT);
        if (clean.startsWith("\"") && clean.endsWith("\"") && clean.length() >= 2) {
            return parseEntityTag(clean).filter(p -> !p.weak()).map(p -> "\"" + p.opaqueTag() + "\"").orElse(null);
        }
        String candidate = "\"" + clean + "\"";
        return isStrongEtag(candidate) ? candidate : null;
    }

    public static String strongEtagForPayload(PayloadCodec.Format format, byte[] encoded) {
        String base = strongEtagFromBytes(encoded);
        if (format == null || format == PayloadCodec.Format.JSON) {
            return base;
        }
        return suffixStrongEtag(base, "-" + format.formatName());
    }

    public static String strongEtagForJson(Object value) {
        try {
            return strongEtagFromBytes(JsonSupport.MAPPER.writeValueAsBytes(value));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize value for ETag computation", e);
        }
    }

    public static String strongEtagForRow(Map<String, Object> row) {
        return row == null ? null : strongEtagForJson(row);
    }

    public static List<String> strongRowEtags(List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<String> etags = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            etags.add(strongEtagForRow(row));
        }
        return etags;
    }

    public static String suffixStrongEtag(String etag, String suffix) {
        if (etag == null || etag.isBlank() || suffix == null || suffix.isEmpty()) {
            return etag;
        }
        Optional<ParsedEtag> parsed = parseEntityTag(etag);
        if (parsed.isEmpty() || parsed.get().weak()) {
            return etag;
        }
        String combined = "\"" + parsed.get().opaqueTag() + suffix + "\"";
        return parseEntityTag(combined).isPresent() ? combined : etag;
    }

    /**
     * Splits HTTP conditional header value(s) on commas outside double quotes.
     */
    public static List<String> parseHeaderTokens(Collection<String> headerValues) {
        if (headerValues == null || headerValues.isEmpty()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        for (String header : headerValues) {
            if (header == null || header.isBlank()) {
                continue;
            }
            boolean inQuotes = false;
            StringBuilder current = new StringBuilder();
            for (int i = 0; i < header.length(); i++) {
                char c = header.charAt(i);
                if (c == '"') {
                    inQuotes = !inQuotes;
                    current.append(c);
                } else if (c == ',' && !inQuotes) {
                    String tok = current.toString().trim();
                    if (!tok.isEmpty()) {
                        tokens.add(tok);
                    }
                    current.setLength(0);
                } else {
                    current.append(c);
                }
            }
            String tail = current.toString().trim();
            if (!tail.isEmpty()) {
                tokens.add(tail);
            }
        }
        return tokens;
    }

    /**
     * RFC 9110 §8.8.3.2 strong comparison: both entity-tags must be valid, strong, and have identical opaque-tags.
     */
    public static boolean strongCompare(String a, String b) {
        Optional<ParsedEtag> pa = parseEntityTag(a);
        Optional<ParsedEtag> pb = parseEntityTag(b);
        return pa.isPresent() && pb.isPresent()
                && !pa.get().weak() && !pb.get().weak()
                && pa.get().opaqueTag().equals(pb.get().opaqueTag());
    }

    /**
     * RFC 9110 §8.8.3.2 weak comparison: both entity-tags must be valid and have identical opaque-tags.
     */
    public static boolean weakCompare(String a, String b) {
        Optional<ParsedEtag> pa = parseEntityTag(a);
        Optional<ParsedEtag> pb = parseEntityTag(b);
        return pa.isPresent() && pb.isPresent()
                && pa.get().opaqueTag().equals(pb.get().opaqueTag());
    }

    public static boolean matchesIfNoneMatch(RoutingContext ctx, String currentEtag) {
        if (ctx == null || ctx.request() == null) {
            return false;
        }
        return matchesIfNoneMatch(ctx.request().headers().getAll("If-None-Match"), currentEtag);
    }

    public static boolean matchesIfNoneMatch(Map<String, String> headers, String currentEtag) {
        List<String> values = headerValuesIgnoreCase(headers, "If-None-Match");
        return matchesIfNoneMatch(values, currentEtag);
    }

    /**
     * RFC 9110 §13.1.2: evaluates {@code If-None-Match} using weak comparison and wildcard {@code *}.
     */
    public static boolean matchesIfNoneMatch(Collection<String> headerValues, String currentEtag) {
        List<String> tokens = parseHeaderTokens(headerValues);
        if (tokens.isEmpty() || currentEtag == null || currentEtag.isBlank()) {
            return false;
        }
        for (String tok : tokens) {
            if ("*".equals(tok)) {
                return true;
            }
            if (weakCompare(tok, currentEtag)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasIfMatch(RoutingContext ctx) {
        if (ctx == null || ctx.request() == null) {
            return false;
        }
        return !parseHeaderTokens(ctx.request().headers().getAll("If-Match")).isEmpty();
    }

    public static boolean hasIfMatch(Collection<String> headerValues) {
        return !parseHeaderTokens(headerValues).isEmpty();
    }

    public static boolean matchesIfMatch(RoutingContext ctx, String currentEtag) {
        if (ctx == null || ctx.request() == null) {
            return true;
        }
        return matchesIfMatch(ctx.request().headers().getAll("If-Match"), currentEtag);
    }

    public static boolean matchesIfMatch(Map<String, String> headers, String currentEtag) {
        return matchesIfMatch(headerValuesIgnoreCase(headers, "If-Match"), currentEtag);
    }

    /**
     * RFC 9110 §13.1.1: returns {@code true} if {@code If-Match} is absent, or if {@code currentEtag}
     * exists and matches {@code *} or any token via strong comparison.
     * When {@code If-Match} is present and {@code currentEtag == null}, returns {@code false} even for {@code *}.
     */
    public static boolean matchesIfMatch(Collection<String> headerValues, String currentEtag) {
        List<String> tokens = parseHeaderTokens(headerValues);
        if (tokens.isEmpty()) {
            return true;
        }
        if (currentEtag == null || currentEtag.isBlank()) {
            return false;
        }
        for (String tok : tokens) {
            if ("*".equals(tok)) {
                return true;
            }
            if (strongCompare(tok, currentEtag)) {
                return true;
            }
        }
        return false;
    }

    public static void appendVary(RoutingContext ctx, String... names) {
        appendCsvHeader(ctx, "Vary", names);
    }

    public static void appendExposeHeaders(RoutingContext ctx, String... names) {
        appendCsvHeader(ctx, "Access-Control-Expose-Headers", names);
    }

    private static void appendCsvHeader(RoutingContext ctx, String headerName, String... names) {
        if (ctx == null || ctx.response() == null || names == null || names.length == 0) {
            return;
        }
        Map<String, String> merged = new LinkedHashMap<>();
        String existing = ctx.response().headers().get(headerName);
        if (existing != null && !existing.isBlank()) {
            for (String part : existing.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    merged.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
                }
            }
        }
        for (String name : names) {
            if (name == null || name.isBlank()) {
                continue;
            }
            String trimmed = name.trim();
            merged.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
        }
        if (!merged.isEmpty()) {
            ctx.response().putHeader(headerName, String.join(", ", merged.values()));
        }
    }

    public static boolean sendNotModifiedIfMatches(
            RoutingContext ctx,
            String etag,
            String cacheControl,
            String... varyHeaders) {
        if (ctx == null || ctx.response().ended() || ctx.response().closed() || etag == null || etag.isBlank()) {
            return false;
        }
        HttpMethod method = ctx.request().method();
        if (!HttpMethod.GET.equals(method) && !HttpMethod.HEAD.equals(method)) {
            return false;
        }
        if (!matchesIfNoneMatch(ctx, etag)) {
            return false;
        }
        var resp = ctx.response();
        resp.putHeader("ETag", etag);
        if (cacheControl != null && !cacheControl.isBlank()) {
            resp.putHeader("Cache-Control", cacheControl);
        }
        if (varyHeaders != null && varyHeaders.length > 0) {
            appendVary(ctx, varyHeaders);
        }
        resp.setStatusCode(304).end();
        return true;
    }

    public static void sendBytesWithEtag(
            RoutingContext ctx,
            String contentType,
            byte[] bytes,
            String etag,
            String cacheControl,
            String... varyHeaders) {
        if (ctx == null || ctx.response().ended() || ctx.response().closed()) {
            return;
        }
        byte[] safeBytes = bytes == null ? new byte[0] : bytes;
        String effectiveEtag = (etag == null || etag.isBlank()) ? strongEtagFromBytes(safeBytes) : etag;
        if (sendNotModifiedIfMatches(ctx, effectiveEtag, cacheControl, varyHeaders)) {
            return;
        }
        var resp = ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", contentType)
                .putHeader("ETag", effectiveEtag);
        if (cacheControl != null && !cacheControl.isBlank()) {
            resp.putHeader("Cache-Control", cacheControl);
        }
        if (varyHeaders != null && varyHeaders.length > 0) {
            appendVary(ctx, varyHeaders);
        }
        if (HttpMethod.HEAD.equals(ctx.request().method())) {
            resp.putHeader("Content-Length", String.valueOf(safeBytes.length)).end();
        } else {
            resp.end(Buffer.buffer(safeBytes));
        }
    }

    public static boolean sendPreconditionFailedIfMismatch(
            RoutingContext ctx,
            String currentEtag,
            String resourceDescription) {
        if (matchesIfMatch(ctx, currentEtag)) {
            return false;
        }
        sendPreconditionFailed(ctx, 412, currentEtag,
                "Precondition failed (If-Match mismatch) for " + resourceDescription, null);
        return true;
    }

    public static void sendPreconditionFailed(
            RoutingContext ctx,
            int statusCode,
            String currentEtag,
            String message,
            Map<String, Object> extraDetails) {
        if (ctx == null || ctx.response().ended() || ctx.response().closed()) {
            return;
        }
        if (currentEtag != null && !currentEtag.isBlank()) {
            ctx.response().putHeader("ETag", currentEtag);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message == null || message.isBlank() ? "Precondition Failed" : message);
        body.put("status", statusCode);
        body.put("code", "PRECONDITION_FAILED");
        if (currentEtag != null && !currentEtag.isBlank()) {
            body.put("currentEtag", currentEtag);
        }
        if (extraDetails != null && !extraDetails.isEmpty()) {
            body.putAll(extraDetails);
        }
        JsonSupport.sendJson(ctx, statusCode, body);
    }

    public static List<String> headerValuesIgnoreCase(Map<String, String> headers, String targetName) {
        if (headers == null || headers.isEmpty() || targetName == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(targetName) && entry.getValue() != null) {
                out.add(entry.getValue());
            }
        }
        return out;
    }

    public static String firstHeaderIgnoreCase(Map<String, String> headers, String targetName) {
        if (headers == null || headers.isEmpty() || targetName == null) {
            return null;
        }
        String direct = headers.get(targetName);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(targetName)) {
                return entry.getValue();
            }
        }
        return null;
    }

    public static Map<String, String> copyWithoutHeader(Map<String, String> headers, String headerToOmit) {
        if (headers == null || headers.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().equalsIgnoreCase(headerToOmit)) {
                copy.put(entry.getKey(), entry.getValue());
            }
        }
        return copy;
    }
}
