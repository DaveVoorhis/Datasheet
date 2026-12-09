package org.reldb.datasheet.cell.sdk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CellUriTest {

    @Test
    void parsesTableUri() {
        CellUri uri = CellUri.parse("ds://local-cell/inventory/products");
        assertEquals("local-cell", uri.getCellId());
        assertEquals("inventory", uri.getDatasourceId());
        assertEquals("products", uri.getTableName());
        assertNull(uri.getFunctionName());
        assertEquals("ds://local-cell/inventory/products", uri.toString());
    }

    @Test
    void parsesFunctionUri() {
        CellUri uri = CellUri.parse("ds://central-cell/PriceGuardPlugin");
        assertEquals("central-cell", uri.getCellId());
        assertEquals("PriceGuardPlugin", uri.getFunctionName());
        assertNull(uri.getDatasourceId());
        assertEquals("ds://central-cell/PriceGuardPlugin", uri.toString());
    }

    @Test
    void rejectsNonDatasheetScheme() {
        assertThrows(IllegalArgumentException.class, () -> CellUri.parse("http://localhost/table"));
    }
}
