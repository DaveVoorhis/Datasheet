package org.reldb.datasheet.cell.sdk;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CellUriTest {

    @Test
    void parsesTableUri() {
        CellUri uri = CellUri.parse("ds://local-cell/inventory/products");
        assertEquals("local-cell", uri.getCellId());
        assertEquals("inventory", uri.getDatasourceId());
        assertEquals("products", uri.getTableName());
        assertNull(uri.getFunctionName());
        assertFalse(uri.isEndpointUri());
        assertFalse(uri.isRestResourceUri());
        assertEquals("ds://local-cell/inventory/products", uri.toString());
        assertEquals(uri, CellUri.forTable("local-cell", "inventory", "products"));
    }

    @Test
    void parsesFunctionUri() {
        CellUri uri = CellUri.parse("ds://central-cell/PriceGuardPlugin");
        assertEquals("central-cell", uri.getCellId());
        assertEquals("PriceGuardPlugin", uri.getFunctionName());
        assertNull(uri.getDatasourceId());
        assertEquals("ds://central-cell/PriceGuardPlugin", uri.toString());
        assertEquals(uri, CellUri.forFunction("central-cell", "PriceGuardPlugin"));
    }

    @Test
    void parsesEndpointUriWithQueryParams() {
        CellUri uri = CellUri.parse("ds://pricing-cell/endpoints/quotes/SKU-1001?qty=10&discount=0.05");
        assertEquals("pricing-cell", uri.getCellId());
        assertTrue(uri.isEndpointUri());
        assertEquals("/quotes/SKU-1001", uri.getEndpointPath());
        assertEquals("10", uri.getQueryParams().get("qty"));
        assertEquals("0.05", uri.getQueryParams().get("discount"));
        assertEquals("ds://pricing-cell/endpoints/quotes/SKU-1001?qty=10&discount=0.05", uri.toString());
        assertEquals("ds://pricing-cell/endpoints/quotes/SKU-1001",
                CellUri.forEndpoint("pricing-cell", "/quotes/SKU-1001").toString());
        assertEquals(uri, CellUri.forEndpoint("pricing-cell", "/quotes/SKU-1001",
                Map.of("qty", "10", "discount", "0.05")));
    }

    @Test
    void parsesRestResourceUri() {
        CellUri uri = CellUri.parse("ds://local-cell/rest:partner-api/catalog/items/42");
        assertEquals("local-cell", uri.getCellId());
        assertTrue(uri.isRestResourceUri());
        assertEquals("partner-api", uri.getRestDatasourceId());
        assertEquals("/catalog/items/42", uri.getRestRelativePath());
        assertEquals(uri, CellUri.forRestResource("local-cell", "partner-api", "/catalog/items/42"));
    }

    @Test
    void parsesExposedResourceUris() {
        CellUri dsUri = CellUri.parse("ds://warehouse-cell/resources/inventory-feed");
        assertEquals("warehouse-cell", dsUri.getCellId());
        assertTrue(dsUri.isResourceUri());
        assertFalse(dsUri.isEndpointUri());
        assertFalse(dsUri.isRestResourceUri());
        assertEquals("inventory-feed", dsUri.getResourceName());
        assertNull(dsUri.getResourceTableName());
        assertEquals("inventory-feed", dsUri.getDatasourceId());
        assertNull(dsUri.getTableName());
        assertEquals(dsUri, CellUri.forResource("warehouse-cell", "inventory-feed"));
        assertEquals("ds://warehouse-cell/resources/inventory-feed", dsUri.toString());

        CellUri tableUri = CellUri.parse("ds://warehouse-cell/resources/inventory-feed/Inventory?region=EU");
        assertTrue(tableUri.isResourceUri());
        assertEquals("inventory-feed", tableUri.getResourceName());
        assertEquals("Inventory", tableUri.getResourceTableName());
        assertEquals("inventory-feed", tableUri.getDatasourceId());
        assertEquals("Inventory", tableUri.getTableName());
        assertEquals("EU", tableUri.getQueryParams().get("region"));
        assertEquals("ds://warehouse-cell/resources/inventory-feed/Inventory",
                CellUri.forResourceTable("warehouse-cell", "inventory-feed", "Inventory").toString());
        assertEquals(tableUri, CellUri.forResourceTable("warehouse-cell", "inventory-feed", "Inventory", Map.of("region", "EU")));
    }

    @Test
    void parsesDatasheetUris() {
        CellUri wsUri = CellUri.parse("ds://warehouse-cell/datasheets/ops-ws");
        assertEquals("warehouse-cell", wsUri.getCellId());
        assertTrue(wsUri.isDatasheetUri());
        assertFalse(wsUri.isResourceUri());
        assertEquals("ops-ws", wsUri.getDatasheetId());
        assertNull(wsUri.getDatasourceId());
        assertNull(wsUri.getTableName());
        assertEquals(wsUri, CellUri.forDatasheet("warehouse-cell", "ops-ws"));
        assertEquals("ds://warehouse-cell/datasheets/ops-ws", wsUri.toString());

        CellUri scopedUri = CellUri.parse("ds://warehouse-cell/datasheets/ops-ws/inventory/products");
        assertTrue(scopedUri.isDatasheetUri());
        assertEquals("ops-ws", scopedUri.getDatasheetId());
        assertEquals("inventory", scopedUri.getDatasourceId());
        assertEquals("products", scopedUri.getTableName());
        assertEquals(scopedUri, CellUri.forDatasheetTable("warehouse-cell", "ops-ws", "inventory", "products"));
    }

    @Test
    void parsesViewUris() {
        CellUri viewsRoot = CellUri.parse("ds://local-cell/views");
        assertTrue(viewsRoot.isViewUri());
        assertFalse(viewsRoot.isResourceUri());
        assertNull(viewsRoot.getViewName());
        assertEquals("views", viewsRoot.getDatasourceId());
        assertNull(viewsRoot.getTableName());
        assertEquals(viewsRoot, CellUri.forViews("local-cell"));

        CellUri viewUri = CellUri.parse("ds://local-cell/views/Blah?limit=10");
        assertTrue(viewUri.isViewUri());
        assertEquals("Blah", viewUri.getViewName());
        assertEquals("views", viewUri.getDatasourceId());
        assertEquals("Blah", viewUri.getTableName());
        assertEquals("10", viewUri.getQueryParams().get("limit"));
        assertEquals(viewUri, CellUri.forView("local-cell", "Blah", Map.of("limit", "10")));
        assertEquals("ds://local-cell/views/Blah", CellUri.forView("local-cell", "Blah").toString());

        CellUri scopedView = CellUri.forDatasheetView("local-cell", "ops-ws", "Blah");
        assertEquals("ds://local-cell/datasheets/ops-ws/views/Blah", scopedView.toString());
        assertTrue(scopedView.isDatasheetUri());
        assertEquals("ops-ws", scopedView.getDatasheetId());
        assertEquals("views", scopedView.getDatasourceId());
        assertEquals("Blah", scopedView.getTableName());
    }

    @Test
    void parsesUpdateUris() {
        CellUri updatesRoot = CellUri.parse("ds://local-cell/updates");
        assertTrue(updatesRoot.isUpdateUri());
        assertFalse(updatesRoot.isViewUri());
        assertFalse(updatesRoot.isResourceUri());
        assertNull(updatesRoot.getUpdateId());
        assertEquals(updatesRoot, CellUri.forUpdates("local-cell"));

        CellUri updateUri = CellUri.parse("ds://local-cell/updates/my-upd?x=1");
        assertTrue(updateUri.isUpdateUri());
        assertEquals("my-upd", updateUri.getUpdateId());
        assertEquals("1", updateUri.getQueryParams().get("x"));
        assertEquals(updateUri, CellUri.forUpdate("local-cell", "my-upd", Map.of("x", "1")));
        assertEquals("ds://local-cell/updates/my-upd", CellUri.forUpdate("local-cell", "my-upd").toString());
    }

    @Test
    void parsesProgrammaticUri() {
        CellUri uri = CellUri.parse("ds://local-cell/prog:fx-rates/ExchangeRates");
        assertEquals("local-cell", uri.getCellId());
        assertTrue(uri.isProgrammaticUri());
        assertEquals("fx-rates", uri.getProgrammaticDatasourceId());
        assertEquals("prog:fx-rates", uri.getDatasourceId());
        assertEquals("ExchangeRates", uri.getTableName());
        assertEquals(uri, CellUri.forProgrammaticTable("local-cell", "fx-rates", "ExchangeRates"));
    }

    @Test
    void parsesFileUri() {
        CellUri uri = CellUri.parse("ds://local-cell/file:sales-csv/sales");
        assertEquals("local-cell", uri.getCellId());
        assertTrue(uri.isFileUri());
        assertEquals("sales-csv", uri.getFileDatasourceId());
        assertEquals("file:sales-csv", uri.getDatasourceId());
        assertEquals("sales", uri.getTableName());
        assertEquals(uri, CellUri.forFileTable("local-cell", "sales-csv", "sales"));
    }

    @Test
    void parsesFormUris() {
        CellUri formsRoot = CellUri.parse("ds://local-cell/forms");
        assertTrue(formsRoot.isFormUri());
        assertNull(formsRoot.getFormId());
        assertEquals(formsRoot, CellUri.forForms("local-cell"));

        CellUri formUri = CellUri.parse("ds://local-cell/forms/order-entry");
        assertTrue(formUri.isFormUri());
        assertEquals("order-entry", formUri.getFormId());
        assertEquals(formUri, CellUri.forForm("local-cell", "order-entry"));
    }

    @Test
    void parsesApplicationUris() {
        CellUri appsRoot = CellUri.parse("ds://local-cell/applications");
        assertTrue(appsRoot.isAppUri());
        assertNull(appsRoot.getAppId());
        assertEquals(appsRoot, CellUri.forApplications("local-cell"));

        CellUri appsTable = CellUri.parse("ds://local-cell/applications/Applications");
        assertTrue(appsTable.isAppUri());
        assertEquals("applications", appsTable.getDatasourceId());
        assertEquals("Applications", appsTable.getTableName());

        CellUri appUri = CellUri.parse("ds://local-cell/apps/operations-portal?region=EMEA");
        assertTrue(appUri.isAppUri());
        assertEquals("operations-portal", appUri.getAppId());
        assertEquals("EMEA", appUri.getQueryParams().get("region"));
        assertEquals("ds://local-cell/apps/operations-portal",
                CellUri.forApp("local-cell", "operations-portal").toString());
        assertEquals(appUri, CellUri.forApp("local-cell", "app:operations-portal", Map.of("region", "EMEA")));

        CellUri perAppTable = CellUri.parse("ds://local-cell/app:operations-portal/Forms");
        assertTrue(perAppTable.isAppUri());
        assertEquals("operations-portal", perAppTable.getAppId());
        assertEquals("app:operations-portal", perAppTable.getDatasourceId());
        assertEquals("Forms", perAppTable.getTableName());
    }

    @Test
    void parsesReportUris() {
        CellUri reportsRoot = CellUri.parse("ds://local-cell/reports");
        assertTrue(reportsRoot.isReportUri());
        assertNull(reportsRoot.getReportId());
        assertEquals(reportsRoot, CellUri.forReports("local-cell"));

        CellUri reportUri = CellUri.parse("ds://local-cell/reports/inv-summary?category=Hardware");
        assertTrue(reportUri.isReportUri());
        assertEquals("inv-summary", reportUri.getReportId());
        assertEquals("Hardware", reportUri.getQueryParams().get("category"));
        assertEquals("ds://local-cell/reports/inv-summary",
                CellUri.forReport("local-cell", "inv-summary").toString());
        assertEquals(reportUri, CellUri.forReport("local-cell", "report:inv-summary", Map.of("category", "Hardware")));

        CellUri perReportTable = CellUri.parse("ds://local-cell/report:inv-summary/Charts");
        assertTrue(perReportTable.isReportUri());
        assertEquals("inv-summary", perReportTable.getReportId());
        assertEquals("report:inv-summary", perReportTable.getDatasourceId());
        assertEquals("Charts", perReportTable.getTableName());
    }

    @Test
    void rejectsNonDatasheetScheme() {
        assertThrows(IllegalArgumentException.class, () -> CellUri.parse("http://localhost/table"));
    }
}
