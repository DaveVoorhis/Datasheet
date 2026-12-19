package org.reldb.datasheet.cell.engine.util;

import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * RFC 3986 path-segment encoding/decoding and outbound URL safety validation.
 */
public final class UrlPathSupport {

    private static final Set<String> BLOCKED_METADATA_HOSTS = Set.of(
            "169.254.169.254",
            "169.254.170.2",
            "metadata.google.internal",
            "metadata.goog",
            "fd00:ec2::254");

    private UrlPathSupport() {
    }

    /**
     * Encodes a single URL path segment per RFC 3986 (spaces as {@code %20}, never {@code +}).
     */
    public static String encodePathSegment(String segment) {
        if (segment == null) {
            return "";
        }
        return URLEncoder.encode(segment, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("%21", "!")
                .replace("%27", "'")
                .replace("%28", "(")
                .replace("%29", ")")
                .replace("%2A", "*")
                .replace("%7E", "~");
    }

    /**
     * Decodes percent-escapes in a single URL path segment without turning {@code +} into space.
     */
    public static String decodePathSegment(String raw) {
        if (raw == null || raw.isEmpty() || raw.indexOf('%') < 0) {
            return raw == null ? "" : raw;
        }
        byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[bytes.length];
        int o = 0;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == '%' && i + 2 < bytes.length) {
                int hi = hexDigit(bytes[i + 1]);
                int lo = hexDigit(bytes[i + 2]);
                if (hi >= 0 && lo >= 0) {
                    out[o++] = (byte) ((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            out[o++] = bytes[i];
        }
        return new String(out, 0, o, StandardCharsets.UTF_8);
    }

    private static int hexDigit(byte b) {
        if (b >= '0' && b <= '9') return b - '0';
        if (b >= 'a' && b <= 'f') return b - 'a' + 10;
        if (b >= 'A' && b <= 'F') return b - 'A' + 10;
        return -1;
    }

    public static boolean isBlockPrivateNetworksEnabled() {
        String env = System.getenv("DATASHEET_BLOCK_PRIVATE_NETWORKS");
        String prop = System.getProperty("datasheet.block.private.networks");
        String val = (env != null && !env.isBlank()) ? env : prop;
        return val != null && Boolean.parseBoolean(val.trim());
    }

    public static URI assertSafeOutboundUrl(String rawUrl) {
        return assertSafeOutboundUrl(rawUrl, isBlockPrivateNetworksEnabled());
    }

    /**
     * Validates that {@code rawUrl} uses {@code http}/{@code https} and does not target
     * cloud instance-metadata endpoints. When {@code blockPrivateNetworks} is {@code true},
     * also blocks loopback, link-local, and RFC 1918 private addresses.
     */
    public static URI assertSafeOutboundUrl(String rawUrl, boolean blockPrivateNetworks) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("Outbound URL must not be blank");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid outbound URL: " + rawUrl, e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("Unsupported outbound URL scheme '" + scheme + "': only http and https are allowed");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Outbound URL must include a host: " + rawUrl);
        }
        String normHost = host.toLowerCase(Locale.ROOT);
        if (normHost.startsWith("[") && normHost.endsWith("]")) {
            normHost = normHost.substring(1, normHost.length() - 1);
        }
        if (BLOCKED_METADATA_HOSTS.contains(normHost)) {
            throw new SecurityException("Blocked outbound request to cloud metadata endpoint: " + host);
        }
        try {
            InetAddress[] addrs = InetAddress.getAllByName(normHost);
            for (InetAddress addr : addrs) {
                String ip = addr.getHostAddress().toLowerCase(Locale.ROOT);
                if (BLOCKED_METADATA_HOSTS.contains(ip)) {
                    throw new SecurityException("Blocked outbound request to cloud metadata IP: " + ip);
                }
                if (blockPrivateNetworks && (addr.isLoopbackAddress()
                        || addr.isLinkLocalAddress()
                        || addr.isSiteLocalAddress()
                        || addr.isAnyLocalAddress())) {
                    throw new SecurityException("Blocked outbound request to private/local address: " + host);
                }
            }
        } catch (UnknownHostException ignored) {
            // Leave DNS resolution failure to HTTP client error reporting when host cannot be resolved.
        }
        return uri;
    }

    public static String formatHttpUrl(String host, int port) {
        String h = (host == null || host.isBlank()) ? "127.0.0.1" : host.trim();
        if (h.contains(":") && !h.startsWith("[")) {
            h = "[" + h + "]";
        }
        return "http://" + h + ":" + port;
    }
}
