package org.reldb.datasheet.workspace.datasources;

import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.DatasourcePlugin;
import org.reldb.datasheet.cell.sdk.DatasourceRequest;
import org.reldb.datasheet.cell.sdk.DatasourceResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Sample update-able {@link DatasourcePlugin} providing an in-memory {@code WorkNotes} table
 * with full CRUD support ({@code INSERT_ROW}, {@code UPDATE_ROW}, {@code DELETE_ROW}) and
 * optional per-datasource isolation.
 */
public class WorkNotesDatasourcePlugin implements DatasourcePlugin {

    private static final String TABLE_NAME = "WorkNotes";
    private static final List<String> COLUMNS = List.of("id", "title", "owner", "priority", "completed", "updated_at");

    private static final class Store {
        final AtomicLong seq = new AtomicLong(0);
        final Map<String, Map<String, Object>> rows = new LinkedHashMap<>();

        Store() {
            seed("Review SKU-1003 reorder threshold", "alice", "HIGH", false);
            seed("Confirm Frankfurt hub receiving bay", "bob", "MEDIUM", true);
        }

        synchronized void seed(String title, String owner, String priority, boolean completed) {
            long id = seq.incrementAndGet();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            row.put("title", title);
            row.put("owner", owner);
            row.put("priority", priority);
            row.put("completed", completed);
            row.put("updated_at", Instant.now().toString());
            rows.put(String.valueOf(id), row);
        }
    }

    private final Map<String, Store> stores = new ConcurrentHashMap<>();

    @Override
    public String getName() {
        return "WorkNotesDatasourcePlugin";
    }

    @Override
    public boolean supportsQuery() {
        return true;
    }

    @Override
    public void onAttach(CellContext context) {
        // Stateless / store-keyed by datasourceId
    }

    @Override
    public DatasourceResponse handleDatasource(DatasourceRequest request) {
        String table = request.getTableName();
        return switch (request.getOperation()) {
            case LIST_TABLES -> DatasourceResponse.tables(List.of(TABLE_NAME), false, true);
            case INSPECT_TABLE -> inspectTable(request, table);
            case LIST_ROWS -> listRows(request, table);
            case GET_ROW -> getRow(request, table);
            case INSERT_ROW -> insertRow(request, table);
            case UPDATE_ROW -> updateRow(request, table);
            case DELETE_ROW -> deleteRow(request, table);
            case QUERY -> executeQuery(request);
        };
    }

    private Store storeFor(DatasourceRequest request) {
        String dsKey = request.getDatasourceId() != null && !request.getDatasourceId().isBlank()
                ? request.getDatasourceId()
                : "default";
        return stores.computeIfAbsent(dsKey, k -> new Store());
    }

    private DatasourceResponse inspectTable(DatasourceRequest request, String table) {
        if (!TABLE_NAME.equalsIgnoreCase(table)) {
            return DatasourceResponse.notFound("Unknown table: " + table);
        }
        String dsId = request.getDatasourceId() != null ? request.getDatasourceId() : "prog:work-notes";
        TableMetadata meta = new TableMetadata(
                dsId,
                TABLE_NAME,
                "PROGRAMMATIC_VIRTUAL",
                List.of("id"),
                List.of(
                        new ColumnMetadata("id", "INTEGER", DatasheetType.INTEGER, false, true, false, null, null),
                        new ColumnMetadata("title", "STRING", DatasheetType.STRING, false, false, true, 255, null),
                        new ColumnMetadata("owner", "STRING", DatasheetType.STRING, true, false, true, 64, "unassigned"),
                        new ColumnMetadata("priority", "STRING", DatasheetType.STRING, false, false, true, 16, "MEDIUM"),
                        new ColumnMetadata("completed", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"),
                        new ColumnMetadata("updated_at", "STRING", DatasheetType.STRING, true, false, true, 64, null)),
                List.of(),
                false);
        return DatasourceResponse.schema(meta, false);
    }

    private DatasourceResponse listRows(DatasourceRequest request, String table) {
        if (!TABLE_NAME.equalsIgnoreCase(table)) {
            return DatasourceResponse.notFound("Unknown table: " + table);
        }
        Store store = storeFor(request);
        List<Map<String, Object>> copy;
        synchronized (store) {
            copy = store.rows.values().stream()
                    .map(r -> (Map<String, Object>) new LinkedHashMap<>(r))
                    .toList();
        }
        return DatasourceResponse.rows(new QueryResult(COLUMNS, copy));
    }

    private DatasourceResponse getRow(DatasourceRequest request, String table) {
        if (!TABLE_NAME.equalsIgnoreCase(table)) {
            return DatasourceResponse.notFound("Unknown table: " + table);
        }
        Store store = storeFor(request);
        synchronized (store) {
            String pk = request.getPrimaryKey();
            if (pk == null) {
                return DatasourceResponse.notFound("WorkNote not found: null");
            }
            Map<String, Object> found = store.rows.get(pk);
            if (found == null) {
                return DatasourceResponse.notFound("WorkNote not found: " + pk);
            }
            return DatasourceResponse.row(new LinkedHashMap<>(found));
        }
    }

    private DatasourceResponse insertRow(DatasourceRequest request, String table) {
        if (!TABLE_NAME.equalsIgnoreCase(table)) {
            return DatasourceResponse.notFound("Unknown table: " + table);
        }
        Map<String, Object> values = request.getValues();
        Object rawTitle = values.get("title");
        if (rawTitle == null || String.valueOf(rawTitle).isBlank()) {
            return DatasourceResponse.error(400, "Missing required field 'title'");
        }
        Store store = storeFor(request);
        synchronized (store) {
            long id;
            if (values.get("id") instanceof Number n) {
                id = n.longValue();
                if (store.rows.containsKey(String.valueOf(id))) {
                    return DatasourceResponse.error(409, "WorkNote already exists with id: " + id);
                }
            } else {
                id = store.seq.incrementAndGet();
            }
            store.seq.accumulateAndGet(id, Math::max);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            row.put("title", String.valueOf(rawTitle).trim());
            row.put("owner", values.get("owner") != null ? String.valueOf(values.get("owner")) : "unassigned");
            row.put("priority", values.get("priority") != null ? String.valueOf(values.get("priority")) : "MEDIUM");
            row.put("completed", toBoolean(values.get("completed")));
            row.put("updated_at", values.get("updated_at") != null
                    ? String.valueOf(values.get("updated_at"))
                    : Instant.now().toString());
            store.rows.put(String.valueOf(id), row);
            return DatasourceResponse.createdRow(new LinkedHashMap<>(row));
        }
    }

    private DatasourceResponse updateRow(DatasourceRequest request, String table) {
        if (!TABLE_NAME.equalsIgnoreCase(table)) {
            return DatasourceResponse.notFound("Unknown table: " + table);
        }
        Store store = storeFor(request);
        synchronized (store) {
            String pk = request.getPrimaryKey();
            Map<String, Object> existing = pk == null ? null : store.rows.get(pk);
            if (existing == null) {
                return DatasourceResponse.notFound("WorkNote not found: " + pk);
            }
            Map<String, Object> updates = request.getValues();
            for (Map.Entry<String, Object> entry : updates.entrySet()) {
                String k = entry.getKey();
                if (k == null || "id".equalsIgnoreCase(k)) {
                    continue;
                }
                if ("completed".equalsIgnoreCase(k)) {
                    existing.put("completed", toBoolean(entry.getValue()));
                } else {
                    String lower = k.toLowerCase(Locale.ROOT);
                    if (COLUMNS.contains(lower)) {
                        existing.put(lower, entry.getValue());
                    }
                }
            }
            if (!updates.containsKey("updated_at")) {
                existing.put("updated_at", Instant.now().toString());
            }
            return DatasourceResponse.affected(1, new LinkedHashMap<>(existing));
        }
    }

    private DatasourceResponse deleteRow(DatasourceRequest request, String table) {
        if (!TABLE_NAME.equalsIgnoreCase(table)) {
            return DatasourceResponse.notFound("Unknown table: " + table);
        }
        Store store = storeFor(request);
        synchronized (store) {
            String pk = request.getPrimaryKey();
            Map<String, Object> removed = pk == null ? null : store.rows.remove(pk);
            if (removed == null) {
                return DatasourceResponse.notFound("WorkNote not found: " + pk);
            }
            return DatasourceResponse.affected(1);
        }
    }

    private DatasourceResponse executeQuery(DatasourceRequest request) {
        Store store = storeFor(request);
        String ownerFilter = !request.getParams().isEmpty() && request.getParams().getFirst() != null
                ? String.valueOf(request.getParams().getFirst()).trim().toLowerCase(Locale.ROOT)
                : null;
        List<Map<String, Object>> matching = new ArrayList<>();
        synchronized (store) {
            for (Map<String, Object> row : store.rows.values()) {
                if (ownerFilter == null || ownerFilter.isEmpty()
                        || String.valueOf(row.get("owner")).toLowerCase(Locale.ROOT).contains(ownerFilter)
                        || String.valueOf(row.get("priority")).toLowerCase(Locale.ROOT).contains(ownerFilter)) {
                    matching.add(new LinkedHashMap<>(row));
                }
            }
        }
        return DatasourceResponse.rows(new QueryResult(COLUMNS, matching));
    }

    private static boolean toBoolean(Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        return raw != null && Boolean.parseBoolean(String.valueOf(raw).trim());
    }
}
