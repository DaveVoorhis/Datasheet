package org.reldb.datasheet.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.store.DatasheetManifest;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Redacts secrets, credentials, tokens, and URL passwords from MCP audit payloads and messages
 * before persistence in {@code mcp_audit_log}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class McpAuditRedactor {

    public static final int MAX_ARGUMENTS_LENGTH = 4096;
    public static final int MAX_MESSAGE_LENGTH = 2048;
    public static final String TRUNCATED_SUFFIX = "...[truncated]";
    private static final String REDACTED = "***";

    private static final Set<String> SENSITIVE_KEY_TOKENS = Set.of(
            "password", "passwd", "pwd", "secret", "token", "apikey", "api_key", "api-key",
            "authorization", "authheader", "auth_header", "cookie", "set-cookie", "credential",
            "credentials", "privatekey", "private_key", "clientsecret", "client_secret",
            "access_token", "refresh_token", "id_token", "passphrase", "x-api-key", "bearer");

    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._~+/=-]+");
    private static final Pattern BASIC_PATTERN =
            Pattern.compile("(?i)(\\bBasic\\s+)[A-Za-z0-9._~+/=-]{4,}");
    private static final Pattern JWT_PATTERN =
            Pattern.compile("\\beyJ[A-Za-z0-9_-]{6,}\\.[A-Za-z0-9_-]{6,}\\.[A-Za-z0-9_-]{6,}\\b");
    private static final Pattern DSAT_PATTERN =
            Pattern.compile("\\bdsat_[A-Za-z0-9_-]+");
    private static final Pattern URL_QUERY_SECRET_PATTERN =
            Pattern.compile("(?i)([?&;#](?:[A-Za-z0-9._-]*?(?:token|secret)|password|passwd|pwd|pass|api[_-]?key|apikey)=)([^&;#\\s\"',}]+)");
    private static final Pattern INLINE_AUTH_PATTERN =
            Pattern.compile("(?i)(\\b(?:authorization|x-api-key|api[_-]?key|password|passwd|pwd|client_secret|access_token|refresh_token|id_token|token|secret)\\b[\"'\\s]*[:=][\"'\\s]*)(?:(?:Bearer|Basic)\\s+)?([^\\s\"',;}&#]+)");

    public static String redactArguments(JsonNode args) {
        if (args == null || args.isNull()) {
            return "{}";
        }
        try {
            JsonNode sanitized = redactNode(args);
            String json = JsonSupport.MAPPER.writeValueAsString(sanitized);
            return capLength(scrubString(json), MAX_ARGUMENTS_LENGTH);
        } catch (Exception e) {
            return capLength(scrubString(args.toString()), MAX_ARGUMENTS_LENGTH);
        }
    }

    public static String redactMessage(String message) {
        if (message == null || message.isBlank()) {
            return null;
        }
        return capLength(scrubString(message), MAX_MESSAGE_LENGTH);
    }

    public static String redactUri(String uri) {
        if (uri == null || uri.isBlank()) {
            return null;
        }
        return capLength(scrubString(uri), 1024);
    }

    static JsonNode redactNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return node;
        }
        if (node.isObject()) {
            ObjectNode out = JsonSupport.MAPPER.createObjectNode();
            for (Map.Entry<String, JsonNode> entry : node.properties()) {
                String key = entry.getKey();
                if (isSensitiveKey(key)) {
                    out.put(key, REDACTED);
                } else {
                    out.set(key, redactNode(entry.getValue()));
                }
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = JsonSupport.MAPPER.createArrayNode();
            for (JsonNode item : node) {
                out.add(redactNode(item));
            }
            return out;
        }
        if (node.isTextual()) {
            return TextNode.valueOf(scrubString(node.asText()));
        }
        return node;
    }

    static boolean isSensitiveKey(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String lower = key.trim().toLowerCase(Locale.ROOT);
        if (SENSITIVE_KEY_TOKENS.contains(lower)) {
            return true;
        }
        String compact = lower.replace("-", "").replace("_", "");
        return compact.contains("password")
                || compact.contains("passwd")
                || compact.contains("secret")
                || compact.contains("apikey")
                || compact.contains("accesstoken")
                || compact.contains("refreshtoken")
                || compact.contains("idtoken")
                || compact.contains("authtoken")
                || compact.contains("authheader")
                || compact.contains("authorization")
                || compact.contains("privatekey")
                || compact.contains("passphrase")
                || compact.contains("cookie")
                || compact.contains("credential")
                || compact.endsWith("token")
                || compact.endsWith("pwd");
    }

    public static String scrubString(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String out = DatasheetManifest.redactUrlSecrets(raw);
        out = URL_QUERY_SECRET_PATTERN.matcher(out).replaceAll("$1" + REDACTED);
        out = BEARER_PATTERN.matcher(out).replaceAll("$1" + REDACTED);
        out = BASIC_PATTERN.matcher(out).replaceAll("$1" + REDACTED);
        out = JWT_PATTERN.matcher(out).replaceAll(REDACTED);
        out = DSAT_PATTERN.matcher(out).replaceAll("dsat_" + REDACTED);
        out = INLINE_AUTH_PATTERN.matcher(out).replaceAll("$1" + REDACTED);
        return out;
    }

    private static String capLength(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        int keep = Math.max(0, maxLen - TRUNCATED_SUFFIX.length());
        return value.substring(0, keep) + TRUNCATED_SUFFIX;
    }
}
