package org.reldb.datasheet.cell.engine.config;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves {@code ${ENV_VAR}} and {@code ${ENV_VAR:default}} placeholders against
 * process environment variables (falling back to JVM system properties).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class EnvPlaceholderResolver {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_.-]*)(?::([^}]*))?}");

    public static String resolve(String raw) {
        if (raw == null || !raw.contains("${")) {
            return raw;
        }
        Matcher matcher = PLACEHOLDER.matcher(raw);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            String defaultVal = matcher.group(2);
            String value = lookup(key);
            if (value == null) {
                if (defaultVal != null) {
                    value = defaultVal;
                } else {
                    throw new IllegalStateException("Unresolved environment variable placeholder: ${" + key + "}");
                }
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String lookup(String key) {
        String env = System.getenv(key);
        if (env != null) {
            return env;
        }
        return System.getProperty(key);
    }
}
