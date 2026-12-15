package org.reldb.datasheet.cell.sdk;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CellUriAndTypesTest {

    @Test
    void parsesAndConstructsTypeUris() {
        CellUri uri = CellUri.forType("finance-cell", "email");
        assertEquals("ds://finance-cell/types/EMAIL", uri.toString());
        assertTrue(uri.isTypeUri());
        assertEquals("EMAIL", uri.getTypeName());

        CellUri parsed = CellUri.parse("ds://finance-cell/types/CURRENCY");
        assertTrue(parsed.isTypeUri());
        assertEquals("finance-cell", parsed.getCellId());
        assertEquals("CURRENCY", parsed.getTypeName());
    }

    @Test
    void columnMetadataTracksCustomTypeAndEffectiveName() {
        ColumnMetadata plain = new ColumnMetadata("title", "VARCHAR", DatasheetType.STRING, false, true, true, 255, null);
        assertNull(plain.customType());
        assertEquals("STRING", plain.effectiveTypeName());

        ColumnMetadata typed = plain.withCustomType("EMAIL");
        assertEquals("EMAIL", typed.customType());
        assertEquals(DatasheetType.STRING, typed.datasheetType());
        assertEquals("EMAIL", typed.effectiveTypeName());

        ColumnMetadata uuidCol = new ColumnMetadata("external_id", "UUID", DatasheetType.UUID, false, true, false, 36, null);
        assertEquals(DatasheetType.UUID, uuidCol.datasheetType());
        assertEquals("UUID", uuidCol.effectiveTypeName());
    }

    @Test
    void typePluginDefaultHandleTypeDispatchesOperations() {
        DatasheetTypeDefinition def = new DatasheetTypeDefinition(
                "CODE",
                DatasheetType.STRING,
                "Upper code",
                "VARCHAR(32)",
                32,
                null,
                "^[A-Z]+$",
                "ABC",
                "text",
                "left");
        DatasheetTypePlugin plugin = new DatasheetTypePlugin() {
            @Override
            public DatasheetTypeDefinition getTypeDefinition() {
                return def;
            }

            @Override
            public String getName() {
                return "CodePlugin";
            }

            @Override
            public void onAttach(CellContext context) {
            }
        };

        DatasheetTypeResponse desc = plugin.handleType(DatasheetTypeRequest.builder()
                .operation(DatasheetTypeRequest.Operation.DESCRIBE)
                .build());
        assertTrue(desc.isValid());
        assertEquals("CODE", desc.getDefinition().name());

        DatasheetTypeDefinition sharedDef = def.withShareMetadata(true, "c1", "ds://c1/types/CODE");
        DatasheetTypeResponse singleDesc = DatasheetTypeResponse.describe(sharedDef);
        assertTrue(singleDesc.getDefinition().shareable());
        assertEquals("ds://c1/types/CODE", singleDesc.getDefinition().sourceUri());

        DatasheetTypeResponse fmt = plugin.handleType(DatasheetTypeRequest.builder()
                .operation(DatasheetTypeRequest.Operation.FORMAT)
                .value(Map.of("k", 1))
                .build());
        assertTrue(fmt.isValid());
        assertEquals("{k=1}", fmt.getFormattedValue());
    }
}
