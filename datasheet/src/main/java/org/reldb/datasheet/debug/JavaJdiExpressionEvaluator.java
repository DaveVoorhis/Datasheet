package org.reldb.datasheet.debug;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ArrayReference;
import com.sun.jdi.BooleanValue;
import com.sun.jdi.ByteValue;
import com.sun.jdi.CharValue;
import com.sun.jdi.ClassType;
import com.sun.jdi.DoubleValue;
import com.sun.jdi.Field;
import com.sun.jdi.FloatValue;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.LongValue;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveValue;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ShortValue;
import com.sun.jdi.StackFrame;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recursive-descent expression evaluator and logpoint template renderer operating
 * against a paused JDI {@link ThreadReference} frame. Always re-acquires the frame
 * after any remote {@code invokeMethod} to avoid {@code InvalidStackFrameException}.
 */
public final class JavaJdiExpressionEvaluator {

    private static final Pattern LOGPOINT_PATTERN = Pattern.compile("\\{([^{}]+)}");

    private final ThreadReference thread;
    private final int frameIndex;
    private final VirtualMachine vm;
    private final String src;
    private int pos;

    private JavaJdiExpressionEvaluator(ThreadReference thread, int frameIndex, String expression) {
        this.thread = thread;
        this.frameIndex = frameIndex;
        this.vm = thread.virtualMachine();
        this.src = expression == null ? "" : expression.trim();
        this.pos = 0;
    }

    public static Value evaluate(ThreadReference thread, int frameIndex, String expression) throws Exception {
        JavaJdiExpressionEvaluator eval = new JavaJdiExpressionEvaluator(thread, frameIndex, expression);
        if (eval.src.isEmpty()) {
            throw new IllegalArgumentException("Empty expression");
        }
        Value result = eval.parseTernary();
        eval.skipWs();
        if (eval.pos < eval.src.length()) {
            throw new IllegalArgumentException("Unexpected token near: " + eval.src.substring(eval.pos));
        }
        return result;
    }

    public static String interpolateLogpoint(ThreadReference thread, int frameIndex, String template) {
        Matcher m = LOGPOINT_PATTERN.matcher(template == null ? "" : template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String expr = m.group(1).trim();
            String text;
            try {
                Value val = evaluate(thread, frameIndex, expr);
                text = formatRawValue(thread, val);
            } catch (Exception e) {
                text = "<err: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()) + ">";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(text));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public static String formatValue(ThreadReference thread, Value val) {
        return switch (val) {
            case null -> "null";
            case StringReference sr -> "\"" + sr.value() + "\"";
            case CharValue cv -> "'" + cv.value() + "'";
            case PrimitiveValue _ -> val.toString();
            case ArrayReference arr -> arr.referenceType().name() + "[" + arr.length() + "]";
            case ObjectReference obj -> {
                try {
                    ReferenceType rt = obj.referenceType();
                    List<Method> ts = rt.methodsByName("toString", "()Ljava/lang/String;");
                    if (!ts.isEmpty() && thread != null) {
                        Value res = obj.invokeMethod(thread, ts.getFirst(), List.of(), ObjectReference.INVOKE_SINGLE_THREADED);
                        if (res instanceof StringReference s) {
                            String str = s.value();
                            yield str.length() > 300 ? str.substring(0, 299) + "…" : str;
                        }
                    }
                } catch (Exception ignored) {
                }
                yield obj.referenceType().name() + "@" + obj.uniqueID();
            }
            default -> val.toString();
        };
    }

    public static String formatRawValue(ThreadReference thread, Value val) {
        if (val == null) {
            return "null";
        }
        if (val instanceof StringReference sr) {
            return sr.value();
        }
        return formatValue(thread, val);
    }

    public static boolean isTruthy(ThreadReference thread, Value val) {
        return switch (val) {
            case null -> false;
            case BooleanValue bv -> bv.value();
            case PrimitiveValue pv -> toDouble(pv) != 0.0;
            case StringReference sr -> !sr.value().isEmpty();
            case ObjectReference obj when obj.referenceType().name().equals("java.lang.Boolean") && thread != null -> {
                try {
                    Method m = obj.referenceType().methodsByName("booleanValue", "()Z").getFirst();
                    Value r = obj.invokeMethod(thread, m, List.of(), ObjectReference.INVOKE_SINGLE_THREADED);
                    yield r instanceof BooleanValue b && b.value();
                } catch (Exception ignored) {
                    yield true;
                }
            }
            default -> true;
        };
    }

    private StackFrame currentFrame() throws Exception {
        return thread.frame(frameIndex);
    }

    private Value parseTernary() throws Exception {
        Value cond = parseOr();
        skipWs();
        if (consume('?')) {
            Value whenTrue = parseTernary();
            expect(':');
            Value whenFalse = parseTernary();
            return isTruthy(thread, cond) ? whenTrue : whenFalse;
        }
        return cond;
    }

    private Value parseOr() throws Exception {
        Value left = parseAnd();
        while (true) {
            skipWs();
            if (consumeStr("||")) {
                if (isTruthy(thread, left)) {
                    parseAnd(); // consume RHS syntax
                    left = vm.mirrorOf(true);
                } else {
                    left = vm.mirrorOf(isTruthy(thread, parseAnd()));
                }
            } else {
                break;
            }
        }
        return left;
    }

    private Value parseAnd() throws Exception {
        Value left = parseEquality();
        while (true) {
            skipWs();
            if (consumeStr("&&")) {
                if (!isTruthy(thread, left)) {
                    parseEquality(); // consume RHS syntax
                    left = vm.mirrorOf(false);
                } else {
                    left = vm.mirrorOf(isTruthy(thread, parseEquality()));
                }
            } else {
                break;
            }
        }
        return left;
    }

    private Value parseEquality() throws Exception {
        Value left = parseRelational();
        while (true) {
            skipWs();
            if (consumeStr("==")) {
                Value right = parseRelational();
                left = vm.mirrorOf(areEqual(left, right));
            } else if (consumeStr("!=")) {
                Value right = parseRelational();
                left = vm.mirrorOf(!areEqual(left, right));
            } else {
                break;
            }
        }
        return left;
    }

    private Value parseRelational() throws Exception {
        Value left = parseAdditive();
        while (true) {
            skipWs();
            if (consumeStr("<=")) {
                left = vm.mirrorOf(compareNumbers(left, parseAdditive()) <= 0);
            } else if (consumeStr(">=")) {
                left = vm.mirrorOf(compareNumbers(left, parseAdditive()) >= 0);
            } else if (consume('<')) {
                left = vm.mirrorOf(compareNumbers(left, parseAdditive()) < 0);
            } else if (consume('>')) {
                left = vm.mirrorOf(compareNumbers(left, parseAdditive()) > 0);
            } else {
                break;
            }
        }
        return left;
    }

    private Value parseAdditive() throws Exception {
        Value left = parseMultiplicative();
        while (true) {
            skipWs();
            if (consume('+')) {
                Value right = parseMultiplicative();
                if (left instanceof StringReference || right instanceof StringReference) {
                    left = vm.mirrorOf(formatRawValue(thread, left) + formatRawValue(thread, right));
                } else {
                    left = addNumbers(left, right);
                }
            } else if (consume('-')) {
                Value right = parseMultiplicative();
                left = subNumbers(left, right);
            } else {
                break;
            }
        }
        return left;
    }

    private Value parseMultiplicative() throws Exception {
        Value left = parseUnary();
        while (true) {
            skipWs();
            if (consume('*')) {
                left = mulNumbers(left, parseUnary());
            } else if (consume('/')) {
                left = divNumbers(left, parseUnary());
            } else if (consume('%')) {
                left = modNumbers(left, parseUnary());
            } else {
                break;
            }
        }
        return left;
    }

    private Value parseUnary() throws Exception {
        skipWs();
        if (consume('!')) {
            return vm.mirrorOf(!isTruthy(thread, parseUnary()));
        }
        if (consume('-')) {
            Value v = parseUnary();
            if (isFloating(v)) {
                return vm.mirrorOf(-toDouble(v));
            }
            return vm.mirrorOf(-toLong(v));
        }
        if (consume('+')) {
            return parseUnary();
        }
        return parsePostfix();
    }

    private Value parsePostfix() throws Exception {
        Value base = parsePrimary();
        while (true) {
            skipWs();
            if (consume('.')) {
                String member = readIdent();
                skipWs();
                if (consume('(')) {
                    List<Value> args = parseArgList();
                    base = invokeOnValue(base, member, args);
                } else {
                    base = accessField(base, member);
                }
            } else if (consume('[')) {
                Value idxVal = parseTernary();
                expect(']');
                if (!(base instanceof ArrayReference arr)) {
                    throw new IllegalArgumentException("Cannot index non-array value");
                }
                int idx = (int) toLong(idxVal);
                base = arr.getValue(idx);
            } else {
                break;
            }
        }
        return base;
    }

    private Value parsePrimary() throws Exception {
        skipWs();
        if (pos >= src.length()) {
            throw new IllegalArgumentException("Unexpected end of expression");
        }
        char c = src.charAt(pos);
        if (c == '(') {
            pos++;
            Value inner = parseTernary();
            expect(')');
            return inner;
        }
        if (c == '"') {
            return vm.mirrorOf(readStringLiteral('"'));
        }
        if (c == '\'') {
            String s = readStringLiteral('\'');
            if (s.length() != 1) {
                throw new IllegalArgumentException("Invalid char literal");
            }
            return vm.mirrorOf(s.charAt(0));
        }
        if (Character.isDigit(c)) {
            return readNumberLiteral();
        }
        if (isIdentStart(c)) {
            String ident = readIdent();
            skipWs();
            if (consume('(')) {
                List<Value> args = parseArgList();
                return invokeUnqualifiedMethod(ident, args);
            }
            return switch (ident) {
                case "true" -> vm.mirrorOf(true);
                case "false" -> vm.mirrorOf(false);
                case "null" -> null;
                case "this" -> currentFrame().thisObject();
                default -> resolveIdentifier(ident);
            };
        }
        throw new IllegalArgumentException("Unexpected character '" + c + "' in expression");
    }

    private List<Value> parseArgList() throws Exception {
        List<Value> args = new ArrayList<>();
        skipWs();
        if (consume(')')) {
            return args;
        }
        while (true) {
            args.add(parseTernary());
            skipWs();
            if (consume(',')) {
                continue;
            }
            expect(')');
            break;
        }
        return args;
    }

    private Value resolveIdentifier(String name) throws Exception {
        StackFrame frame = currentFrame();
        try {
            LocalVariable lv = frame.visibleVariableByName(name);
            if (lv != null) {
                return frame.getValue(lv);
            }
        } catch (AbsentInformationException ignored) {
        }
        ObjectReference self = frame.thisObject();
        if (self != null) {
            Field f = self.referenceType().fieldByName(name);
            if (f != null) {
                return self.getValue(f);
            }
        }
        ReferenceType decl = frame.location().declaringType();
        if (decl != null) {
            Field sf = decl.fieldByName(name);
            if (sf != null && sf.isStatic()) {
                return decl.getValue(sf);
            }
        }
        // Check if identifier names a loaded class (for static access like Math.max)
        List<ReferenceType> loaded = vm.classesByName(name);
        if (loaded.isEmpty()) {
            loaded = vm.classesByName("java.lang." + name);
        }
        if (!loaded.isEmpty() && loaded.getFirst() instanceof ClassType ct) {
            return ct.classObject();
        }
        throw new IllegalArgumentException("Unknown variable or field: " + name);
    }

    private Value accessField(Value base, String member) {
        return switch (base) {
            case null -> throw new NullPointerException("Cannot read field '" + member + "' of null");
            case ArrayReference arr when "length".equals(member) -> vm.mirrorOf(arr.length());
            case ObjectReference obj -> {
                ReferenceType rt = obj.referenceType();
                Field f = rt.fieldByName(member);
                if (f != null) {
                    yield obj.getValue(f);
                }
                // Support static field access when base is a java.lang.Class mirror
                if (obj instanceof com.sun.jdi.ClassObjectReference cor) {
                    ReferenceType reflected = cor.reflectedType();
                    Field sf = reflected.fieldByName(member);
                    if (sf != null && sf.isStatic()) {
                        yield reflected.getValue(sf);
                    }
                }
                throw new IllegalArgumentException("Field '" + member + "' not found on " + rt.name());
            }
            default -> throw new IllegalArgumentException("Cannot access field '" + member + "' on primitive value");
        };
    }

    private Value invokeUnqualifiedMethod(String name, List<Value> args) throws Exception {
        StackFrame frame = currentFrame();
        ObjectReference self = frame.thisObject();
        if (self != null) {
            Method m = findMatchingMethod(self.referenceType(), name, args);
            if (m != null) {
                return self.invokeMethod(thread, m, coerceArgs(m, args), ObjectReference.INVOKE_SINGLE_THREADED);
            }
        }
        ReferenceType decl = frame.location().declaringType();
        if (decl instanceof ClassType ct) {
            Method sm = findMatchingMethod(ct, name, args);
            if (sm != null && sm.isStatic()) {
                return ct.invokeMethod(thread, sm, coerceArgs(sm, args), ClassType.INVOKE_SINGLE_THREADED);
            }
        }
        throw new IllegalArgumentException("Method '" + name + "' not found");
    }

    private Value invokeOnValue(Value base, String methodName, List<Value> args) throws Exception {
        if (base == null) {
            throw new NullPointerException("Cannot invoke '" + methodName + "' on null");
        }
        if (!(base instanceof ObjectReference obj)) {
            throw new IllegalArgumentException("Cannot invoke '" + methodName + "' on primitive value");
        }
        if (obj instanceof com.sun.jdi.ClassObjectReference cor && cor.reflectedType() instanceof ClassType ct) {
            Method sm = findMatchingMethod(ct, methodName, args);
            if (sm != null && sm.isStatic()) {
                return ct.invokeMethod(thread, sm, coerceArgs(sm, args), ClassType.INVOKE_SINGLE_THREADED);
            }
        }
        Method m = findMatchingMethod(obj.referenceType(), methodName, args);
        if (m == null) {
            throw new IllegalArgumentException("Method '" + methodName + "' not found on " + obj.referenceType().name());
        }
        return obj.invokeMethod(thread, m, coerceArgs(m, args), ObjectReference.INVOKE_SINGLE_THREADED);
    }

    private Method findMatchingMethod(ReferenceType rt, String name, List<Value> args) {
        List<Method> candidates = rt.methodsByName(name);
        Method fallback = null;
        for (Method m : candidates) {
            List<String> paramTypes = m.argumentTypeNames();
            if (paramTypes.size() != args.size()) {
                continue;
            }
            if (argsCompatible(paramTypes, args)) {
                return m;
            }
            if (fallback == null) {
                fallback = m;
            }
        }
        return fallback;
    }

    private static boolean argsCompatible(List<String> paramTypes, List<Value> args) {
        for (int i = 0; i < paramTypes.size(); i++) {
            Value a = args.get(i);
            String pt = paramTypes.get(i);
            if (a == null) {
                if (isPrimitiveTypeName(pt)) return false;
                continue;
            }
            String at = a.type().name();
            if (pt.equals(at) || "java.lang.Object".equals(pt) || "java.lang.CharSequence".equals(pt) && "java.lang.String".equals(at)) {
                continue;
            }
            if (isNumericTypeName(pt) && isNumericTypeName(at)) {
                continue;
            }
            if (a instanceof ObjectReference obj && implementsOrExtends(obj.referenceType(), pt)) {
                continue;
            }
            return false;
        }
        return true;
    }

    private List<Value> coerceArgs(Method m, List<Value> args) {
        List<String> paramTypes = m.argumentTypeNames();
        List<Value> out = new ArrayList<>(args.size());
        for (int i = 0; i < args.size(); i++) {
            Value a = args.get(i);
            String pt = paramTypes.get(i);
            if (a instanceof PrimitiveValue) {
                out.add(switch (pt) {
                    case "double" -> vm.mirrorOf(toDouble(a));
                    case "float" -> vm.mirrorOf((float) toDouble(a));
                    case "long" -> vm.mirrorOf(toLong(a));
                    case "int" -> vm.mirrorOf((int) toLong(a));
                    case "short" -> vm.mirrorOf((short) toLong(a));
                    case "byte" -> vm.mirrorOf((byte) toLong(a));
                    default -> a;
                });
            } else {
                out.add(a);
            }
        }
        return out;
    }

    private static boolean implementsOrExtends(ReferenceType rt, String targetName) {
        if (rt == null) return false;
        if (rt.name().equals(targetName)) return true;
        if (rt instanceof ClassType ct) {
            if (implementsOrExtends(ct.superclass(), targetName)) return true;
            for (var iface : ct.allInterfaces()) {
                if (iface.name().equals(targetName)) return true;
            }
        }
        return false;
    }

    private static boolean isPrimitiveTypeName(String t) {
        return "boolean".equals(t) || "byte".equals(t) || "short".equals(t) || "char".equals(t)
                || "int".equals(t) || "long".equals(t) || "float".equals(t) || "double".equals(t);
    }

    private static boolean isNumericTypeName(String t) {
        return "byte".equals(t) || "short".equals(t) || "int".equals(t) || "long".equals(t)
                || "float".equals(t) || "double".equals(t);
    }

    private boolean areEqual(Value a, Value b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return switch (a) {
            case StringReference sa when b instanceof StringReference sb -> sa.value().equals(sb.value());
            case BooleanValue ba when b instanceof BooleanValue bb -> ba.value() == bb.value();
            case PrimitiveValue _ when b instanceof PrimitiveValue -> (isFloating(a) || isFloating(b))
                    ? Double.compare(toDouble(a), toDouble(b)) == 0
                    : toLong(a) == toLong(b);
            case ObjectReference oa when b instanceof ObjectReference ob -> oa.uniqueID() == ob.uniqueID();
            default -> a.equals(b);
        };
    }

    private static int compareNumbers(Value a, Value b) {
        if (isFloating(a) || isFloating(b)) {
            return Double.compare(toDouble(a), toDouble(b));
        }
        return Long.compare(toLong(a), toLong(b));
    }

    private Value addNumbers(Value a, Value b) {
        return (isFloating(a) || isFloating(b)) ? vm.mirrorOf(toDouble(a) + toDouble(b)) : vm.mirrorOf(toLong(a) + toLong(b));
    }

    private Value subNumbers(Value a, Value b) {
        return (isFloating(a) || isFloating(b)) ? vm.mirrorOf(toDouble(a) - toDouble(b)) : vm.mirrorOf(toLong(a) - toLong(b));
    }

    private Value mulNumbers(Value a, Value b) {
        return (isFloating(a) || isFloating(b)) ? vm.mirrorOf(toDouble(a) * toDouble(b)) : vm.mirrorOf(toLong(a) * toLong(b));
    }

    private Value divNumbers(Value a, Value b) {
        return (isFloating(a) || isFloating(b)) ? vm.mirrorOf(toDouble(a) / toDouble(b)) : vm.mirrorOf(toLong(a) / toLong(b));
    }

    private Value modNumbers(Value a, Value b) {
        return (isFloating(a) || isFloating(b)) ? vm.mirrorOf(toDouble(a) % toDouble(b)) : vm.mirrorOf(toLong(a) % toLong(b));
    }

    private static boolean isFloating(Value v) {
        return v instanceof DoubleValue || v instanceof FloatValue;
    }

    private static double toDouble(Value v) {
        if (v instanceof DoubleValue d) return d.value();
        if (v instanceof FloatValue f) return f.value();
        if (v instanceof LongValue l) return l.value();
        if (v instanceof IntegerValue i) return i.value();
        if (v instanceof ShortValue s) return s.value();
        if (v instanceof ByteValue b) return b.value();
        if (v instanceof CharValue c) return c.value();
        throw new IllegalArgumentException("Expected numeric value, got: " + (v == null ? "null" : v.type().name()));
    }

    private static long toLong(Value v) {
        if (v instanceof LongValue l) return l.value();
        if (v instanceof IntegerValue i) return i.value();
        if (v instanceof ShortValue s) return s.value();
        if (v instanceof ByteValue b) return b.value();
        if (v instanceof CharValue c) return c.value();
        if (v instanceof DoubleValue d) return (long) d.value();
        if (v instanceof FloatValue f) return (long) f.value();
        throw new IllegalArgumentException("Expected integer value, got: " + (v == null ? "null" : v.type().name()));
    }

    private void skipWs() {
        while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
            pos++;
        }
    }

    private boolean consume(char ch) {
        if (pos < src.length() && src.charAt(pos) == ch) {
            pos++;
            return true;
        }
        return false;
    }

    private boolean consumeStr(String s) {
        if (src.startsWith(s, pos)) {
            pos += s.length();
            return true;
        }
        return false;
    }

    private void expect(char ch) {
        skipWs();
        if (!consume(ch)) {
            throw new IllegalArgumentException("Expected '" + ch + "' at position " + pos);
        }
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '$';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private String readIdent() {
        skipWs();
        int start = pos;
        if (pos >= src.length() || !isIdentStart(src.charAt(pos))) {
            throw new IllegalArgumentException("Expected identifier at position " + pos);
        }
        pos++;
        while (pos < src.length() && isIdentPart(src.charAt(pos))) {
            pos++;
        }
        return src.substring(start, pos);
    }

    private String readStringLiteral(char quote) {
        pos++; // skip opening quote
        StringBuilder sb = new StringBuilder();
        while (pos < src.length()) {
            char c = src.charAt(pos++);
            if (c == '\\' && pos < src.length()) {
                char esc = src.charAt(pos++);
                sb.append(switch (esc) {
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    case '"' -> '"';
                    case '\'' -> '\'';
                    case '\\' -> '\\';
                    default -> esc;
                });
            } else if (c == quote) {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        throw new IllegalArgumentException("Unterminated string literal");
    }

    private Value readNumberLiteral() {
        int start = pos;
        boolean isFloat = false;
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (Character.isDigit(c)) {
                pos++;
            } else if (c == '.' && !isFloat && pos + 1 < src.length() && Character.isDigit(src.charAt(pos + 1))) {
                isFloat = true;
                pos++;
            } else {
                break;
            }
        }
        boolean isLong = false;
        if (pos < src.length()) {
            char suf = src.charAt(pos);
            if (suf == 'L' || suf == 'l') {
                isLong = true;
                pos++;
            } else if (suf == 'D' || suf == 'd' || suf == 'F' || suf == 'f') {
                isFloat = true;
                pos++;
            }
        }
        String numText = src.substring(start, pos);
        if (numText.endsWith("L") || numText.endsWith("l") || numText.endsWith("D") || numText.endsWith("d")
                || numText.endsWith("F") || numText.endsWith("f")) {
            numText = numText.substring(0, numText.length() - 1);
        }
        if (isFloat) {
            return vm.mirrorOf(Double.parseDouble(numText));
        }
        if (isLong) {
            return vm.mirrorOf(Long.parseLong(numText));
        }
        try {
            return vm.mirrorOf(Integer.parseInt(numText));
        } catch (NumberFormatException e) {
            return vm.mirrorOf(Long.parseLong(numText));
        }
    }
}
