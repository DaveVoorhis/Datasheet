package org.reldb.datasheet.sdk;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CellUriTest {

    @Test
    void parsesBareCellUri() {
        CellUri uri = CellUri.parse("ds://local-cell");
        assertEquals("local-cell", uri.getCellId());
        assertFalse(uri.hasDatasheetScope());
        assertFalse(uri.isDatasheetUri());
        assertTrue(uri.getResourceSegments().isEmpty());
        assertEquals(uri, CellUri.forCell("local-cell"));
        assertEquals("ds://local-cell", uri.toString());
    }

    @Test
    void parsesTableUri() {
        CellUri uri = CellUri.parse("ds://local-cell/datasheets/default/inventory/products");
        assertEquals("local-cell", uri.getCellId());
        assertTrue(uri.hasDatasheetScope());
        assertEquals("default", uri.getDatasheetId());
        assertEquals("inventory", uri.getDatasourceId());
        assertEquals("products", uri.getTableName());
        assertNull(uri.getFunctionName());
        assertFalse(uri.isEndpointUri());
        assertFalse(uri.isRestResourceUri());
        assertEquals("ds://local-cell/datasheets/default/inventory/products", uri.toString());
        assertEquals(uri, CellUri.forTable("local-cell", "default", "inventory", "products"));
    }

    @Test
    void parsesFunctionUri() {
        CellUri uri = CellUri.parse("ds://central-cell/datasheets/ops/PriceGuardPlugin");
        assertEquals("central-cell", uri.getCellId());
        assertEquals("ops", uri.getDatasheetId());
        assertEquals("PriceGuardPlugin", uri.getFunctionName());
        assertNull(uri.getDatasourceId());
        assertEquals("ds://central-cell/datasheets/ops/PriceGuardPlugin", uri.toString());
        assertEquals(uri, CellUri.forFunction("central-cell", "ops", "PriceGuardPlugin"));
    }

    @Test
    void parsesEndpointUriWithQueryParams() {
        CellUri uri = CellUri.parse("ds://pricing-cell/datasheets/live/endpoints/quotes/SKU-1001?qty=10&discount=0.05");
        assertEquals("pricing-cell", uri.getCellId());
        assertEquals("live", uri.getDatasheetId());
        assertTrue(uri.isEndpointUri());
        assertEquals("/quotes/SKU-1001", uri.getEndpointPath());
        assertEquals("10", uri.getQueryParams().get("qty"));
        assertEquals("0.05", uri.getQueryParams().get("discount"));
        assertEquals("ds://pricing-cell/datasheets/live/endpoints/quotes/SKU-1001?qty=10&discount=0.05", uri.toString());
        assertEquals("ds://pricing-cell/datasheets/live/endpoints/quotes/SKU-1001",
                CellUri.forEndpoint("pricing-cell", "live", "/quotes/SKU-1001").toString());
        assertEquals(uri, CellUri.forEndpoint("pricing-cell", "live", "/quotes/SKU-1001",
                Map.of("qty", "10", "discount", "0.05")));
    }

    @Test
    void parsesRestResourceUri() {
        CellUri uri = CellUri.parse("ds://local-cell/datasheets/default/rest:partner-api/catalog/items/42");
        assertEquals("local-cell", uri.getCellId());
        assertEquals("default", uri.getDatasheetId());
        assertTrue(uri.isRestResourceUri());
        assertEquals("partner-api", uri.getRestDatasourceId());
        assertEquals("/catalog/items/42", uri.getRestRelativePath());
        assertEquals(uri, CellUri.forRestResource("local-cell", "default", "partner-api", "/catalog/items/42"));
    }

    @Test
    void parsesExposedResourceUris() {
        CellUri dsUri = CellUri.parse("ds://warehouse-cell/datasheets/ops/resources/inventory-feed");
        assertEquals("warehouse-cell", dsUri.getCellId());
        assertEquals("ops", dsUri.getDatasheetId());
        assertTrue(dsUri.isResourceUri());
        assertFalse(dsUri.isEndpointUri());
        assertFalse(dsUri.isRestResourceUri());
        assertEquals("inventory-feed", dsUri.getResourceName());
        assertNull(dsUri.getResourceTableName());
        assertEquals("inventory-feed", dsUri.getDatasourceId());
        assertNull(dsUri.getTableName());
        assertEquals(dsUri, CellUri.forResource("warehouse-cell", "ops", "inventory-feed"));
        assertEquals("ds://warehouse-cell/datasheets/ops/resources/inventory-feed", dsUri.toString());

        CellUri tableUri = CellUri.parse("ds://warehouse-cell/datasheets/ops/resources/inventory-feed/Inventory?region=EU");
        assertTrue(tableUri.isResourceUri());
        assertEquals("ops", tableUri.getDatasheetId());
        assertEquals("inventory-feed", tableUri.getResourceName());
        assertEquals("Inventory", tableUri.getResourceTableName());
        assertEquals("inventory-feed", tableUri.getDatasourceId());
        assertEquals("Inventory", tableUri.getTableName());
        assertEquals("EU", tableUri.getQueryParams().get("region"));
        assertEquals("ds://warehouse-cell/datasheets/ops/resources/inventory-feed/Inventory",
                CellUri.forResourceTable("warehouse-cell", "ops", "inventory-feed", "Inventory").toString());
        assertEquals(tableUri, CellUri.forResourceTable("warehouse-cell", "ops", "inventory-feed", "Inventory", Map.of("region", "EU")));
    }

    @Test
    void parsesDatasheetUris() {
        CellUri wsUri = CellUri.parse("ds://warehouse-cell/datasheets/ops-ws");
        assertEquals("warehouse-cell", wsUri.getCellId());
        assertTrue(wsUri.isDatasheetUri());
        assertTrue(wsUri.hasDatasheetScope());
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
        CellUri viewsRoot = CellUri.parse("ds://local-cell/datasheets/ops-ws/views");
        assertTrue(viewsRoot.isViewUri());
        assertFalse(viewsRoot.isResourceUri());
        assertEquals("ops-ws", viewsRoot.getDatasheetId());
        assertNull(viewsRoot.getViewName());
        assertEquals("views", viewsRoot.getDatasourceId());
        assertNull(viewsRoot.getTableName());
        assertEquals(viewsRoot, CellUri.forViews("local-cell", "ops-ws"));

        CellUri viewUri = CellUri.parse("ds://local-cell/datasheets/ops-ws/views/Blah?limit=10");
        assertTrue(viewUri.isViewUri());
        assertEquals("ops-ws", viewUri.getDatasheetId());
        assertEquals("Blah", viewUri.getViewName());
        assertEquals("views", viewUri.getDatasourceId());
        assertEquals("Blah", viewUri.getTableName());
        assertEquals("10", viewUri.getQueryParams().get("limit"));
        assertEquals(viewUri, CellUri.forView("local-cell", "ops-ws", "Blah", Map.of("limit", "10")));
        assertEquals("ds://local-cell/datasheets/ops-ws/views/Blah", CellUri.forView("local-cell", "ops-ws", "Blah").toString());

        CellUri scopedView = CellUri.forDatasheetView("local-cell", "ops-ws", "Blah");
        assertEquals("ds://local-cell/datasheets/ops-ws/views/Blah", scopedView.toString());
        assertTrue(scopedView.isDatasheetUri());
        assertTrue(scopedView.isViewUri());
        assertEquals("ops-ws", scopedView.getDatasheetId());
        assertEquals("views", scopedView.getDatasourceId());
        assertEquals("Blah", scopedView.getTableName());
    }

    @Test
    void parsesUpdateUris() {
        CellUri updatesRoot = CellUri.parse("ds://local-cell/datasheets/default/updates");
        assertTrue(updatesRoot.isUpdateUri());
        assertFalse(updatesRoot.isViewUri());
        assertFalse(updatesRoot.isResourceUri());
        assertNull(updatesRoot.getUpdateId());
        assertEquals(updatesRoot, CellUri.forUpdates("local-cell", "default"));

        CellUri updateUri = CellUri.parse("ds://local-cell/datasheets/default/updates/my-upd?x=1");
        assertTrue(updateUri.isUpdateUri());
        assertEquals("default", updateUri.getDatasheetId());
        assertEquals("my-upd", updateUri.getUpdateId());
        assertEquals("1", updateUri.getQueryParams().get("x"));
        assertEquals(updateUri, CellUri.forUpdate("local-cell", "default", "my-upd", Map.of("x", "1")));
        assertEquals("ds://local-cell/datasheets/default/updates/my-upd", CellUri.forUpdate("local-cell", "default", "my-upd").toString());
    }

    @Test
    void parsesProgrammaticUri() {
        CellUri uri = CellUri.parse("ds://local-cell/datasheets/default/prog:fx-rates/ExchangeRates");
        assertEquals("local-cell", uri.getCellId());
        assertEquals("default", uri.getDatasheetId());
        assertTrue(uri.isProgrammaticUri());
        assertEquals("fx-rates", uri.getProgrammaticDatasourceId());
        assertEquals("prog:fx-rates", uri.getDatasourceId());
        assertEquals("ExchangeRates", uri.getTableName());
        assertEquals(uri, CellUri.forProgrammaticTable("local-cell", "default", "fx-rates", "ExchangeRates"));
    }

    @Test
    void parsesFileUri() {
        CellUri uri = CellUri.parse("ds://local-cell/datasheets/default/file:sales-csv/sales");
        assertEquals("local-cell", uri.getCellId());
        assertEquals("default", uri.getDatasheetId());
        assertTrue(uri.isFileUri());
        assertEquals("sales-csv", uri.getFileDatasourceId());
        assertEquals("file:sales-csv", uri.getDatasourceId());
        assertEquals("sales", uri.getTableName());
        assertEquals(uri, CellUri.forFileTable("local-cell", "default", "sales-csv", "sales"));
    }

    @Test
    void parsesFormUris() {
        CellUri formsRoot = CellUri.parse("ds://local-cell/datasheets/default/forms");
        assertTrue(formsRoot.isFormUri());
        assertNull(formsRoot.getFormId());
        assertEquals(formsRoot, CellUri.forForms("local-cell", "default"));

        CellUri formUri = CellUri.parse("ds://local-cell/datasheets/default/forms/order-entry");
        assertTrue(formUri.isFormUri());
        assertEquals("default", formUri.getDatasheetId());
        assertEquals("order-entry", formUri.getFormId());
        assertEquals(formUri, CellUri.forForm("local-cell", "default", "order-entry"));
    }

    @Test
    void parsesApplicationUris() {
        CellUri appsRoot = CellUri.parse("ds://local-cell/datasheets/default/applications");
        assertTrue(appsRoot.isAppUri());
        assertNull(appsRoot.getAppId());
        assertEquals(appsRoot, CellUri.forApplications("local-cell", "default"));

        CellUri appsTable = CellUri.parse("ds://local-cell/datasheets/default/applications/Applications");
        assertTrue(appsTable.isAppUri());
        assertEquals("applications", appsTable.getDatasourceId());
        assertEquals("Applications", appsTable.getTableName());

        CellUri appUri = CellUri.parse("ds://local-cell/datasheets/default/apps/operations-portal?region=EMEA");
        assertTrue(appUri.isAppUri());
        assertEquals("default", appUri.getDatasheetId());
        assertEquals("operations-portal", appUri.getAppId());
        assertEquals("EMEA", appUri.getQueryParams().get("region"));
        assertEquals("ds://local-cell/datasheets/default/apps/operations-portal",
                CellUri.forApp("local-cell", "default", "operations-portal").toString());
        assertEquals(appUri, CellUri.forApp("local-cell", "default", "app:operations-portal", Map.of("region", "EMEA")));

        CellUri perAppTable = CellUri.parse("ds://local-cell/datasheets/default/app:operations-portal/Forms");
        assertTrue(perAppTable.isAppUri());
        assertEquals("operations-portal", perAppTable.getAppId());
        assertEquals("app:operations-portal", perAppTable.getDatasourceId());
        assertEquals("Forms", perAppTable.getTableName());
    }

    @Test
    void parsesReportUris() {
        CellUri reportsRoot = CellUri.parse("ds://local-cell/datasheets/default/reports");
        assertTrue(reportsRoot.isReportUri());
        assertNull(reportsRoot.getReportId());
        assertEquals(reportsRoot, CellUri.forReports("local-cell", "default"));

        CellUri reportUri = CellUri.parse("ds://local-cell/datasheets/default/reports/inv-summary?category=Hardware");
        assertTrue(reportUri.isReportUri());
        assertEquals("default", reportUri.getDatasheetId());
        assertEquals("inv-summary", reportUri.getReportId());
        assertEquals("Hardware", reportUri.getQueryParams().get("category"));
        assertEquals("ds://local-cell/datasheets/default/reports/inv-summary",
                CellUri.forReport("local-cell", "default", "inv-summary").toString());
        assertEquals(reportUri, CellUri.forReport("local-cell", "default", "report:inv-summary", Map.of("category", "Hardware")));

        CellUri perReportTable = CellUri.parse("ds://local-cell/datasheets/default/report:inv-summary/Charts");
        assertTrue(perReportTable.isReportUri());
        assertEquals("inv-summary", perReportTable.getReportId());
        assertEquals("report:inv-summary", perReportTable.getDatasourceId());
        assertEquals("Charts", perReportTable.getTableName());
    }

    @Test
    void rejectsNonDatasheetScheme() {
        assertThrows(IllegalArgumentException.class, () -> CellUri.parse("http://localhost/table"));
    }

    @Test
    void unscopedResourceUriReportsNoDatasheetScope() {
        CellUri unscoped = CellUri.parse("ds://local-cell/inventory/products");
        assertFalse(unscoped.hasDatasheetScope());
        assertFalse(unscoped.isDatasheetUri());
    }
}
