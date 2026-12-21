package org.reldb.datasheet.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.util.GroupPathSupport;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Definition of a grid-based form with resizeable rows and columns, where each cell is either
 * empty, contains a {@link FormWidget}, or embeds a predefined form via {@link SubformRef}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FormDefinition(
        @JsonProperty("id") String id,
        @JsonProperty("title") String title,
        @JsonProperty("description") String description,
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("readOnly") Boolean readOnly,
        @JsonProperty("allowFilter") Boolean allowFilter,
        @JsonProperty("allowSort") Boolean allowSort,
        @JsonProperty("columns") List<FormColumn> columns,
        @JsonProperty("rows") List<FormRow> rows,
        @JsonProperty("cells") List<FormCell> cells,
        @JsonProperty("properties") Map<String, Object> properties,
        @JsonProperty("viewParameters") Map<String, String> viewParameters,
        @JsonProperty("writeTargets") List<FormWriteTarget> writeTargets,
        @JsonProperty("codeBehind") FormCodeBehindConfig codeBehind,
        @JsonProperty("group") String group) {

    public static final int MAX_GRID_ROWS = 500;
    public static final int MAX_GRID_COLUMNS = 200;
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    @JsonCreator
    public FormDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Form id must not be blank");
        }
        id = normalizeId(id);
        if (!SAFE_ID.matcher(id).matches()) {
            throw new IllegalArgumentException(
                    "Invalid form id '" + id + "' (expected alphanumeric/._- starting with alphanumeric)");
        }
        title = (title == null || title.isBlank()) ? id : title.trim();
        description = (description == null || description.isBlank()) ? null : description.trim();
        datasourceId = (datasourceId == null || datasourceId.isBlank()) ? null : datasourceId.trim();
        tableName = (tableName == null || tableName.isBlank()) ? null : tableName.trim();
        readOnly = readOnly == null ? Boolean.FALSE : readOnly;
        allowFilter = allowFilter == null ? Boolean.TRUE : allowFilter;
        allowSort = allowSort == null ? Boolean.TRUE : allowSort;
        columns = columns == null ? List.of() : List.copyOf(columns);
        rows = rows == null ? List.of() : List.copyOf(rows);
        if (rows.size() > MAX_GRID_ROWS) {
            throw new IllegalArgumentException("Form grid row count " + rows.size() + " exceeds maximum " + MAX_GRID_ROWS);
        }
        if (columns.size() > MAX_GRID_COLUMNS) {
            throw new IllegalArgumentException("Form grid column count " + columns.size() + " exceeds maximum " + MAX_GRID_COLUMNS);
        }
        properties = (properties == null || properties.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
        viewParameters = (viewParameters == null || viewParameters.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(viewParameters));
        writeTargets = writeTargets == null ? List.of() : List.copyOf(writeTargets);

        List<FormCell> sortedCells = new ArrayList<>();
        if (cells != null) {
            sortedCells.addAll(cells);
            sortedCells.sort(Comparator.comparingInt(FormCell::row).thenComparingInt(FormCell::column));
        }

        Map<String, FormCell> occupied = new HashMap<>();
        for (FormCell cell : sortedCells) {
            if (cell == null) {
                throw new IllegalArgumentException("Form cells list must not contain null entries");
            }
            if (cell.row() + cell.effectiveRowSpan() > rows.size()) {
                throw new IllegalArgumentException(
                        "Cell (" + cell.row() + "," + cell.column() + ") with rowSpan=" + cell.effectiveRowSpan()
                                + " exceeds grid row count " + rows.size());
            }
            if (cell.column() + cell.effectiveColSpan() > columns.size()) {
                throw new IllegalArgumentException(
                        "Cell (" + cell.row() + "," + cell.column() + ") with colSpan=" + cell.effectiveColSpan()
                                + " exceeds grid column count " + columns.size());
            }
            if (cell.contentKind() == FormCellContentKind.SUBFORM
                    && cell.subform() != null
                    && cell.subform().formId().equalsIgnoreCase(id)) {
                throw new IllegalArgumentException(
                        "Form '" + id + "' cannot reference itself as a subform");
            }
            for (int r = cell.row(); r < cell.row() + cell.effectiveRowSpan(); r++) {
                for (int c = cell.column(); c < cell.column() + cell.effectiveColSpan(); c++) {
                    String coord = r + ":" + c;
                    FormCell prior = occupied.put(coord, cell);
                    if (prior != null) {
                        throw new IllegalArgumentException(
                                "Overlapping cells at (" + r + "," + c + "): ("
                                        + prior.row() + "," + prior.column() + ") and ("
                                        + cell.row() + "," + cell.column() + ")");
                    }
                }
            }
        }
        cells = List.copyOf(sortedCells);
        group = GroupPathSupport.normalizeGroup(group);
    }

    public FormDefinition(
            String id,
            String title,
            String description,
            String datasourceId,
            String tableName,
            Boolean readOnly,
            Boolean allowFilter,
            Boolean allowSort,
            List<FormColumn> columns,
            List<FormRow> rows,
            List<FormCell> cells,
            Map<String, Object> properties,
            Map<String, String> viewParameters,
            List<FormWriteTarget> writeTargets,
            FormCodeBehindConfig codeBehind) {
        this(id, title, description, datasourceId, tableName, readOnly, allowFilter, allowSort,
                columns, rows, cells, properties, viewParameters, writeTargets, codeBehind, null);
    }

    public FormDefinition(
            String id,
            String title,
            String description,
            String datasourceId,
            String tableName,
            Boolean readOnly,
            Boolean allowFilter,
            Boolean allowSort,
            List<FormColumn> columns,
            List<FormRow> rows,
            List<FormCell> cells,
            Map<String, Object> properties) {
        this(id, title, description, datasourceId, tableName, readOnly, allowFilter, allowSort,
                columns, rows, cells, properties, null, null, null, null);
    }

    public FormDefinition(
            String id,
            String title,
            String description,
            String datasourceId,
            String tableName,
            Boolean readOnly,
            List<FormColumn> columns,
            List<FormRow> rows,
            List<FormCell> cells,
            Map<String, Object> properties) {
        this(id, title, description, datasourceId, tableName, readOnly, Boolean.TRUE, Boolean.TRUE,
                columns, rows, cells, properties, null, null, null, null);
    }

    public static FormDefinition grid(String id, int rowCount, int columnCount) {
        return grid(id, id, rowCount, columnCount);
    }

    public static FormDefinition grid(String id, String title, int rowCount, int columnCount) {
        if (rowCount < 0) {
            throw new IllegalArgumentException("Row count must be >= 0, got: " + rowCount);
        }
        if (columnCount < 0) {
            throw new IllegalArgumentException("Column count must be >= 0, got: " + columnCount);
        }
        List<FormRow> rowList = new ArrayList<>(rowCount);
        for (int i = 0; i < rowCount; i++) {
            rowList.add(FormRow.defaultRow());
        }
        List<FormColumn> colList = new ArrayList<>(columnCount);
        for (int i = 0; i < columnCount; i++) {
            colList.add(FormColumn.defaultColumn());
        }
        return new FormDefinition(id, title, null, null, null, false, colList, rowList, List.of(), Map.of());
    }

    public static String normalizeId(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.toLowerCase(Locale.ROOT).startsWith("form:")
                ? trimmed.substring("form:".length()).trim()
                : trimmed;
    }

    @JsonIgnore
    public String fullDatasourceId() {
        return "form:" + id;
    }

    @JsonIgnore
    public boolean isReadOnly() {
        return Boolean.TRUE.equals(readOnly);
    }

    @JsonIgnore
    public boolean isFilterAllowed() {
        return Boolean.TRUE.equals(allowFilter);
    }

    @JsonIgnore
    public boolean isSortAllowed() {
        return Boolean.TRUE.equals(allowSort);
    }

    @JsonIgnore
    public int rowCount() {
        return rows.size();
    }

    @JsonIgnore
    public int columnCount() {
        return columns.size();
    }

    /**
     * Returns the cell explicitly anchored at {@code (row, column)}, or an empty cell if unoccupied.
     */
    public FormCell getCell(int row, int column) {
        validateCoord(row, column);
        return findExactCell(row, column).orElseGet(() -> FormCell.empty(row, column));
    }

    /**
     * Finds the cell explicitly stored at {@code (row, column)} if present.
     */
    public Optional<FormCell> findExactCell(int row, int column) {
        return cells.stream()
                .filter(c -> c.row() == row && c.column() == column)
                .findFirst();
    }

    /**
     * Finds any stored cell whose span covers {@code (row, column)}.
     */
    public Optional<FormCell> findOccupyingCell(int row, int column) {
        validateCoord(row, column);
        return cells.stream()
                .filter(c -> c.occupies(row, column))
                .findFirst();
    }

    /**
     * Returns all non-empty cells (widgets and subforms) sorted by row then column.
     */
    @JsonIgnore
    public List<FormCell> populatedCells() {
        return cells.stream().filter(c -> !c.isEmpty()).toList();
    }

    /**
     * Projects the full grid, returning every uncovered coordinate as either its stored cell
     * or an {@link FormCell#empty(int, int)} cell.
     */
    public List<FormCell> allGridCells() {
        List<FormCell> out = new ArrayList<>();
        for (int r = 0; r < rows.size(); r++) {
            for (int c = 0; c < columns.size(); c++) {
                Optional<FormCell> occ = findOccupyingCell(r, c);
                if (occ.isPresent()) {
                    FormCell cell = occ.get();
                    if (cell.row() == r && cell.column() == c) {
                        out.add(cell);
                    }
                } else {
                    out.add(FormCell.empty(r, c));
                }
            }
        }
        return out;
    }

    /**
     * Returns all distinct predefined form IDs referenced by subform cells in this form.
     */
    @JsonIgnore
    public Set<String> referencedSubformIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (FormCell cell : cells) {
            if (cell.contentKind() == FormCellContentKind.SUBFORM && cell.subform() != null) {
                ids.add(cell.subform().formId());
            }
        }
        return Collections.unmodifiableSet(ids);
    }

    public FormDefinition withId(String updatedId) {
        return new FormDefinition(updatedId, title, description, datasourceId, tableName,
                readOnly, allowFilter, allowSort, columns, rows, cells, properties, viewParameters, writeTargets, codeBehind, group);
    }

    public FormDefinition withCells(List<FormCell> updatedCells) {
        return new FormDefinition(id, title, description, datasourceId, tableName,
                readOnly, allowFilter, allowSort, columns, rows, updatedCells, properties, viewParameters, writeTargets, codeBehind, group);
    }

    public FormDefinition withColumnsAndCells(List<FormColumn> updatedColumns, List<FormCell> updatedCells) {
        return new FormDefinition(id, title, description, datasourceId, tableName,
                readOnly, allowFilter, allowSort, updatedColumns, rows, updatedCells, properties, viewParameters, writeTargets, codeBehind, group);
    }

    public FormDefinition withRowsAndCells(List<FormRow> updatedRows, List<FormCell> updatedCells) {
        return new FormDefinition(id, title, description, datasourceId, tableName,
                readOnly, allowFilter, allowSort, columns, updatedRows, updatedCells, properties, viewParameters, writeTargets, codeBehind, group);
    }

    public FormDefinition withCodeBehind(FormCodeBehindConfig updated) {
        return new FormDefinition(id, title, description, datasourceId, tableName,
                readOnly, allowFilter, allowSort, columns, rows, cells, properties,
                viewParameters, writeTargets, updated, group);
    }

    public FormDefinition withGroup(String nextGroup) {
        return new FormDefinition(id, title, description, datasourceId, tableName,
                readOnly, allowFilter, allowSort, columns, rows, cells, properties,
                viewParameters, writeTargets, codeBehind, nextGroup);
    }

    private void validateCoord(int row, int column) {
        if (row < 0 || row >= rows.size()) {
            throw new IllegalArgumentException(
                    "Row index " + row + " out of bounds [0, " + rows.size() + ") for form '" + id + "'");
        }
        if (column < 0 || column >= columns.size()) {
            throw new IllegalArgumentException(
                    "Column index " + column + " out of bounds [0, " + columns.size() + ") for form '" + id + "'");
        }
    }
}
