package org.reldb.datasheet.sdk;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SiteUriTest {

    @Test
    void parsesBareSiteUri() {
        SiteUri uri = SiteUri.parse("ds://local-site");
        assertEquals("local-site", uri.getSiteId());
        assertFalse(uri.hasDatasheetScope());
        assertFalse(uri.isDatasheetUri());
        assertTrue(uri.getResourceSegments().isEmpty());
        assertEquals(uri, SiteUri.forSite("local-site"));
        assertEquals("ds://local-site", uri.toString());
    }

    @Test
    void parsesTableUri() {
        SiteUri uri = SiteUri.parse("ds://local-site/datasheets/default/inventory/products");
        assertEquals("local-site", uri.getSiteId());
        assertTrue(uri.hasDatasheetScope());
        assertEquals("default", uri.getDatasheetId());
        assertEquals("inventory", uri.getDatasourceId());
        assertEquals("products", uri.getTableName());
        assertNull(uri.getFunctionName());
        assertFalse(uri.isEndpointUri());
        assertFalse(uri.isRestResourceUri());
        assertEquals("ds://local-site/datasheets/default/inventory/products", uri.toString());
        assertEquals(uri, SiteUri.forTable("local-site", "default", "inventory", "products"));
    }

    @Test
    void parsesFunctionUri() {
        SiteUri uri = SiteUri.parse("ds://central-site/datasheets/ops/PriceGuardPlugin");
        assertEquals("central-site", uri.getSiteId());
        assertEquals("ops", uri.getDatasheetId());
        assertEquals("PriceGuardPlugin", uri.getFunctionName());
        assertNull(uri.getDatasourceId());
        assertEquals("ds://central-site/datasheets/ops/PriceGuardPlugin", uri.toString());
        assertEquals(uri, SiteUri.forFunction("central-site", "ops", "PriceGuardPlugin"));
    }

    @Test
    void parsesEndpointUriWithQueryParams() {
        SiteUri uri = SiteUri.parse("ds://pricing-site/datasheets/live/endpoints/quotes/SKU-1001?qty=10&discount=0.05");
        assertEquals("pricing-site", uri.getSiteId());
        assertEquals("live", uri.getDatasheetId());
        assertTrue(uri.isEndpointUri());
        assertEquals("/quotes/SKU-1001", uri.getEndpointPath());
        assertEquals("10", uri.getQueryParams().get("qty"));
        assertEquals("0.05", uri.getQueryParams().get("discount"));
        assertEquals("ds://pricing-site/datasheets/live/endpoints/quotes/SKU-1001?qty=10&discount=0.05", uri.toString());
        assertEquals("ds://pricing-site/datasheets/live/endpoints/quotes/SKU-1001",
                SiteUri.forEndpoint("pricing-site", "live", "/quotes/SKU-1001").toString());
        assertEquals(uri, SiteUri.forEndpoint("pricing-site", "live", "/quotes/SKU-1001",
                Map.of("qty", "10", "discount", "0.05")));
    }

    @Test
    void parsesRestResourceUri() {
        SiteUri uri = SiteUri.parse("ds://local-site/datasheets/default/rest:partner-api/catalog/items/42");
        assertEquals("local-site", uri.getSiteId());
        assertEquals("default", uri.getDatasheetId());
        assertTrue(uri.isRestResourceUri());
        assertEquals("partner-api", uri.getRestDatasourceId());
        assertEquals("/catalog/items/42", uri.getRestRelativePath());
        assertEquals(uri, SiteUri.forRestResource("local-site", "default", "partner-api", "/catalog/items/42"));
    }

    @Test
    void parsesExposedResourceUris() {
        SiteUri dsUri = SiteUri.parse("ds://warehouse-site/datasheets/ops/resources/inventory-feed");
        assertEquals("warehouse-site", dsUri.getSiteId());
        assertEquals("ops", dsUri.getDatasheetId());
        assertTrue(dsUri.isResourceUri());
        assertFalse(dsUri.isEndpointUri());
        assertFalse(dsUri.isRestResourceUri());
        assertEquals("inventory-feed", dsUri.getResourceName());
        assertNull(dsUri.getResourceTableName());
        assertEquals("inventory-feed", dsUri.getDatasourceId());
        assertNull(dsUri.getTableName());
        assertEquals(dsUri, SiteUri.forResource("warehouse-site", "ops", "inventory-feed"));
        assertEquals("ds://warehouse-site/datasheets/ops/resources/inventory-feed", dsUri.toString());

        SiteUri tableUri = SiteUri.parse("ds://warehouse-site/datasheets/ops/resources/inventory-feed/Inventory?region=EU");
        assertTrue(tableUri.isResourceUri());
        assertEquals("ops", tableUri.getDatasheetId());
        assertEquals("inventory-feed", tableUri.getResourceName());
        assertEquals("Inventory", tableUri.getResourceTableName());
        assertEquals("inventory-feed", tableUri.getDatasourceId());
        assertEquals("Inventory", tableUri.getTableName());
        assertEquals("EU", tableUri.getQueryParams().get("region"));
        assertEquals("ds://warehouse-site/datasheets/ops/resources/inventory-feed/Inventory",
                SiteUri.forResourceTable("warehouse-site", "ops", "inventory-feed", "Inventory").toString());
        assertEquals(tableUri, SiteUri.forResourceTable("warehouse-site", "ops", "inventory-feed", "Inventory", Map.of("region", "EU")));
    }

    @Test
    void parsesDatasheetUris() {
        SiteUri wsUri = SiteUri.parse("ds://warehouse-site/datasheets/ops-ws");
        assertEquals("warehouse-site", wsUri.getSiteId());
        assertTrue(wsUri.isDatasheetUri());
        assertTrue(wsUri.hasDatasheetScope());
        assertFalse(wsUri.isResourceUri());
        assertEquals("ops-ws", wsUri.getDatasheetId());
        assertNull(wsUri.getDatasourceId());
        assertNull(wsUri.getTableName());
        assertEquals(wsUri, SiteUri.forDatasheet("warehouse-site", "ops-ws"));
        assertEquals("ds://warehouse-site/datasheets/ops-ws", wsUri.toString());

        SiteUri scopedUri = SiteUri.parse("ds://warehouse-site/datasheets/ops-ws/inventory/products");
        assertTrue(scopedUri.isDatasheetUri());
        assertEquals("ops-ws", scopedUri.getDatasheetId());
        assertEquals("inventory", scopedUri.getDatasourceId());
        assertEquals("products", scopedUri.getTableName());
        assertEquals(scopedUri, SiteUri.forDatasheetTable("warehouse-site", "ops-ws", "inventory", "products"));
    }

    @Test
    void parsesViewUris() {
        SiteUri viewsRoot = SiteUri.parse("ds://local-site/datasheets/ops-ws/views");
        assertTrue(viewsRoot.isViewUri());
        assertFalse(viewsRoot.isResourceUri());
        assertEquals("ops-ws", viewsRoot.getDatasheetId());
        assertNull(viewsRoot.getViewName());
        assertEquals("views", viewsRoot.getDatasourceId());
        assertNull(viewsRoot.getTableName());
        assertEquals(viewsRoot, SiteUri.forViews("local-site", "ops-ws"));

        SiteUri viewUri = SiteUri.parse("ds://local-site/datasheets/ops-ws/views/Blah?limit=10");
        assertTrue(viewUri.isViewUri());
        assertEquals("ops-ws", viewUri.getDatasheetId());
        assertEquals("Blah", viewUri.getViewName());
        assertEquals("views", viewUri.getDatasourceId());
        assertEquals("Blah", viewUri.getTableName());
        assertEquals("10", viewUri.getQueryParams().get("limit"));
        assertEquals(viewUri, SiteUri.forView("local-site", "ops-ws", "Blah", Map.of("limit", "10")));
        assertEquals("ds://local-site/datasheets/ops-ws/views/Blah", SiteUri.forView("local-site", "ops-ws", "Blah").toString());

        SiteUri scopedView = SiteUri.forDatasheetView("local-site", "ops-ws", "Blah");
        assertEquals("ds://local-site/datasheets/ops-ws/views/Blah", scopedView.toString());
        assertTrue(scopedView.isDatasheetUri());
        assertTrue(scopedView.isViewUri());
        assertEquals("ops-ws", scopedView.getDatasheetId());
        assertEquals("views", scopedView.getDatasourceId());
        assertEquals("Blah", scopedView.getTableName());
    }

    @Test
    void parsesUpdateUris() {
        SiteUri updatesRoot = SiteUri.parse("ds://local-site/datasheets/default/updates");
        assertTrue(updatesRoot.isUpdateUri());
        assertFalse(updatesRoot.isViewUri());
        assertFalse(updatesRoot.isResourceUri());
        assertNull(updatesRoot.getUpdateId());
        assertEquals(updatesRoot, SiteUri.forUpdates("local-site", "default"));

        SiteUri updateUri = SiteUri.parse("ds://local-site/datasheets/default/updates/my-upd?x=1");
        assertTrue(updateUri.isUpdateUri());
        assertEquals("default", updateUri.getDatasheetId());
        assertEquals("my-upd", updateUri.getUpdateId());
        assertEquals("1", updateUri.getQueryParams().get("x"));
        assertEquals(updateUri, SiteUri.forUpdate("local-site", "default", "my-upd", Map.of("x", "1")));
        assertEquals("ds://local-site/datasheets/default/updates/my-upd", SiteUri.forUpdate("local-site", "default", "my-upd").toString());
    }

    @Test
    void parsesProgrammaticUri() {
        SiteUri uri = SiteUri.parse("ds://local-site/datasheets/default/prog:fx-rates/ExchangeRates");
        assertEquals("local-site", uri.getSiteId());
        assertEquals("default", uri.getDatasheetId());
        assertTrue(uri.isProgrammaticUri());
        assertEquals("fx-rates", uri.getProgrammaticDatasourceId());
        assertEquals("prog:fx-rates", uri.getDatasourceId());
        assertEquals("ExchangeRates", uri.getTableName());
        assertEquals(uri, SiteUri.forProgrammaticTable("local-site", "default", "fx-rates", "ExchangeRates"));
    }

    @Test
    void parsesFileUri() {
        SiteUri uri = SiteUri.parse("ds://local-site/datasheets/default/file:sales-csv/sales");
        assertEquals("local-site", uri.getSiteId());
        assertEquals("default", uri.getDatasheetId());
        assertTrue(uri.isFileUri());
        assertEquals("sales-csv", uri.getFileDatasourceId());
        assertEquals("file:sales-csv", uri.getDatasourceId());
        assertEquals("sales", uri.getTableName());
        assertEquals(uri, SiteUri.forFileTable("local-site", "default", "sales-csv", "sales"));
    }

    @Test
    void parsesFormUris() {
        SiteUri formsRoot = SiteUri.parse("ds://local-site/datasheets/default/forms");
        assertTrue(formsRoot.isFormUri());
        assertNull(formsRoot.getFormId());
        assertEquals(formsRoot, SiteUri.forForms("local-site", "default"));

        SiteUri formUri = SiteUri.parse("ds://local-site/datasheets/default/forms/order-entry");
        assertTrue(formUri.isFormUri());
        assertEquals("default", formUri.getDatasheetId());
        assertEquals("order-entry", formUri.getFormId());
        assertEquals(formUri, SiteUri.forForm("local-site", "default", "order-entry"));
    }

    @Test
    void parsesApplicationUris() {
        SiteUri appsRoot = SiteUri.parse("ds://local-site/datasheets/default/applications");
        assertTrue(appsRoot.isAppUri());
        assertNull(appsRoot.getAppId());
        assertEquals(appsRoot, SiteUri.forApplications("local-site", "default"));

        SiteUri appsTable = SiteUri.parse("ds://local-site/datasheets/default/applications/Applications");
        assertTrue(appsTable.isAppUri());
        assertEquals("applications", appsTable.getDatasourceId());
        assertEquals("Applications", appsTable.getTableName());

        SiteUri appUri = SiteUri.parse("ds://local-site/datasheets/default/apps/operations-portal?region=EMEA");
        assertTrue(appUri.isAppUri());
        assertEquals("default", appUri.getDatasheetId());
        assertEquals("operations-portal", appUri.getAppId());
        assertEquals("EMEA", appUri.getQueryParams().get("region"));
        assertEquals("ds://local-site/datasheets/default/apps/operations-portal",
                SiteUri.forApp("local-site", "default", "operations-portal").toString());
        assertEquals(appUri, SiteUri.forApp("local-site", "default", "app:operations-portal", Map.of("region", "EMEA")));

        SiteUri perAppTable = SiteUri.parse("ds://local-site/datasheets/default/app:operations-portal/Forms");
        assertTrue(perAppTable.isAppUri());
        assertEquals("operations-portal", perAppTable.getAppId());
        assertEquals("app:operations-portal", perAppTable.getDatasourceId());
        assertEquals("Forms", perAppTable.getTableName());
    }

    @Test
    void parsesReportUris() {
        SiteUri reportsRoot = SiteUri.parse("ds://local-site/datasheets/default/reports");
        assertTrue(reportsRoot.isReportUri());
        assertNull(reportsRoot.getReportId());
        assertEquals(reportsRoot, SiteUri.forReports("local-site", "default"));

        SiteUri reportUri = SiteUri.parse("ds://local-site/datasheets/default/reports/inv-summary?category=Hardware");
        assertTrue(reportUri.isReportUri());
        assertEquals("default", reportUri.getDatasheetId());
        assertEquals("inv-summary", reportUri.getReportId());
        assertEquals("Hardware", reportUri.getQueryParams().get("category"));
        assertEquals("ds://local-site/datasheets/default/reports/inv-summary",
                SiteUri.forReport("local-site", "default", "inv-summary").toString());
        assertEquals(reportUri, SiteUri.forReport("local-site", "default", "report:inv-summary", Map.of("category", "Hardware")));

        SiteUri perReportTable = SiteUri.parse("ds://local-site/datasheets/default/report:inv-summary/Charts");
        assertTrue(perReportTable.isReportUri());
        assertEquals("inv-summary", perReportTable.getReportId());
        assertEquals("report:inv-summary", perReportTable.getDatasourceId());
        assertEquals("Charts", perReportTable.getTableName());
    }

    @Test
    void rejectsNonDatasheetScheme() {
        assertThrows(IllegalArgumentException.class, () -> SiteUri.parse("http://localhost/table"));
    }

    @Test
    void unscopedResourceUriReportsNoDatasheetScope() {
        SiteUri unscoped = SiteUri.parse("ds://local-site/inventory/products");
        assertFalse(unscoped.hasDatasheetScope());
        assertFalse(unscoped.isDatasheetUri());
    }
}
