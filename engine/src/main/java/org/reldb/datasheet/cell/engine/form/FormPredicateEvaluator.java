package org.reldb.datasheet.cell.engine.form;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Zero-eval recursive-descent parser and evaluator for subform restricting predicate expressions.
 *
 * <p>Supports child record field references (bare {@code quantity}, {@code [Unit Price]},
 * {@code $child.quantity}, {@code $row.quantity}, {@code CHILD('quantity')}), parent record
 * field references ({@code $parent.id}, {@code $parent.[Order ID]}, {@code $parent['Order ID']},
 * {@code parent.id}, {@code PARENT('id')}), arithmetic, comparisons, SQL-style predicates
 * ({@code IN}, {@code NOT IN}, {@code IS NULL}, {@code IS NOT NULL}, {@code LIKE}), logical
 * operators ({@code &&}/{@code AND}, {@code ||}/{@code OR}, {@code !}/{@code NOT}), ternary
 * conditionals, and safe built-in helper functions.</p>
 */
public final class FormPredicateEvaluator {

    private static final int MAX_EXPRESSION_LENGTH = 16_384;
    private static final int MAX_PARSE_DEPTH = 64;
    private static final int MAX_LIKE_CACHE = 256;
    private static final Set<String> BLOCKED_KEYS = Set.of("__proto__", "constructor", "prototype");
    private static final Map<String, Pattern> LIKE_PATTERN_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Pattern> eldest) {
                    return size() > MAX_LIKE_CACHE;
                }
            });

    private FormPredicateEvaluator() {
    }

    public static void validate(String expression) {
        if (expression == null || expression.isBlank()) {
            return;
        }
        parse(expression);
    }

    public static CompiledPredicate parse(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("Subform predicate expression must not be blank");
        }
        if (expression.length() > MAX_EXPRESSION_LENGTH) {
            throw new IllegalArgumentException("Subform predicate expression exceeds maximum length of " + MAX_EXPRESSION_LENGTH);
        }
        String trimmed = expression.trim();
        if (trimmed.startsWith("=")) {
            trimmed = trimmed.substring(1).trim();
        }
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Subform predicate expression must not be blank");
        }
        List<Token> tokens = tokenize(trimmed);
        if (tokens.isEmpty()) {
            throw new IllegalArgumentException("Subform predicate expression must not be blank");
        }
        Parser parser = new Parser(tokens);
        Expr root = parser.parse();
        Set<String> parentFields = new LinkedHashSet<>();
        collectParentFields(root, parentFields);
        return new CompiledPredicate(expression.trim(), root, Collections.unmodifiableSet(parentFields));
    }

    public static Set<String> extractParentFields(String expression) {
        if (expression == null || expression.isBlank()) {
            return Set.of();
        }
        return parse(expression).referencedParentFields();
    }

    public static final class CompiledPredicate {
        private final String expression;
        private final Expr root;
        private final Set<String> referencedParentFields;

        private CompiledPredicate(String expression, Expr root, Set<String> referencedParentFields) {
            this.expression = expression;
            this.root = root;
            this.referencedParentFields = referencedParentFields;
        }

        public String expression() {
            return expression;
        }

        public Set<String> referencedParentFields() {
            return referencedParentFields;
        }

        public Object evaluate(Map<String, ?> childRow, Map<String, ?> parentRow) {
            EvalContext ctx = new EvalContext(
                    childRow == null ? Map.of() : childRow,
                    parentRow == null ? Map.of() : parentRow);
            return evalExpr(root, ctx);
        }

        public boolean test(Map<String, ?> childRow, Map<String, ?> parentRow) {
            return isTruthy(evaluate(childRow, parentRow));
        }
    }

    // ==================== Tokenizer ====================

    private enum TokenType {
        NUMBER,
        STRING,
        BOOLEAN,
        NULL,
        IDENT,
        KEYWORD,
        OP,
        PUNCT
    }

    private record Token(TokenType type, Object value, String raw, boolean bracketed) {
    }

    private static List<Token> tokenize(String input) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        int len = input.length();

        while (i < len) {
            char ch = input.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }

            // Numbers
            if (Character.isDigit(ch) || (ch == '.' && i + 1 < len && Character.isDigit(input.charAt(i + 1)))) {
                int start = i;
                boolean hasDot = ch == '.';
                i++;
                while (i < len) {
                    char c = input.charAt(i);
                    if (Character.isDigit(c)) {
                        i++;
                    } else if (c == '.' && !hasDot) {
                        hasDot = true;
                        i++;
                    } else {
                        break;
                    }
                }
                String numStr = input.substring(start, i);
                try {
                    tokens.add(new Token(TokenType.NUMBER, new BigDecimal(numStr), numStr, false));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid number literal '" + numStr + "' in predicate");
                }
                continue;
            }

            // Quoted strings
            if (ch == '\'' || ch == '"') {
                int start = i;
                i++;
                StringBuilder sb = new StringBuilder();
                boolean closed = false;
                while (i < len) {
                    char c = input.charAt(i);
                    if (c == '\\') {
                        i++;
                        if (i < len) {
                            char esc = input.charAt(i);
                            switch (esc) {
                                case 'n' -> sb.append('\n');
                                case 't' -> sb.append('\t');
                                case 'r' -> sb.append('\r');
                                default -> sb.append(esc);
                            }
                            i++;
                        }
                    } else if (c == ch) {
                        closed = true;
                        i++;
                        break;
                    } else {
                        sb.append(c);
                        i++;
                    }
                }
                if (!closed) {
                    throw new IllegalArgumentException("Unterminated string literal in predicate");
                }
                tokens.add(new Token(TokenType.STRING, sb.toString(), input.substring(start, i), false));
                continue;
            }

            // Bracketed identifier [Field Name] vs bracket string subscript ['Field Name']
            if (ch == '[') {
                int probe = i + 1;
                while (probe < len && Character.isWhitespace(input.charAt(probe))) {
                    probe++;
                }
                if (probe < len && (input.charAt(probe) == '\'' || input.charAt(probe) == '"')) {
                    tokens.add(new Token(TokenType.PUNCT, "[", "[", false));
                    i++;
                    continue;
                }
                i++;
                StringBuilder name = new StringBuilder();
                boolean closed = false;
                while (i < len) {
                    char c = input.charAt(i);
                    if (c == ']') {
                        closed = true;
                        i++;
                        break;
                    }
                    name.append(c);
                    i++;
                }
                String trimmed = name.toString().trim();
                if (!closed || trimmed.isEmpty()) {
                    throw new IllegalArgumentException("Invalid bracketed identifier in predicate");
                }
                tokens.add(new Token(TokenType.IDENT, trimmed, "[" + trimmed + "]", true));
                continue;
            }

            if (ch == ']') {
                tokens.add(new Token(TokenType.PUNCT, "]", "]", false));
                i++;
                continue;
            }

            // Three-char operators
            if (i + 3 <= len) {
                String three = input.substring(i, i + 3);
                if ("===".equals(three) || "!==".equals(three)) {
                    tokens.add(new Token(TokenType.OP, three.substring(0, 2), three, false));
                    i += 3;
                    continue;
                }
            }

            // Two-char operators
            if (i + 2 <= len) {
                String two = input.substring(i, i + 2);
                if ("==".equals(two) || "!=".equals(two) || "<>".equals(two)
                        || "<=".equals(two) || ">=".equals(two)
                        || "&&".equals(two) || "||".equals(two)) {
                    String norm = "<>".equals(two) ? "!=" : two;
                    tokens.add(new Token(TokenType.OP, norm, two, false));
                    i += 2;
                    continue;
                }
            }

            // Single-char operators & punctuation
            if ("+-*/%<>=!?:,().".indexOf(ch) >= 0) {
                String s = String.valueOf(ch);
                if (ch == '=') {
                    tokens.add(new Token(TokenType.OP, "==", "=", false));
                } else if ("(),.?:".indexOf(ch) >= 0) {
                    tokens.add(new Token(TokenType.PUNCT, s, s, false));
                } else {
                    tokens.add(new Token(TokenType.OP, s, s, false));
                }
                i++;
                continue;
            }

            // Identifiers / keywords
            if (Character.isLetter(ch) || ch == '_' || ch == '$') {
                int start = i;
                i++;
                while (i < len) {
                    char c = input.charAt(i);
                    if (Character.isLetterOrDigit(c) || c == '_' || c == '$') {
                        i++;
                    } else {
                        break;
                    }
                }
                String raw = input.substring(start, i);
                String upper = raw.toUpperCase(Locale.ROOT);
                boolean nextIsParen = i < len && input.charAt(i) == '(';
                if ("TRUE".equals(upper)) {
                    tokens.add(new Token(TokenType.BOOLEAN, Boolean.TRUE, raw, false));
                } else if ("FALSE".equals(upper)) {
                    tokens.add(new Token(TokenType.BOOLEAN, Boolean.FALSE, raw, false));
                } else if ("NULL".equals(upper)) {
                    tokens.add(new Token(TokenType.NULL, null, raw, false));
                } else if (!nextIsParen && "AND".equals(upper)) {
                    tokens.add(new Token(TokenType.OP, "&&", raw, false));
                } else if (!nextIsParen && "OR".equals(upper)) {
                    tokens.add(new Token(TokenType.OP, "||", raw, false));
                } else if (!nextIsParen && "NOT".equals(upper)) {
                    tokens.add(new Token(TokenType.KEYWORD, upper, raw, false));
                } else if ("IN".equals(upper) || "IS".equals(upper) || "LIKE".equals(upper)) {
                    tokens.add(new Token(TokenType.KEYWORD, upper, raw, false));
                } else {
                    tokens.add(new Token(TokenType.IDENT, raw, raw, false));
                }
                continue;
            }

            throw new IllegalArgumentException("Unexpected character '" + ch + "' in predicate");
        }
        return tokens;
    }

    // ==================== AST ====================

    private enum MapKind {
        CHILD,
        PARENT
    }

    private sealed interface Expr permits LiteralExpr, ChildFieldExpr, ParentFieldExpr,
            RootMapExpr, PropertyAccessExpr, CallExpr, UnaryExpr, BinaryExpr,
            TernaryExpr, IsNullExpr, InExpr, LikeExpr {
    }

    private record LiteralExpr(Object value) implements Expr {
    }

    private record ChildFieldExpr(String fieldName) implements Expr {
    }

    private record ParentFieldExpr(String fieldName) implements Expr {
    }

    private record RootMapExpr(MapKind kind) implements Expr {
    }

    private record PropertyAccessExpr(Expr target, String propertyName) implements Expr {
    }

    private record CallExpr(String functionName, List<Expr> args) implements Expr {
    }

    private record UnaryExpr(String op, Expr operand) implements Expr {
    }

    private record BinaryExpr(String op, Expr left, Expr right) implements Expr {
    }

    private record TernaryExpr(Expr condition, Expr thenExpr, Expr elseExpr) implements Expr {
    }

    private record IsNullExpr(Expr target, boolean negated) implements Expr {
    }

    private record InExpr(Expr target, List<Expr> options, boolean negated) implements Expr {
    }

    private record LikeExpr(Expr target, Expr pattern, boolean negated) implements Expr {
    }

    // ==================== Parser ====================

    private static final class Parser {
        private final List<Token> tokens;
        private int pos = 0;
        private int depth = 0;

        private Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        private void enterDepth() {
            if (++depth > MAX_PARSE_DEPTH) {
                throw new IllegalArgumentException("Predicate expression exceeds maximum nesting depth of " + MAX_PARSE_DEPTH);
            }
        }

        private void exitDepth() {
            depth--;
        }

        private Token peek(int offset) {
            int idx = pos + offset;
            return (idx >= 0 && idx < tokens.size()) ? tokens.get(idx) : null;
        }

        private Token consume() {
            return pos < tokens.size() ? tokens.get(pos++) : null;
        }

        private boolean match(TokenType type, Object value) {
            Token t = peek(0);
            if (t == null || t.type() != type) {
                return false;
            }
            if (value != null && !value.equals(t.value())) {
                return false;
            }
            pos++;
            return true;
        }

        private boolean matchKeyword(String kw) {
            Token t = peek(0);
            if (t != null && t.type() == TokenType.KEYWORD && kw.equals(t.value())) {
                pos++;
                return true;
            }
            return false;
        }

        private boolean peekKeyword(int offset, String kw) {
            Token t = peek(offset);
            return t != null && t.type() == TokenType.KEYWORD && kw.equals(t.value());
        }

        private Expr parse() {
            Expr expr = parseTernary();
            if (pos < tokens.size()) {
                throw new IllegalArgumentException("Unexpected token '" + tokens.get(pos).raw() + "' in predicate");
            }
            return expr;
        }

        private Expr parseTernary() {
            Expr cond = parseOr();
            if (match(TokenType.PUNCT, "?")) {
                Expr thenExpr = parseTernary();
                if (!match(TokenType.PUNCT, ":")) {
                    throw new IllegalArgumentException("Expected ':' in conditional expression");
                }
                Expr elseExpr = parseTernary();
                return new TernaryExpr(cond, thenExpr, elseExpr);
            }
            return cond;
        }

        private Expr parseOr() {
            Expr left = parseAnd();
            while (match(TokenType.OP, "||")) {
                left = new BinaryExpr("||", left, parseAnd());
            }
            return left;
        }

        private Expr parseAnd() {
            Expr left = parseNot();
            while (match(TokenType.OP, "&&")) {
                left = new BinaryExpr("&&", left, parseNot());
            }
            return left;
        }

        private Expr parseNot() {
            if (matchKeyword("NOT")) {
                enterDepth();
                try {
                    return new UnaryExpr("!", parseNot());
                } finally {
                    exitDepth();
                }
            }
            return parseEquality();
        }

        private Expr parseEquality() {
            Expr left = parseRelational();
            while (true) {
                if (match(TokenType.OP, "==")) {
                    left = new BinaryExpr("==", left, parseRelational());
                } else if (match(TokenType.OP, "!=")) {
                    left = new BinaryExpr("!=", left, parseRelational());
                } else {
                    break;
                }
            }
            return left;
        }

        private Expr parseRelational() {
            Expr left = parseAdditive();
            while (true) {
                Token t = peek(0);
                if (t != null && t.type() == TokenType.OP && isOrderedOp(String.valueOf(t.value()))) {
                    consume();
                    left = new BinaryExpr(String.valueOf(t.value()), left, parseAdditive());
                } else if (matchKeyword("IS")) {
                    boolean negated = matchKeyword("NOT");
                    if (!match(TokenType.NULL, null)) {
                        throw new IllegalArgumentException("Expected NULL after IS" + (negated ? " NOT" : ""));
                    }
                    left = new IsNullExpr(left, negated);
                } else if (matchKeyword("IN")) {
                    left = new InExpr(left, parseInList(), false);
                } else if (matchKeyword("LIKE")) {
                    left = new LikeExpr(left, parseAdditive(), false);
                } else if (peekKeyword(0, "NOT") && peekKeyword(1, "IN")) {
                    consume();
                    consume();
                    left = new InExpr(left, parseInList(), true);
                } else if (peekKeyword(0, "NOT") && peekKeyword(1, "LIKE")) {
                    consume();
                    consume();
                    left = new LikeExpr(left, parseAdditive(), true);
                } else {
                    break;
                }
            }
            return left;
        }

        private List<Expr> parseInList() {
            if (!match(TokenType.PUNCT, "(")) {
                throw new IllegalArgumentException("Expected '(' after IN");
            }
            List<Expr> items = new ArrayList<>();
            if (!match(TokenType.PUNCT, ")")) {
                do {
                    items.add(parseTernary());
                } while (match(TokenType.PUNCT, ","));
                if (!match(TokenType.PUNCT, ")")) {
                    throw new IllegalArgumentException("Expected ')' after IN list");
                }
            }
            return List.copyOf(items);
        }

        private Expr parseAdditive() {
            Expr left = parseMultiplicative();
            while (true) {
                if (match(TokenType.OP, "+")) {
                    left = new BinaryExpr("+", left, parseMultiplicative());
                } else if (match(TokenType.OP, "-")) {
                    left = new BinaryExpr("-", left, parseMultiplicative());
                } else {
                    break;
                }
            }
            return left;
        }

        private Expr parseMultiplicative() {
            Expr left = parseUnary();
            while (true) {
                if (match(TokenType.OP, "*")) {
                    left = new BinaryExpr("*", left, parseUnary());
                } else if (match(TokenType.OP, "/")) {
                    left = new BinaryExpr("/", left, parseUnary());
                } else if (match(TokenType.OP, "%")) {
                    left = new BinaryExpr("%", left, parseUnary());
                } else {
                    break;
                }
            }
            return left;
        }

        private Expr parseUnary() {
            if (match(TokenType.OP, "!")) {
                enterDepth();
                try {
                    return new UnaryExpr("!", parseUnary());
                } finally {
                    exitDepth();
                }
            }
            if (match(TokenType.OP, "-")) {
                enterDepth();
                try {
                    return new UnaryExpr("-", parseUnary());
                } finally {
                    exitDepth();
                }
            }
            if (match(TokenType.OP, "+")) {
                enterDepth();
                try {
                    return new UnaryExpr("+", parseUnary());
                } finally {
                    exitDepth();
                }
            }
            return parsePostfix();
        }

        private Expr parsePostfix() {
            Expr val = parsePrimary();
            while (true) {
                if (match(TokenType.PUNCT, ".")) {
                    Token propTok = consume();
                    if (propTok == null || (propTok.type() != TokenType.IDENT
                            && propTok.type() != TokenType.KEYWORD
                            && propTok.type() != TokenType.BOOLEAN
                            && propTok.type() != TokenType.NULL)) {
                        throw new IllegalArgumentException("Expected property name after '.'");
                    }
                    String propName = propTok.type() == TokenType.IDENT
                            ? String.valueOf(propTok.value())
                            : propTok.raw();
                    val = combinePropertyAccess(val, propName);
                } else if (match(TokenType.PUNCT, "[")) {
                    Token strTok = consume();
                    if (strTok == null || strTok.type() != TokenType.STRING) {
                        throw new IllegalArgumentException("Expected quoted property name inside '[...]'");
                    }
                    if (!match(TokenType.PUNCT, "]")) {
                        throw new IllegalArgumentException("Expected ']' after property name");
                    }
                    val = combinePropertyAccess(val, String.valueOf(strTok.value()));
                } else {
                    break;
                }
            }
            return val;
        }

        private static Expr combinePropertyAccess(Expr target, String propertyName) {
            if (BLOCKED_KEYS.contains(propertyName)) {
                throw new IllegalArgumentException("Disallowed property name '" + propertyName + "'");
            }
            if (target instanceof RootMapExpr(MapKind kind)) {
                return kind == MapKind.PARENT
                        ? new ParentFieldExpr(propertyName)
                        : new ChildFieldExpr(propertyName);
            }
            return new PropertyAccessExpr(target, propertyName);
        }

        private Expr parsePrimary() {
            Token tok = peek(0);
            if (tok == null) {
                throw new IllegalArgumentException("Unexpected end of predicate expression");
            }
            if (tok.type() == TokenType.NUMBER
                    || tok.type() == TokenType.STRING
                    || tok.type() == TokenType.BOOLEAN
                    || tok.type() == TokenType.NULL) {
                consume();
                return new LiteralExpr(tok.value());
            }
            if (match(TokenType.PUNCT, "(")) {
                enterDepth();
                try {
                    Expr inner = parseTernary();
                    if (!match(TokenType.PUNCT, ")")) {
                        throw new IllegalArgumentException("Expected ')' in predicate");
                    }
                    return inner;
                } finally {
                    exitDepth();
                }
            }
            if (tok.type() == TokenType.IDENT) {
                consume();
                String identName = String.valueOf(tok.value());
                if (!tok.bracketed() && match(TokenType.PUNCT, "(")) {
                    List<Expr> args = new ArrayList<>();
                    if (!match(TokenType.PUNCT, ")")) {
                        do {
                            args.add(parseTernary());
                        } while (match(TokenType.PUNCT, ","));
                        if (!match(TokenType.PUNCT, ")")) {
                            throw new IllegalArgumentException("Expected ')' after arguments to " + identName);
                        }
                    }
                    String fnUpper = identName.toUpperCase(Locale.ROOT);
                    if (!isSupportedFunction(fnUpper)) {
                        throw new IllegalArgumentException("Unknown function '" + identName + "' in predicate");
                    }
                    return new CallExpr(fnUpper, List.copyOf(args));
                }
                if (!tok.bracketed()) {
                    if ("$parent".equalsIgnoreCase(identName)) {
                        return new RootMapExpr(MapKind.PARENT);
                    }
                    if ("$child".equalsIgnoreCase(identName) || "$row".equalsIgnoreCase(identName)) {
                        return new RootMapExpr(MapKind.CHILD);
                    }
                    if ("parent".equalsIgnoreCase(identName)) {
                        Token next = peek(0);
                        if (next != null && next.type() == TokenType.PUNCT
                                && (".".equals(next.value()) || "[".equals(next.value()))) {
                            return new RootMapExpr(MapKind.PARENT);
                        }
                    }
                }
                if (BLOCKED_KEYS.contains(identName)) {
                    throw new IllegalArgumentException("Disallowed identifier '" + identName + "'");
                }
                return new ChildFieldExpr(identName);
            }
            throw new IllegalArgumentException("Unexpected token '" + tok.raw() + "' in predicate");
        }

        private static boolean isOrderedOp(String op) {
            return "<".equals(op) || "<=".equals(op) || ">".equals(op) || ">=".equals(op);
        }
    }

    // ==================== Parent Field Extraction ====================

    private static void collectParentFields(Expr expr, Set<String> out) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case ParentFieldExpr(String fieldName) -> {
                if (fieldName != null && !fieldName.isBlank()) {
                    out.add(fieldName.trim());
                }
            }
            case PropertyAccessExpr pa -> collectParentFields(pa.target(), out);
            case CallExpr(String functionName, List<Expr> args) -> {
                if ("PARENT".equals(functionName) && !args.isEmpty()
                        && args.getFirst() instanceof LiteralExpr(Object val)
                        && val instanceof String s && !s.isBlank()) {
                    out.add(s.trim());
                }
                for (Expr a : args) {
                    collectParentFields(a, out);
                }
            }
            case UnaryExpr u -> collectParentFields(u.operand(), out);
            case BinaryExpr b -> {
                collectParentFields(b.left(), out);
                collectParentFields(b.right(), out);
            }
            case TernaryExpr(Expr cond, Expr thenExpr, Expr elseExpr) -> {
                collectParentFields(cond, out);
                collectParentFields(thenExpr, out);
                collectParentFields(elseExpr, out);
            }
            case IsNullExpr n -> collectParentFields(n.target(), out);
            case InExpr in -> {
                collectParentFields(in.target(), out);
                for (Expr opt : in.options()) {
                    collectParentFields(opt, out);
                }
            }
            case LikeExpr lk -> {
                collectParentFields(lk.target(), out);
                collectParentFields(lk.pattern(), out);
            }
            case LiteralExpr ignored -> {
            }
            case ChildFieldExpr ignored -> {
            }
            case RootMapExpr ignored -> {
            }
        }
    }

    // ==================== Evaluation ====================

    private record EvalContext(Map<String, ?> childRow, Map<String, ?> parentRow) {
    }

    private static Object evalExpr(Expr expr, EvalContext ctx) {
        return switch (expr) {
            case LiteralExpr(Object value) -> value;
            case ChildFieldExpr(String fieldName) -> lookupIgnoreCase(ctx.childRow(), fieldName);
            case ParentFieldExpr(String fieldName) -> lookupIgnoreCase(ctx.parentRow(), fieldName);
            case RootMapExpr(MapKind kind) -> kind == MapKind.PARENT ? ctx.parentRow() : ctx.childRow();
            case PropertyAccessExpr(Expr target, String propertyName) -> {
                Object obj = evalExpr(target, ctx);
                if (obj instanceof Map<?, ?> map) {
                    yield lookupIgnoreCase(map, propertyName);
                }
                yield null;
            }
            case UnaryExpr(String op, Expr operand) -> {
                Object val = evalExpr(operand, ctx);
                yield switch (op) {
                    case "!" -> !isTruthy(val);
                    case "-" -> toBigDecimal(val).negate();
                    case "+" -> toBigDecimal(val);
                    default -> throw new IllegalStateException("Unexpected unary operator: " + op);
                };
            }
            case BinaryExpr(String op, Expr left, Expr right) -> evalBinary(op, left, right, ctx);
            case TernaryExpr(Expr cond, Expr thenExpr, Expr elseExpr) ->
                    isTruthy(evalExpr(cond, ctx)) ? evalExpr(thenExpr, ctx) : evalExpr(elseExpr, ctx);
            case IsNullExpr(Expr target, boolean negated) -> {
                boolean isNull = evalExpr(target, ctx) == null;
                yield negated != isNull;
            }
            case InExpr(Expr target, List<Expr> options, boolean negated) -> {
                Object leftVal = evalExpr(target, ctx);
                boolean matched = false;
                for (Expr opt : options) {
                    Object optVal = evalExpr(opt, ctx);
                    if (optVal instanceof Collection<?> col) {
                        for (Object elem : col) {
                            if (compareEqual(leftVal, elem)) {
                                matched = true;
                                break;
                            }
                        }
                    } else if (compareEqual(leftVal, optVal)) {
                        matched = true;
                    }
                    if (matched) {
                        break;
                    }
                }
                yield negated != matched;
            }
            case LikeExpr(Expr target, Expr pattern, boolean negated) -> {
                Object leftVal = evalExpr(target, ctx);
                Object patVal = evalExpr(pattern, ctx);
                if (leftVal == null || patVal == null) {
                    yield Boolean.FALSE;
                }
                boolean matched = matchesSqlLike(String.valueOf(leftVal), String.valueOf(patVal));
                yield negated != matched;
            }
            case CallExpr(String functionName, List<Expr> args) -> {
                if ("IF".equals(functionName)) {
                    boolean cond = !args.isEmpty() && isTruthy(evalExpr(args.getFirst(), ctx));
                    if (cond) {
                        yield args.size() > 1 ? evalExpr(args.get(1), ctx) : null;
                    }
                    yield args.size() > 2 ? evalExpr(args.get(2), ctx) : null;
                }
                List<Object> evalArgs = new ArrayList<>(args.size());
                for (Expr arg : args) {
                    evalArgs.add(evalExpr(arg, ctx));
                }
                yield invokeFunction(functionName, evalArgs, ctx);
            }
        };
    }

    private static Object evalBinary(String op, Expr leftExpr, Expr rightExpr, EvalContext ctx) {
        if ("&&".equals(op)) {
            return isTruthy(evalExpr(leftExpr, ctx)) && isTruthy(evalExpr(rightExpr, ctx));
        }
        if ("||".equals(op)) {
            return isTruthy(evalExpr(leftExpr, ctx)) || isTruthy(evalExpr(rightExpr, ctx));
        }
        Object left = evalExpr(leftExpr, ctx);
        Object right = evalExpr(rightExpr, ctx);
        return switch (op) {
            case "==" -> compareEqual(left, right);
            case "!=" -> !compareEqual(left, right);
            case "<", "<=", ">", ">=" -> compareOrdered(left, right, op);
            case "+" -> evalAdd(left, right);
            case "-" -> toBigDecimal(left).subtract(toBigDecimal(right));
            case "*" -> toBigDecimal(left).multiply(toBigDecimal(right));
            case "/" -> {
                BigDecimal denom = toBigDecimal(right);
                yield denom.compareTo(BigDecimal.ZERO) == 0
                        ? BigDecimal.ZERO
                        : toBigDecimal(left).divide(denom, 10, java.math.RoundingMode.HALF_UP).stripTrailingZeros();
            }
            case "%" -> {
                BigDecimal denom = toBigDecimal(right);
                yield denom.compareTo(BigDecimal.ZERO) == 0
                        ? BigDecimal.ZERO
                        : toBigDecimal(left).remainder(denom);
            }
            default -> throw new IllegalStateException("Unexpected binary operator: " + op);
        };
    }

    private static Object evalAdd(Object left, Object right) {
        if (left instanceof String || right instanceof String) {
            BigDecimal ln = tryParseBigDecimal(left);
            BigDecimal rn = tryParseBigDecimal(right);
            if (left instanceof Number && ln != null && rn != null) {
                return ln.add(rn);
            }
            if (right instanceof Number && ln != null && rn != null) {
                return ln.add(rn);
            }
            String lStr = left == null ? "" : String.valueOf(left);
            String rStr = right == null ? "" : String.valueOf(right);
            return lStr + rStr;
        }
        return toBigDecimal(left).add(toBigDecimal(right));
    }

    // ==================== Built-in Functions ====================

    private static boolean isSupportedFunction(String fnUpper) {
        return switch (fnUpper) {
            case "PARENT", "CHILD", "CONTAINS", "STARTSWITH", "ENDSWITH",
                 "LOWER", "UPPER", "TRIM", "LEN", "SUBSTR", "REPLACE", "CONCAT",
                 "ABS", "ROUND", "FLOOR", "CEIL", "MIN", "MAX", "SUM", "AVG",
                 "NUMBER", "COALESCE", "ISBLANK", "NOT", "IF", "TODAY", "NOW" -> true;
            default -> false;
        };
    }

    private static Object invokeFunction(String fn, List<Object> args, EvalContext ctx) {
        return switch (fn) {
            case "PARENT" -> {
                String name = args.isEmpty() || args.getFirst() == null ? "" : String.valueOf(args.getFirst()).trim();
                yield name.isEmpty() ? null : lookupIgnoreCase(ctx.parentRow(), name);
            }
            case "CHILD" -> {
                String name = args.isEmpty() || args.getFirst() == null ? "" : String.valueOf(args.getFirst()).trim();
                yield name.isEmpty() ? null : lookupIgnoreCase(ctx.childRow(), name);
            }
            case "CONTAINS" -> {
                String hay = argStr(args, 0).toLowerCase(Locale.ROOT);
                String needle = argStr(args, 1).toLowerCase(Locale.ROOT);
                yield needle.isEmpty() || hay.contains(needle);
            }
            case "STARTSWITH" -> argStr(args, 0).toLowerCase(Locale.ROOT)
                    .startsWith(argStr(args, 1).toLowerCase(Locale.ROOT));
            case "ENDSWITH" -> argStr(args, 0).toLowerCase(Locale.ROOT)
                    .endsWith(argStr(args, 1).toLowerCase(Locale.ROOT));
            case "LOWER" -> argStr(args, 0).toLowerCase(Locale.ROOT);
            case "UPPER" -> argStr(args, 0).toUpperCase(Locale.ROOT);
            case "TRIM" -> argStr(args, 0).trim();
            case "LEN" -> {
                Object v = args.isEmpty() ? null : args.getFirst();
                if (v == null) {
                    yield 0;
                }
                if (v instanceof Collection<?> col) {
                    yield col.size();
                }
                yield String.valueOf(v).length();
            }
            case "SUBSTR" -> {
                String src = argStr(args, 0);
                long rawStart = args.size() > 1 ? toBigDecimal(args.get(1)).longValue() : 0L;
                int start = (int) Math.clamp(rawStart, 0L, src.length());
                if (start >= src.length()) {
                    yield "";
                }
                if (args.size() > 2 && args.get(2) != null) {
                    long rawLen = toBigDecimal(args.get(2)).longValue();
                    int length = (int) Math.clamp(rawLen, 0L, src.length() - start);
                    yield src.substring(start, start + length);
                }
                yield src.substring(start);
            }
            case "REPLACE" -> {
                String src = argStr(args, 0);
                String target = argStr(args, 1);
                String repl = argStr(args, 2);
                yield target.isEmpty() ? src : src.replace(target, repl);
            }
            case "CONCAT" -> {
                StringBuilder sb = new StringBuilder();
                for (Object a : flatten(args)) {
                    if (a != null) {
                        sb.append(a);
                    }
                }
                yield sb.toString();
            }
            case "ABS" -> args.isEmpty() ? BigDecimal.ZERO : toBigDecimal(args.getFirst()).abs();
            case "ROUND" -> {
                BigDecimal n = args.isEmpty() ? BigDecimal.ZERO : toBigDecimal(args.getFirst());
                int digits = args.size() > 1 ? Math.clamp(toBigDecimal(args.get(1)).intValue(), 0, 10) : 0;
                yield n.setScale(digits, java.math.RoundingMode.HALF_UP);
            }
            case "FLOOR" -> args.isEmpty() ? BigDecimal.ZERO
                    : toBigDecimal(args.getFirst()).setScale(0, java.math.RoundingMode.FLOOR);
            case "CEIL" -> args.isEmpty() ? BigDecimal.ZERO
                    : toBigDecimal(args.getFirst()).setScale(0, java.math.RoundingMode.CEILING);
            case "MIN" -> {
                BigDecimal best = null;
                for (Object a : flatten(args)) {
                    BigDecimal bd = tryParseBigDecimal(a);
                    if (bd != null && (best == null || bd.compareTo(best) < 0)) {
                        best = bd;
                    }
                }
                yield best == null ? BigDecimal.ZERO : best;
            }
            case "MAX" -> {
                BigDecimal best = null;
                for (Object a : flatten(args)) {
                    BigDecimal bd = tryParseBigDecimal(a);
                    if (bd != null && (best == null || bd.compareTo(best) > 0)) {
                        best = bd;
                    }
                }
                yield best == null ? BigDecimal.ZERO : best;
            }
            case "SUM" -> {
                BigDecimal total = BigDecimal.ZERO;
                for (Object a : flatten(args)) {
                    BigDecimal bd = tryParseBigDecimal(a);
                    if (bd != null) {
                        total = total.add(bd);
                    }
                }
                yield total;
            }
            case "AVG" -> {
                BigDecimal total = BigDecimal.ZERO;
                int count = 0;
                for (Object a : flatten(args)) {
                    BigDecimal bd = tryParseBigDecimal(a);
                    if (bd != null) {
                        total = total.add(bd);
                        count++;
                    }
                }
                yield count == 0 ? BigDecimal.ZERO
                        : total.divide(BigDecimal.valueOf(count), 10, java.math.RoundingMode.HALF_UP).stripTrailingZeros();
            }
            case "NUMBER" -> {
                BigDecimal bd = args.isEmpty() ? null : tryParseBigDecimal(args.getFirst());
                yield bd == null ? BigDecimal.ZERO : bd;
            }
            case "COALESCE" -> {
                for (Object a : args) {
                    if (!isBlank(a)) {
                        yield a;
                    }
                }
                yield null;
            }
            case "ISBLANK" -> args.isEmpty() || isBlank(args.getFirst());
            case "NOT" -> args.isEmpty() || !isTruthy(args.getFirst());
            case "IF" -> isTruthy(args.isEmpty() ? null : args.getFirst())
                    ? (args.size() > 1 ? args.get(1) : null)
                    : (args.size() > 2 ? args.get(2) : null);
            case "TODAY" -> LocalDate.now().toString();
            case "NOW" -> Instant.now().toString();
            default -> throw new IllegalStateException("Unsupported function: " + fn);
        };
    }

    // ==================== Value Helpers ====================

    public static boolean valuesEqual(Object a, Object b) {
        return compareEqual(a, b);
    }

    private static Object lookupIgnoreCase(Map<?, ?> map, String key) {
        if (map == null || key == null || BLOCKED_KEYS.contains(key)) {
            return null;
        }
        if (map.containsKey(key)) {
            return map.get(key);
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null && String.valueOf(entry.getKey()).equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static boolean compareEqual(Object a, Object b) {
        if (a == null && b == null) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        if (a instanceof Boolean || b instanceof Boolean) {
            Boolean ba = toStrictBoolean(a);
            Boolean bb = toStrictBoolean(b);
            return ba != null && ba.equals(bb);
        }
        BigDecimal ba = tryParseBigDecimal(a);
        BigDecimal bb = tryParseBigDecimal(b);
        if (ba != null && bb != null) {
            return ba.compareTo(bb) == 0;
        }
        return String.valueOf(a).trim().equalsIgnoreCase(String.valueOf(b).trim());
    }

    private static boolean compareOrdered(Object a, Object b, String op) {
        if (a == null || b == null) {
            return false;
        }
        BigDecimal ba = tryParseBigDecimal(a);
        BigDecimal bb = tryParseBigDecimal(b);
        int cmp;
        if (ba != null && bb != null) {
            cmp = ba.compareTo(bb);
        } else {
            cmp = String.valueOf(a).trim().compareToIgnoreCase(String.valueOf(b).trim());
        }
        return switch (op) {
            case "<" -> cmp < 0;
            case "<=" -> cmp <= 0;
            case ">" -> cmp > 0;
            case ">=" -> cmp >= 0;
            default -> false;
        };
    }

    private static Boolean toStrictBoolean(Object v) {
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof Number n) {
            double d = n.doubleValue();
            if (d == 1.0) return Boolean.TRUE;
            if (d == 0.0) return Boolean.FALSE;
            return null;
        }
        if (v instanceof String s) {
            String t = s.trim().toLowerCase(Locale.ROOT);
            if ("true".equals(t) || "1".equals(t)) return Boolean.TRUE;
            if ("false".equals(t) || "0".equals(t)) return Boolean.FALSE;
        }
        return null;
    }

    private static boolean matchesSqlLike(String text, String sqlPattern) {
        Pattern compiled = LIKE_PATTERN_CACHE.computeIfAbsent(sqlPattern, pat -> {
            StringBuilder regex = new StringBuilder("^");
            StringBuilder literal = new StringBuilder();
            boolean prevWildcard = false;
            for (int i = 0; i < pat.length(); i++) {
                char c = pat.charAt(i);
                if (c == '%') {
                    if (!literal.isEmpty()) {
                        regex.append(Pattern.quote(literal.toString()));
                        literal.setLength(0);
                    }
                    if (!prevWildcard) {
                        regex.append(".*");
                        prevWildcard = true;
                    }
                } else if (c == '_') {
                    if (!literal.isEmpty()) {
                        regex.append(Pattern.quote(literal.toString()));
                        literal.setLength(0);
                    }
                    regex.append('.');
                    prevWildcard = false;
                } else {
                    literal.append(c);
                    prevWildcard = false;
                }
            }
            if (!literal.isEmpty()) {
                regex.append(Pattern.quote(literal.toString()));
            }
            regex.append("$");
            return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        });
        return compiled.matcher(text).matches();
    }

    private static boolean isBlank(Object v) {
        return v == null || (v instanceof String s && s.trim().isEmpty());
    }

    private static boolean isTruthy(Object v) {
        return switch (v) {
            case null -> false;
            case Boolean b -> b;
            case BigDecimal bd -> bd.compareTo(BigDecimal.ZERO) != 0;
            case Number n -> {
                double d = n.doubleValue();
                yield d != 0.0 && !Double.isNaN(d);
            }
            case String s -> {
                String t = s.trim().toLowerCase(Locale.ROOT);
                yield !t.isEmpty() && !"false".equals(t) && !"0".equals(t);
            }
            case Collection<?> col -> !col.isEmpty();
            default -> true;
        };
    }

    private static BigDecimal toBigDecimal(Object v) {
        if (v == null) {
            return BigDecimal.ZERO;
        }
        if (v instanceof Boolean b) {
            return b ? BigDecimal.ONE : BigDecimal.ZERO;
        }
        BigDecimal bd = tryParseBigDecimal(v);
        return bd == null ? BigDecimal.ZERO : bd;
    }

    private static BigDecimal tryParseBigDecimal(Object v) {
        if (v == null || v instanceof Boolean) {
            return null;
        }
        if (v instanceof BigDecimal bd) {
            return bd;
        }
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
            return BigDecimal.valueOf(((Number) v).longValue());
        }
        if (v instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) {
                return null;
            }
            return BigDecimal.valueOf(d);
        }
        String text = String.valueOf(v).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String argStr(List<Object> args, int idx) {
        if (idx >= args.size() || args.get(idx) == null) {
            return "";
        }
        return String.valueOf(args.get(idx));
    }

    private static List<Object> flatten(List<Object> args) {
        List<Object> out = new ArrayList<>();
        for (Object a : args) {
            if (a instanceof Collection<?> col) {
                out.addAll(col);
            } else {
                out.add(a);
            }
        }
        return out;
    }
}
