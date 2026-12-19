package org.reldb.datasheet.cell.engine.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Character-level SQL read-only guard that skips comments, string literals,
 * quoted identifiers, and PostgreSQL dollar-quoted strings.
 *
 * <p>Blocks stacked statements, {@code PRAGMA}, {@code EXPLAIN ANALYZE}, and
 * any data-modifying or DDL keyword at any parenthesis depth (including
 * PostgreSQL/SQLite data-modifying CTEs).</p>
 */
public final class SqlReadOnlyGuard {

    private static final Set<String> READ_ONLY_LEADING_KEYWORDS = Set.of(
            "SELECT", "WITH", "VALUES", "EXPLAIN", "SHOW", "DESCRIBE", "DESC");

    private static final Set<String> WRITE_OR_DDL_KEYWORDS = Set.of(
            "INSERT", "UPDATE", "DELETE", "MERGE", "UPSERT", "REPLACE",
            "CREATE", "ALTER", "DROP", "TRUNCATE",
            "ATTACH", "DETACH", "VACUUM", "REINDEX", "PRAGMA",
            "GRANT", "REVOKE", "CALL", "EXEC", "EXECUTE",
            "COPY", "LOCK", "UNLOCK", "SET", "RESET", "BEGIN", "COMMIT", "ROLLBACK", "SAVEPOINT");

    private record Token(String text, String upper, boolean isWord) {
    }

    private SqlReadOnlyGuard() {
    }

    public static boolean isReadOnly(String sql) {
        return checkReadOnly(sql) == null;
    }

    public static void assertReadOnly(String sql, String contextMessage) {
        String violation = checkReadOnly(sql);
        if (violation != null) {
            throw new SecurityException((contextMessage == null || contextMessage.isBlank()
                    ? "Read-only SQL policy violation: "
                    : contextMessage + ": ") + violation);
        }
    }

    /**
     * Returns {@code null} when {@code sql} is strictly read-only, or a human-readable violation reason.
     */
    public static String checkReadOnly(String sql) {
        if (sql == null || sql.isBlank()) {
            return "SQL statement must not be blank";
        }
        List<Token> tokens = tokenize(sql);
        if (tokens.isEmpty()) {
            return "SQL statement contains no executable tokens";
        }

        // Reject stacked statements (any token following a semicolon).
        boolean sawSemicolon = false;
        for (Token tok : tokens) {
            if (";".equals(tok.text())) {
                sawSemicolon = true;
            } else if (sawSemicolon) {
                return "Multiple SQL statements are not allowed in read-only mode";
            }
        }

        // Strip trailing semicolon for leading-token analysis.
        List<Token> body = new ArrayList<>(tokens);
        while (!body.isEmpty() && ";".equals(body.getLast().text())) {
            body.removeLast();
        }
        if (body.isEmpty()) {
            return "SQL statement contains no executable tokens";
        }

        // Allow leading parenthesized queries such as (SELECT 1) UNION (SELECT 2)
        int firstIdx = 0;
        while (firstIdx < body.size() && "(".equals(body.get(firstIdx).text())) {
            firstIdx++;
        }
        if (firstIdx >= body.size() || !body.get(firstIdx).isWord()) {
            return "Only read-only SELECT/WITH/VALUES/EXPLAIN queries are allowed";
        }
        String firstUpper = body.get(firstIdx).upper();
        if (!READ_ONLY_LEADING_KEYWORDS.contains(firstUpper)) {
            return "Statement keyword '" + firstUpper + "' is not allowed in read-only mode";
        }

        // EXPLAIN ANALYZE actually executes the wrapped statement (including DML).
        if ("EXPLAIN".equals(firstUpper)) {
            for (int i = firstIdx + 1; i < body.size(); i++) {
                Token t = body.get(i);
                if (t.isWord() && "ANALYZE".equals(t.upper())) {
                    return "EXPLAIN ANALYZE is not allowed in read-only mode";
                }
                if (t.isWord() && "SELECT".equals(t.upper())) {
                    break;
                }
            }
        }

        // Scan every unquoted keyword at any parenthesis depth to block writable CTEs, PRAGMA, DDL, etc.
        // Allow SELECT ... FOR UPDATE only if it isn't preceded by DML? No, FOR UPDATE acquires write locks.
        for (Token tok : body) {
            if (tok.isWord() && WRITE_OR_DDL_KEYWORDS.contains(tok.upper())) {
                return "Keyword '" + tok.upper() + "' is not allowed in read-only mode";
            }
        }
        return null;
    }

    /**
     * Strips SQL comments and returns the first unquoted uppercase keyword, or empty string if none.
     */
    public static String leadingKeyword(String sql) {
        if (sql == null || sql.isBlank()) {
            return "";
        }
        for (Token tok : tokenize(sql)) {
            if ("(".equals(tok.text())) {
                continue;
            }
            if (tok.isWord()) {
                return tok.upper();
            }
            break;
        }
        return "";
    }

    /**
     * Removes SQL line/block comments and replaces quoted string literals with spaces so regex
     * or substring scans will not match text inside comments or literals.
     */
    public static String stripCommentsAndStrings(String sql) {
        if (sql == null || sql.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(sql.length());
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                i = skipLineComment(sql, i + 2);
                out.append(' ');
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i = skipBlockComment(sql, i + 2);
                out.append(' ');
            } else if (c == '\'') {
                i = skipQuoted(sql, i + 1, '\'');
                out.append(" '' ");
            } else if (c == '$') {
                int endTag = matchDollarQuoteTag(sql, i);
                if (endTag > i) {
                    String tag = sql.substring(i, endTag);
                    int close = sql.indexOf(tag, endTag);
                    i = close >= 0 ? close + tag.length() : n;
                    out.append(" '' ");
                } else {
                    out.append(c);
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static List<Token> tokenize(String sql) {
        List<Token> tokens = new ArrayList<>();
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                i = skipLineComment(sql, i + 2);
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i = skipBlockComment(sql, i + 2);
            } else if (c == '\'') {
                i = skipQuoted(sql, i + 1, '\'');
                tokens.add(new Token("''", "''", false));
            } else if (c == '"') {
                int end = skipQuoted(sql, i + 1, '"');
                tokens.add(new Token("\"\"", "\"\"", false));
                i = end;
            } else if (c == '`') {
                int end = skipQuoted(sql, i + 1, '`');
                tokens.add(new Token("``", "``", false));
                i = end;
            } else if (c == '$') {
                int endTag = matchDollarQuoteTag(sql, i);
                if (endTag > i) {
                    String tag = sql.substring(i, endTag);
                    int close = sql.indexOf(tag, endTag);
                    i = close >= 0 ? close + tag.length() : n;
                    tokens.add(new Token("$$", "$$", false));
                } else {
                    tokens.add(new Token("$", "$", false));
                    i++;
                }
            } else if (c == ';' || c == '(' || c == ')') {
                String s = String.valueOf(c);
                tokens.add(new Token(s, s, false));
                i++;
            } else if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < n && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
                    i++;
                }
                String word = sql.substring(start, i);
                tokens.add(new Token(word, word.toUpperCase(Locale.ROOT), true));
            } else {
                tokens.add(new Token(String.valueOf(c), String.valueOf(c), false));
                i++;
            }
        }
        return tokens;
    }

    private static int skipLineComment(String sql, int i) {
        int n = sql.length();
        while (i < n && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
            i++;
        }
        return i;
    }

    private static int skipBlockComment(String sql, int i) {
        int n = sql.length();
        int depth = 1;
        while (i < n && depth > 0) {
            char c = sql.charAt(i);
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                depth++;
                i += 2;
            } else if (c == '*' && i + 1 < n && sql.charAt(i + 1) == '/') {
                depth--;
                i += 2;
            } else {
                i++;
            }
        }
        return i;
    }

    private static int skipQuoted(String sql, int i, char quote) {
        int n = sql.length();
        while (i < n) {
            if (sql.charAt(i) == quote) {
                if (i + 1 < n && sql.charAt(i + 1) == quote) {
                    i += 2;
                } else {
                    return i + 1;
                }
            } else {
                i++;
            }
        }
        return n;
    }

    private static int matchDollarQuoteTag(String sql, int start) {
        int n = sql.length();
        if (start + 1 >= n) return start;
        if (sql.charAt(start + 1) == '$') {
            return start + 2;
        }
        char first = sql.charAt(start + 1);
        if (!(Character.isLetter(first) || first == '_')) {
            return start;
        }
        int i = start + 2;
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '$') {
                return i + 1;
            }
            if (!(Character.isLetterOrDigit(c) || c == '_')) {
                return start;
            }
            i++;
        }
        return start;
    }
}
