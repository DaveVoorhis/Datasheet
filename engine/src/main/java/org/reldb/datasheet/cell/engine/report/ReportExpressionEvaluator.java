package org.reldb.datasheet.cell.engine.report;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.cell.engine.form.FormPredicateEvaluator;
import org.reldb.datasheet.cell.engine.util.HtmlXmlEscaper;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Safe zero-eval expression evaluation, predicate filtering, statistical aggregation,
 * value formatting, template token interpolation, and XSS-safe Markdown conversion
 * for Datasheet summary reports.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReportExpressionEvaluator {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("\\{\\{\\s*([^}]+?)\\s*}}");
    private static final Pattern AGG_PATTERN = Pattern.compile("^agg:([A-Za-z_]+)\\(([^)]*)\\)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern INLINE_CODE_PATTERN = Pattern.compile("`([^`]+)`");
    private static final ThreadLocal<Map<String, DecimalFormat>> DECIMAL_FORMAT_CACHE =
            ThreadLocal.withInitial(java.util.HashMap::new);

    private static DecimalFormat decimalFormat(String pattern) {
        return DECIMAL_FORMAT_CACHE.get().computeIfAbsent(
                pattern, p -> new DecimalFormat(p, DecimalFormatSymbols.getInstance(Locale.US)));
    }

    /**
     * Structured Markdown block parsed from narrative rich text (used by Word/DOCX/MHTML exporters).
     */
    public record MarkdownBlock(String kind, int level, String text) {
    }

    public static Object evaluateExpression(String expression, Map<String, Object> row, Map<String, String> params) {
        if (expression == null || expression.isBlank()) {
            return null;
        }
        FormPredicateEvaluator.CompiledPredicate compiled = FormPredicateEvaluator.parse(expression);
        return compiled.evaluate(row == null ? Map.of() : row, params == null ? Map.of() : params);
    }

    public static Object resolveFieldValue(Map<String, ?> row, String fieldName) {
        if (row == null || fieldName == null || fieldName.isBlank()) {
            return null;
        }
        if (row.containsKey(fieldName)) {
            return row.get(fieldName);
        }
        for (Map.Entry<String, ?> entry : row.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(fieldName)) {
                return entry.getValue();
            }
        }
        return null;
    }

    public static BigDecimal toNumericOrNull(Object raw) {
        if (raw == null || raw instanceof Boolean) {
            return null;
        }
        if (raw instanceof BigDecimal bd) {
            return bd;
        }
        if (raw instanceof Integer || raw instanceof Long || raw instanceof Short || raw instanceof Byte) {
            return BigDecimal.valueOf(((Number) raw).longValue());
        }
        if (raw instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? BigDecimal.valueOf(d) : null;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static Object computeAggregate(
            List<Map<String, Object>> rows,
            String fieldName,
            ReportAggregateType aggregateType) {
        ReportAggregateType type = aggregateType == null ? ReportAggregateType.NONE : aggregateType;
        if (type == ReportAggregateType.NONE) {
            return null;
        }
        List<Map<String, Object>> safeRows = rows == null ? List.of() : rows;
        if (type == ReportAggregateType.COUNT) {
            if (fieldName == null || fieldName.isBlank()) {
                return (long) safeRows.size();
            }
            long count = 0;
            for (Map<String, Object> row : safeRows) {
                Object val = resolveFieldValue(row, fieldName);
                if (val != null && !(val instanceof String s && s.isBlank())) {
                    count++;
                }
            }
            return count;
        }
        if (type == ReportAggregateType.DISTINCT_COUNT) {
            if (fieldName == null || fieldName.isBlank()) {
                return 0L;
            }
            Set<String> seen = new LinkedHashSet<>();
            for (Map<String, Object> row : safeRows) {
                Object val = resolveFieldValue(row, fieldName);
                if (val != null) {
                    String s = String.valueOf(val).trim();
                    if (!s.isEmpty()) {
                        seen.add(s);
                    }
                }
            }
            return (long) seen.size();
        }
        if (fieldName == null || fieldName.isBlank()) {
            return (type == ReportAggregateType.SUM) ? BigDecimal.ZERO : null;
        }
        List<BigDecimal> numbers = new ArrayList<>();
        for (Map<String, Object> row : safeRows) {
            BigDecimal bd = toNumericOrNull(resolveFieldValue(row, fieldName));
            if (bd != null) {
                numbers.add(bd);
            }
        }
        if (numbers.isEmpty()) {
            return (type == ReportAggregateType.SUM) ? BigDecimal.ZERO : null;
        }
        return switch (type) {
            case SUM -> numbers.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            case AVG -> {
                BigDecimal sum = numbers.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
                yield sum.divide(BigDecimal.valueOf(numbers.size()), 6, RoundingMode.HALF_UP).stripTrailingZeros();
            }
            case MIN -> Collections.min(numbers);
            case MAX -> Collections.max(numbers);
            case MEDIAN -> {
                List<BigDecimal> sorted = new ArrayList<>(numbers);
                Collections.sort(sorted);
                int n = sorted.size();
                if (n % 2 == 1) {
                    yield sorted.get(n / 2);
                }
                BigDecimal a = sorted.get((n / 2) - 1);
                BigDecimal b = sorted.get(n / 2);
                yield a.add(b).divide(BigDecimal.valueOf(2), 6, RoundingMode.HALF_UP).stripTrailingZeros();
            }
            case STDDEV -> {
                if (numbers.size() <= 1) {
                    yield BigDecimal.ZERO;
                }
                BigDecimal mean = numbers.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                        .divide(BigDecimal.valueOf(numbers.size()), MathContext.DECIMAL128);
                BigDecimal sqSum = BigDecimal.ZERO;
                for (BigDecimal num : numbers) {
                    BigDecimal diff = num.subtract(mean, MathContext.DECIMAL128);
                    sqSum = sqSum.add(diff.multiply(diff, MathContext.DECIMAL128), MathContext.DECIMAL128);
                }
                BigDecimal variance = sqSum.divide(BigDecimal.valueOf(numbers.size()), MathContext.DECIMAL128);
                BigDecimal stddev = variance.sqrt(MathContext.DECIMAL128);
                yield stddev.setScale(6, RoundingMode.HALF_UP).stripTrailingZeros();
            }
            default -> null;
        };
    }

    public static String formatValue(
            Object value,
            ReportValueFormat format,
            String currencySymbol,
            Integer decimals) {
        if (value == null) {
            return "";
        }
        ReportValueFormat effective = format == null ? ReportValueFormat.AUTO : format;
        if (effective == ReportValueFormat.AUTO) {
            if (value instanceof Boolean) {
                effective = ReportValueFormat.BOOLEAN;
            } else if (value instanceof Integer || value instanceof Long) {
                effective = ReportValueFormat.INTEGER;
            } else if (value instanceof Number) {
                effective = ReportValueFormat.DECIMAL;
            } else {
                effective = ReportValueFormat.TEXT;
            }
        }
        String symbol = (currencySymbol == null || currencySymbol.isBlank()) ? "$" : currencySymbol;
        return switch (effective) {
            case INTEGER -> {
                BigDecimal bd = toNumericOrNull(value);
                if (bd == null) {
                    yield String.valueOf(value);
                }
                yield decimalFormat("#,##0").format(bd.setScale(0, RoundingMode.HALF_UP));
            }
            case DECIMAL -> {
                BigDecimal bd = toNumericOrNull(value);
                if (bd == null) {
                    yield String.valueOf(value);
                }
                int scale = decimals == null ? 2 : Math.clamp(decimals, 0, 12);
                String pattern = scale <= 0 ? "#,##0" : "#,##0." + "0".repeat(scale);
                yield decimalFormat(pattern).format(bd.setScale(scale, RoundingMode.HALF_UP));
            }
            case CURRENCY -> {
                BigDecimal bd = toNumericOrNull(value);
                if (bd == null) {
                    yield String.valueOf(value);
                }
                int scale = decimals == null ? 2 : Math.clamp(decimals, 0, 12);
                String pattern = scale <= 0 ? "#,##0" : "#,##0." + "0".repeat(scale);
                BigDecimal rounded = bd.setScale(scale, RoundingMode.HALF_UP);
                yield rounded.signum() < 0
                        ? "-" + symbol + decimalFormat(pattern).format(rounded.abs())
                        : symbol + decimalFormat(pattern).format(rounded);
            }
            case PERCENT -> {
                BigDecimal bd = toNumericOrNull(value);
                if (bd == null) {
                    yield String.valueOf(value);
                }
                int scale = decimals == null ? 1 : Math.clamp(decimals, 0, 12);
                String pattern = scale <= 0 ? "#,##0" : "#,##0." + "0".repeat(scale);
                yield decimalFormat(pattern).format(bd.setScale(scale, RoundingMode.HALF_UP)) + "%";
            }
            case BOOLEAN -> {
                if (value instanceof Boolean b) {
                    yield b ? "Yes" : "No";
                }
                String s = String.valueOf(value).trim();
                if ("1".equals(s) || "true".equalsIgnoreCase(s)) {
                    yield "Yes";
                }
                if ("0".equals(s) || "false".equalsIgnoreCase(s)) {
                    yield "No";
                }
                yield s;
            }
            case DATE -> {
                String text = String.valueOf(value).trim();
                if (text.length() >= 10 && text.charAt(4) == '-' && text.charAt(7) == '-') {
                    yield text.substring(0, 10);
                }
                yield text;
            }
            case TIMESTAMP -> {
                String text = String.valueOf(value).trim();
                try {
                    Instant inst = Instant.parse(text);
                    yield DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'")
                            .withZone(ZoneOffset.UTC)
                            .format(inst);
                } catch (Exception ignored) {
                    yield text;
                }
            }
            default -> String.valueOf(value);
        };
    }

    public static String interpolate(
            String template,
            ReportDefinition report,
            Map<String, String> viewParams,
            List<Map<String, Object>> scopeRows,
            Map<String, String> extras,
            Instant generatedAt) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        Matcher matcher = TOKEN_PATTERN.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String token = matcher.group(1).trim();
            String replacement = resolveTemplateToken(token, report, viewParams, scopeRows, extras, generatedAt);
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String resolveTemplateToken(
            String token,
            ReportDefinition report,
            Map<String, String> viewParams,
            List<Map<String, Object>> scopeRows,
            Map<String, String> extras,
            Instant generatedAt) {
        String lower = token.toLowerCase(Locale.ROOT);
        if ("page".equals(lower) || "pages".equals(lower)) {
            return "{{" + lower + "}}";
        }
        if (extras != null && extras.containsKey(token)) {
            return extras.get(token);
        }
        if (extras != null && extras.containsKey(lower)) {
            return extras.get(lower);
        }
        if (report != null) {
            switch (lower) {
                case "report.id" -> { return report.id(); }
                case "report.title" -> { return report.title(); }
                case "report.subtitle" -> { return report.subtitle() == null ? "" : report.subtitle(); }
                case "report.description" -> { return report.description() == null ? "" : report.description(); }
                case "datasource" -> { return report.datasourceId() == null ? "" : report.datasourceId(); }
                case "table" -> { return report.tableName() == null ? "" : report.tableName(); }
                default -> { }
            }
        }
        Instant ts = generatedAt == null ? Instant.now() : generatedAt;
        switch (lower) {
            case "date" -> { return LocalDate.ofInstant(ts, ZoneOffset.UTC).toString(); }
            case "datetime" -> {
                return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'")
                        .withZone(ZoneOffset.UTC)
                        .format(ts);
            }
            case "rowcount" -> { return String.valueOf(scopeRows == null ? 0 : scopeRows.size()); }
            default -> { }
        }
        if (lower.startsWith("param.") && viewParams != null) {
            String key = token.substring(6).trim();
            for (Map.Entry<String, String> e : viewParams.entrySet()) {
                if (e.getKey().equalsIgnoreCase(key)) {
                    return e.getValue() == null ? "" : e.getValue();
                }
            }
            return "";
        }
        Matcher aggMatcher = AGG_PATTERN.matcher(token);
        if (aggMatcher.matches()) {
            String fnName = aggMatcher.group(1).trim().toUpperCase(Locale.ROOT);
            String field = aggMatcher.group(2).trim();
            try {
                ReportAggregateType agg = ReportAggregateType.valueOf(fnName);
                Object result = computeAggregate(scopeRows, field.isEmpty() ? null : field, agg);
                return formatValue(result, ReportValueFormat.AUTO, "$", 2);
            } catch (IllegalArgumentException ignored) {
                return "";
            }
        }
        return "";
    }

    public static List<MarkdownBlock> parseMarkdownBlocks(String markdown) {
        if (markdown == null || markdown.isBlank()) {
            return List.of();
        }
        List<MarkdownBlock> blocks = new ArrayList<>();
        String[] lines = markdown.replace("\r\n", "\n").split("\n");
        StringBuilder paragraph = new StringBuilder();
        for (String rawLine : lines) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) {
                flushParagraph(paragraph, blocks);
                continue;
            }
            if (trimmed.equals("---") || trimmed.equals("***")) {
                flushParagraph(paragraph, blocks);
                blocks.add(new MarkdownBlock("hr", 0, ""));
                continue;
            }
            if (trimmed.startsWith("### ")) {
                flushParagraph(paragraph, blocks);
                blocks.add(new MarkdownBlock("heading", 3, trimmed.substring(4).trim()));
                continue;
            }
            if (trimmed.startsWith("## ")) {
                flushParagraph(paragraph, blocks);
                blocks.add(new MarkdownBlock("heading", 2, trimmed.substring(3).trim()));
                continue;
            }
            if (trimmed.startsWith("# ")) {
                flushParagraph(paragraph, blocks);
                blocks.add(new MarkdownBlock("heading", 1, trimmed.substring(2).trim()));
                continue;
            }
            if (trimmed.startsWith("> ")) {
                flushParagraph(paragraph, blocks);
                blocks.add(new MarkdownBlock("quote", 0, trimmed.substring(2).trim()));
                continue;
            }
            if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                flushParagraph(paragraph, blocks);
                blocks.add(new MarkdownBlock("bullet", 0, trimmed.substring(2).trim()));
                continue;
            }
            if (trimmed.matches("^\\d+\\.\\s+.*")) {
                flushParagraph(paragraph, blocks);
                blocks.add(new MarkdownBlock("numbered", 0, trimmed.replaceFirst("^\\d+\\.\\s+", "")));
                continue;
            }
            if (!paragraph.isEmpty()) {
                paragraph.append(' ');
            }
            paragraph.append(trimmed);
        }
        flushParagraph(paragraph, blocks);
        return blocks;
    }

    private static void flushParagraph(StringBuilder paragraph, List<MarkdownBlock> blocks) {
        if (!paragraph.isEmpty()) {
            blocks.add(new MarkdownBlock("paragraph", 0, paragraph.toString()));
            paragraph.setLength(0);
        }
    }

    public static String markdownToHtml(String markdown) {
        List<MarkdownBlock> blocks = parseMarkdownBlocks(markdown);
        if (blocks.isEmpty()) {
            return "";
        }
        StringBuilder html = new StringBuilder();
        boolean inUl = false;
        boolean inOl = false;
        for (MarkdownBlock b : blocks) {
            if (!"bullet".equals(b.kind()) && inUl) {
                html.append("</ul>");
                inUl = false;
            }
            if (!"numbered".equals(b.kind()) && inOl) {
                html.append("</ol>");
                inOl = false;
            }
            switch (b.kind()) {
                case "hr" -> html.append("<hr class=\"rpt-md-hr\"/>");
                case "heading" -> {
                    int lvl = Math.clamp(b.level(), 1, 3);
                    html.append("<h").append(lvl + 2).append(" class=\"rpt-md-h").append(lvl).append("\">")
                            .append(formatInlineMarkdownHtml(b.text()))
                            .append("</h").append(lvl + 2).append('>');
                }
                case "quote" -> html.append("<blockquote class=\"rpt-md-quote\">")
                        .append(formatInlineMarkdownHtml(b.text()))
                        .append("</blockquote>");
                case "bullet" -> {
                    if (!inUl) {
                        html.append("<ul class=\"rpt-md-list\">");
                        inUl = true;
                    }
                    html.append("<li>").append(formatInlineMarkdownHtml(b.text())).append("</li>");
                }
                case "numbered" -> {
                    if (!inOl) {
                        html.append("<ol class=\"rpt-md-list\">");
                        inOl = true;
                    }
                    html.append("<li>").append(formatInlineMarkdownHtml(b.text())).append("</li>");
                }
                default -> html.append("<p class=\"rpt-md-p\">")
                        .append(formatInlineMarkdownHtml(b.text()))
                        .append("</p>");
            }
        }
        if (inUl) html.append("</ul>");
        if (inOl) html.append("</ol>");
        return html.toString();
    }

    public static String escapeHtml(String raw) {
        return HtmlXmlEscaper.escapeHtml(raw);
    }

    private static String formatInlineMarkdownHtml(String raw) {
        String escaped = escapeHtml(raw);
        List<String> codeSpans = new ArrayList<>();
        Matcher codeMatcher = INLINE_CODE_PATTERN.matcher(escaped);
        StringBuilder protectedBuf = new StringBuilder();
        while (codeMatcher.find()) {
            String placeholder = "\0CODE" + codeSpans.size() + "\0";
            codeSpans.add("<code>" + codeMatcher.group(1) + "</code>");
            codeMatcher.appendReplacement(protectedBuf, Matcher.quoteReplacement(placeholder));
        }
        codeMatcher.appendTail(protectedBuf);
        String processed = protectedBuf.toString();
        processed = processed.replaceAll("\\*\\*([^*]+)\\*\\*", "<strong>$1</strong>");
        processed = processed.replaceAll("\\*([^*]+)\\*", "<em>$1</em>");
        for (int i = 0; i < codeSpans.size(); i++) {
            processed = processed.replace("\0CODE" + i + "\0", codeSpans.get(i));
        }
        return processed;
    }
}
