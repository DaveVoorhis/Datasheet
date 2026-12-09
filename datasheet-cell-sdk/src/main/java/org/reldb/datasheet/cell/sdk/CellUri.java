package org.reldb.datasheet.cell.sdk;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Uniform Resource Identifier for addressing data and logic across Cells.
 *
 * <p>Examples:</p>
 * <ul>
 *     <li>{@code ds://local-cell/inventory/products} (table resource)</li>
 *     <li>{@code ds://central-cell/PriceGuardPlugin} (logic function resource)</li>
 * </ul>
 */
public final class CellUri {

    public static final String SCHEME = "ds";

    private final String cellId;
    private final List<String> segments;

    private CellUri(String cellId, List<String> segments) {
        if (cellId == null || cellId.isBlank()) {
            throw new IllegalArgumentException("Cell ID must not be blank");
        }
        this.cellId = cellId;
        this.segments = List.copyOf(segments);
    }

    public static CellUri parse(String raw) {
        Objects.requireNonNull(raw, "URI string must not be null");
        URI uri = URI.create(raw.trim());
        if (!SCHEME.equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("Expected 'ds://' scheme, got: " + raw);
        }
        String cellId = uri.getHost();
        if (cellId == null || cellId.isBlank()) {
            // Fall back to authority for ids containing characters not allowed in RFC host
            cellId = uri.getAuthority();
        }
        if (cellId == null || cellId.isBlank()) {
            throw new IllegalArgumentException("Missing Cell ID in URI: " + raw);
        }
        String path = uri.getPath();
        List<String> segments = (path == null || path.isEmpty() || "/".equals(path))
                ? List.of()
                : Arrays.stream(path.split("/")).filter(s -> !s.isEmpty()).toList();
        return new CellUri(cellId, segments);
    }

    public static CellUri forTable(String cellId, String datasourceId, String tableName) {
        return new CellUri(cellId, List.of(datasourceId, tableName));
    }

    public static CellUri forFunction(String cellId, String functionName) {
        return new CellUri(cellId, List.of(functionName));
    }

    public String getCellId() {
        return cellId;
    }

    public List<String> getSegments() {
        return segments;
    }

    public String getDatasourceId() {
        return segments.size() >= 2 ? segments.get(0) : null;
    }

    public String getTableName() {
        return segments.size() >= 2 ? segments.get(1) : null;
    }

    public String getFunctionName() {
        return segments.size() == 1 ? segments.get(0) : null;
    }

    @Override
    public String toString() {
        if (segments.isEmpty()) {
            return SCHEME + "://" + cellId;
        }
        return SCHEME + "://" + cellId + "/" + String.join("/", segments);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CellUri other)) return false;
        return cellId.equals(other.cellId) && segments.equals(other.segments);
    }

    @Override
    public int hashCode() {
        return Objects.hash(cellId, segments);
    }
}
