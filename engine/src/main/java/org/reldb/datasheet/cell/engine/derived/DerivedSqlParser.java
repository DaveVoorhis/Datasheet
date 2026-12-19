package org.reldb.datasheet.cell.engine.derived;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight recursive-descent parser for read-only SQLite / ANSI SQL {@code SELECT},
 * {@code WITH}, and set-operation ({@code UNION}, {@code INTERSECT}, {@code EXCEPT}) queries.
 *
 * <p>Used by {@link DerivedDefinitionTranslator} to translate SQL derivations into
 * relational operator graphs and Query-by-Example specifications.</p>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DerivedSqlParser {

    public sealed interface QueryNode permits SelectQuery, SetOpQuery, WithQuery {}

    public record WithQuery(boolean recursive, List<CteDef> ctes, QueryNode body) implements QueryNode {}

    public record CteDef(String name, List<String> columnNames, QueryNode query) {}

    public enum SetOp { UNION, INTERSECT, EXCEPT }

    public record SetOpQuery(
            QueryNode left,
            SetOp op,
            boolean all,
            QueryNode right,
            List<OrderItem> orderBy,
            Integer limit,
            Integer offset) implements QueryNode {}

    public record SelectQuery(
            boolean distinct,
            List<SelectItem> items,
            List<TableRef> from,
            List<JoinRef> joins,
            String whereSql,
            List<String> groupBy,
            String havingSql,
            List<OrderItem> orderBy,
            Integer limit,
            Integer offset) implements QueryNode {}

    public record SelectItem(String exprSql, String alias, boolean wildcard, String wildcardQualifier) {}

    public record TableRef(String tableName, QueryNode subquery, String alias) {}

    public enum JoinKind { NATURAL, INNER, LEFT, RIGHT, FULL, CROSS }

    public record JoinRef(JoinKind kind, TableRef table, String onSql, List<String> usingCols) {}

    public record OrderItem(String exprSql, String direction) {}

    public static QueryNode parse(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL query must not be blank");
        }
        List<Token> tokens = tokenize(sql);
        if (tokens.isEmpty()) {
            throw new IllegalArgumentException("SQL query contains no statements");
        }
        Parser p = new Parser(tokens, sql);
        QueryNode node = p.parseQuery();
        if (p.peek().type() == TokenType.SEMICOLON) {
            p.advance();
        }
        if (p.peek().type() != TokenType.EOF) {
            throw new IllegalArgumentException("Unexpected trailing SQL token near '" + p.peek().text() + "'");
        }
        return node;
    }

    /**
     * Splits a boolean expression on top-level {@code AND} operators (respecting parentheses and quotes).
     */
    public static List<String> splitTopLevelAnd(String exprSql) {
        if (exprSql == null || exprSql.isBlank()) {
            return List.of();
        }
        List<Token> toks = tokenize(exprSql);
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int startOffset = toks.isEmpty() ? 0 : toks.getFirst().start();
        for (Token t : toks) {
            if (t.type() == TokenType.EOF) {
                break;
            }
            if (t.type() == TokenType.LPAREN) {
                depth++;
            } else if (t.type() == TokenType.RPAREN) {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0 && t.type() == TokenType.IDENT && t.upper().equals("AND")) {
                String seg = exprSql.substring(startOffset, t.start()).trim();
                if (!seg.isEmpty()) {
                    parts.add(stripOuterParens(seg));
                }
                startOffset = t.end();
            }
        }
        String tail = exprSql.substring(startOffset).trim();
        if (!tail.isEmpty()) {
            parts.add(stripOuterParens(tail));
        }
        return parts;
    }

    public static String stripOuterParens(String expr) {
        if (expr == null) {
            return "";
        }
        String s = expr.trim();
        while (s.startsWith("(") && s.endsWith(")")) {
            List<Token> toks = tokenize(s);
            if (toks.size() < 3 || toks.getFirst().type() != TokenType.LPAREN) {
                break;
            }
            int depth = 0;
            boolean wrapsAll = true;
            for (int i = 0; i < toks.size() - 1; i++) {
                Token t = toks.get(i);
                if (t.type() == TokenType.LPAREN) {
                    depth++;
                } else if (t.type() == TokenType.RPAREN) {
                    depth--;
                    if (depth == 0 && i < toks.size() - 2) {
                        wrapsAll = false;
                        break;
                    }
                }
            }
            if (!wrapsAll) {
                break;
            }
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    public static String unquoteIdent(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.length() >= 2) {
            if ((s.startsWith("\"") && s.endsWith("\""))
                    || (s.startsWith("`") && s.endsWith("`"))) {
                return s.substring(1, s.length() - 1).replace("\"\"", "\"");
            }
            if (s.startsWith("[") && s.endsWith("]")) {
                return s.substring(1, s.length() - 1);
            }
        }
        return s;
    }

    // ==================== Tokenizer ====================

    enum TokenType {
        IDENT, QUOTED_IDENT, STRING, NUMBER, PARAM, SYMBOL, LPAREN, RPAREN, COMMA, DOT, STAR, SEMICOLON, EOF
    }

    record Token(TokenType type, String text, String upper, int start, int end) {}

    static List<Token> tokenize(String sql) {
        List<Token> out = new ArrayList<>();
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            // Line comment --
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                int nl = sql.indexOf('\n', i + 2);
                i = nl < 0 ? n : nl + 1;
                continue;
            }
            // Block comment /* ... */
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                continue;
            }
            // String literal '...'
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
                String txt = sql.substring(start, i);
                out.add(new Token(TokenType.STRING, txt, txt, start, i));
                continue;
            }
            // Quoted identifier "..." or `...` or [...]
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
                String txt = sql.substring(start, i);
                out.add(new Token(TokenType.QUOTED_IDENT, txt, txt.toUpperCase(Locale.ROOT), start, i));
                continue;
            }
            // Numbers
            if (Character.isDigit(c)) {
                int start = i++;
                while (i < n && (Character.isDigit(sql.charAt(i)) || sql.charAt(i) == '.')) {
                    i++;
                }
                if (i < n && (sql.charAt(i) == 'e' || sql.charAt(i) == 'E')) {
                    i++;
                    if (i < n && (sql.charAt(i) == '+' || sql.charAt(i) == '-')) {
                        i++;
                    }
                    while (i < n && Character.isDigit(sql.charAt(i))) {
                        i++;
                    }
                }
                String txt = sql.substring(start, i);
                out.add(new Token(TokenType.NUMBER, txt, txt, start, i));
                continue;
            }
            // Identifiers / keywords
            if (Character.isLetter(c) || c == '_') {
                int start = i++;
                while (i < n && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_' || sql.charAt(i) == '$')) {
                    i++;
                }
                String txt = sql.substring(start, i);
                out.add(new Token(TokenType.IDENT, txt, txt.toUpperCase(Locale.ROOT), start, i));
                continue;
            }
            // Named parameter :paramName
            if (c == ':' && i + 1 < n && (Character.isLetter(sql.charAt(i + 1)) || sql.charAt(i + 1) == '_')) {
                int start = i;
                int j = i + 2;
                while (j < n && (Character.isLetterOrDigit(sql.charAt(j)) || sql.charAt(j) == '_')) {
                    j++;
                }
                String txt = sql.substring(start, j);
                out.add(new Token(TokenType.PARAM, txt, txt, start, j));
                i = j;
                continue;
            }
            // Multi-char operators
            if (i + 1 < n) {
                String two = sql.substring(i, i + 2);
                if (two.equals("<=") || two.equals(">=") || two.equals("<>") || two.equals("!=") || two.equals("||") || two.equals("::")) {
                    out.add(new Token(TokenType.SYMBOL, two, two, i, i + 2));
                    i += 2;
                    continue;
                }
            }
            TokenType tt = switch (c) {
                case '(' -> TokenType.LPAREN;
                case ')' -> TokenType.RPAREN;
                case ',' -> TokenType.COMMA;
                case '.' -> TokenType.DOT;
                case '*' -> TokenType.STAR;
                case ';' -> TokenType.SEMICOLON;
                default -> TokenType.SYMBOL;
            };
            String txt = String.valueOf(c);
            out.add(new Token(tt, txt, txt, i, i + 1));
            i++;
        }
        out.add(new Token(TokenType.EOF, "", "", n, n));
        return out;
    }

    // ==================== Recursive Descent Parser ====================

    private static final class Parser {
        private final List<Token> tokens;
        private final String sql;
        private int pos = 0;

        Parser(List<Token> tokens, String sql) {
            this.tokens = tokens;
            this.sql = sql;
        }

        Token peek() {
            return tokens.get(Math.min(pos, tokens.size() - 1));
        }

        Token peek(int offset) {
            return tokens.get(Math.min(pos + offset, tokens.size() - 1));
        }

        Token advance() {
            Token t = peek();
            if (pos < tokens.size() - 1) {
                pos++;
            }
            return t;
        }

        boolean isKeyword(String kw) {
            Token t = peek();
            return t.type() == TokenType.IDENT && t.upper().equals(kw);
        }

        boolean matchKeyword(String kw) {
            if (isKeyword(kw)) {
                advance();
                return true;
            }
            return false;
        }

        void expectKeyword(String kw) {
            if (!matchKeyword(kw)) {
                throw new IllegalArgumentException("Expected SQL keyword '" + kw + "' near '" + peek().text() + "'");
            }
        }

        boolean match(TokenType tt) {
            if (peek().type() == tt) {
                advance();
                return true;
            }
            return false;
        }

        void expect(TokenType tt, String what) {
            if (!match(tt)) {
                throw new IllegalArgumentException("Expected " + what + " near '" + peek().text() + "'");
            }
        }

        String parseIdentifier() {
            Token t = peek();
            if (t.type() == TokenType.IDENT || t.type() == TokenType.QUOTED_IDENT) {
                advance();
                return unquoteIdent(t.text());
            }
            throw new IllegalArgumentException("Expected identifier near '" + t.text() + "'");
        }

        QueryNode parseQuery() {
            if (isKeyword("WITH")) {
                return parseWith();
            }
            return parseSetOp();
        }

        private WithQuery parseWith() {
            expectKeyword("WITH");
            boolean recursive = matchKeyword("RECURSIVE");
            List<CteDef> ctes = new ArrayList<>();
            do {
                String name = parseIdentifier();
                List<String> colNames = new ArrayList<>();
                if (match(TokenType.LPAREN)) {
                    do {
                        colNames.add(parseIdentifier());
                    } while (match(TokenType.COMMA));
                    expect(TokenType.RPAREN, "')'");
                }
                expectKeyword("AS");
                if (matchKeyword("NOT")) {
                    expectKeyword("MATERIALIZED");
                } else {
                    matchKeyword("MATERIALIZED");
                }
                expect(TokenType.LPAREN, "'('");
                QueryNode cteQuery = parseQuery();
                expect(TokenType.RPAREN, "')'");
                ctes.add(new CteDef(name, colNames, cteQuery));
            } while (match(TokenType.COMMA));
            QueryNode body = parseQuery();
            return new WithQuery(recursive, ctes, body);
        }

        private QueryNode parseSetOp() {
            QueryNode left = parsePrimaryQuery();
            while (isKeyword("UNION") || isKeyword("INTERSECT") || isKeyword("EXCEPT")) {
                SetOp op;
                if (matchKeyword("UNION")) {
                    op = SetOp.UNION;
                } else if (matchKeyword("INTERSECT")) {
                    op = SetOp.INTERSECT;
                } else {
                    expectKeyword("EXCEPT");
                    op = SetOp.EXCEPT;
                }
                boolean all = matchKeyword("ALL");
                QueryNode right = parsePrimaryQuery();
                List<OrderItem> orderBy = List.of();
                Integer limit = null;
                Integer offset = null;
                if (!isKeyword("UNION") && !isKeyword("INTERSECT") && !isKeyword("EXCEPT")) {
                    if (isKeyword("ORDER")) {
                        orderBy = parseOrderBy();
                    }
                    if (isKeyword("LIMIT")) {
                        int[] limOff = parseLimitOffset();
                        limit = limOff[0];
                        offset = limOff[1] >= 0 ? limOff[1] : null;
                    }
                }
                left = new SetOpQuery(left, op, all, right, orderBy, limit, offset);
            }
            return left;
        }

        private QueryNode parsePrimaryQuery() {
            if (match(TokenType.LPAREN)) {
                QueryNode inner = parseQuery();
                expect(TokenType.RPAREN, "')'");
                return inner;
            }
            return parseSelect();
        }

        private SelectQuery parseSelect() {
            expectKeyword("SELECT");
            boolean distinct = false;
            if (matchKeyword("DISTINCT")) {
                distinct = true;
            } else {
                matchKeyword("ALL");
            }
            List<SelectItem> items = parseSelectItems();
            List<TableRef> from = new ArrayList<>();
            List<JoinRef> joins = new ArrayList<>();
            if (matchKeyword("FROM")) {
                from.add(parseTableRef());
                while (true) {
                    if (match(TokenType.COMMA)) {
                        TableRef next = parseTableRef();
                        joins.add(new JoinRef(JoinKind.CROSS, next, null, List.of()));
                    } else if (isJoinStart()) {
                        joins.add(parseJoin());
                    } else {
                        break;
                    }
                }
            }
            String whereSql = null;
            if (matchKeyword("WHERE")) {
                whereSql = captureClauseExpr(() -> isKeyword("GROUP") || isKeyword("HAVING")
                        || isKeyword("ORDER") || isKeyword("LIMIT") || isKeyword("UNION")
                        || isKeyword("INTERSECT") || isKeyword("EXCEPT")
                        || peek().type() == TokenType.RPAREN || peek().type() == TokenType.SEMICOLON
                        || peek().type() == TokenType.EOF);
            }
            List<String> groupBy = new ArrayList<>();
            if (isKeyword("GROUP") && peek(1).type() == TokenType.IDENT && peek(1).upper().equals("BY")) {
                advance();
                advance();
                do {
                    groupBy.add(captureClauseExpr(() -> peek().type() == TokenType.COMMA
                            || isKeyword("HAVING") || isKeyword("ORDER") || isKeyword("LIMIT")
                            || isKeyword("UNION") || isKeyword("INTERSECT") || isKeyword("EXCEPT")
                            || peek().type() == TokenType.RPAREN || peek().type() == TokenType.SEMICOLON
                            || peek().type() == TokenType.EOF));
                } while (match(TokenType.COMMA));
            }
            String havingSql = null;
            if (matchKeyword("HAVING")) {
                havingSql = captureClauseExpr(() -> isKeyword("ORDER") || isKeyword("LIMIT")
                        || isKeyword("UNION") || isKeyword("INTERSECT") || isKeyword("EXCEPT")
                        || peek().type() == TokenType.RPAREN || peek().type() == TokenType.SEMICOLON
                        || peek().type() == TokenType.EOF);
            }
            List<OrderItem> orderBy = isKeyword("ORDER") ? parseOrderBy() : List.of();
            Integer limit = null;
            Integer offset = null;
            if (isKeyword("LIMIT")) {
                int[] limOff = parseLimitOffset();
                limit = limOff[0];
                offset = limOff[1] >= 0 ? limOff[1] : null;
            }
            return new SelectQuery(distinct, items, from, joins, whereSql, groupBy, havingSql, orderBy, limit, offset);
        }

        private List<SelectItem> parseSelectItems() {
            List<SelectItem> items = new ArrayList<>();
            do {
                if (peek().type() == TokenType.STAR) {
                    advance();
                    items.add(new SelectItem("*", null, true, null));
                    continue;
                }
                if ((peek().type() == TokenType.IDENT || peek().type() == TokenType.QUOTED_IDENT)
                        && peek(1).type() == TokenType.DOT
                        && peek(2).type() == TokenType.STAR) {
                    String qual = parseIdentifier();
                    advance(); // .
                    advance(); // *
                    items.add(new SelectItem(qual + ".*", null, true, qual));
                    continue;
                }
                int startOffset = peek().start();
                int endOffset = scanSelectItemExprEnd();
                String exprSql = sql.substring(startOffset, endOffset).trim();
                String alias = null;
                if (matchKeyword("AS")) {
                    alias = parseIdentifier();
                } else if ((peek().type() == TokenType.IDENT || peek().type() == TokenType.QUOTED_IDENT)
                        && !isSelectClauseStopKeyword()) {
                    alias = parseIdentifier();
                }
                items.add(new SelectItem(exprSql, alias, false, null));
            } while (match(TokenType.COMMA));
            return items;
        }

        private int scanSelectItemExprEnd() {
            int startPos = pos;
            int depth = 0;
            int lastEnd = peek().start();
            while (peek().type() != TokenType.EOF) {
                Token t = peek();
                if (depth == 0) {
                    if (t.type() == TokenType.COMMA || t.type() == TokenType.RPAREN || t.type() == TokenType.SEMICOLON) {
                        break;
                    }
                    if (t.type() == TokenType.IDENT && (t.upper().equals("AS") || isSelectClauseStopKeyword())) {
                        break;
                    }
                    // Implicit alias: previous token ended an operand/paren and current is IDENT/QUOTED_IDENT not an operator/keyword
                    if (pos > startPos
                            && (t.type() == TokenType.IDENT || t.type() == TokenType.QUOTED_IDENT)
                            && isImplicitAliasPosition()) {
                        break;
                    }
                }
                if (t.type() == TokenType.LPAREN) depth++;
                else if (t.type() == TokenType.RPAREN) depth = Math.max(0, depth - 1);
                lastEnd = t.end();
                advance();
            }
            return lastEnd;
        }

        private boolean isImplicitAliasPosition() {
            if (pos <= 0) return false;
            Token prev = tokens.get(pos - 1);
            if (prev.type() == TokenType.DOT) return false;
            Token cur = peek();
            if (cur.type() == TokenType.IDENT) {
                String u = cur.upper();
                if (u.equals("AND") || u.equals("OR") || u.equals("IS") || u.equals("IN")
                        || u.equals("LIKE") || u.equals("GLOB") || u.equals("MATCH")
                        || u.equals("REGEXP") || u.equals("BETWEEN") || u.equals("NOT")
                        || u.equals("THEN") || u.equals("WHEN") || u.equals("ELSE")
                        || u.equals("END") || u.equals("ASC") || u.equals("DESC")
                        || u.equals("OVER") || u.equals("FILTER") || u.equals("COLLATE")
                        || u.equals("ESCAPE")) {
                    return false;
                }
            }
            // If prev was a literal, RPAREN, or IDENT (and prev wasn't an operator keyword like AS/CASE/WHEN/THEN/ELSE/NOT/AND/OR/IS/IN/LIKE/BETWEEN)
            if (prev.type() == TokenType.RPAREN || prev.type() == TokenType.STRING || prev.type() == TokenType.NUMBER) {
                return true;
            }
            if (prev.type() == TokenType.IDENT || prev.type() == TokenType.QUOTED_IDENT) {
                String pu = prev.upper();
                return !pu.equals("CASE") && !pu.equals("WHEN") && !pu.equals("THEN")
                        && !pu.equals("ELSE") && !pu.equals("NOT") && !pu.equals("AND")
                        && !pu.equals("OR") && !pu.equals("IS") && !pu.equals("IN")
                        && !pu.equals("LIKE") && !pu.equals("BETWEEN") && !pu.equals("DISTINCT")
                        && !pu.equals("CAST") && !pu.equals("OVER") && !pu.equals("FILTER")
                        && !pu.equals("COLLATE") && !pu.equals("ESCAPE");
            }
            return false;
        }

        private boolean isSelectClauseStopKeyword() {
            Token t = peek();
            if (t.type() != TokenType.IDENT) return false;
            String u = t.upper();
            return u.equals("FROM") || u.equals("WHERE") || u.equals("GROUP")
                    || u.equals("HAVING") || u.equals("ORDER") || u.equals("LIMIT")
                    || u.equals("UNION") || u.equals("INTERSECT") || u.equals("EXCEPT");
        }

        private TableRef parseTableRef() {
            String tableName = null;
            QueryNode subquery = null;
            if (match(TokenType.LPAREN)) {
                subquery = parseQuery();
                expect(TokenType.RPAREN, "')'");
            } else {
                String first = parseIdentifier();
                if (match(TokenType.DOT)) {
                    String second = parseIdentifier();
                    tableName = first + "." + second;
                } else {
                    tableName = first;
                }
            }
            String alias = null;
            if (matchKeyword("AS")) {
                alias = parseIdentifier();
            } else if ((peek().type() == TokenType.IDENT || peek().type() == TokenType.QUOTED_IDENT)
                    && !isTableClauseStopKeyword()) {
                alias = parseIdentifier();
            }
            if (alias == null) {
                alias = tableName != null ? simpleName(tableName) : "sub";
            }
            return new TableRef(tableName, subquery, alias);
        }

        private static String simpleName(String name) {
            int dot = name.lastIndexOf('.');
            return dot >= 0 ? name.substring(dot + 1) : name;
        }

        private boolean isTableClauseStopKeyword() {
            Token t = peek();
            if (t.type() != TokenType.IDENT) return false;
            String u = t.upper();
            return u.equals("JOIN") || u.equals("INNER") || u.equals("LEFT") || u.equals("RIGHT")
                    || u.equals("FULL") || u.equals("CROSS") || u.equals("NATURAL")
                    || u.equals("ON") || u.equals("USING") || u.equals("WHERE")
                    || u.equals("GROUP") || u.equals("HAVING") || u.equals("ORDER")
                    || u.equals("LIMIT") || u.equals("UNION") || u.equals("INTERSECT")
                    || u.equals("EXCEPT");
        }

        private boolean isJoinStart() {
            return isKeyword("JOIN") || isKeyword("INNER") || isKeyword("LEFT")
                    || isKeyword("RIGHT") || isKeyword("FULL")
                    || isKeyword("CROSS") || isKeyword("NATURAL");
        }

        private JoinRef parseJoin() {
            JoinKind kind = JoinKind.INNER;
            if (matchKeyword("NATURAL")) {
                if (matchKeyword("LEFT")) {
                    matchKeyword("OUTER");
                } else if (matchKeyword("RIGHT")) {
                    matchKeyword("OUTER");
                } else if (matchKeyword("FULL")) {
                    matchKeyword("OUTER");
                } else {
                    matchKeyword("INNER");
                }
                kind = JoinKind.NATURAL;
            } else if (matchKeyword("LEFT")) {
                matchKeyword("OUTER");
                kind = JoinKind.LEFT;
            } else if (matchKeyword("RIGHT")) {
                matchKeyword("OUTER");
                kind = JoinKind.RIGHT;
            } else if (matchKeyword("FULL")) {
                matchKeyword("OUTER");
                kind = JoinKind.FULL;
            } else if (matchKeyword("CROSS")) {
                kind = JoinKind.CROSS;
            } else {
                matchKeyword("INNER");
            }
            expectKeyword("JOIN");
            TableRef table = parseTableRef();
            String onSql = null;
            List<String> usingCols = new ArrayList<>();
            if (matchKeyword("ON")) {
                onSql = captureClauseExpr(() -> isJoinStart() || peek().type() == TokenType.COMMA
                        || isKeyword("WHERE") || isKeyword("GROUP") || isKeyword("HAVING")
                        || isKeyword("ORDER") || isKeyword("LIMIT") || isKeyword("UNION")
                        || isKeyword("INTERSECT") || isKeyword("EXCEPT")
                        || peek().type() == TokenType.RPAREN || peek().type() == TokenType.SEMICOLON
                        || peek().type() == TokenType.EOF);
            } else if (matchKeyword("USING")) {
                expect(TokenType.LPAREN, "'('");
                do {
                    usingCols.add(parseIdentifier());
                } while (match(TokenType.COMMA));
                expect(TokenType.RPAREN, "')'");
            }
            return new JoinRef(kind, table, onSql, usingCols);
        }

        private List<OrderItem> parseOrderBy() {
            expectKeyword("ORDER");
            expectKeyword("BY");
            List<OrderItem> items = new ArrayList<>();
            do {
                String expr = captureClauseExpr(() -> peek().type() == TokenType.COMMA
                        || isKeyword("ASC") || isKeyword("DESC") || isKeyword("NULLS") || isKeyword("LIMIT")
                        || isKeyword("UNION") || isKeyword("INTERSECT") || isKeyword("EXCEPT")
                        || peek().type() == TokenType.RPAREN || peek().type() == TokenType.SEMICOLON
                        || peek().type() == TokenType.EOF);
                String dir = "ASC";
                if (matchKeyword("DESC")) {
                    dir = "DESC";
                } else {
                    matchKeyword("ASC");
                }
                if (matchKeyword("NULLS")) {
                    if (!matchKeyword("FIRST")) {
                        matchKeyword("LAST");
                    }
                }
                items.add(new OrderItem(expr, dir));
            } while (match(TokenType.COMMA));
            return items;
        }

        private int[] parseLimitOffset() {
            expectKeyword("LIMIT");
            Token limTok = advance();
            int limit = parseLimitValue(limTok);
            int offset = -1;
            if (matchKeyword("OFFSET")) {
                offset = parseLimitValue(advance());
            } else if (match(TokenType.COMMA)) {
                // MySQL/SQLite LIMIT offset, count
                int second = parseLimitValue(advance());
                offset = limit;
                limit = second;
            }
            return new int[]{limit, offset};
        }

        private static int parseLimitValue(Token tok) {
            if (tok.type() == TokenType.PARAM || "?".equals(tok.text())) {
                return -1;
            }
            return Integer.parseInt(tok.text());
        }

        private String captureClauseExpr(java.util.function.BooleanSupplier stopCondition) {
            int start = peek().start();
            int end = start;
            int depth = 0;
            while (peek().type() != TokenType.EOF) {
                if (depth == 0 && stopCondition.getAsBoolean()) {
                    break;
                }
                Token t = peek();
                if (t.type() == TokenType.LPAREN) depth++;
                else if (t.type() == TokenType.RPAREN) depth = Math.max(0, depth - 1);
                end = t.end();
                advance();
            }
            return sql.substring(start, end).trim();
        }
    }
}
