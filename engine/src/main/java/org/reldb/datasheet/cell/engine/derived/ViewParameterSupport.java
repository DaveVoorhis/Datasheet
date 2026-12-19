package org.reldb.datasheet.cell.engine.derived;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.cell.sdk.DatasheetType;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Utilities for scanning, validating, coercing, and binding named {@code :paramName} placeholders
 * in parameterized derived Views.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ViewParameterSupport {

    public record CompiledSql(
            String sql,
            Object[] positionalParams,
            Map<String, Object> resolvedValues) {
    }

    public static List<String> extractParameterNames(String sql) {
        if (sql == null || sql.isBlank()) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        Set<String> seenLower = new LinkedHashSet<>();
        scanSql(sql, (name, start, end) -> {
            if (seenLower.add(name.toLowerCase(Locale.ROOT))) {
                names.add(name);
            }
            return null;
        });
        return List.copyOf(names);
    }

    public static List<DerivedDatasourceConfig.ViewParameter> mergeDeclaredAndSqlParameters(
            List<DerivedDatasourceConfig.ViewParameter> declared,
            String sql) {
        List<DerivedDatasourceConfig.ViewParameter> result = new ArrayList<>();
        Set<String> seenLower = new LinkedHashSet<>();
        if (declared != null) {
            for (DerivedDatasourceConfig.ViewParameter p : declared) {
                if (p != null && seenLower.add(p.name().toLowerCase(Locale.ROOT))) {
                    result.add(p);
                }
            }
        }
        for (String sqlParam : extractParameterNames(sql)) {
            if (seenLower.add(sqlParam.toLowerCase(Locale.ROOT))) {
                result.add(new DerivedDatasourceConfig.ViewParameter(
                        sqlParam, DatasheetType.STRING, null, null, Boolean.TRUE, null));
            }
        }
        return List.copyOf(result);
    }

    public static void validateParameterDefinitions(List<DerivedDatasourceConfig.ViewParameter> parameters) {
        if (parameters == null || parameters.isEmpty()) {
            return;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (DerivedDatasourceConfig.ViewParameter p : parameters) {
            if (p == null) {
                throw new IllegalArgumentException("View parameter entry must not be null");
            }
            String key = p.name().toLowerCase(Locale.ROOT);
            if (!seen.add(key)) {
                throw new IllegalArgumentException("Duplicate view parameter name: " + p.name());
            }
            if (p.defaultValue() != null) {
                coerceValue(p, p.defaultValue());
            }
        }
    }

    public static CompiledSql compileSql(
            String viewId,
            String sql,
            List<DerivedDatasourceConfig.ViewParameter> declaredParams,
            Map<String, ?> suppliedValues,
            boolean allowNullForMissing) {
        List<DerivedDatasourceConfig.ViewParameter> effective = mergeDeclaredAndSqlParameters(declaredParams, sql);
        if (effective.isEmpty()) {
            return new CompiledSql(sql, new Object[0], Map.of());
        }

        Map<String, DerivedDatasourceConfig.ViewParameter> byLowerName = new LinkedHashMap<>();
        for (DerivedDatasourceConfig.ViewParameter p : effective) {
            byLowerName.put(p.name().toLowerCase(Locale.ROOT), p);
        }

        Map<String, Object> resolved = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        for (DerivedDatasourceConfig.ViewParameter p : effective) {
            Object raw = lookupSuppliedValue(suppliedValues, p.name());
            boolean hasSupplied = isNonEmpty(raw);
            if (!hasSupplied && p.defaultValue() != null) {
                raw = p.defaultValue();
                hasSupplied = isNonEmpty(raw);
            }
            if (!hasSupplied) {
                if (p.isRequired() && !allowNullForMissing) {
                    missing.add(p.name());
                } else {
                    resolved.put(p.name(), null);
                }
            } else {
                resolved.put(p.name(), coerceValue(p, raw));
            }
        }

        if (!missing.isEmpty()) {
            throw new MissingViewParametersException(viewId, missing, effective);
        }

        List<Object> positional = new ArrayList<>();
        String rewritten = scanSql(sql, (name, start, end) -> {
            DerivedDatasourceConfig.ViewParameter def = byLowerName.get(name.toLowerCase(Locale.ROOT));
            String canonicalName = def != null ? def.name() : name;
            positional.add(resolved.get(canonicalName));
            return "?";
        });

        return new CompiledSql(rewritten, positional.toArray(), resolved);
    }

    public static boolean hasAllRequiredValues(
            DerivedDatasourceConfig cfg,
            Map<String, ?> suppliedValues) {
        if (cfg == null) {
            return true;
        }
        for (DerivedDatasourceConfig.ViewParameter p : cfg.effectiveParameters()) {
            if (!p.isRequired()) {
                continue;
            }
            Object raw = lookupSuppliedValue(suppliedValues, p.name());
            if (!isNonEmpty(raw) && !isNonEmpty(p.defaultValue())) {
                return false;
            }
        }
        return true;
    }

    private static Object lookupSuppliedValue(Map<String, ?> suppliedValues, String paramName) {
        if (suppliedValues == null || suppliedValues.isEmpty() || paramName == null) {
            return null;
        }
        if (suppliedValues.containsKey(paramName)) {
            return suppliedValues.get(paramName);
        }
        String prefixed = "param." + paramName;
        if (suppliedValues.containsKey(prefixed)) {
            return suppliedValues.get(prefixed);
        }
        for (Map.Entry<String, ?> entry : suppliedValues.entrySet()) {
            String k = entry.getKey();
            if (k == null) {
                continue;
            }
            if (k.equalsIgnoreCase(paramName) || k.equalsIgnoreCase(prefixed)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static boolean isNonEmpty(Object raw) {
        if (raw == null) {
            return false;
        }
        if (raw instanceof String s) {
            return !s.isBlank();
        }
        return true;
    }

    public static Object coerceValue(DerivedDatasourceConfig.ViewParameter param, Object raw) {
        if (raw == null) {
            return null;
        }
        DatasheetType type = param.type() != null ? param.type() : DatasheetType.STRING;
        String str = String.valueOf(raw);
        return switch (type) {
            case INTEGER -> {
                if (raw instanceof Integer || raw instanceof Long) {
                    yield ((Number) raw).longValue();
                }
                if (raw instanceof Number n && Math.floor(n.doubleValue()) == n.doubleValue()) {
                    yield n.longValue();
                }
                try {
                    yield Long.parseLong(str.trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException(
                            "Parameter '" + param.name() + "' must be an INTEGER (got '" + str + "')");
                }
            }
            case DECIMAL -> switch (raw) {
                case BigDecimal bd -> bd;
                case Double d -> {
                    if (!Double.isFinite(d)) {
                        throw new IllegalArgumentException(
                                "Parameter '" + param.name() + "' must be a finite DECIMAL number (got '" + str + "')");
                    }
                    yield BigDecimal.valueOf(d);
                }
                case Float f -> {
                    if (!Float.isFinite(f)) {
                        throw new IllegalArgumentException(
                                "Parameter '" + param.name() + "' must be a finite DECIMAL number (got '" + str + "')");
                    }
                    yield BigDecimal.valueOf(f.doubleValue());
                }
                case Number n -> new BigDecimal(n.toString());
                default -> {
                    try {
                        yield new BigDecimal(str.trim());
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException(
                                "Parameter '" + param.name() + "' must be a DECIMAL number (got '" + str + "')");
                    }
                }
            };
            case BOOLEAN -> {
                if (raw instanceof Boolean b) {
                    yield b;
                }
                if (raw instanceof Number n) {
                    yield n.intValue() != 0;
                }
                String lower = str.trim().toLowerCase(Locale.ROOT);
                if ("true".equals(lower) || "1".equals(lower) || "yes".equals(lower)) {
                    yield Boolean.TRUE;
                }
                if ("false".equals(lower) || "0".equals(lower) || "no".equals(lower)) {
                    yield Boolean.FALSE;
                }
                throw new IllegalArgumentException(
                        "Parameter '" + param.name() + "' must be a BOOLEAN (true/false, got '" + str + "')");
            }
            case UUID -> {
                try {
                    yield UUID.fromString(str.trim()).toString().toLowerCase(Locale.ROOT);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(
                            "Parameter '" + param.name() + "' must be a valid UUID (got '" + str + "')");
                }
            }
            default -> str;
        };
    }

    @FunctionalInterface
    public interface ParamVisitor {
        String replace(String name, int start, int end);
    }

    public static String scanSql(String sql, ParamVisitor visitor) {
        return scanSql(sql, visitor, false);
    }

    public static String scanSql(String sql, ParamVisitor visitor, boolean allowDottedNames) {
        int n = sql.length();
        StringBuilder out = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            // Line comment --
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                int nl = sql.indexOf('\n', i + 2);
                int end = nl < 0 ? n : nl + 1;
                out.append(sql, i, end);
                i = end;
                continue;
            }
            // Block comment /* ... */
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                int close = sql.indexOf("*/", i + 2);
                int end = close < 0 ? n : close + 2;
                out.append(sql, i, end);
                i = end;
                continue;
            }
            // Single-quoted string literal '...'
            if (c == '\'') {
                int start = i++;
                while (i < n) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < n && sql.charAt(i + 1) == '\'') {
                            i += 2;
                        } else {
                            i++;
                            break;
                        }
                    } else {
                        i++;
                    }
                }
                out.append(sql, start, i);
                continue;
            }
            // Double-quoted / backtick / bracket identifier
            if (c == '"' || c == '`' || c == '[') {
                char close = c == '[' ? ']' : c;
                int start = i++;
                while (i < n) {
                    if (sql.charAt(i) == close) {
                        if (close == '"' && i + 1 < n && sql.charAt(i + 1) == '"') {
                            i += 2;
                        } else {
                            i++;
                            break;
                        }
                    } else {
                        i++;
                    }
                }
                out.append(sql, start, i);
                continue;
            }
            // PostgreSQL dollar-quoted string literal $$...$$ or $tag$...$tag$
            if (c == '$') {
                String tag = matchDollarTag(sql, i);
                if (tag != null) {
                    int close = sql.indexOf(tag, i + tag.length());
                    int end = close < 0 ? n : close + tag.length();
                    out.append(sql, i, end);
                    i = end;
                    continue;
                }
            }
            // Double colon :: (Postgres cast, etc.)
            if (c == ':' && i + 1 < n && sql.charAt(i + 1) == ':') {
                out.append("::");
                i += 2;
                continue;
            }
            // Named parameter :paramName (optionally :body.field)
            if (c == ':' && i + 1 < n && isIdentStart(sql.charAt(i + 1))) {
                int start = i;
                int j = i + 2;
                while (j < n && (isIdentPart(sql.charAt(j)) || (allowDottedNames && sql.charAt(j) == '.'))) {
                    j++;
                }
                while (allowDottedNames && j > i + 2 && sql.charAt(j - 1) == '.') {
                    j--;
                }
                String name = sql.substring(i + 1, j);
                String rep = visitor.replace(name, start, j);
                out.append(rep != null ? rep : sql.substring(start, j));
                i = j;
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static String matchDollarTag(String sql, int start) {
        int end = start + 1;
        while (end < sql.length()) {
            char ch = sql.charAt(end);
            if (ch == '$') {
                return sql.substring(start, end + 1);
            }
            if (!Character.isLetterOrDigit(ch) && ch != '_') {
                return null;
            }
            end++;
        }
        return null;
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }
}
