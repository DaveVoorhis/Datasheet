package org.reldb.datasheet.cell.engine.util;

import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Thread-safe bounded LRU cache mapping request keys to HTTP {@code ETag}s and cached response bodies.
 */
public final class HttpEtagCache {

    public record CachedEntry(
            String etag,
            String body,
            Map<String, String> headers,
            long storedAtMillis) {
    }

    private final int maxEntries;
    private final int maxBodyChars;
    private final LinkedHashMap<String, CachedEntry> entries;

    public HttpEtagCache(int maxEntries, int maxBodyChars) {
        this.maxEntries = Math.max(1, maxEntries);
        this.maxBodyChars = Math.max(0, maxBodyChars);
        this.entries = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CachedEntry> eldest) {
                return size() > HttpEtagCache.this.maxEntries;
            }
        };
    }

    public synchronized CachedEntry get(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        return entries.get(key);
    }

    public synchronized void put(String key, String etag, String body, Map<String, String> headers) {
        if (key == null || key.isBlank() || etag == null || etag.isBlank() || body == null) {
            return;
        }
        if (body.length() > maxBodyChars) {
            return;
        }
        String cacheControl = findCacheControlHeader(headers);
        if (containsNoStore(cacheControl)) {
            return;
        }
        Map<String, String> safeHeaders = (headers == null || headers.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
        entries.put(key, new CachedEntry(etag.trim(), body, safeHeaders, System.currentTimeMillis()));
    }

    public synchronized void putIfNotNoStore(String key, HttpHeaders responseHeaders, String body) {
        if (responseHeaders == null || isNoStore(responseHeaders)) {
            return;
        }
        String etag = responseHeaders.firstValue("ETag").orElse(null);
        if (etag == null || etag.isBlank()) {
            return;
        }
        put(key, etag, body, extractSafeHeaders(responseHeaders));
    }

    public synchronized void invalidateByPrefix(String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return;
        }
        entries.keySet().removeIf(k -> k.startsWith(prefix));
    }

    public synchronized void clear() {
        entries.clear();
    }

    public synchronized int size() {
        return entries.size();
    }

    public static String sha256Short(String value) {
        if (value == null || value.isEmpty()) {
            return "anon";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (Exception e) {
            return Integer.toHexString(value.hashCode());
        }
    }

    public static Map<String, String> extractSafeHeaders(HttpHeaders headers) {
        if (headers == null) {
            return Collections.emptyMap();
        }
        Map<String, List<String>> map = headers.map();
        if (map.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : map.entrySet()) {
            String name = entry.getKey();
            if (name == null || name.isBlank() || name.startsWith(":")
                    || "set-cookie".equalsIgnoreCase(name)) {
                continue;
            }
            List<String> values = entry.getValue();
            if (values != null && !values.isEmpty()) {
                out.put(canonicalHeaderName(name), String.join(", ", values));
            }
        }
        return out;
    }

    public static boolean isNoStore(HttpHeaders headers) {
        if (headers == null) {
            return false;
        }
        for (String val : headers.allValues("Cache-Control")) {
            if (containsNoStore(val)) {
                return true;
            }
        }
        return false;
    }

    public static boolean containsNoStore(String cacheControl) {
        if (cacheControl == null || cacheControl.isBlank()) {
            return false;
        }
        for (String directive : cacheControl.split(",")) {
            String d = directive.trim().toLowerCase(Locale.ROOT);
            if ("no-store".equals(d) || d.startsWith("no-store=")) {
                return true;
            }
        }
        return false;
    }

    private static String findCacheControlHeader(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase("Cache-Control")) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static String canonicalHeaderName(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "etag" -> "ETag";
            case "cache-control" -> "Cache-Control";
            case "content-type" -> "Content-Type";
            case "content-length" -> "Content-Length";
            case "content-disposition" -> "Content-Disposition";
            case "vary" -> "Vary";
            case "last-modified" -> "Last-Modified";
            case "location" -> "Location";
            case "www-authenticate" -> "WWW-Authenticate";
            default -> raw;
        };
    }
}
