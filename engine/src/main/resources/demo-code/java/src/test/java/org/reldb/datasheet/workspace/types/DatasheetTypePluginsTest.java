package org.reldb.datasheet.workspace.types;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.DatasheetTypePlugin;
import org.reldb.datasheet.cell.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.cell.sdk.DatasheetTypeResponse;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatasheetTypePluginsTest {

    @Test
    void emailTypePluginValidatesNormalizesAndFormats() {
        DatasheetTypePlugin plugin = new EmailTypePlugin();
        assertEquals("EMAIL", plugin.getTypeDefinition().name());
        assertEquals(DatasheetType.STRING, plugin.getTypeDefinition().baseType());

        DatasheetTypeResponse valid = plugin.handleType(DatasheetTypeRequest.builder()
                .operation(DatasheetTypeRequest.Operation.VALIDATE)
                .value("  Alice.Smith@Example.COM ")
                .build());
        assertTrue(valid.isValid());
        assertEquals("alice.smith@example.com", valid.getNormalizedValue());

        DatasheetTypeResponse invalid = plugin.handleType(DatasheetTypeRequest.builder()
                .operation(DatasheetTypeRequest.Operation.VALIDATE)
                .value("not-an-email")
                .build());
        assertFalse(invalid.isValid());
        assertEquals(422, invalid.getStatusCode());

        DatasheetTypeResponse formatted = plugin.handleType(DatasheetTypeRequest.builder()
                .operation(DatasheetTypeRequest.Operation.FORMAT)
                .value(" Bob@Example.ORG ")
                .build());
        assertEquals("bob@example.org", formatted.getFormattedValue());
    }

    @Test
    void currencyTypePluginValidatesRoundsAndFormatsWithConfig() {
        DatasheetTypePlugin plugin = new CurrencyTypePlugin();
        assertEquals("CURRENCY", plugin.getTypeDefinition().name());
        assertEquals(DatasheetType.DECIMAL, plugin.getTypeDefinition().baseType());

        DatasheetTypeResponse valid = plugin.handleType(DatasheetTypeRequest.builder()
                .operation(DatasheetTypeRequest.Operation.PARSE)
                .value("€1,234.567")
                .config(Map.of("symbol", "€", "scale", 2))
                .build());
        assertTrue(valid.isValid());
        assertEquals(1234.57, ((Number) valid.getNormalizedValue()).doubleValue(), 0.001);

        DatasheetTypeResponse neg = plugin.handleType(DatasheetTypeRequest.builder()
                .operation(DatasheetTypeRequest.Operation.VALIDATE)
                .value("-10.00")
                .build());
        assertFalse(neg.isValid());

        DatasheetTypeResponse fmt = plugin.handleType(DatasheetTypeRequest.builder()
                .operation(DatasheetTypeRequest.Operation.FORMAT)
                .value(19.5)
                .config(Map.of("symbol", "£", "scale", 2))
                .build());
        assertEquals("£19.50", fmt.getFormattedValue());
    }
}
