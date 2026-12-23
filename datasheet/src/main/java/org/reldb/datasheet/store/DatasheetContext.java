package org.reldb.datasheet.store;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Thread-local carrier for the request-scoped (or tool/worker-scoped) datasheet ID
 * and {@link DatasheetRuntime}, enabling concurrent multi-datasheet isolation across
 * IAM evaluation, event publishing, 2PC transactions, and downstream services.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DatasheetContext {

    @FunctionalInterface
    public interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    @FunctionalInterface
    public interface ThrowingRunnable {
        void run() throws Exception;
    }

    public record Scope(String datasheetId, DatasheetRuntime runtime) {
    }

    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();

    public static void set(DatasheetRuntime runtime) {
        if (runtime == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(new Scope(runtime.getId(), runtime));
        }
    }

    public static void setId(String datasheetId) {
        if (datasheetId == null || datasheetId.isBlank()) {
            CURRENT.remove();
        } else {
            Scope existing = CURRENT.get();
            DatasheetRuntime rt = (existing != null && datasheetId.equalsIgnoreCase(existing.datasheetId()))
                    ? existing.runtime()
                    : null;
            CURRENT.set(new Scope(datasheetId.trim(), rt));
        }
    }

    public static Scope get() {
        return CURRENT.get();
    }

    public static DatasheetRuntime current() {
        Scope scope = CURRENT.get();
        return scope == null ? null : scope.runtime();
    }

    public static String currentId() {
        Scope scope = CURRENT.get();
        return scope == null ? null : scope.datasheetId();
    }

    public static String currentIdOrDefault(String fallback) {
        String id = currentId();
        return (id == null || id.isBlank()) ? fallback : id;
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static <T> T withRuntime(DatasheetRuntime runtime, ThrowingSupplier<T> action) throws Exception {
        Scope prev = CURRENT.get();
        set(runtime);
        try {
            return action.get();
        } finally {
            restore(prev);
        }
    }

    public static void runWithRuntime(DatasheetRuntime runtime, ThrowingRunnable action) throws Exception {
        Scope prev = CURRENT.get();
        set(runtime);
        try {
            action.run();
        } finally {
            restore(prev);
        }
    }

    public static <T> T withDatasheetId(String datasheetId, java.util.function.Supplier<T> action) {
        Scope prev = CURRENT.get();
        setId(datasheetId);
        try {
            return action.get();
        } finally {
            restore(prev);
        }
    }

    private static void restore(Scope prev) {
        if (prev == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(prev);
        }
    }
}
