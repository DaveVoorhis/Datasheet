package org.reldb.datasheet.cell.engine.util;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Thread-safe, O(1) case-insensitive named registry keyed by canonical lowercase ID.
 * Atomic swap on rename ensures concurrent readers never observe a missing entry.
 */
public abstract class AbstractNamedCatalog<T> {

    private final ConcurrentHashMap<String, T> entries = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();

    protected abstract String idOf(T item);

    protected String normalizeRawId(String rawId) {
        return rawId == null ? "" : rawId.trim();
    }

    protected String canonicalKey(String rawId) {
        return normalizeRawId(rawId).toLowerCase(Locale.ROOT);
    }

    protected String entityLabel() {
        return "entry";
    }

    public T register(T item) {
        if (item == null) {
            throw new IllegalArgumentException(entityLabel() + " must not be null");
        }
        String key = canonicalKey(idOf(item));
        if (key.isEmpty()) {
            throw new IllegalArgumentException(entityLabel() + " id must not be blank");
        }
        synchronized (writeLock) {
            entries.put(key, item);
        }
        return item;
    }

    public boolean unregister(String id) {
        String key = canonicalKey(id);
        if (key.isEmpty()) {
            return false;
        }
        synchronized (writeLock) {
            return entries.remove(key) != null;
        }
    }

    public boolean contains(String id) {
        String key = canonicalKey(id);
        return !key.isEmpty() && entries.containsKey(key);
    }

    public Optional<T> find(String id) {
        String key = canonicalKey(id);
        if (key.isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(entries.get(key));
    }

    public T get(String id) {
        return find(id)
                .orElseThrow(() -> new IllegalArgumentException("Unknown " + entityLabel() + ": " + id));
    }

    public T rename(String oldId, String newId, Function<T, T> withNewId) {
        String cleanOld = normalizeRawId(oldId);
        String cleanNew = normalizeRawId(newId);
        if (cleanOld.isEmpty() || cleanNew.isEmpty()) {
            throw new IllegalArgumentException(entityLabel() + " id must not be blank");
        }
        String oldKey = cleanOld.toLowerCase(Locale.ROOT);
        String newKey = cleanNew.toLowerCase(Locale.ROOT);
        synchronized (writeLock) {
            T existing = entries.get(oldKey);
            if (existing == null) {
                throw new IllegalArgumentException("Unknown " + entityLabel() + ": " + oldId);
            }
            String actualOldId = idOf(existing);
            if (actualOldId.equals(cleanNew)) {
                return existing;
            }
            if (!oldKey.equals(newKey) && entries.containsKey(newKey)) {
                throw new IllegalArgumentException(entityLabel() + " already exists: " + cleanNew);
            }
            T updated = withNewId.apply(existing);
            entries.put(newKey, updated);
            if (!oldKey.equals(newKey)) {
                entries.remove(oldKey);
            }
            return updated;
        }
    }

    public List<T> listAll() {
        return entries.values().stream()
                .sorted(Comparator.comparing(this::idOf, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public int size() {
        return entries.size();
    }

    public void clear() {
        synchronized (writeLock) {
            entries.clear();
        }
    }
}
