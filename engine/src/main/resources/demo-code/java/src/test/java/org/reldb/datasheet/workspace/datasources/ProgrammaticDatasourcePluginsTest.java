package org.reldb.datasheet.workspace.datasources;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasourceRequest;
import org.reldb.datasheet.cell.sdk.DatasourceResponse;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProgrammaticDatasourcePluginsTest {

    @Test
    void fxRatesPluginIsReadOnlyAndSupportsQuery() {
        FxRatesDatasourcePlugin plugin = new FxRatesDatasourcePlugin();
        assertTrue(plugin.isReadOnly());
        assertTrue(plugin.supportsQuery());

        DatasourceResponse tables = plugin.handleDatasource(DatasourceRequest.builder()
                .operation(DatasourceRequest.Operation.LIST_TABLES)
                .datasourceId("prog:fx-rates")
                .build());
        assertEquals(List.of("ExchangeRates"), tables.getTables());
        assertEquals(Boolean.TRUE, tables.getReadOnly());

        DatasourceResponse schema = plugin.handleDatasource(DatasourceRequest.builder()
                .operation(DatasourceRequest.Operation.INSPECT_TABLE)
                .datasourceId("prog:fx-rates")
                .tableName("ExchangeRates")
                .build());
        assertEquals(List.of("pair"), schema.getTableMetadata().primaryKeyColumns());
        assertTrue(schema.getTableMetadata().columns().stream().noneMatch(ColumnMetadata::editable));

        DatasourceResponse rows = plugin.handleDatasource(DatasourceRequest.builder()
                .operation(DatasourceRequest.Operation.LIST_ROWS)
                .datasourceId("prog:fx-rates")
                .tableName("ExchangeRates")
                .config(Map.of("baseCurrency", "GBP"))
                .build());
        assertEquals(5, rows.getQueryResult().rowCount());
        assertTrue(rows.getQueryResult().getRows().stream()
                .allMatch(r -> "GBP".equals(r.get("base_currency"))));

        DatasourceResponse writeRejected = plugin.handleDatasource(DatasourceRequest.builder()
                .operation(DatasourceRequest.Operation.INSERT_ROW)
                .datasourceId("prog:fx-rates")
                .tableName("ExchangeRates")
                .values(Map.of("pair", "GBP/XYZ", "rate", 2.0))
                .build());
        assertEquals(403, writeRejected.getStatusCode());
    }

    @Test
    void workNotesPluginSupportsFullCrud() {
        WorkNotesDatasourcePlugin plugin = new WorkNotesDatasourcePlugin();
        assertFalse(plugin.isReadOnly());
        assertTrue(plugin.supportsQuery());

        DatasourceResponse inserted = plugin.handleDatasource(DatasourceRequest.builder()
                .operation(DatasourceRequest.Operation.INSERT_ROW)
                .datasourceId("prog:notes-unit")
                .tableName("WorkNotes")
                .values(Map.of("title", "Verify shipment", "owner", "dave", "priority", "HIGH", "completed", false))
                .build());
        assertEquals(201, inserted.getStatusCode());
        String newId = String.valueOf(inserted.getRow().get("id"));

        DatasourceResponse updated = plugin.handleDatasource(DatasourceRequest.builder()
                .operation(DatasourceRequest.Operation.UPDATE_ROW)
                .datasourceId("prog:notes-unit")
                .tableName("WorkNotes")
                .primaryKey(newId)
                .values(Map.of("completed", true))
                .build());
        assertEquals(200, updated.getStatusCode());
        assertEquals(Boolean.TRUE, updated.getRow().get("completed"));

        DatasourceResponse deleted = plugin.handleDatasource(DatasourceRequest.builder()
                .operation(DatasourceRequest.Operation.DELETE_ROW)
                .datasourceId("prog:notes-unit")
                .tableName("WorkNotes")
                .primaryKey(newId)
                .build());
        assertEquals(1, deleted.getAffected());
    }
}
