package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.EqualsAndHashCode;
import lombok.RequiredArgsConstructor;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * Typed wrapper around a grid cell value, providing safe conversions for plugin logic.
 */
@EqualsAndHashCode
@RequiredArgsConstructor(onConstructor_ = @JsonCreator)
public final class CellValue {

    private static final CellValue NULL = new CellValue(null);

    private final Object value;

    public static CellValue of(Object value) {
        return value == null ? NULL : new CellValue(value);
    }

    public static CellValue empty() {
        return NULL;
    }

    @JsonValue
    public Object raw() {
        return value;
    }

    public boolean isNull() {
        return value == null;
    }

    public String asString() {
        return value == null ? null : String.valueOf(value);
    }

    public double asDouble() {
        if (value == null) {
            throw new IllegalStateException("Cell value is null");
        }
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        return Double.parseDouble(value.toString().trim());
    }

    public long asLong() {
        if (value == null) {
            throw new IllegalStateException("Cell value is null");
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        return Long.parseLong(value.toString().trim());
    }

    public int asInt() {
        if (value == null) {
            throw new IllegalStateException("Cell value is null");
        }
        if (value instanceof Number n) {
            return n.intValue();
        }
        return Integer.parseInt(value.toString().trim());
    }

    public BigDecimal asDecimal() {
        return switch (value) {
            case null -> throw new IllegalStateException("Cell value is null");
            case BigDecimal bd -> bd;
            case BigInteger bi -> new BigDecimal(bi);
            case Byte b -> BigDecimal.valueOf(b.longValue());
            case Short s -> BigDecimal.valueOf(s.longValue());
            case Integer i -> BigDecimal.valueOf(i.longValue());
            case Long l -> BigDecimal.valueOf(l);
            case Float f -> {
                if (!Float.isFinite(f)) {
                    throw new NumberFormatException("Non-finite float value: " + f);
                }
                yield new BigDecimal(Float.toString(f));
            }
            case Double d -> {
                if (!Double.isFinite(d)) {
                    throw new NumberFormatException("Non-finite double value: " + d);
                }
                yield BigDecimal.valueOf(d);
            }
            case Number n -> new BigDecimal(n.toString());
            default -> new BigDecimal(value.toString().trim());
        };
    }

    public boolean asBoolean() {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        return Boolean.parseBoolean(value.toString().trim());
    }

    @Override
    public String toString() {
        return String.valueOf(value);
    }
}
