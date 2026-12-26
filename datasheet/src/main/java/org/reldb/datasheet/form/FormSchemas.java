package org.reldb.datasheet.form;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.List;

/**
 * Relational grid schemas projecting {@link FormDefinition} catalogs and individual forms
 * as Datasheet datasources ({@code forms} and {@code form:<id>}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class FormSchemas {

    public static final String FORMS_DATASOURCE_ID = "forms";
    public static final String FORM_PREFIX = SiteUri.FORM_PREFIX;

    // Catalog-level ("forms") table names
    public static final String TABLE_FORMS = "Forms";
    public static final String TABLE_FORM_COLUMNS = "Form_Columns";
    public static final String TABLE_FORM_ROWS = "Form_Rows";
    public static final String TABLE_FORM_CELLS = "Form_Cells";

    // Per-form ("form:<id>") table names
    public static final String TABLE_FORM = "Form";
    public static final String TABLE_COLUMNS = "Columns";
    public static final String TABLE_ROWS = "Rows";
    public static final String TABLE_CELLS = "Cells";

    public static List<String> catalogTables() {
        return List.of(TABLE_FORMS, TABLE_FORM_COLUMNS, TABLE_FORM_ROWS, TABLE_FORM_CELLS);
    }

    public static List<String> perFormTables() {
        return List.of(TABLE_FORM, TABLE_COLUMNS, TABLE_ROWS, TABLE_CELLS);
    }

    public static String canonicalizeCatalogTable(String tableName) {
        return matchTableName(tableName, catalogTables(), "Unknown forms datasource table: ");
    }

    public static String canonicalizePerFormTable(String tableName) {
        return matchTableName(tableName, perFormTables(), "Unknown form datasource table: ");
    }

    public static TableMetadata schemaForCatalog(String tableName) {
        String canonical = canonicalizeCatalogTable(tableName);
        return switch (canonical) {
            case TABLE_FORMS -> formHeaderSchema(FORMS_DATASOURCE_ID, TABLE_FORMS, true);
            case TABLE_FORM_COLUMNS -> columnsSchema(FORMS_DATASOURCE_ID, TABLE_FORM_COLUMNS, true);
            case TABLE_FORM_ROWS -> rowsSchema(FORMS_DATASOURCE_ID, TABLE_FORM_ROWS, true);
            case TABLE_FORM_CELLS -> cellsSchema(FORMS_DATASOURCE_ID, TABLE_FORM_CELLS, true);
            default -> throw new IllegalArgumentException("Unknown forms datasource table: " + tableName);
        };
    }

    public static TableMetadata schemaForForm(String formId, String tableName) {
        String canonicalDs = FORM_PREFIX + FormDefinition.normalizeId(formId);
        String canonicalTable = canonicalizePerFormTable(tableName);
        return switch (canonicalTable) {
            case TABLE_FORM -> formHeaderSchema(canonicalDs, TABLE_FORM, false);
            case TABLE_COLUMNS -> columnsSchema(canonicalDs, TABLE_COLUMNS, false);
            case TABLE_ROWS -> rowsSchema(canonicalDs, TABLE_ROWS, false);
            case TABLE_CELLS -> cellsSchema(canonicalDs, TABLE_CELLS, false);
            default -> throw new IllegalArgumentException("Unknown form datasource table: " + tableName);
        };
    }

    private static TableMetadata formHeaderSchema(String datasourceId, String tableName, boolean catalogScope) {
        return new TableMetadata(
                datasourceId,
                tableName,
                "FORM_VIRTUAL",
                List.of("id"),
                List.of(
                        new ColumnMetadata("id", "STRING", DatasheetType.STRING, false, true, catalogScope, 128, null),
                        new ColumnMetadata("title", "STRING", DatasheetType.STRING, true, false, true, 255, null),
                        new ColumnMetadata("description", "TEXT", DatasheetType.TEXT, true, false, true, null, null),
                        new ColumnMetadata("datasourceId", "STRING", DatasheetType.STRING, true, false, true, 128, null),
                        new ColumnMetadata("tableName", "STRING", DatasheetType.STRING, true, false, true, 128, null),
                        new ColumnMetadata("readOnly", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"),
                        new ColumnMetadata("allowFilter", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"),
                        new ColumnMetadata("allowSort", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"),
                        new ColumnMetadata("rowCount", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "1"),
                        new ColumnMetadata("columnCount", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "1"),
                        new ColumnMetadata("properties", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("viewParameters", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("writeTargets", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("codeBehind", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("group", "STRING", DatasheetType.STRING, true, false, true, 240, null),
                        new ColumnMetadata("definition", "JSON", DatasheetType.JSON, true, false, true, null, null)),
                List.of(),
                false);
    }

    private static TableMetadata columnsSchema(String datasourceId, String tableName, boolean includeFormId) {
        List<ColumnMetadata> cols = new ArrayList<>();
        List<String> pk;
        List<ForeignKeyMetadata> fks = List.of();
        if (includeFormId) {
            pk = List.of("columnKey");
            cols.add(new ColumnMetadata("columnKey", "STRING", DatasheetType.STRING, false, true, false, 160, null));
            cols.add(new ColumnMetadata("formId", "STRING", DatasheetType.STRING, false, false, true, 128, null));
            fks = List.of(new ForeignKeyMetadata(
                    "fk_form_columns_form", List.of("formId"), TABLE_FORMS, List.of("id"), "CASCADE", "CASCADE"));
        } else {
            pk = List.of("columnIndex");
        }
        cols.add(new ColumnMetadata("columnIndex", "INTEGER", DatasheetType.INTEGER, false, !includeFormId, true, null, null));
        cols.add(new ColumnMetadata("label", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("width", "DECIMAL", DatasheetType.DECIMAL, true, false, true, null, null));
        cols.add(new ColumnMetadata("unit", "ENUM", DatasheetType.STRING, false, false, true, 16, FormSizeUnit.FR.name()));
        cols.add(new ColumnMetadata("minWidth", "DECIMAL", DatasheetType.DECIMAL, true, false, true, null, null));
        cols.add(new ColumnMetadata("maxWidth", "DECIMAL", DatasheetType.DECIMAL, true, false, true, null, null));
        cols.add(new ColumnMetadata("resizable", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"));
        return new TableMetadata(datasourceId, tableName, "FORM_VIRTUAL", pk, cols, List.of(), false, fks, List.of());
    }

    private static TableMetadata rowsSchema(String datasourceId, String tableName, boolean includeFormId) {
        List<ColumnMetadata> cols = new ArrayList<>();
        List<String> pk;
        List<ForeignKeyMetadata> fks = List.of();
        if (includeFormId) {
            pk = List.of("rowKey");
            cols.add(new ColumnMetadata("rowKey", "STRING", DatasheetType.STRING, false, true, false, 160, null));
            cols.add(new ColumnMetadata("formId", "STRING", DatasheetType.STRING, false, false, true, 128, null));
            fks = List.of(new ForeignKeyMetadata(
                    "fk_form_rows_form", List.of("formId"), TABLE_FORMS, List.of("id"), "CASCADE", "CASCADE"));
        } else {
            pk = List.of("rowIndex");
        }
        cols.add(new ColumnMetadata("rowIndex", "INTEGER", DatasheetType.INTEGER, false, !includeFormId, true, null, null));
        cols.add(new ColumnMetadata("label", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("height", "DECIMAL", DatasheetType.DECIMAL, true, false, true, null, null));
        cols.add(new ColumnMetadata("unit", "ENUM", DatasheetType.STRING, false, false, true, 16, FormSizeUnit.AUTO.name()));
        cols.add(new ColumnMetadata("minHeight", "DECIMAL", DatasheetType.DECIMAL, true, false, true, null, null));
        cols.add(new ColumnMetadata("maxHeight", "DECIMAL", DatasheetType.DECIMAL, true, false, true, null, null));
        cols.add(new ColumnMetadata("resizable", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"));
        return new TableMetadata(datasourceId, tableName, "FORM_VIRTUAL", pk, cols, List.of(), false, fks, List.of());
    }

    private static TableMetadata cellsSchema(String datasourceId, String tableName, boolean includeFormId) {
        List<ColumnMetadata> cols = new ArrayList<>();
        List<ForeignKeyMetadata> fks = new ArrayList<>();
        cols.add(new ColumnMetadata("cellKey", "STRING", DatasheetType.STRING, false, true, false, 192, null));
        if (includeFormId) {
            cols.add(new ColumnMetadata("formId", "STRING", DatasheetType.STRING, false, false, true, 128, null));
            fks.add(new ForeignKeyMetadata(
                    "fk_form_cells_form", List.of("formId"), TABLE_FORMS, List.of("id"), "CASCADE", "CASCADE"));
            fks.add(new ForeignKeyMetadata(
                    "fk_form_cells_subform", List.of("subformId"), TABLE_FORMS, List.of("id"), "RESTRICT", "CASCADE"));
        }
        cols.add(new ColumnMetadata("rowIndex", "INTEGER", DatasheetType.INTEGER, false, false, true, null, null));
        cols.add(new ColumnMetadata("columnIndex", "INTEGER", DatasheetType.INTEGER, false, false, true, null, null));
        cols.add(new ColumnMetadata("rowSpan", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "1"));
        cols.add(new ColumnMetadata("colSpan", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "1"));
        cols.add(new ColumnMetadata("contentKind", "ENUM", DatasheetType.STRING, false, false, true, 16, FormCellContentKind.EMPTY.name()));
        cols.add(new ColumnMetadata("widgetType", "ENUM", DatasheetType.STRING, true, false, true, 32, null));
        cols.add(new ColumnMetadata("widgetId", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("label", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("fieldName", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("placeholder", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("defaultValue", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("required", "BOOLEAN", DatasheetType.BOOLEAN, true, false, true, null, "false"));
        cols.add(new ColumnMetadata("readOnly", "BOOLEAN", DatasheetType.BOOLEAN, true, false, true, null, "false"));
        cols.add(new ColumnMetadata("disabled", "BOOLEAN", DatasheetType.BOOLEAN, true, false, true, null, "false"));
        cols.add(new ColumnMetadata("visible", "BOOLEAN", DatasheetType.BOOLEAN, true, false, true, null, "true"));
        cols.add(new ColumnMetadata("tooltip", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("options", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("validation", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("alignment", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("properties", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("lookup", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("subformId", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("subformTitle", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("subformDatasourceId", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("subformTableName", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("subformFieldMappings", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("subformReadOnly", "BOOLEAN", DatasheetType.BOOLEAN, true, false, true, null, null));
        cols.add(new ColumnMetadata("subformScrollable", "BOOLEAN", DatasheetType.BOOLEAN, true, false, true, null, "true"));
        cols.add(new ColumnMetadata("subformDisplayMode", "ENUM", DatasheetType.STRING, true, false, true, 16, "SINGLE"));
        cols.add(new ColumnMetadata("subformLinkMode", "ENUM", DatasheetType.STRING, true, false, true, 24, "NONE"));
        cols.add(new ColumnMetadata("subformForeignKeyName", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("subformPredicate", "TEXT", DatasheetType.TEXT, true, false, true, null, null));
        return new TableMetadata(datasourceId, tableName, "FORM_VIRTUAL", List.of("cellKey"), cols, List.of(), false, fks, List.of());
    }

    private static String matchTableName(String tableName, List<String> candidates, String errorPrefix) {
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Table name must not be blank");
        }
        String trimmed = tableName.trim();
        for (String candidate : candidates) {
            if (candidate.equalsIgnoreCase(trimmed)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException(errorPrefix + tableName);
    }
}
