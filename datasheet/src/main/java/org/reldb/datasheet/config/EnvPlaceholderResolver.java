package org.reldb.datasheet.config;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves {@code ${ENV_VAR}} and {@code ${ENV_VAR:default}} placeholders against
 * process environment variables (falling back to JVM system properties).
 *
 * <p>When resolving for a specific datasource ID via {@link #resolveForDatasource(String, String)},
 * datasource-scoped variables {@code ${DATASOURCE_ID_ENV_VAR}} are checked before unscoped
 * {@code ${ENV_VAR}} variables (with non-alphanumeric characters in the datasource ID converted
 * to underscores and uppercased, e.g., {@code analytics-pg} + {@code ${DB_PASSWORD}} checks
 * {@code ANALYTICS_PG_DB_PASSWORD} before {@code DB_PASSWORD}).</p>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class EnvPlaceholderResolver {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_.-]*)(?::([^}]*))?}");
    private static final Set<String> BLOCKED_INTERNAL_SECRETS = Set.of(
            "DATASHEET_JWT_SECRET",
            "DATASHEET_JWT_PUBLIC_KEY",
            "DATASHEET_JWT_PUBLIC_KEY_FILE",
            "DATASHEET_JWKS_JSON",
            "DATASHEET_JWKS_FILE",
            "DATASHEET_WORKER_SECRET",
            "DATASHEET_AUTH_TOKEN",
            "DATASHEET_IAM_DB_PASSWORD",
            "DATASHEET_IAM_SESSION_SECRET",
            "DATASHEET_IAM_ENCRYPTION_KEY",
            "DATASHEET.JWT.SECRET",
            "DATASHEET.JWT.PUBLIC.KEY",
            "DATASHEET.JWT.PUBLIC.KEY.FILE",
            "DATASHEET.JWKS.JSON",
            "DATASHEET.JWKS.FILE",
            "DATASHEET.WORKER.SECRET",
            "DATASHEET.AUTH.TOKEN",
            "DATASHEET.IAM.DB.PASSWORD",
            "DATASHEET.IAM.SESSION.SECRET",
            "DATASHEET.IAM.ENCRYPTION.KEY");

    public static String resolve(String raw) {
        return resolveForDatasource(null, raw);
    }

    public static String resolveForDatasource(String datasourceId, String raw) {
        if (raw == null || !raw.contains("${")) {
            return raw;
        }
        String prefix = normalizeEnvPrefix(datasourceId);
        String rawTrimmedId = datasourceId == null ? "" : datasourceId.trim();

        Matcher matcher = PLACEHOLDER.matcher(raw);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            String defaultVal = matcher.group(2);
            if (isBlockedSecret(key)) {
                throw new SecurityException("Referencing internal engine secret '${" + key + "}' is not permitted");
            }
            String value = lookupForDatasource(prefix, rawTrimmedId, key);
            if (value == null) {
                if (defaultVal != null) {
                    value = defaultVal;
                } else {
                    String scopedHint = (!prefix.isEmpty() && !key.toUpperCase(Locale.ROOT).startsWith(prefix + "_"))
                            ? " (checked " + prefix + "_" + key + " and " + key + ")"
                            : "";
                    throw new IllegalStateException("Unresolved environment variable placeholder: ${" + key + "}" + scopedHint);
                }
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    public static String normalizeEnvPrefix(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            return "";
        }
        String norm = datasourceId.trim().replaceAll("[^A-Za-z0-9]+", "_");
        norm = norm.replaceAll("^_+|_+$", "");
        return norm.toUpperCase(Locale.ROOT);
    }

    private static String lookupForDatasource(String prefix, String rawTrimmedId, String key) {
        if (!prefix.isEmpty() && !key.toUpperCase(Locale.ROOT).startsWith(prefix + "_")) {
            String scopedExact = lookup(prefix + "_" + key);
            if (scopedExact != null) {
                return scopedExact;
            }
            String scopedUpper = lookup(prefix + "_" + key.toUpperCase(Locale.ROOT));
            if (scopedUpper != null) {
                return scopedUpper;
            }
            if (!rawTrimmedId.isEmpty()) {
                String rawScoped = lookup(rawTrimmedId + "_" + key);
                if (rawScoped != null) {
                    return rawScoped;
                }
            }
        }
        return lookup(key);
    }

    private static boolean isBlockedSecret(String key) {
        if (key == null) {
            return false;
        }
        return BLOCKED_INTERNAL_SECRETS.contains(key.trim().toUpperCase(Locale.ROOT));
    }

    private static String lookup(String key) {
        String env = System.getenv(key);
        if (env != null) {
            return env;
        }
        return System.getProperty(key);
    }
}
