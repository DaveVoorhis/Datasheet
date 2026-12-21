package org.reldb.datasheet.execution;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Optimistic concurrency precondition passed into {@link GuardedMutationService}
 * update and delete operations.
 *
 * <p>{@code expectedValues} may legitimately map a column name to {@code null}
 * (asserting that the current SQL column value is {@code NULL}), so the map is
 * wrapped with {@link Collections#unmodifiableMap} rather than {@code Map.copyOf}.
 */
public record RowPrecondition(String ifMatch, Map<String, Object> expectedValues) {

    public static final RowPrecondition NONE = new RowPrecondition(null, Collections.emptyMap());

    public RowPrecondition {
        ifMatch = (ifMatch == null || ifMatch.isBlank()) ? null : ifMatch.trim();
        expectedValues = (expectedValues == null || expectedValues.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(expectedValues));
    }

    public static RowPrecondition ofIfMatch(String ifMatch) {
        return of(ifMatch, null);
    }

    public static RowPrecondition of(String ifMatch, Map<String, Object> expectedValues) {
        String norm = (ifMatch == null || ifMatch.isBlank()) ? null : ifMatch.trim();
        boolean hasExpected = expectedValues != null && !expectedValues.isEmpty();
        if (norm == null && !hasExpected) {
            return NONE;
        }
        return new RowPrecondition(norm, hasExpected ? expectedValues : Collections.emptyMap());
    }

    public boolean hasIfMatch() {
        return ifMatch != null && !ifMatch.isBlank();
    }

    public boolean hasExpectedValues() {
        return !expectedValues.isEmpty();
    }

    public boolean isEmpty() {
        return !hasIfMatch() && !hasExpectedValues();
    }
}
