package org.reldb.datasheet.stream;

import io.vertx.core.Vertx;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Lightweight, ephemeral in-memory registry tracking which rows currently have
 * unsaved edits by active Grid, Form, or Standalone Application sessions.
 *
 * <p>Emits coarse {@code ROW_EDITING} snapshots over {@link GridEventBus}
 * whenever a table's editing set changes — never cell-level cursor positions.
 */
@Slf4j
public final class RowEditingRegistry implements AutoCloseable {

    public static final Duration DEFAULT_TTL = Duration.ofSeconds(60);
    private static final long REAPER_INTERVAL_MS = 15_000L;
    private static final int MAX_CLIENTS = 512;
    private static final int MAX_ROWS_PER_CLIENT = 64;
    private static final int MAX_CLIENT_ID_LENGTH = 128;

    private record TableKey(String datasheetId, String datasourceId, String tableName) {
        static TableKey of(String datasheetId, String datasourceId, String tableName) {
            return new TableKey(
                    normLower(datasheetId),
                    normLower(datasourceId),
                    normLower(tableName));
        }
    }

    private record EditorInfo(
            String clientId,
            String subject,
            boolean authenticated,
            String surface,
            String datasheetId,
            String datasourceId,
            String tableName,
            Set<String> rowKeys,
            Instant since,
            Instant updatedAt) {

        TableKey tableKey() {
            return TableKey.of(datasheetId, datasourceId, tableName);
        }

        Map<String, Object> toPublicMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("clientId", clientId);
            m.put("subject", subject);
            m.put("authenticated", authenticated);
            m.put("surface", surface);
            m.put("since", since.toString());
            return m;
        }
    }

    private record TableSnapshotEvent(
            String datasheetId,
            String datasourceId,
            String tableName,
            Map<String, List<Map<String, Object>>> editingRows) {
    }

    private final Vertx vertx;
    private final GridEventBus eventBus;
    private final Duration ttl;
    private final Supplier<Instant> clock;

    private final Object lock = new Object();
    private final Map<String, EditorInfo> byClientId = new LinkedHashMap<>();
    private long reaperTimerId = -1L;
    private boolean closed;

    public RowEditingRegistry(Vertx vertx, GridEventBus eventBus) {
        this(vertx, eventBus, DEFAULT_TTL, Instant::now);
    }

    RowEditingRegistry(Vertx vertx, GridEventBus eventBus, Duration ttl, Supplier<Instant> clock) {
        this.vertx = vertx;
        this.eventBus = eventBus;
        this.ttl = Objects.requireNonNull(ttl, "ttl");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public void start() {
        if (vertx == null) {
            return;
        }
        synchronized (lock) {
            if (closed || reaperTimerId != -1L) {
                return;
            }
            long intervalMs = Math.clamp(ttl.toMillis() / 4, 100L, REAPER_INTERVAL_MS);
            reaperTimerId = vertx.setPeriodic(intervalMs, _ -> evictExpired());
        }
    }

    public void updateClientEditing(
            String rawClientId,
            String rawSubject,
            boolean authenticated,
            String rawSurface,
            String rawDatasheetId,
            String rawDatasourceId,
            String rawTableName,
            Collection<String> rawRowKeys) {
        String clientId = normalizeClientId(rawClientId);
        if (clientId == null) {
            return;
        }
        String datasourceId = trimToNull(rawDatasourceId);
        String tableName = trimToNull(rawTableName);
        String datasheetId = trimToNull(rawDatasheetId);
        if (datasheetId == null) {
            datasheetId = "default";
        }
        Set<String> normalizedRows = normalizeRowKeys(rawRowKeys);
        String subject = trimToNull(rawSubject);
        if (subject == null) {
            subject = "anonymous";
        }
        String surface = normalizeSurface(rawSurface);

        List<TableSnapshotEvent> toPublish = new ArrayList<>();
        synchronized (lock) {
            if (closed) {
                return;
            }
            Instant now = clock.get();
            EditorInfo prev = byClientId.get(clientId);
            Map<TableKey, Map<String, List<Map<String, Object>>>> beforeSnapshots = new LinkedHashMap<>();
            Map<TableKey, String[]> displayNames = new LinkedHashMap<>();

            if (prev != null) {
                TableKey prevKey = prev.tableKey();
                beforeSnapshots.put(prevKey, snapshotLocked(prevKey));
                displayNames.put(prevKey, new String[]{prev.datasheetId(), prev.datasourceId(), prev.tableName()});
            }

            if (datasourceId == null || tableName == null || normalizedRows.isEmpty()) {
                byClientId.remove(clientId);
            } else {
                TableKey nextKey = TableKey.of(datasheetId, datasourceId, tableName);
                if (!beforeSnapshots.containsKey(nextKey)) {
                    beforeSnapshots.put(nextKey, snapshotLocked(nextKey));
                    displayNames.put(nextKey, new String[]{datasheetId, datasourceId, tableName});
                }
                Instant since = (prev != null && prev.tableKey().equals(nextKey)) ? prev.since() : now;
                evictOldestIfFullLocked(clientId);
                byClientId.put(clientId, new EditorInfo(
                        clientId, subject, authenticated, surface,
                        datasheetId, datasourceId, tableName,
                        normalizedRows, since, now));
            }

            for (Map.Entry<TableKey, Map<String, List<Map<String, Object>>>> entry : beforeSnapshots.entrySet()) {
                TableKey tk = entry.getKey();
                Map<String, List<Map<String, Object>>> after = snapshotLocked(tk);
                if (!snapshotSetsEqual(entry.getValue(), after)) {
                    String[] disp = displayNames.get(tk);
                    toPublish.add(new TableSnapshotEvent(disp[0], disp[1], disp[2], after));
                }
            }
        }
        publishAll(toPublish);
    }

    public void clearClient(String rawClientId) {
        String clientId = normalizeClientId(rawClientId);
        if (clientId == null) {
            return;
        }
        TableSnapshotEvent evt = null;
        synchronized (lock) {
            EditorInfo removed = byClientId.remove(clientId);
            if (removed != null) {
                TableKey tk = removed.tableKey();
                evt = new TableSnapshotEvent(
                        removed.datasheetId(), removed.datasourceId(), removed.tableName(), snapshotLocked(tk));
            }
        }
        if (evt != null) {
            publish(evt);
        }
    }

    public void clearRow(String rawDatasheetId, String rawDatasourceId, String rawTableName, String rawRowKey) {
        String datasourceId = trimToNull(rawDatasourceId);
        String tableName = trimToNull(rawTableName);
        String rowKey = trimToNull(rawRowKey);
        if (datasourceId == null || tableName == null || rowKey == null) {
            return;
        }
        String dsScope = normLower(rawDatasheetId);
        String targetDs = normLower(datasourceId);
        String targetTbl = normLower(tableName);

        List<TableSnapshotEvent> toPublish = new ArrayList<>();
        synchronized (lock) {
            Map<TableKey, String[]> affectedTables = new LinkedHashMap<>();
            Iterator<Map.Entry<String, EditorInfo>> it = byClientId.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, EditorInfo> entry = it.next();
                EditorInfo info = entry.getValue();
                boolean dsMatches = dsScope.isEmpty() || normLower(info.datasheetId()).equals(dsScope);
                if (!dsMatches
                        || !normLower(info.datasourceId()).equals(targetDs)
                        || !normLower(info.tableName()).equals(targetTbl)) {
                    continue;
                }
                if (!info.rowKeys().contains(rowKey)) {
                    continue;
                }
                Set<String> remaining = new LinkedHashSet<>(info.rowKeys());
                remaining.remove(rowKey);
                TableKey tk = info.tableKey();
                affectedTables.putIfAbsent(tk, new String[]{info.datasheetId(), info.datasourceId(), info.tableName()});
                if (remaining.isEmpty()) {
                    it.remove();
                } else {
                    entry.setValue(new EditorInfo(
                            info.clientId(), info.subject(), info.authenticated(), info.surface(),
                            info.datasheetId(), info.datasourceId(), info.tableName(),
                            Collections.unmodifiableSet(remaining), info.since(), info.updatedAt()));
                }
            }
            for (Map.Entry<TableKey, String[]> entry : affectedTables.entrySet()) {
                String[] disp = entry.getValue();
                toPublish.add(new TableSnapshotEvent(disp[0], disp[1], disp[2], snapshotLocked(entry.getKey())));
            }
        }
        publishAll(toPublish);
    }

    public void touchClient(String rawClientId) {
        String clientId = normalizeClientId(rawClientId);
        if (clientId == null) {
            return;
        }
        synchronized (lock) {
            if (closed) {
                return;
            }
            EditorInfo info = byClientId.get(clientId);
            if (info != null) {
                byClientId.put(clientId, new EditorInfo(
                        info.clientId(), info.subject(), info.authenticated(), info.surface(),
                        info.datasheetId(), info.datasourceId(), info.tableName(),
                        info.rowKeys(), info.since(), clock.get()));
            }
        }
    }

    public Map<String, List<Map<String, Object>>> snapshotForTable(
            String rawDatasheetId, String rawDatasourceId, String rawTableName) {
        String datasourceId = trimToNull(rawDatasourceId);
        String tableName = trimToNull(rawTableName);
        if (datasourceId == null || tableName == null) {
            return Map.of();
        }
        String datasheetId = trimToNull(rawDatasheetId);
        if (datasheetId == null) {
            datasheetId = "default";
        }
        TableKey tk = TableKey.of(datasheetId, datasourceId, tableName);
        synchronized (lock) {
            return snapshotLocked(tk);
        }
    }

    public void evictExpired() {
        List<TableSnapshotEvent> toPublish = new ArrayList<>();
        synchronized (lock) {
            if (closed || byClientId.isEmpty()) {
                return;
            }
            Instant now = clock.get();
            Map<TableKey, String[]> affected = new LinkedHashMap<>();
            Iterator<Map.Entry<String, EditorInfo>> it = byClientId.entrySet().iterator();
            while (it.hasNext()) {
                EditorInfo info = it.next().getValue();
                if (now.isAfter(info.updatedAt().plus(ttl))) {
                    affected.putIfAbsent(info.tableKey(),
                            new String[]{info.datasheetId(), info.datasourceId(), info.tableName()});
                    it.remove();
                }
            }
            for (Map.Entry<TableKey, String[]> entry : affected.entrySet()) {
                String[] disp = entry.getValue();
                toPublish.add(new TableSnapshotEvent(disp[0], disp[1], disp[2], snapshotLocked(entry.getKey())));
            }
        }
        publishAll(toPublish);
    }

    private Map<String, List<Map<String, Object>>> snapshotLocked(TableKey target) {
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        for (EditorInfo info : byClientId.values()) {
            if (!info.tableKey().equals(target)) {
                continue;
            }
            Map<String, Object> pub = info.toPublicMap();
            for (String rk : info.rowKeys()) {
                out.computeIfAbsent(rk, _ -> new ArrayList<>()).add(pub);
            }
        }
        return out;
    }

    private void evictOldestIfFullLocked(String incomingClientId) {
        if (byClientId.containsKey(incomingClientId) || byClientId.size() < MAX_CLIENTS) {
            return;
        }
        String oldestKey = null;
        Instant oldestSeen = null;
        for (Map.Entry<String, EditorInfo> entry : byClientId.entrySet()) {
            if (oldestSeen == null || entry.getValue().updatedAt().isBefore(oldestSeen)) {
                oldestSeen = entry.getValue().updatedAt();
                oldestKey = entry.getKey();
            }
        }
        if (oldestKey != null) {
            byClientId.remove(oldestKey);
        }
    }

    private void publishAll(List<TableSnapshotEvent> events) {
        for (TableSnapshotEvent evt : events) {
            publish(evt);
        }
    }

    private void publish(TableSnapshotEvent evt) {
        if (eventBus == null) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("datasheetId", evt.datasheetId());
            payload.put("editingRows", evt.editingRows());
            eventBus.publishForDatasheet(
                    evt.datasheetId(), "ROW_EDITING", evt.datasourceId(), evt.tableName(), null, payload, null);
        } catch (Exception e) {
            log.debug("Failed to publish ROW_EDITING snapshot: {}", e.getMessage());
        }
    }

    private static boolean snapshotSetsEqual(
            Map<String, List<Map<String, Object>>> a,
            Map<String, List<Map<String, Object>>> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (Map.Entry<String, List<Map<String, Object>>> entry : a.entrySet()) {
            List<Map<String, Object>> other = b.get(entry.getKey());
            if (other == null || other.size() != entry.getValue().size()) {
                return false;
            }
            for (int i = 0; i < other.size(); i++) {
                if (!Objects.equals(entry.getValue().get(i).get("clientId"), other.get(i).get("clientId"))
                        || !Objects.equals(entry.getValue().get(i).get("subject"), other.get(i).get("subject"))
                        || !Objects.equals(entry.getValue().get(i).get("surface"), other.get(i).get("surface"))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Set<String> normalizeRowKeys(Collection<String> rawRowKeys) {
        if (rawRowKeys == null || rawRowKeys.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String rk : rawRowKeys) {
            if (rk == null) {
                continue;
            }
            String trimmed = rk.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
                if (out.size() >= MAX_ROWS_PER_CLIENT) {
                    break;
                }
            }
        }
        return Collections.unmodifiableSet(out);
    }

    private static String normalizeClientId(String rawClientId) {
        String trimmed = trimToNull(rawClientId);
        if (trimmed == null || trimmed.length() > MAX_CLIENT_ID_LENGTH) {
            return null;
        }
        return trimmed;
    }

    private static String normalizeSurface(String rawSurface) {
        String trimmed = trimToNull(rawSurface);
        if (trimmed == null) {
            return "grid";
        }
        return switch (trimmed.toLowerCase(Locale.ROOT)) {
            case "form" -> "form";
            case "app" -> "app";
            default -> "grid";
        };
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String normLower(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    @Override
    public void close() {
        long timerId;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            timerId = reaperTimerId;
            reaperTimerId = -1L;
            byClientId.clear();
        }
        if (timerId != -1L && vertx != null) {
            try {
                vertx.cancelTimer(timerId);
            } catch (Throwable ignored) {
            }
        }
    }
}
