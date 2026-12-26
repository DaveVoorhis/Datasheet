package org.reldb.datasheet.server;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.app.ApplicationIconSupport;
import org.reldb.datasheet.app.ApplicationRelease;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.catalog.CreateTableRequest;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.catalog.ForeignKeySpec;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SqlObjectService;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.derived.DerivedDataService;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.derived.DerivedDefinitionMode;
import org.reldb.datasheet.derived.DerivedDefinitionTranslator;
import org.reldb.datasheet.derived.DerivedQbeSpec;
import org.reldb.datasheet.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.execution.PluginHook;
import org.reldb.datasheet.file.FileDatasourceCatalog;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.file.FileDatasourceFormat;
import org.reldb.datasheet.form.FormCell;
import org.reldb.datasheet.form.FormCodeBehindConfig;
import org.reldb.datasheet.form.FormColumn;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormFieldLookup;
import org.reldb.datasheet.form.FormRow;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.form.FormWidget;
import org.reldb.datasheet.form.FormWidgetOption;
import org.reldb.datasheet.form.FormWidgetType;
import org.reldb.datasheet.form.FormWidgetValidation;
import org.reldb.datasheet.form.FormWriteTarget;
import org.reldb.datasheet.form.SubformRef;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.lookup.ColumnLookupConfig;
import org.reldb.datasheet.lookup.LookupRegistry;
import org.reldb.datasheet.migration.LiquibaseMigrationService;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.report.ReportAggregateType;
import org.reldb.datasheet.report.ReportBand;
import org.reldb.datasheet.report.ReportBreakpoint;
import org.reldb.datasheet.report.ReportChart;
import org.reldb.datasheet.report.ReportChartType;
import org.reldb.datasheet.report.ReportCodeBehindConfig;
import org.reldb.datasheet.report.ReportColumn;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.report.ReportDefinitionMode;
import org.reldb.datasheet.report.ReportGridBand;
import org.reldb.datasheet.report.ReportGridBreakSection;
import org.reldb.datasheet.report.ReportGridCell;
import org.reldb.datasheet.report.ReportGridCellType;
import org.reldb.datasheet.report.ReportGridLayout;
import org.reldb.datasheet.report.ReportGridTrack;
import org.reldb.datasheet.report.ReportPageSetup;
import org.reldb.datasheet.report.ReportSection;
import org.reldb.datasheet.report.ReportSectionPlacement;
import org.reldb.datasheet.report.ReportSectionType;
import org.reldb.datasheet.report.ReportService;
import org.reldb.datasheet.report.ReportSummaryBar;
import org.reldb.datasheet.report.ReportSummaryMetric;
import org.reldb.datasheet.report.ReportValueFormat;
import org.reldb.datasheet.resource.ExposedResourceRequest;
import org.reldb.datasheet.resource.ExposedResourceService;
import org.reldb.datasheet.resource.ExternalDsCatalog;
import org.reldb.datasheet.resource.ExternalDsConfig;
import org.reldb.datasheet.rest.RestActionMapping;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.rest.RestDatasourceConfig;
import org.reldb.datasheet.rest.RestQueryParamSpec;
import org.reldb.datasheet.rest.RestResourceMapping;
import org.reldb.datasheet.system.SystemSchemas;
import org.reldb.datasheet.type.CustomDatasheetTypeConfig;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.update.UpdateCatalog;
import org.reldb.datasheet.update.UpdateConfig;
import org.reldb.datasheet.update.UpdateService;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.LookupOption;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Seeds the multi-datasource default Datasheet vertical slice covering every datasource type:
 * <ul>
 *     <li>SQL ({@code inventory} with 6 FK-linked tables and {@code finance} with 3 FK-linked tables).</li>
 *     <li>Git-as-a-Database ({@code git:code} and {@code git:ops-policies}).</li>
 *     <li>Hosted REST endpoints + {@link PluginHook} ({@code PriceGuardPlugin} on {@code Inventory.price}).</li>
 *     <li>Programmatic datasources ({@code prog:fx-rates} [RO USD], {@code prog:fx-rates-eur} [RO EUR], and {@code prog:work-notes} [RW]).</li>
 *     <li>External REST datasources ({@code rest:inventory-api} [RW] and {@code rest:site-directory} [RO]).</li>
 *     <li>Exposed {@code ds://} resources and linked {@code ds://} datasources ({@code ds:shared-finance}, {@code ds:shared-notes}).</li>
 *     <li>Derived Views across SQL, Graph, QBE, live, materialized, parameterized, and SQL+Programmatic joins.</li>
 *     <li>Predefined Forms across master-detail (inbound FK, outbound FK, cross-DB attribute mapping, and predicate expressions), code-behind, parametric View write targets, programmatic datasources, read-only cards, unbound calculators, and {@code RUN_UPDATE} Update-runner action buttons.</li>
 * </ul>
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DemoBootstrapper {

    public static final String DEMO_DATASOURCE_ID = "inventory";
    public static final String DEMO_FINANCE_DATASOURCE_ID = "finance";
    public static final String DEMO_FULFILLMENT_DATASOURCE_ID = "fulfillment";
    public static final String DEMO_TABLE_NAME = "Inventory";
    public static final String DEMO_REPO_NAME = "code";
    public static final String DEMO_POLICIES_REPO_NAME = "ops-policies";

    private static final String LEGACY_INVENTORY_STOCK_SEARCH_SQL =
            "SELECT id, sku, name, category, price, stock, status FROM Inventory WHERE stock >= :min_stock ORDER BY id ASC";
    private static final String INVENTORY_STOCK_SEARCH_SQL =
            "SELECT id, sku, name, category, price, stock, status, CASE WHEN stock >= 100 THEN 'Active' ELSE status END AS synced_status FROM Inventory WHERE stock >= :min_stock ORDER BY id ASC";
    private static final String LEGACY_SYNC_INVENTORY_DESC =
            "Merge matching rows from the parameterized inventory-stock-search View (:min_stock) back into Inventory.";

    public record BootstrapContext(
            String datasheetId,
            Path datasheetDataDir,
            String siteId,
            DatasourceCatalog catalog,
            JdbcDataService dataService,
            RestDatasourceCatalog restCatalog,
            ExternalDsCatalog externalDsCatalog,
            DerivedDatasourceCatalog derivedCatalog,
            DerivedDataService derivedDataService,
            ExposedResourceService exposedResourceService,
            ProgrammaticDatasourceCatalog programmaticCatalog,
            GitRepositoryManager gitManager,
            HookRegistry hookRegistry,
            GitEndpointManifestLoader manifestLoader,
            String runtimeMode) {

        public BootstrapContext {
            datasheetId = (datasheetId == null || datasheetId.isBlank()) ? "default" : datasheetId.trim();
        }
    }

    private static final List<String> DEMO_CODE_RESOURCE_PATHS = List.of(
            "endpoints.json",
            "java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java",
            "java/src/test/java/org/reldb/datasheet/workspace/hooks/PriceGuardPluginTest.java",
            "java/src/main/java/org/reldb/datasheet/workspace/forms/inventory/catalog/InventoryFormCodeBehindPlugin.java",
            "java/src/test/java/org/reldb/datasheet/workspace/forms/inventory/catalog/InventoryFormCodeBehindPluginTest.java",
            "java/src/main/java/org/reldb/datasheet/workspace/endpoints/InventoryQuotePlugin.java",
            "java/src/test/java/org/reldb/datasheet/workspace/endpoints/InventoryQuotePluginTest.java",
            "java/src/main/java/org/reldb/datasheet/workspace/datasources/FxRatesDatasourcePlugin.java",
            "java/src/main/java/org/reldb/datasheet/workspace/datasources/WorkNotesDatasourcePlugin.java",
            "java/src/test/java/org/reldb/datasheet/workspace/datasources/ProgrammaticDatasourcePluginsTest.java",
            "java/src/main/java/org/reldb/datasheet/workspace/types/EmailTypePlugin.java",
            "java/src/main/java/org/reldb/datasheet/workspace/types/CurrencyTypePlugin.java",
            "java/src/test/java/org/reldb/datasheet/workspace/types/DatasheetTypePluginsTest.java",
            "java/src/main/java/org/reldb/datasheet/workspace/reports/logistics/fulfillment/FulfillmentReportCodeBehindPlugin.java",
            "java/src/test/java/org/reldb/datasheet/workspace/reports/logistics/fulfillment/FulfillmentReportCodeBehindPluginTest.java",
            "python/hooks/promo_guard.py",
            "python/tests/test_promo_guard.py",
            "js/hooks/sku-badge.js",
            "js/tests/sku-badge.test.js");

    public static void bootstrap(
            Path datasheetDataDir,
            DatasourceCatalog catalog,
            JdbcDataService dataService,
            HookRegistry hookRegistry,
            GitEndpointManifestLoader manifestLoader,
            ProgrammaticDatasourceCatalog programmaticCatalog,
            String runtimeMode) throws Exception {
        Path normalizedDir = datasheetDataDir.toAbsolutePath().normalize();
        Files.createDirectories(normalizedDir);

        // 1. Seed SQLite multi-table Inventory & Operations database inside this datasheet's data directory
        Path dbFile = normalizedDir.resolve("db").resolve("inventory.db");
        Files.createDirectories(dbFile.getParent());
        catalog.register(DatasourceConfig.sqlite(DEMO_DATASOURCE_ID, "db/inventory.db"));

        // Keep Inventory's exact schema/column order and alphabetically-first name so existing queries & UI defaults stay stable.
        dataService.executeUpdate(DEMO_DATASOURCE_ID, """
                CREATE TABLE IF NOT EXISTS Inventory (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    sku TEXT NOT NULL,
                    name TEXT NOT NULL,
                    category TEXT NOT NULL,
                    price REAL NOT NULL,
                    stock INTEGER NOT NULL,
                    status TEXT NOT NULL
                )
                """);

        dataService.executeUpdate(DEMO_DATASOURCE_ID, """
                CREATE TABLE IF NOT EXISTS Locations (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    code TEXT NOT NULL UNIQUE,
                    name TEXT NOT NULL,
                    region TEXT NOT NULL,
                    kind TEXT NOT NULL
                )
                """);

        dataService.executeUpdate(DEMO_DATASOURCE_ID, """
                CREATE TABLE IF NOT EXISTS Suppliers (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    code TEXT NOT NULL UNIQUE,
                    name TEXT NOT NULL,
                    country TEXT NOT NULL,
                    lead_time_days INTEGER NOT NULL,
                    active INTEGER NOT NULL DEFAULT 1
                )
                """);

        dataService.executeUpdate(DEMO_DATASOURCE_ID, """
                CREATE TABLE IF NOT EXISTS StockLevels (
                    location_id INTEGER NOT NULL,
                    inventory_id INTEGER NOT NULL,
                    quantity INTEGER NOT NULL,
                    reorder_point INTEGER NOT NULL,
                    bin_code TEXT NOT NULL,
                    PRIMARY KEY (location_id, inventory_id),
                    FOREIGN KEY (location_id) REFERENCES Locations(id) ON DELETE CASCADE ON UPDATE CASCADE,
                    FOREIGN KEY (inventory_id) REFERENCES Inventory(id) ON DELETE CASCADE ON UPDATE CASCADE
                )
                """);

        dataService.executeUpdate(DEMO_DATASOURCE_ID, """
                CREATE TABLE IF NOT EXISTS Orders (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    order_number TEXT NOT NULL UNIQUE,
                    order_type TEXT NOT NULL,
                    location_id INTEGER NOT NULL,
                    supplier_id INTEGER,
                    status TEXT NOT NULL,
                    order_date TEXT NOT NULL,
                    FOREIGN KEY (location_id) REFERENCES Locations(id) ON DELETE RESTRICT ON UPDATE CASCADE,
                    FOREIGN KEY (supplier_id) REFERENCES Suppliers(id) ON DELETE SET NULL ON UPDATE CASCADE
                )
                """);

        dataService.executeUpdate(DEMO_DATASOURCE_ID, """
                CREATE TABLE IF NOT EXISTS OrderItems (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    order_id INTEGER NOT NULL,
                    inventory_id INTEGER NOT NULL,
                    quantity INTEGER NOT NULL,
                    unit_price REAL NOT NULL,
                    FOREIGN KEY (order_id) REFERENCES Orders(id) ON DELETE CASCADE ON UPDATE CASCADE,
                    FOREIGN KEY (inventory_id) REFERENCES Inventory(id) ON DELETE CASCADE ON UPDATE CASCADE
                )
                """);

        var countResult = dataService.executeQuery(DEMO_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM Inventory");
        long existingCount = countResult.getValue(0, "cnt").asLong();
        if (existingCount == 0) {
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Inventory (id, sku, name, category, price, stock, status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    1, "SKU-1001", "Precision Caliper", "Hardware", 45.00, 120, "Active");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Inventory (id, sku, name, category, price, stock, status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    2, "SKU-1002", "Thermal Sensor Array", "Electronics", 120.00, 48, "Active");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Inventory (id, sku, name, category, price, stock, status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    3, "SKU-1003", "Carbon Fiber Enclosure", "Chassis", 250.00, 15, "Active");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Inventory (id, sku, name, category, price, stock, status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    4, "SKU-1004", "Industrial Relay Pack", "Electronics", 80.00, 210, "Review");
            log.info("Seeded sample Inventory rows in {}", dbFile);
        }

        long locationsCount = dataService.executeQuery(DEMO_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM Locations")
                .getValue(0, "cnt").asLong();
        if (locationsCount == 0) {
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Locations (id, code, name, region, kind) VALUES (?, ?, ?, ?, ?)",
                    1, "LOC-LON", "London Hub", "EMEA", "Distribution");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Locations (id, code, name, region, kind) VALUES (?, ?, ?, ?, ?)",
                    2, "LOC-NYC", "Newark Depot", "AMER", "Fulfillment");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Locations (id, code, name, region, kind) VALUES (?, ?, ?, ?, ?)",
                    3, "LOC-TYO", "Tokyo Annex", "APAC", "Assembly");
        }

        long suppliersCount = dataService.executeQuery(DEMO_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM Suppliers")
                .getValue(0, "cnt").asLong();
        if (suppliersCount == 0) {
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Suppliers (id, code, name, country, lead_time_days, active) VALUES (?, ?, ?, ?, ?, ?)",
                    1, "SUP-AERO", "AeroAlloy Ltd", "UK", 7, 1);
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Suppliers (id, code, name, country, lead_time_days, active) VALUES (?, ?, ?, ?, ?, ?)",
                    2, "SUP-OPTIX", "Kyoto Photonics KK", "JP", 14, 1);
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Suppliers (id, code, name, country, lead_time_days, active) VALUES (?, ?, ?, ?, ?, ?)",
                    3, "SUP-NORD", "Nordic Polymers AS", "NO", 10, 1);
        }

        long stockLevelsCount = dataService.executeQuery(DEMO_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM StockLevels")
                .getValue(0, "cnt").asLong();
        if (stockLevelsCount == 0) {
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO StockLevels (location_id, inventory_id, quantity, reorder_point, bin_code) VALUES (?, ?, ?, ?, ?)",
                    1, 1, 80, 25, "A1-04");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO StockLevels (location_id, inventory_id, quantity, reorder_point, bin_code) VALUES (?, ?, ?, ?, ?)",
                    1, 2, 30, 12, "B2-11");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO StockLevels (location_id, inventory_id, quantity, reorder_point, bin_code) VALUES (?, ?, ?, ?, ?)",
                    2, 1, 40, 15, "W3-02");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO StockLevels (location_id, inventory_id, quantity, reorder_point, bin_code) VALUES (?, ?, ?, ?, ?)",
                    2, 3, 15, 6, "W1-09");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO StockLevels (location_id, inventory_id, quantity, reorder_point, bin_code) VALUES (?, ?, ?, ?, ?)",
                    3, 2, 18, 10, "T4-01");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO StockLevels (location_id, inventory_id, quantity, reorder_point, bin_code) VALUES (?, ?, ?, ?, ?)",
                    3, 4, 210, 50, "T1-08");
        }

        long ordersCount = dataService.executeQuery(DEMO_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM Orders")
                .getValue(0, "cnt").asLong();
        if (ordersCount == 0) {
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Orders (id, order_number, order_type, location_id, supplier_id, status, order_date) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    1, "PO-2026-001", "RESTOCK", 1, 1, "OPEN", "2026-04-01");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Orders (id, order_number, order_type, location_id, supplier_id, status, order_date) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    2, "PO-2026-002", "RESTOCK", 2, 2, "SHIPPED", "2026-04-03");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Orders (id, order_number, order_type, location_id, supplier_id, status, order_date) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    3, "PO-2026-003", "RESTOCK", 2, 3, "OPEN", "2026-04-05");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Orders (id, order_number, order_type, location_id, supplier_id, status, order_date) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    4, "INT-2026-004", "INTERNAL_TRANSFER", 3, null, "CLOSED", "2026-04-06");
        }

        long orderItemsCount = dataService.executeQuery(DEMO_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM OrderItems")
                .getValue(0, "cnt").asLong();
        if (orderItemsCount == 0) {
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO OrderItems (id, order_id, inventory_id, quantity, unit_price) VALUES (?, ?, ?, ?, ?)",
                    1, 1, 1, 20, 42.50);
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO OrderItems (id, order_id, inventory_id, quantity, unit_price) VALUES (?, ?, ?, ?, ?)",
                    2, 1, 4, 50, 76.00);
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO OrderItems (id, order_id, inventory_id, quantity, unit_price) VALUES (?, ?, ?, ?, ?)",
                    3, 2, 2, 12, 115.00);
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO OrderItems (id, order_id, inventory_id, quantity, unit_price) VALUES (?, ?, ?, ?, ?)",
                    4, 3, 3, 10, 240.00);
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO OrderItems (id, order_id, inventory_id, quantity, unit_price) VALUES (?, ?, ?, ?, ?)",
                    5, 3, 1, 5, 44.00);
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO OrderItems (id, order_id, inventory_id, quantity, unit_price) VALUES (?, ?, ?, ?, ?)",
                    6, 4, 2, 4, 120.00);
        }

        // 2. Attach live code/ PriceGuardPlugin hook to Inventory.price
        hookRegistry.register(new PluginHook(
                "hook-price-guard",
                DEMO_DATASOURCE_ID,
                DEMO_TABLE_NAME,
                "price",
                "PriceGuardPlugin",
                "org.reldb.datasheet.workspace.hooks.PriceGuardPlugin",
                null,
                null,
                runtimeMode));

        // 3. Load hosted REST endpoints from Git manifests
        if (manifestLoader != null) {
            manifestLoader.loadAllRepos();
        }

        // 4. Seed example programmatic datasources (both read-only and update-able)
        if (programmaticCatalog != null) {
            seedProgrammaticDatasources(programmaticCatalog, runtimeMode);
        }

        log.info("Demo vertical slice ready: datasource='{}' (Inventory, Locations, Suppliers, StockLevels, Orders, OrderItems), codeRepo='git:{}'",
                DEMO_DATASOURCE_ID, DEMO_REPO_NAME);
    }

    public static void bootstrap(BootstrapContext ctx) throws Exception {
        bootstrap(
                ctx.datasheetDataDir(),
                ctx.catalog(),
                ctx.dataService(),
                ctx.hookRegistry(),
                ctx.manifestLoader(),
                ctx.programmaticCatalog(),
                ctx.runtimeMode());

        Path normalizedDir = ctx.datasheetDataDir().toAbsolutePath().normalize();
        seedFinanceSqlite(normalizedDir, ctx.catalog(), ctx.dataService());
        seedOpsPoliciesGitRepo(normalizedDir, ctx.gitManager());
        seedRestDatasources(ctx.restCatalog());
        seedExposedAndLinkedDs(ctx);
        seedViews(ctx);
    }

    /**
     * Seeds the managed embedded H2 {@code fulfillment} database demonstrating Liquibase-tracked
     * table creation, a self-referential FK ({@code Carriers.parent_carrier_id}), auto-generated
     * UUID primary keys ({@code Shipments.id}), custom type bindings ({@code EMAIL}, {@code CURRENCY}),
     * manual {@code STATIC} column lookups, physical SQL views ({@code ActiveShipments},
     * {@code CarrierCostSummary}), and H2 Java-alias stored routines ({@code CalculateFreightQuote},
     * {@code GetShipmentsByRegion}).
     */
    public static void seedDemoFulfillmentH2(
            Path datasheetDataDir,
            DatasourceCatalog catalog,
            JdbcDataService dataService,
            LiquibaseMigrationService migrationService,
            SqlObjectService sqlObjectService,
            DatasheetTypeService typeService,
            LookupRegistry lookupRegistry) throws Exception {
        if (catalog == null || dataService == null || migrationService == null) {
            return;
        }
        Path dbDir = datasheetDataDir.toAbsolutePath().normalize().resolve("db");
        Files.createDirectories(dbDir);
        if (!catalog.exists(DEMO_FULFILLMENT_DATASOURCE_ID)) {
            catalog.register(DatasourceConfig.h2File(DEMO_FULFILLMENT_DATASOURCE_ID, "db/fulfillment"));
        }

        if (h2TableMissing(catalog, "Carriers")) {
            migrationService.createTable(DEMO_FULFILLMENT_DATASOURCE_ID, new CreateTableRequest(
                    "Carriers",
                    List.of(
                            new CreateTableRequest.ColumnSpec("id", DatasheetType.INTEGER, true, true, false, null, null),
                            new CreateTableRequest.ColumnSpec("code", DatasheetType.STRING, false, false, false, null, null),
                            new CreateTableRequest.ColumnSpec("name", DatasheetType.STRING, false, false, false, null, null),
                            new CreateTableRequest.ColumnSpec("service_tier", DatasheetType.STRING, false, false, false, null, null),
                            new CreateTableRequest.ColumnSpec("contact_email", DatasheetType.STRING, false, false, false, null, null, "EMAIL"),
                            new CreateTableRequest.ColumnSpec("base_rate", DatasheetType.DECIMAL, false, false, false, null, null, "CURRENCY"),
                            new CreateTableRequest.ColumnSpec("parent_carrier_id", DatasheetType.INTEGER, false, false, true, null, null)),
                    List.of(new ForeignKeySpec(
                            "fk_carriers_parent",
                            List.of("parent_carrier_id"),
                            "Carriers",
                            List.of("id"),
                            "SET NULL",
                            "CASCADE"))));
        }

        if (h2TableMissing(catalog, "Shipments")) {
            migrationService.createTable(DEMO_FULFILLMENT_DATASOURCE_ID, new CreateTableRequest(
                    "Shipments",
                    List.of(
                            new CreateTableRequest.ColumnSpec("id", DatasheetType.UUID, true, false, false, null, null),
                            new CreateTableRequest.ColumnSpec("tracking_number", DatasheetType.STRING, false, false, false, null, null),
                            new CreateTableRequest.ColumnSpec("order_number", DatasheetType.STRING, false, false, false, null, null),
                            new CreateTableRequest.ColumnSpec("carrier_id", DatasheetType.INTEGER, false, false, false, null, null),
                            new CreateTableRequest.ColumnSpec("destination_region", DatasheetType.STRING, false, false, false, null, null),
                            new CreateTableRequest.ColumnSpec("weight_kg", DatasheetType.DECIMAL, false, false, false, null, null),
                            new CreateTableRequest.ColumnSpec("shipping_cost", DatasheetType.DECIMAL, false, false, false, null, null, "CURRENCY"),
                            new CreateTableRequest.ColumnSpec("status", DatasheetType.STRING, false, false, false, null, null),
                            new CreateTableRequest.ColumnSpec("priority_rating", DatasheetType.INTEGER, false, false, false, null, null),
                            new CreateTableRequest.ColumnSpec("shipped_at", DatasheetType.TIMESTAMP, false, false, true, null, null),
                            new CreateTableRequest.ColumnSpec("notes", DatasheetType.TEXT, false, false, true, null, null)),
                    List.of(new ForeignKeySpec(
                            "fk_shipments_carrier",
                            List.of("carrier_id"),
                            "Carriers",
                            List.of("id"),
                            "RESTRICT",
                            "CASCADE"))));
        }

        long carriersCount = dataService.executeQuery(
                DEMO_FULFILLMENT_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM \"Carriers\"")
                .getValue(0, "cnt").asLong();
        if (carriersCount == 0) {
            dataService.executeUpdate(DEMO_FULFILLMENT_DATASOURCE_ID,
                    "INSERT INTO \"Carriers\" (\"id\", \"code\", \"name\", \"service_tier\", \"contact_email\", \"base_rate\", \"parent_carrier_id\") VALUES (?, ?, ?, ?, ?, ?, ?)",
                    1, "CAR-GLOBAL", "GlobalFreight Holdings", "FREIGHT", "dispatch@globalfreight.example", 35.00, null);
            dataService.executeUpdate(DEMO_FULFILLMENT_DATASOURCE_ID,
                    "INSERT INTO \"Carriers\" (\"id\", \"code\", \"name\", \"service_tier\", \"contact_email\", \"base_rate\", \"parent_carrier_id\") VALUES (?, ?, ?, ?, ?, ?, ?)",
                    2, "CAR-EMEA", "EuroSwift Express", "EXPRESS", "emea-ops@euroswift.example", 24.50, 1);
            dataService.executeUpdate(DEMO_FULFILLMENT_DATASOURCE_ID,
                    "INSERT INTO \"Carriers\" (\"id\", \"code\", \"name\", \"service_tier\", \"contact_email\", \"base_rate\", \"parent_carrier_id\") VALUES (?, ?, ?, ?, ?, ?, ?)",
                    3, "CAR-AMER", "TransAtlantic Parcel", "STANDARD", "support@transatlantic.example", 18.00, 1);
            dataService.executeUpdate(DEMO_FULFILLMENT_DATASOURCE_ID,
                    "INSERT INTO \"Carriers\" (\"id\", \"code\", \"name\", \"service_tier\", \"contact_email\", \"base_rate\", \"parent_carrier_id\") VALUES (?, ?, ?, ?, ?, ?, ?)",
                    4, "CAR-APAC", "Pacific Air Cargo", "EXPRESS", "cargo@pacificair.example", 29.00, 1);
            try (Connection c = catalog.getConnection(DEMO_FULFILLMENT_DATASOURCE_ID);
                 Statement st = c.createStatement()) {
                st.execute("ALTER TABLE \"Carriers\" ALTER COLUMN \"id\" RESTART WITH 5");
            }
        }

        long shipmentsCount = dataService.executeQuery(
                DEMO_FULFILLMENT_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM \"Shipments\"")
                .getValue(0, "cnt").asLong();
        if (shipmentsCount == 0) {
            dataService.executeUpdate(DEMO_FULFILLMENT_DATASOURCE_ID,
                    "INSERT INTO \"Shipments\" (\"id\", \"tracking_number\", \"order_number\", \"carrier_id\", \"destination_region\", \"weight_kg\", \"shipping_cost\", \"status\", \"priority_rating\", \"shipped_at\", \"notes\") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    java.util.UUID.fromString("11111111-1111-4111-8111-000000000001"),
                    "SHP-2026-1001", "PO-2026-001", 2, "EMEA", 18.5, 86.13, "IN_TRANSIT", 4,
                    java.sql.Timestamp.valueOf("2026-04-02 09:15:00"),
                    "Air-express pallet cleared customs at Heathrow.");
            dataService.executeUpdate(DEMO_FULFILLMENT_DATASOURCE_ID,
                    "INSERT INTO \"Shipments\" (\"id\", \"tracking_number\", \"order_number\", \"carrier_id\", \"destination_region\", \"weight_kg\", \"shipping_cost\", \"status\", \"priority_rating\", \"shipped_at\", \"notes\") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    java.util.UUID.fromString("11111111-1111-4111-8111-000000000002"),
                    "SHP-2026-1002", "PO-2026-002", 3, "AMER", 9.2, 40.08, "DELIVERED", 3,
                    java.sql.Timestamp.valueOf("2026-04-04 14:40:00"),
                    "Signed by Newark receiving dock.");
            dataService.executeUpdate(DEMO_FULFILLMENT_DATASOURCE_ID,
                    "INSERT INTO \"Shipments\" (\"id\", \"tracking_number\", \"order_number\", \"carrier_id\", \"destination_region\", \"weight_kg\", \"shipping_cost\", \"status\", \"priority_rating\", \"shipped_at\", \"notes\") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    java.util.UUID.fromString("11111111-1111-4111-8111-000000000003"),
                    "SHP-2026-1003", "PO-2026-003", 3, "AMER", 26.0, 80.40, "DELAYED", 5,
                    java.sql.Timestamp.valueOf("2026-04-06 07:30:00"),
                    "Weather hold at regional hub; monitor SLA escalation.");
            dataService.executeUpdate(DEMO_FULFILLMENT_DATASOURCE_ID,
                    "INSERT INTO \"Shipments\" (\"id\", \"tracking_number\", \"order_number\", \"carrier_id\", \"destination_region\", \"weight_kg\", \"shipping_cost\", \"status\", \"priority_rating\", \"shipped_at\", \"notes\") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    java.util.UUID.fromString("11111111-1111-4111-8111-000000000004"),
                    "SHP-2026-1004", "INT-2026-004", 4, "APAC", 12.0, 72.25, "PENDING", 4,
                    null,
                    "Awaiting Tokyo Annex consolidation window.");
        }

        if (typeService != null) {
            typeService.assignColumnType(DEMO_FULFILLMENT_DATASOURCE_ID, "Carriers", "contact_email", "EMAIL");
            typeService.assignColumnType(DEMO_FULFILLMENT_DATASOURCE_ID, "Carriers", "base_rate", "CURRENCY");
            typeService.assignColumnType(DEMO_FULFILLMENT_DATASOURCE_ID, "Shipments", "shipping_cost", "CURRENCY");
            typeService.setColumnAutoGenerated(DEMO_FULFILLMENT_DATASOURCE_ID, "Shipments", "id", true);
        }

        if (lookupRegistry != null) {
            if (lookupRegistry.find(DEMO_FULFILLMENT_DATASOURCE_ID, "Shipments", "status").isEmpty()) {
                lookupRegistry.register(new ColumnLookupConfig(
                        null, DEMO_FULFILLMENT_DATASOURCE_ID, "Shipments", "status", "STATIC", false,
                        null, null, null, List.of(), null, null, null, null,
                        List.of(
                                new LookupOption("PENDING", "Pending"),
                                new LookupOption("IN_TRANSIT", "In Transit"),
                                new LookupOption("DELIVERED", "Delivered"),
                                new LookupOption("DELAYED", "Delayed"))));
            }
            if (lookupRegistry.find(DEMO_FULFILLMENT_DATASOURCE_ID, "Carriers", "service_tier").isEmpty()) {
                lookupRegistry.register(new ColumnLookupConfig(
                        null, DEMO_FULFILLMENT_DATASOURCE_ID, "Carriers", "service_tier", "STATIC", false,
                        null, null, null, List.of(), null, null, null, null,
                        List.of(
                                new LookupOption("EXPRESS", "Express"),
                                new LookupOption("STANDARD", "Standard"),
                                new LookupOption("FREIGHT", "Freight"))));
            }
        }

        if (sqlObjectService != null) {
            if (h2ViewMissing(catalog, "ActiveShipments")) {
                sqlObjectService.createView(DEMO_FULFILLMENT_DATASOURCE_ID, "ActiveShipments", """
                        SELECT s."tracking_number",
                               s."order_number",
                               c."name" AS "carrier_name",
                               c."service_tier",
                               s."destination_region",
                               s."weight_kg",
                               s."shipping_cost",
                               s."status",
                               s."priority_rating",
                               s."shipped_at"
                        FROM "Shipments" s
                        JOIN "Carriers" c ON s."carrier_id" = c."id"
                        WHERE s."status" <> 'DELIVERED'
                        ORDER BY s."priority_rating" DESC, s."tracking_number" ASC
                        """, true);
            }
            if (h2ViewMissing(catalog, "CarrierCostSummary")) {
                sqlObjectService.createView(DEMO_FULFILLMENT_DATASOURCE_ID, "CarrierCostSummary", """
                        SELECT c."code" AS "carrier_code",
                               c."name" AS "carrier_name",
                               c."service_tier",
                               COUNT(s."id") AS "shipment_count",
                               COALESCE(SUM(s."shipping_cost"), 0) AS "total_shipping_cost"
                        FROM "Carriers" c
                        LEFT JOIN "Shipments" s ON s."carrier_id" = c."id"
                        GROUP BY c."code", c."name", c."service_tier"
                        ORDER BY c."code" ASC
                        """, true);
            }
            if (h2RoutineMissing(catalog, "CalculateFreightQuote")) {
                sqlObjectService.createProcedure(
                        DEMO_FULFILLMENT_DATASOURCE_ID,
                        "CalculateFreightQuote",
                        "FUNCTION",
                        """
                                CREATE ALIAS "CalculateFreightQuote" AS $$
                                import java.math.BigDecimal;
                                import java.math.RoundingMode;
                                @CODE
                                BigDecimal calculateFreightQuote(String serviceTier, Double weightKg, Boolean express) {
                                    String tier = serviceTier == null ? "STANDARD" : serviceTier.trim().toUpperCase();
                                    double base = switch (tier) {
                                        case "EXPRESS" -> 24.50;
                                        case "FREIGHT" -> 35.00;
                                        default -> 18.00;
                                    };
                                    double weight = weightKg == null ? 0.0 : Math.max(0.0, weightKg);
                                    double perKg = "FREIGHT".equals(tier) ? 1.85 : 2.40;
                                    double raw = (base + weight * perKg) * (Boolean.TRUE.equals(express) ? 1.25 : 1.0);
                                    return BigDecimal.valueOf(raw).setScale(2, RoundingMode.HALF_UP);
                                }
                                $$
                                """,
                        true);
            }
            if (h2RoutineMissing(catalog, "GetShipmentsByRegion")) {
                sqlObjectService.createProcedure(
                        DEMO_FULFILLMENT_DATASOURCE_ID,
                        "GetShipmentsByRegion",
                        "PROCEDURE",
                        """
                                CREATE ALIAS "GetShipmentsByRegion" AS $$
                                import java.sql.*;
                                import org.h2.tools.SimpleResultSet;
                                @CODE
                                ResultSet getShipmentsByRegion(Connection conn, String region) throws SQLException {
                                    SimpleResultSet rs = new SimpleResultSet();
                                    rs.addColumn("tracking_number", Types.VARCHAR, 48, 0);
                                    rs.addColumn("order_number", Types.VARCHAR, 48, 0);
                                    rs.addColumn("carrier_name", Types.VARCHAR, 120, 0);
                                    rs.addColumn("destination_region", Types.VARCHAR, 32, 0);
                                    rs.addColumn("shipping_cost", Types.DOUBLE, 12, 2);
                                    rs.addColumn("status", Types.VARCHAR, 32, 0);
                                    boolean all = region == null || region.isBlank() || "ALL".equalsIgnoreCase(region.trim());
                                    String sql = all
                                            ? "SELECT s.\\"tracking_number\\", s.\\"order_number\\", c.\\"name\\", s.\\"destination_region\\", s.\\"shipping_cost\\", s.\\"status\\" FROM \\"Shipments\\" s JOIN \\"Carriers\\" c ON s.\\"carrier_id\\" = c.\\"id\\" ORDER BY s.\\"tracking_number\\""
                                            : "SELECT s.\\"tracking_number\\", s.\\"order_number\\", c.\\"name\\", s.\\"destination_region\\", s.\\"shipping_cost\\", s.\\"status\\" FROM \\"Shipments\\" s JOIN \\"Carriers\\" c ON s.\\"carrier_id\\" = c.\\"id\\" WHERE UPPER(s.\\"destination_region\\") = UPPER(?) ORDER BY s.\\"tracking_number\\"";
                                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                                        if (!all) {
                                            ps.setString(1, region.trim());
                                        }
                                        try (ResultSet src = ps.executeQuery()) {
                                            while (src.next()) {
                                                rs.addRow(src.getString(1), src.getString(2), src.getString(3),
                                                        src.getString(4), src.getDouble(5), src.getString(6));
                                            }
                                        }
                                    }
                                    return rs;
                                }
                                $$
                                """,
                        true);
            }
        }
        log.debug("Seeded fulfillment H2 database '{}' at {}", DEMO_FULFILLMENT_DATASOURCE_ID, dbDir.resolve("fulfillment.mv.db"));
    }

    private static boolean h2TableMissing(DatasourceCatalog catalog, String tableName) throws Exception {
        try (Connection c = catalog.getConnection(DEMO_FULFILLMENT_DATASOURCE_ID);
             var ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = CURRENT_SCHEMA() AND UPPER(TABLE_NAME) = UPPER(?)")) {
            ps.setString(1, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                return !rs.next() || rs.getLong(1) == 0;
            }
        }
    }

    private static boolean h2ViewMissing(DatasourceCatalog catalog, String viewName) throws Exception {
        try (Connection c = catalog.getConnection(DEMO_FULFILLMENT_DATASOURCE_ID);
             var ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM INFORMATION_SCHEMA.VIEWS WHERE TABLE_SCHEMA = CURRENT_SCHEMA() AND UPPER(TABLE_NAME) = UPPER(?)")) {
            ps.setString(1, viewName);
            try (ResultSet rs = ps.executeQuery()) {
                return !rs.next() || rs.getLong(1) == 0;
            }
        }
    }

    private static boolean h2RoutineMissing(DatasourceCatalog catalog, String routineName) throws Exception {
        try (Connection c = catalog.getConnection(DEMO_FULFILLMENT_DATASOURCE_ID);
             var ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM INFORMATION_SCHEMA.ROUTINES WHERE ROUTINE_SCHEMA = CURRENT_SCHEMA() AND UPPER(ROUTINE_NAME) = UPPER(?)")) {
            ps.setString(1, routineName);
            try (ResultSet rs = ps.executeQuery()) {
                return !rs.next() || rs.getLong(1) == 0;
            }
        }
    }

    /**
     * Seeds realistic CSV, TXT, and multi-sheet Excel (with formula and per-tab header offset)
     * file datasources inside {@code <datasheetDataDir>/files/}.
     */
    public static void seedDemoFiles(Path datasheetDataDir, FileDatasourceCatalog fileCatalog) throws Exception {
        if (fileCatalog == null) {
            return;
        }
        Path filesDir = datasheetDataDir.toAbsolutePath().normalize().resolve("files");
        Files.createDirectories(filesDir);

        Path csvFile = filesDir.resolve("regional-sales.csv");
        if (!Files.exists(csvFile)) {
            Files.writeString(csvFile, """
                    sale_id,quarter,region,sku,units_sold,revenue_usd
                    SLS-201,2026-Q2,EMEA,SKU-1001,64,2880.00
                    SLS-202,2026-Q2,AMER,SKU-1001,42,1890.00
                    SLS-203,2026-Q2,EMEA,SKU-1002,28,3360.00
                    SLS-204,2026-Q2,APAC,SKU-1002,19,2280.00
                    SLS-205,2026-Q2,AMER,SKU-1003,11,2750.00
                    SLS-206,2026-Q2,APAC,SKU-1004,95,7600.00
                    """, StandardCharsets.UTF_8);
        }
        if (!fileCatalog.contains("regional-sales")) {
            fileCatalog.register(new FileDatasourceConfig(
                    "regional-sales",
                    "files/regional-sales.csv",
                    FileDatasourceFormat.CSV,
                    false,
                    true,
                    ",",
                    "UTF-8",
                    "sale_id",
                    "regional-sales",
                    null,
                    null,
                    null,
                    null,
                    null,
                    "Quarterly regional unit sales and revenue CSV joined in regional-sales-performance View"));
        }

        Path txtFile = filesDir.resolve("dispatch-checklist.txt");
        if (!Files.exists(txtFile)) {
            Files.writeString(txtFile, """
                    === Pre-Dispatch Warehouse Checklist (2026-Q2) ===
                    1. Verify SKU-1001 calibration certificates before sealing LOC-LON pallets.
                    2. Confirm SKU-1002 ESD foam inserts for air-express parcels.
                    3. Inspect SKU-1003 carbon fiber enclosures for corner-impact protection.
                    4. Check SKU-1004 relay pack lot numbers against QC release log.
                    5. Reconcile active shipments in fulfillment.ActiveShipments before cutoff.
                    6. Confirm customs invoices match finance.Invoices currency codes.
                    7. Escalate any DELAYED shipment with priority_rating >= 5 to Ops Lead.
                    8. Verify Newark Depot (LOC-NYC) dock appointment window.
                    9. Archive signed bills of lading for Tokyo Annex (LOC-TYO).
                    """, StandardCharsets.UTF_8);
        }
        if (!fileCatalog.contains("dispatch-checklist")) {
            fileCatalog.register(new FileDatasourceConfig(
                    "dispatch-checklist",
                    "files/dispatch-checklist.txt",
                    FileDatasourceFormat.TXT,
                    false,
                    false,
                    null,
                    "UTF-8",
                    null,
                    "dispatch-checklist",
                    null,
                    null,
                    null,
                    null,
                    "TEXT",
                    "Editable pre-dispatch checklist demonstrating TXT row view and full Text Editor mode"));
        }

        Path xlsxFile = filesDir.resolve("supplier-catalog.xlsx");
        if (!Files.exists(xlsxFile)) {
            try (XSSFWorkbook wb = new XSSFWorkbook()) {
                Sheet priceSheet = wb.createSheet("PriceList");
                Row banner = priceSheet.createRow(0);
                banner.createCell(0).setCellValue("2026 Supplier Catalog — Volume Pricing (USD)");

                Row hdr = priceSheet.createRow(1);
                hdr.createCell(0).setCellValue("supplier_code");
                hdr.createCell(1).setCellValue("sku");
                hdr.createCell(2).setCellValue("unit_cost");
                hdr.createCell(3).setCellValue("volume_discount_price");

                Object[][] priceRows = {
                        {"SUP-AERO", "SKU-1001", 34.00},
                        {"SUP-OPTIX", "SKU-1002", 92.00},
                        {"SUP-NORD", "SKU-1003", 195.00},
                        {"SUP-OPTIX", "SKU-1004", 61.50}
                };
                for (int i = 0; i < priceRows.length; i++) {
                    int rowIdx = i + 2;
                    int excelRow = rowIdx + 1;
                    Row r = priceSheet.createRow(rowIdx);
                    r.createCell(0).setCellValue((String) priceRows[i][0]);
                    r.createCell(1).setCellValue((String) priceRows[i][1]);
                    r.createCell(2).setCellValue((Double) priceRows[i][2]);
                    r.createCell(3).setCellFormula("ROUND(C" + excelRow + "*0.9,2)");
                }

                Sheet leadSheet = wb.createSheet("LeadTimes");
                Row leadHdr = leadSheet.createRow(0);
                leadHdr.createCell(0).setCellValue("supplier_code");
                leadHdr.createCell(1).setCellValue("region");
                leadHdr.createCell(2).setCellValue("standard_days");
                leadHdr.createCell(3).setCellValue("express_days");

                Object[][] leadRows = {
                        {"SUP-AERO", "EMEA", 7, 2},
                        {"SUP-OPTIX", "APAC", 14, 4},
                        {"SUP-NORD", "AMER", 10, 3}
                };
                for (int i = 0; i < leadRows.length; i++) {
                    Row r = leadSheet.createRow(i + 1);
                    r.createCell(0).setCellValue((String) leadRows[i][0]);
                    r.createCell(1).setCellValue((String) leadRows[i][1]);
                    r.createCell(2).setCellValue((Integer) leadRows[i][2]);
                    r.createCell(3).setCellValue((Integer) leadRows[i][3]);
                }

                FormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();
                evaluator.evaluateAll();
                try (OutputStream out = Files.newOutputStream(xlsxFile)) {
                    wb.write(out);
                }
            }
        }
        if (!fileCatalog.contains("supplier-catalog")) {
            fileCatalog.register(new FileDatasourceConfig(
                    "supplier-catalog",
                    "files/supplier-catalog.xlsx",
                    FileDatasourceFormat.XLSX,
                    false,
                    true,
                    null,
                    "UTF-8",
                    null,
                    null,
                    null,
                    null,
                    null,
                    Map.of("PriceList", new FileDatasourceConfig.SheetOffset(2, 1, true)),
                    null,
                    "Multi-sheet Excel workbook with formula pricing and per-tab PriceList header offset"));
        }
    }

    private static void seedProgrammaticDatasources(ProgrammaticDatasourceCatalog programmaticCatalog, String runtimeMode) {
        if (!programmaticCatalog.contains("fx-rates")) {
            programmaticCatalog.register(new ProgrammaticDatasourceConfig(
                    "fx-rates",
                    "FxRatesDatasourcePlugin",
                    runtimeMode,
                    null,
                    null,
                    true,
                    true,
                    "Read-only programmatic foreign exchange rates (USD base)",
                    Map.of("baseCurrency", "USD")));
        }
        if (!programmaticCatalog.contains("fx-rates-eur")) {
            programmaticCatalog.register(new ProgrammaticDatasourceConfig(
                    "fx-rates-eur",
                    "FxRatesDatasourcePlugin",
                    runtimeMode,
                    null,
                    null,
                    true,
                    true,
                    "Read-only programmatic foreign exchange rates (EUR base config variant)",
                    Map.of("baseCurrency", "EUR")));
        }
        if (!programmaticCatalog.contains("work-notes")) {
            programmaticCatalog.register(new ProgrammaticDatasourceConfig(
                    "work-notes",
                    "WorkNotesDatasourcePlugin",
                    runtimeMode,
                    null,
                    null,
                    false,
                    true,
                    "Update-able programmatic operational work notes",
                    Map.of()));
        }
    }

    private static void seedFinanceSqlite(Path normalizedDir, DatasourceCatalog catalog, JdbcDataService dataService)
            throws Exception {
        if (catalog == null || dataService == null) {
            return;
        }
        catalog.register(DatasourceConfig.sqlite(DEMO_FINANCE_DATASOURCE_ID, "db/finance.db"));

        dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID, """
                CREATE TABLE IF NOT EXISTS CostCenters (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    code TEXT NOT NULL UNIQUE,
                    name TEXT NOT NULL,
                    department TEXT NOT NULL,
                    owner TEXT NOT NULL
                )
                """);

        dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID, """
                CREATE TABLE IF NOT EXISTS Budgets (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    cost_center_id INTEGER NOT NULL,
                    fiscal_quarter TEXT NOT NULL,
                    allocated_usd REAL NOT NULL,
                    spent_usd REAL NOT NULL,
                    FOREIGN KEY (cost_center_id) REFERENCES CostCenters(id) ON DELETE RESTRICT ON UPDATE CASCADE
                )
                """);

        dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID, """
                CREATE TABLE IF NOT EXISTS Invoices (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    budget_id INTEGER NOT NULL,
                    invoice_number TEXT NOT NULL UNIQUE,
                    supplier_code TEXT NOT NULL,
                    order_number TEXT NOT NULL,
                    amount_usd REAL NOT NULL,
                    currency TEXT NOT NULL,
                    paid INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY (budget_id) REFERENCES Budgets(id) ON DELETE CASCADE ON UPDATE CASCADE
                )
                """);

        long ccCount = dataService.executeQuery(DEMO_FINANCE_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM CostCenters")
                .getValue(0, "cnt").asLong();
        if (ccCount == 0) {
            dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID,
                    "INSERT INTO CostCenters (id, code, name, department, owner) VALUES (?, ?, ?, ?, ?)",
                    1, "CC-OPS", "Global Logistics Ops", "Operations", "alice");
            dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID,
                    "INSERT INTO CostCenters (id, code, name, department, owner) VALUES (?, ?, ?, ?, ?)",
                    2, "CC-ENG", "Hardware & Sensors R&D", "Engineering", "bob");
            dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID,
                    "INSERT INTO CostCenters (id, code, name, department, owner) VALUES (?, ?, ?, ?, ?)",
                    3, "CC-MFG", "Precision Assembly", "Manufacturing", "claire");
        }

        long budgetsCount = dataService.executeQuery(DEMO_FINANCE_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM Budgets")
                .getValue(0, "cnt").asLong();
        if (budgetsCount == 0) {
            dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID,
                    "INSERT INTO Budgets (id, cost_center_id, fiscal_quarter, allocated_usd, spent_usd) VALUES (?, ?, ?, ?, ?)",
                    1, 1, "2026-Q2", 45000.00, 18400.00);
            dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID,
                    "INSERT INTO Budgets (id, cost_center_id, fiscal_quarter, allocated_usd, spent_usd) VALUES (?, ?, ?, ?, ?)",
                    2, 2, "2026-Q2", 62000.00, 29150.00);
            dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID,
                    "INSERT INTO Budgets (id, cost_center_id, fiscal_quarter, allocated_usd, spent_usd) VALUES (?, ?, ?, ?, ?)",
                    3, 3, "2026-Q2", 38000.00, 14600.00);
            dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID,
                    "INSERT INTO Budgets (id, cost_center_id, fiscal_quarter, allocated_usd, spent_usd) VALUES (?, ?, ?, ?, ?)",
                    4, 1, "2026-Q3", 50000.00, 4200.00);
        }

        long invCount = dataService.executeQuery(DEMO_FINANCE_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM Invoices")
                .getValue(0, "cnt").asLong();
        if (invCount == 0) {
            dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID,
                    "INSERT INTO Invoices (id, budget_id, invoice_number, supplier_code, order_number, amount_usd, currency, paid) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    1, 1, "INV-2026-801", "SUP-AERO", "PO-2026-001", 4650.00, "USD", 1);
            dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID,
                    "INSERT INTO Invoices (id, budget_id, invoice_number, supplier_code, order_number, amount_usd, currency, paid) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    2, 2, "INV-2026-802", "SUP-OPTIX", "PO-2026-002", 1380.00, "EUR", 0);
            dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID,
                    "INSERT INTO Invoices (id, budget_id, invoice_number, supplier_code, order_number, amount_usd, currency, paid) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    3, 3, "INV-2026-803", "SUP-NORD", "PO-2026-003", 2620.00, "USD", 0);
            dataService.executeUpdate(DEMO_FINANCE_DATASOURCE_ID,
                    "INSERT INTO Invoices (id, budget_id, invoice_number, supplier_code, order_number, amount_usd, currency, paid) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    4, 4, "INV-2026-804", "SUP-OPTIX", "INT-2026-004", 480.00, "JPY", 1);
        }
        log.debug("Seeded finance SQLite database '{}' at {}", DEMO_FINANCE_DATASOURCE_ID, normalizedDir.resolve("db").resolve("finance.db"));
    }

    private static void seedOpsPoliciesGitRepo(Path normalizedDir, GitRepositoryManager gitManager) throws Exception {
        if (gitManager == null) {
            return;
        }
        Path policiesDir = normalizedDir.resolve("repos").resolve(DEMO_POLICIES_REPO_NAME);
        gitManager.registerOrInitRepo(DEMO_POLICIES_REPO_NAME, policiesDir);
        if (gitManager.getHeadCommitHash(DEMO_POLICIES_REPO_NAME).isPresent()) {
            return;
        }
        Map<String, String> v1Files = new LinkedHashMap<>();
        v1Files.put("policies/reorder-policy.md", """
                # Warehouse Reorder Policy

                - Maintain safety stock above `reorder_point` across all Locations.
                - Price edits exceeding 20% in `inventory / Inventory` require supervisor sign-off.
                """);
        v1Files.put("policies/pricing-approval.md", """
                # Pricing Approval Policy

                - Routine price adjustments within +/- 20% are auto-approved by `PriceGuardPlugin`.
                - Adjustments exceeding 20% must be reviewed and signed off by Operations.
                """);
        gitManager.upsertFilesAndCommit(
                DEMO_POLICIES_REPO_NAME,
                v1Files,
                "Initial commit: add operational reorder and pricing approval policies",
                "Operations Lead",
                "ops@datasheet.local");

        gitManager.upsertFilesAndCommit(
                DEMO_POLICIES_REPO_NAME,
                Map.of("policies/reorder-policy.md", """
                        # Warehouse Reorder Policy (Rev 2)

                        - Maintain safety stock above `reorder_point` across `LOC-LON`, `LOC-NYC`, and `LOC-TYO`.
                        - Review `views/low-stock-alerts` daily before raising `PO-*` restock orders.
                        - Cross-check non-USD invoices against `prog:fx-rates` and `prog:fx-rates-eur`.
                        """),
                "Revise reorder policy for multi-location warehouses and FX cross-checks",
                "Operations Lead",
                "ops@datasheet.local");
    }

    private static void seedRestDatasources(RestDatasourceCatalog restCatalog) {
        if (restCatalog == null) {
            return;
        }
        if (!restCatalog.contains("inventory-api")) {
            List<ColumnMetadata> invCols = List.of(
                    new ColumnMetadata("id", "INTEGER", DatasheetType.INTEGER, false, true, false, null, null),
                    new ColumnMetadata("sku", "STRING", DatasheetType.STRING, false, false, true, 64, null),
                    new ColumnMetadata("name", "STRING", DatasheetType.STRING, false, false, true, 128, null),
                    new ColumnMetadata("category", "STRING", DatasheetType.STRING, false, false, true, 64, null),
                    new ColumnMetadata("price", "DECIMAL", DatasheetType.DECIMAL, false, false, true, null, null),
                    new ColumnMetadata("stock", "INTEGER", DatasheetType.INTEGER, false, false, true, null, null),
                    new ColumnMetadata("status", "STRING", DatasheetType.STRING, false, false, true, 32, null));
            List<RestActionMapping> actions = List.of(
                    new RestActionMapping(
                            "getQuote",
                            "GET",
                            "/quotes/{sku}",
                            "Calculate an Inventory quote via InventoryQuotePlugin",
                            List.of(
                                    new RestQueryParamSpec("qty", "2", "Requested unit quantity", false, "integer", null, null),
                                    new RestQueryParamSpec("discount", "0.05", "Fractional discount rate", false, "number", null, null)),
                            null,
                            List.of(
                                    new RestQueryParamSpec("sku", "SKU-1001", "Inventory item SKU", true, "string", null, null)),
                            null,
                            null),
                    new RestActionMapping(
                            "adjustSkuPrice",
                            "PATCH",
                            "/quotes/{sku}/price",
                            "Update unit price through hook-guarded PriceGuardPlugin endpoint",
                            List.of(),
                            Map.of("price", 48.00),
                            List.of(
                                    new RestQueryParamSpec("sku", "SKU-1001", "Inventory item SKU", true, "string", null, null)),
                            Map.of(
                                    "type", "object",
                                    "required", List.of("price"),
                                    "properties", Map.of(
                                            "price", Map.of(
                                                    "type", "number",
                                                    "minimum", 0.01,
                                                    "description", "Updated unit price"))),
                            null));
            restCatalog.register(new RestDatasourceConfig(
                    "inventory-api",
                    "${DATASHEET_SELF_URL:http://127.0.0.1:8080}/datasheets/${DATASHEET_ID:default}/endpoints",
                    "NONE",
                    null,
                    null,
                    Map.of(),
                    List.of(
                            new RestResourceMapping(
                                    "Items",
                                    "/inventory/items",
                                    "/inventory/items/{id}",
                                    "id",
                                    "$.rows",
                                    "$.row",
                                    "POST",
                                    "PUT",
                                    "DELETE",
                                    List.of(),
                                    invCols,
                                    List.of(),
                                    false),
                            new RestResourceMapping(
                                    "LowStockFeed",
                                    "/inventory/low-stock",
                                    null,
                                    "sku",
                                    "$.rows",
                                    null,
                                    "POST",
                                    "PATCH",
                                    "DELETE",
                                    List.of(new RestQueryParamSpec("threshold", "50", "Maximum stock threshold", false)),
                                    List.of(),
                                    List.of(),
                                    true)),
                    actions,
                    false));
        }

        if (!restCatalog.contains("site-directory")) {
            restCatalog.register(new RestDatasourceConfig(
                    "site-directory",
                    "${DATASHEET_SELF_URL:http://127.0.0.1:8080}/datasheets/${DATASHEET_ID:default}/api/v1",
                    "NONE",
                    null,
                    null,
                    Map.of(),
                    List.of(
                            new RestResourceMapping(
                                    "HostedEndpoints",
                                    "/endpoints",
                                    null,
                                    "endpointId",
                                    "$.endpoints",
                                    null,
                                    "POST",
                                    "PATCH",
                                    "DELETE",
                                    List.of(),
                                    List.of(),
                                    List.of(),
                                    true),
                            new RestResourceMapping(
                                    "ProgrammaticCatalog",
                                    "/programmatic",
                                    null,
                                    "id",
                                    "$.programmaticDatasources",
                                    null,
                                    "POST",
                                    "PATCH",
                                    "DELETE",
                                    List.of(),
                                    List.of(),
                                    List.of(),
                                    true)),
                    List.of(new RestActionMapping(
                            "exportOpenApi",
                            "GET",
                            "/endpoints/openapi.json",
                            "Fetch live OpenAPI 3.1.0 document for this Site",
                            List.of(),
                            null)),
                    true));
        }
    }

    private static void seedExposedAndLinkedDs(BootstrapContext ctx) throws Exception {
        String siteId = (ctx.siteId() == null || ctx.siteId().isBlank()) ? "local-site" : ctx.siteId();
        String dsId = ctx.datasheetId();
        ExposedResourceService exposed = ctx.exposedResourceService();
        if (exposed != null) {
            // Keep inventory unexposed by default so inventory UI workflows keep direct SQL sharing semantics,
            // while exposing finance and programmatic prog:work-notes as ready-to-use ds:// feeds.
            if (exposed.listAll().stream().noneMatch(r -> "finance-feed".equalsIgnoreCase(r.resourceName()))) {
                exposed.expose(siteId, new ExposedResourceRequest(
                        "finance-feed",
                        DEMO_FINANCE_DATASOURCE_ID,
                        "Read-only shared feed of CostCenters, Budgets, and Invoices",
                        List.of("CostCenters", "Budgets", "Invoices"),
                        true,
                        true,
                        true));
            }
            if (exposed.listAll().stream().noneMatch(r -> "work-notes-feed".equalsIgnoreCase(r.resourceName()))) {
                exposed.expose(siteId, new ExposedResourceRequest(
                        "work-notes-feed",
                        "prog:work-notes",
                        "Update-able shared feed backed by programmatic prog:work-notes",
                        List.of("WorkNotes"),
                        false,
                        true,
                        true));
            }
        }

        ExternalDsCatalog dsCatalog = ctx.externalDsCatalog();
        if (dsCatalog != null) {
            if (!dsCatalog.contains("shared-finance")) {
                dsCatalog.register(new ExternalDsConfig(
                        "shared-finance",
                        SiteUri.forResource(siteId, dsId, "finance-feed").toString(),
                        siteId,
                        dsId,
                        null,
                        "RESOURCE",
                        "finance-feed",
                        null,
                        List.of("CostCenters", "Budgets", "Invoices"),
                        Map.of(),
                        true,
                        true,
                        true,
                        "Linked read-only ds:// feed of finance CostCenters, Budgets, and Invoices"));
            }
            if (!dsCatalog.contains("shared-notes")) {
                dsCatalog.register(new ExternalDsConfig(
                        "shared-notes",
                        SiteUri.forResource(siteId, dsId, "work-notes-feed").toString(),
                        siteId,
                        dsId,
                        null,
                        "RESOURCE",
                        "work-notes-feed",
                        null,
                        List.of("WorkNotes"),
                        Map.of(),
                        false,
                        false,
                        true,
                        "Linked update-able ds:// feed over prog:work-notes"));
            }
        }
    }

    @SuppressWarnings("resource") // DerivedDataService lifecycle is managed by SiteEngineServer
    private static void seedViews(BootstrapContext ctx) throws Exception {
        DerivedDatasourceCatalog derivedCatalog = ctx.derivedCatalog();
        if (derivedCatalog == null || ctx.derivedDataService() == null) {
            return;
        }

        if (!derivedCatalog.contains("low-stock-alerts")) {
            ctx.derivedDataService().createOrUpdate(new DerivedDatasourceConfig(
                    "low-stock-alerts",
                    DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL,
                    null,
                    List.of(
                            new DerivedDatasourceConfig.DerivedInput("inv", DEMO_DATASOURCE_ID, "Inventory", Map.of()),
                            new DerivedDatasourceConfig.DerivedInput("sl", DEMO_DATASOURCE_ID, "StockLevels", Map.of()),
                            new DerivedDatasourceConfig.DerivedInput("loc", DEMO_DATASOURCE_ID, "Locations", Map.of())),
                    """
                            SELECT sl.location_id || '-' || sl.inventory_id AS stock_key,
                                   inv.sku,
                                   inv.name,
                                   loc.code AS location_code,
                                   sl.quantity,
                                   sl.reorder_point,
                                   sl.bin_code
                            FROM sl
                            JOIN inv ON sl.inventory_id = inv.id
                            JOIN loc ON sl.location_id = loc.id
                            WHERE sl.quantity <= sl.reorder_point * 3
                            ORDER BY sl.quantity ASC
                            """,
                    "stock_key",
                    true,
                    false,
                    true,
                    "Materialized read-only SQL View highlighting SKUs approaching warehouse reorder thresholds",
                    DerivedDefinitionMode.SQL,
                    null,
                    null,
                    List.of(),
                    "Inventory/Alerts"), true);
        }

        if (!derivedCatalog.contains("orders-pipeline")) {
            DerivedDefinitionTranslator.SchemaResolver schemaResolver = (_, tbl) -> switch (tbl) {
                case "Orders" -> List.of("id", "order_number", "order_type", "location_id", "supplier_id", "status", "order_date");
                case "Locations" -> List.of("id", "code", "name", "region", "kind");
                default -> List.of();
            };
            List<DerivedDatasourceConfig.DerivedInput> orderInputs = List.of(
                    new DerivedDatasourceConfig.DerivedInput("ord", DEMO_DATASOURCE_ID, "Orders", Map.of()),
                    new DerivedDatasourceConfig.DerivedInput("loc", DEMO_DATASOURCE_ID, "Locations", Map.of()));
            String ordersSql = "SELECT ord.id, ord.order_number, ord.order_type, loc.name, ord.status, ord.order_date "
                    + "FROM ord LEFT JOIN loc ON ord.location_id = loc.id ORDER BY ord.id ASC";
            DerivedDefinitionTranslator.TranslationResult graphTranslated = DerivedDefinitionTranslator.translate(
                    DerivedDefinitionMode.SQL,
                    DerivedDefinitionMode.GRAPH,
                    DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL,
                    null,
                    orderInputs,
                    ordersSql,
                    null,
                    null,
                    schemaResolver);
            ctx.derivedDataService().createOrUpdate(new DerivedDatasourceConfig(
                    "orders-pipeline",
                    DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL,
                    null,
                    orderInputs,
                    ordersSql,
                    null,
                    false,
                    false,
                    true,
                    "Live Relational Graph View joining Orders and Locations",
                    DerivedDefinitionMode.GRAPH,
                    graphTranslated.graph(),
                    null,
                    List.of(),
                    "Procurement/Orders"), false);
        }

        if (!derivedCatalog.contains("budget-utilization-qbe")) {
            List<DerivedDatasourceConfig.DerivedInput> qbeInputs = List.of(
                    new DerivedDatasourceConfig.DerivedInput("bud", DEMO_FINANCE_DATASOURCE_ID, "Budgets", Map.of()),
                    new DerivedDatasourceConfig.DerivedInput("cc", DEMO_FINANCE_DATASOURCE_ID, "CostCenters", Map.of()));
            DerivedQbeSpec qbeSpec = new DerivedQbeSpec(
                    List.of(
                            new DerivedQbeSpec.QbeTable(
                                    "t1",
                                    "bud",
                                    DEMO_FINANCE_DATASOURCE_ID,
                                    "Budgets",
                                    List.of("id", "cost_center_id", "fiscal_quarter", "allocated_usd", "spent_usd"),
                                    false,
                                    List.of(new DerivedQbeSpec.QbeRow(false, Map.of(
                                            "id", "P. AO.",
                                            "cost_center_id", "_cc",
                                            "fiscal_quarter", "P.",
                                            "allocated_usd", "P.",
                                            "spent_usd", "P.")))),
                            new DerivedQbeSpec.QbeTable(
                                    "t2",
                                    "cc",
                                    DEMO_FINANCE_DATASOURCE_ID,
                                    "CostCenters",
                                    List.of("id", "code", "name", "department", "owner"),
                                    true,
                                    List.of(new DerivedQbeSpec.QbeRow(false, Map.of(
                                            "id", "_cc",
                                            "code", "P.",
                                            "department", "P."))))),
                    List.of(new DerivedQbeSpec.QbeComputedColumn(
                            "remaining_usd",
                            "ROUND(bud.allocated_usd - bud.spent_usd, 2)",
                            null,
                            true)),
                    List.of(),
                    false,
                    null);
            DerivedDefinitionTranslator.QbeCompileResult compiledQbe = DerivedDefinitionTranslator.compileQbe(
                    qbeSpec,
                    DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL,
                    null);
            ctx.derivedDataService().createOrUpdate(new DerivedDatasourceConfig(
                    "budget-utilization-qbe",
                    DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL,
                    null,
                    qbeInputs,
                    compiledQbe.sql(),
                    "id",
                    true,
                    true,
                    false,
                    "Materialized editable QBE View tracking quarterly CostCenter budget utilization",
                    DerivedDefinitionMode.QBE,
                    null,
                    qbeSpec,
                    List.of(),
                    "Finance/Budgets"), true);
        }

        if (!derivedCatalog.contains("inventory-eur-rates")) {
            ctx.derivedDataService().createOrUpdate(new DerivedDatasourceConfig(
                    "inventory-eur-rates",
                    DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL,
                    null,
                    List.of(
                            new DerivedDatasourceConfig.DerivedInput("inv", DEMO_DATASOURCE_ID, "Inventory", Map.of()),
                            new DerivedDatasourceConfig.DerivedInput("fx", "prog:fx-rates", "ExchangeRates", Map.of())),
                    """
                            SELECT inv.id,
                                   inv.sku,
                                   inv.name,
                                   inv.price AS price_usd,
                                   ROUND(inv.price * fx.rate, 2) AS price_eur,
                                   inv.stock,
                                   inv.status
                            FROM inv
                            CROSS JOIN fx
                            WHERE fx.quote_currency = 'EUR'
                            ORDER BY inv.id ASC
                            """,
                    "id",
                    true,
                    false,
                    true,
                    "Cross-source View joining SQL Inventory (inventory) with programmatic prog:fx-rates (EUR)",
                    DerivedDefinitionMode.SQL,
                    null,
                    null,
                    List.of(),
                    "Inventory/Pricing"), true);
        }

        if (!derivedCatalog.contains("inventory-stock-search")) {
            ctx.derivedDataService().createOrUpdate(buildInventoryStockSearchConfig(), false);
        }

        seedRegionalSalesPerformanceView(derivedCatalog, ctx.derivedDataService());
    }

    public static void seedRegionalSalesPerformanceView(
            DerivedDatasourceCatalog derivedCatalog,
            DerivedDataService derivedDataService) throws Exception {
        if (derivedCatalog == null || derivedDataService == null || derivedCatalog.contains("regional-sales-performance")) {
            return;
        }
        derivedDataService.createOrUpdate(new DerivedDatasourceConfig(
                "regional-sales-performance",
                DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL,
                null,
                List.of(
                        new DerivedDatasourceConfig.DerivedInput("rs", "file:regional-sales", "regional-sales", Map.of()),
                        new DerivedDatasourceConfig.DerivedInput("inv", DEMO_DATASOURCE_ID, "Inventory", Map.of())),
                """
                        SELECT rs.sale_id,
                               rs.quarter,
                               rs.region,
                               inv.sku,
                               inv.name,
                               rs.units_sold,
                               rs.revenue_usd,
                               inv.stock AS current_stock,
                               ROUND(CAST(rs.units_sold AS REAL) / NULLIF(inv.stock + rs.units_sold, 0), 3) AS sell_through_ratio
                        FROM rs
                        JOIN inv ON rs.sku = inv.sku
                        ORDER BY rs.revenue_usd DESC
                        """,
                "sale_id",
                false,
                false,
                true,
                "Cross-source live View joining CSV file:regional-sales with SQL inventory.Inventory",
                DerivedDefinitionMode.SQL,
                null,
                null,
                List.of(),
                "Fulfillment/Regional"), false);
    }

    /**
     * Seeds a curated set of demo Forms covering reusable subforms, master-detail linking modes
     * (inbound FK, outbound FK, cross-database attribute mapping, and predicate expression),
     * code-behind event handlers, parameterized View write targets, programmatic datasources,
     * read-only inspection cards, unbound calculated forms, and {@code RUN_UPDATE} Update-runner action buttons.
     */
    public static void seedDemoForms(FormService formService, String runtimeMode) {
        if (formService == null) {
            return;
        }
        String effectiveRuntime = (runtimeMode == null || runtimeMode.isBlank()) ? "jvm-inprocess" : runtimeMode;
        FormFieldLookup staticCategoryLookup = new FormFieldLookup(
                "STATIC", true, null, null, null, List.of(), null, null, null, null,
                List.of(
                        new org.reldb.datasheet.sdk.LookupOption("Hardware", "Hardware"),
                        new org.reldb.datasheet.sdk.LookupOption("Electronics", "Electronics"),
                        new org.reldb.datasheet.sdk.LookupOption("Chassis", "Chassis"),
                        new org.reldb.datasheet.sdk.LookupOption("Optics", "Optics")));
        FormFieldLookup skuTableLookup = new FormFieldLookup(
                "TABLE", false, DEMO_DATASOURCE_ID, DEMO_TABLE_NAME, "sku", List.of("sku", "name"),
                null, null, null, null, List.of());

        // 1. Reusable subforms (saved first so parent SubformRef resolution succeeds)
        saveIfMissing(formService, new FormDefinition(
                "orderitems-subform",
                "Order Line Items",
                "Reusable subform for OrderItems (tabular lines or single-item edit card)",
                DEMO_DATASOURCE_ID,
                "OrderItems",
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, required(
                                FormWidget.lookup("inventory_id", "Inventory Item", DEMO_DATASOURCE_ID, DEMO_TABLE_NAME, "id", "name"))),
                        FormCell.widget(0, 1, withValidation(
                                required(FormWidget.numberInput("quantity", "Quantity")),
                                minNumberValidation(1.0, "Quantity must be >= 1"))),
                        FormCell.widget(1, 0, withValidation(
                                required(FormWidget.numberInput("unit_price", "Unit Price")),
                                minNumberValidation(0.0, "Unit price must be >= 0"))),
                        FormCell.widget(1, 1, withProps(
                                FormWidget.computed("Line Total", "quantity * unit_price"),
                                Map.of("format", "currency")))),
                Map.of()));

        saveIfMissing(formService, new FormDefinition(
                "location-detail-subform",
                "Warehouse Location Card",
                "Read-only card displaying fulfillment hub details",
                DEMO_DATASOURCE_ID,
                "Locations",
                true,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, readOnly(FormWidget.textInput("code", "Location Code"))),
                        FormCell.widget(0, 1, readOnly(FormWidget.textInput("name", "Warehouse Name"))),
                        FormCell.widget(1, 0, withProps(
                                FormWidget.badge("region", "Region"),
                                Map.of("colorMap", Map.of("EMEA", "#38bdf8", "AMER", "#a855f7", "APAC", "#22c55e")))),
                        FormCell.widget(1, 1, readOnly(FormWidget.textInput("kind", "Facility Type")))),
                Map.of("recordLabelTemplate", "{{code}} — {{name}}")));

        saveIfMissing(formService, new FormDefinition(
                "invoices-subform",
                "Finance Invoices",
                "Reusable subform bound to finance / Invoices",
                DEMO_FINANCE_DATASOURCE_ID,
                "Invoices",
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, required(FormWidget.textInput("invoice_number", "Invoice #"))),
                        FormCell.widget(0, 1, required(FormWidget.textInput("order_number", "Order #"))),
                        FormCell.widget(1, 0, required(FormWidget.lookup("budget_id", "Budget", DEMO_FINANCE_DATASOURCE_ID, "Budgets", "id", "fiscal_quarter"))),
                        FormCell.widget(1, 1, required(FormWidget.textInput("supplier_code", "Supplier Code"))),
                        FormCell.widget(2, 0, required(FormWidget.numberInput("amount_usd", "Amount (USD)"))),
                        FormCell.widget(2, 1, required(withDefault(FormWidget.select("currency", "Currency", List.of(
                                FormWidgetOption.of("USD"),
                                FormWidgetOption.of("EUR"),
                                FormWidgetOption.of("GBP"),
                                FormWidgetOption.of("JPY"))), "USD"))),
                        FormCell.widget(3, 0, FormWidget.checkbox("paid", "Paid"))),
                Map.of()));

        saveIfMissing(formService, new FormDefinition(
                "budget-lines-subform",
                "Quarterly Budget Lines",
                "Reusable subform bound to finance / Budgets with remaining balance formula",
                DEMO_FINANCE_DATASOURCE_ID,
                "Budgets",
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, required(FormWidget.textInput("fiscal_quarter", "Fiscal Quarter"))),
                        FormCell.widget(0, 1, withValidation(
                                required(FormWidget.numberInput("allocated_usd", "Allocated (USD)")),
                                minNumberValidation(0.0, "Allocated budget must be >= 0"))),
                        FormCell.widget(1, 0, withValidation(
                                required(FormWidget.numberInput("spent_usd", "Spent (USD)")),
                                minNumberValidation(0.0, "Spent amount must be >= 0"))),
                        FormCell.widget(1, 1, withProps(
                                FormWidget.computed("Remaining (USD)", "allocated_usd - spent_usd"),
                                Map.of("format", "currency")))),
                Map.of()));

        // 2. Master-Detail form demonstrating outbound FK, inbound FK, cross-DB attribute mapping, & subform aggregates
        saveIfMissing(formService, new FormDefinition(
                "order-entry-master-detail",
                "Order Entry (Master-Detail)",
                "Orders with outbound FK Location card, inbound FK OrderItems, and cross-database Finance Invoices",
                DEMO_DATASOURCE_ID,
                "Orders",
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, required(FormWidget.textInput("order_number", "Order Number"))),
                        FormCell.widget(0, 1, FormWidget.datePicker("order_date", "Order Date")),
                        FormCell.widget(0, 2, FormWidget.select("status", "Status", List.of(
                                FormWidgetOption.of("OPEN"),
                                FormWidgetOption.of("SHIPPED"),
                                FormWidgetOption.of("CLOSED")))),
                        FormCell.widget(1, 0, FormWidget.select("order_type", "Order Type", List.of(
                                FormWidgetOption.of("RESTOCK", "Restock"),
                                FormWidgetOption.of("INTERNAL_TRANSFER", "Internal Transfer")))),
                        FormCell.widget(1, 1, FormWidget.lookup("location_id", "Location", DEMO_DATASOURCE_ID, "Locations", "id", "name")),
                        FormCell.widget(1, 2, FormWidget.lookup("supplier_id", "Supplier", DEMO_DATASOURCE_ID, "Suppliers", "id", "name")),
                        FormCell.subform(2, 0, 1, 3, new SubformRef(
                                "location-detail-subform",
                                "Fulfillment Location (Outbound FK)",
                                DEMO_DATASOURCE_ID,
                                "Locations",
                                Map.of("location_id", "id"),
                                Boolean.TRUE,
                                Boolean.TRUE,
                                "SINGLE",
                                "FOREIGN_KEY",
                                null,
                                null)),
                        FormCell.subform(3, 0, 1, 3, new SubformRef(
                                "orderitems-subform",
                                "Order Line Items (Inbound FK)",
                                DEMO_DATASOURCE_ID,
                                "OrderItems",
                                Map.of("id", "order_id"),
                                Boolean.FALSE,
                                Boolean.TRUE,
                                "TABULAR",
                                "FOREIGN_KEY",
                                null,
                                null)),
                        FormCell.subform(4, 0, 1, 3, new SubformRef(
                                "invoices-subform",
                                "Matching Finance Invoices (Cross-DB Mapping)",
                                DEMO_FINANCE_DATASOURCE_ID,
                                "Invoices",
                                Map.of("order_number", "order_number"),
                                Boolean.FALSE,
                                Boolean.TRUE,
                                "TABULAR",
                                "FIELD_MAPPING",
                                null,
                                null)),
                        FormCell.widget(5, 0, withProps(
                                FormWidget.computed("Line Items", "SUBFORM_COUNT('orderitems-subform')"),
                                Map.of("format", "number"))),
                        FormCell.widget(5, 1, withProps(
                                FormWidget.computed("Total Units", "SUBFORM_SUM('orderitems-subform', 'quantity')"),
                                Map.of("format", "number"))),
                        FormCell.widget(5, 2, withProps(
                                FormWidget.computed("Invoiced USD", "SUBFORM_SUM('invoices-subform', 'amount_usd')"),
                                Map.of("format", "currency")))),
                Map.of("recordLabelTemplate", "{{order_number}} — {{status}}")));

        // 3. Master-Detail form demonstrating live restricting predicate expression ($parent.id & $parent.min_qty)
        saveIfMissing(formService, new FormDefinition(
                "order-predicate-review",
                "High-Volume Order Review (Predicate)",
                "Filters embedded OrderItems via live parent predicate order_id == $parent.id && quantity >= $parent.min_qty",
                DEMO_DATASOURCE_ID,
                "Orders",
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, readOnly(FormWidget.textInput("order_number", "Order Number"))),
                        FormCell.widget(0, 1, withProps(
                                FormWidget.badge("status", "Status"),
                                Map.of("colorMap", Map.of("OPEN", "#f59e0b", "SHIPPED", "#38bdf8", "CLOSED", "#22c55e")))),
                        FormCell.widget(0, 2, new FormWidget(
                                FormWidgetType.NUMBER_INPUT,
                                null,
                                "Min Line Qty Filter",
                                "min_qty",
                                null,
                                10,
                                Boolean.FALSE,
                                Boolean.FALSE,
                                Boolean.FALSE,
                                Boolean.TRUE,
                                "Adjust threshold to live-filter matching order lines below",
                                List.of(),
                                null,
                                null,
                                Map.of(),
                                null)),
                        FormCell.subform(1, 0, 1, 3, new SubformRef(
                                "orderitems-subform",
                                "Qualifying Order Lines (Predicate)",
                                DEMO_DATASOURCE_ID,
                                "OrderItems",
                                Map.of(),
                                Boolean.FALSE,
                                Boolean.TRUE,
                                "TABULAR",
                                "PREDICATE",
                                null,
                                "order_id == $parent.id && quantity >= $parent.min_qty")),
                        FormCell.widget(2, 0, withProps(
                                FormWidget.computed("Matching Lines", "SUBFORM_COUNT('orderitems-subform')"),
                                Map.of("format", "number"))),
                        FormCell.widget(2, 1, 1, 2, withProps(
                                FormWidget.computed("Matching Units", "SUBFORM_SUM('orderitems-subform', 'quantity')"),
                                Map.of("format", "number")))),
                Map.of("recordLabelTemplate", "{{order_number}} · {{order_type}}")));

        // 4. Finance domain master-detail form
        saveIfMissing(formService, new FormDefinition(
                "cost-center-budgets",
                "Cost Center Budgets (Finance)",
                "Finance CostCenters with quarterly Budgets subform and live totals",
                DEMO_FINANCE_DATASOURCE_ID,
                "CostCenters",
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, required(FormWidget.textInput("code", "Cost Center Code"))),
                        FormCell.widget(0, 1, 1, 2, required(FormWidget.textInput("name", "Cost Center Name"))),
                        FormCell.widget(1, 0, required(FormWidget.textInput("department", "Department"))),
                        FormCell.widget(1, 1, 1, 2, required(FormWidget.textInput("owner", "Owner"))),
                        FormCell.subform(2, 0, 1, 3, new SubformRef(
                                "budget-lines-subform",
                                "Quarterly Budgets (Inbound FK)",
                                DEMO_FINANCE_DATASOURCE_ID,
                                "Budgets",
                                Map.of("id", "cost_center_id"),
                                Boolean.FALSE,
                                Boolean.TRUE,
                                "TABULAR",
                                "FOREIGN_KEY",
                                null,
                                null)),
                        FormCell.widget(3, 0, withProps(
                                FormWidget.computed("Total Allocated", "SUBFORM_SUM('budget-lines-subform', 'allocated_usd')"),
                                Map.of("format", "currency"))),
                        FormCell.widget(3, 1, withProps(
                                FormWidget.computed("Total Spent", "SUBFORM_SUM('budget-lines-subform', 'spent_usd')"),
                                Map.of("format", "currency"))),
                        FormCell.widget(3, 2, withProps(
                                FormWidget.computed("Remaining Budget",
                                        "SUBFORM_SUM('budget-lines-subform', 'allocated_usd') - SUBFORM_SUM('budget-lines-subform', 'spent_usd')"),
                                Map.of("format", "currency")))),
                Map.of("recordLabelTemplate", "{{code}} — {{name}}")));

        // 5. Polyglot Code-Behind form bound to Inventory + InventoryFormCodeBehindPlugin
        saveIfMissing(formService, new FormDefinition(
                "inventory-manager-cb",
                "Inventory Manager (Code-Behind)",
                "Inventory editor with InventoryFormCodeBehindPlugin events, conditional alert, progress bar, and quote endpoint action",
                DEMO_DATASOURCE_ID,
                DEMO_TABLE_NAME,
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, required(FormWidget.textInput("sku", "SKU"))),
                        FormCell.widget(0, 1, required(FormWidget.textInput("name", "Item Name"))),
                        FormCell.widget(0, 2, FormWidget.textInput("category", "Category").withLookup(staticCategoryLookup)),
                        FormCell.widget(1, 0, withValidation(
                                required(FormWidget.numberInput("price", "Unit Price")),
                                minNumberValidation(0.0, "Price must be >= 0"))),
                        FormCell.widget(1, 1, withValidation(
                                required(FormWidget.numberInput("stock", "Stock on Hand")),
                                minNumberValidation(0.0, "Stock must be >= 0"))),
                        FormCell.widget(1, 2, FormWidget.select("status", "Status", List.of(
                                FormWidgetOption.of("Active"),
                                FormWidgetOption.of("Review"),
                                FormWidgetOption.of("Discontinued")))),
                        FormCell.widget(2, 0, FormWidget.progress("stock", "Stock Capacity", 250.0)),
                        FormCell.widget(2, 1, withProps(
                                FormWidget.computed("Inventory Value", "price * stock"),
                                Map.of("format", "currency"))),
                        FormCell.widget(2, 2, withProps(
                                FormWidget.badge("status", "Status"),
                                Map.of("colorMap", Map.of("Active", "#22c55e", "Review", "#f59e0b", "Discontinued", "#ef4444")))),
                        FormCell.widget(3, 0, 1, 3, withProps(
                                FormWidget.label("LOW STOCK ALERT — Stock is below 50 units"),
                                Map.of("visibleWhen", "stock < 50", "color", "#f59e0b", "fontWeight", "600"))),
                        FormCell.widget(4, 0, withWidgetId(
                                FormWidget.button("Apply 10% Discount", "CODE_BEHIND"),
                                "btnApplyDiscount")),
                        FormCell.widget(4, 1, withWidgetId(
                                FormWidget.button("Restock +10", "CODE_BEHIND"),
                                "btnRestock")),
                        FormCell.widget(4, 2, withProps(
                                FormWidget.button("Fetch Live Quote", "CALL_ENDPOINT"),
                                Map.of(
                                        "endpointPath", "/endpoints/quotes/{{sku}}",
                                        "resultTitle", "Live Inventory Quote",
                                        "resultFields", quoteResultFields())))),
                Map.of("recordLabelTemplate", "{{sku}} — {{name}}"),
                Map.of(),
                List.of(),
                new FormCodeBehindConfig(
                        true,
                        "InventoryFormCodeBehindPlugin",
                        effectiveRuntime,
                        null,
                        null,
                        "java/src/main/java/org/reldb/datasheet/workspace/forms/inventory/catalog/InventoryFormCodeBehindPlugin.java",
                        List.of("FORM_OPEN", "RECORD_CURRENT", "FIELD_CHANGE", "WIDGET_CLICK", "BEFORE_SAVE"),
                        List.of("price"),
                        Map.of("discountPct", 10, "restockDelta", 10))));

        // 6. Parametric View form with mutable write target back to inventory.Inventory
        saveIfMissing(formService, new FormDefinition(
                "stock-search-view-form",
                "Stock Search (Parametric View)",
                "Bound to parametric View inventory-stock-search with inline parameter bar and write target back to Inventory",
                "views",
                "inventory-stock-search",
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, withProps(required(FormWidget.textInput("sku", "SKU")), Map.of("readOnlyWhen", "!$isNew"))),
                        FormCell.widget(0, 1, required(FormWidget.textInput("name", "Item Name"))),
                        FormCell.widget(1, 0, FormWidget.textInput("category", "Category")),
                        FormCell.widget(1, 1, required(withDefault(FormWidget.select("status", "Status", List.of(
                                FormWidgetOption.of("Active"),
                                FormWidgetOption.of("Review"),
                                FormWidgetOption.of("Discontinued"))), "Active"))),
                        FormCell.widget(2, 0, withValidation(
                                required(FormWidget.numberInput("price", "Unit Price")),
                                minNumberValidation(0.0, "Price must be >= 0"))),
                        FormCell.widget(2, 1, withValidation(
                                required(FormWidget.numberInput("stock", "Stock")),
                                minNumberValidation(0.0, "Stock must be >= 0"))),
                        FormCell.widget(3, 0, 1, 2, withProps(
                                FormWidget.computed("On-Hand Value", "price * stock"),
                                Map.of("format", "currency"))),
                        FormCell.widget(4, 0, withTooltip(
                                FormWidget.runUpdateButton(
                                        "Preview Sync (>= Current Stock)",
                                        "sync-inventory-from-search",
                                        Map.of("min_stock", "=stock"),
                                        true,
                                        false),
                                "Dry-run sync-inventory-from-search using this record's stock as :min_stock")),
                        FormCell.widget(4, 1, withTooltip(
                                withProps(
                                        FormWidget.runUpdateButton(
                                                "Sync Inventory (>= Current Stock)",
                                                "sync-inventory-from-search",
                                                Map.of("min_stock", "=stock"),
                                                false,
                                                true),
                                        Map.of(
                                                "confirmMessage", "Merge Inventory items with stock >= {{stock}} (from {{sku}})?",
                                                "refreshForm", true,
                                                "showResult", true)),
                                "Run sync-inventory-from-search using this record's stock as :min_stock"))),
                Map.of("recordLabelTemplate", "{{sku}} — {{name}}"),
                Map.of("min_stock", "20"),
                List.of(new FormWriteTarget(
                        "inventory.Inventory",
                        DEMO_DATASOURCE_ID,
                        DEMO_TABLE_NAME,
                        "id",
                        "id",
                        Map.of("id", "id", "sku", "sku", "name", "name", "category", "category",
                                "price", "price", "stock", "stock", "status", "status"),
                        true,
                        true,
                        false,
                        true)),
                null));

        // 7. Programmatic datasource form (prog:work-notes / WorkNotes)
        saveIfMissing(formService, new FormDefinition(
                "work-notes-form",
                "Operational Work Notes (Programmatic)",
                "Form backed by update-able programmatic datasource prog:work-notes / WorkNotes",
                "prog:work-notes",
                "WorkNotes",
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, 1, 2, required(FormWidget.textInput("title", "Note Title"))),
                        FormCell.widget(1, 0, FormWidget.textInput("owner", "Owner")),
                        FormCell.widget(1, 1, withProps(
                                FormWidget.badge("priority", "Priority Badge"),
                                Map.of("colorMap", Map.of("HIGH", "#ef4444", "MEDIUM", "#f59e0b", "LOW", "#22c55e")))),
                        FormCell.widget(2, 0, FormWidget.radioGroup("priority", "Priority", List.of(
                                FormWidgetOption.of("LOW", "Low"),
                                FormWidgetOption.of("MEDIUM", "Medium"),
                                FormWidgetOption.of("HIGH", "High")))),
                        FormCell.widget(2, 1, FormWidget.toggle("completed", "Completed"))),
                Map.of("recordLabelTemplate", "{{title}} ({{priority}})")));

        // 8. Unbound calculated form with TABLE lookup, sliders, formulas, and CALL_ENDPOINT action
        saveIfMissing(formService, new FormDefinition(
                "quick-quote-calculator",
                "Quick Quote Calculator",
                "Unbound interactive calculator estimating line quotes and invoking /endpoints/quotes/:sku",
                null,
                null,
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, withDefault(FormWidget.textInput("sku", "SKU"), "SKU-1001")
                                .withLookup(skuTableLookup)),
                        FormCell.widget(0, 1, withDefault(FormWidget.numberInput("unit_price", "Est. Unit Price"), 45.0)),
                        FormCell.widget(1, 0, withDefault(FormWidget.slider("qty", "Quantity", 1.0, 100.0, 1.0), 10)),
                        FormCell.widget(1, 1, withDefault(FormWidget.slider("discount", "Discount Rate", 0.0, 0.25, 0.05), 0.10)),
                        FormCell.widget(2, 0, withProps(
                                FormWidget.computed("Subtotal", "unit_price * qty"),
                                Map.of("format", "currency"))),
                        FormCell.widget(2, 1, withProps(
                                FormWidget.computed("Estimated Net Total", "unit_price * qty * (1 - discount)"),
                                Map.of("format", "currency"))),
                        FormCell.widget(3, 0, withProps(
                                FormWidget.button("Fetch Server Quote", "CALL_ENDPOINT"),
                                Map.of(
                                        "endpointPath", "/endpoints/quotes/{{sku}}?qty={{qty}}&discount={{discount}}",
                                        "resultTitle", "Server Quote",
                                        "resultFields", quoteResultFields()))),
                        FormCell.widget(3, 1, FormWidget.button("Reset", "RESET"))),
                Map.of()));

        // 9. Unbound operations console showcasing parameterized RUN_UPDATE buttons, dry-run preview, confirmation, and subform refresh
        saveIfMissing(formService, new FormDefinition(
                "stock-update-console",
                "Stock & Alerts Update Console",
                "Unbound operations console demonstrating parameterized RUN_UPDATE buttons, dry-run previews, confirmations, and live subform refresh",
                null,
                null,
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, withTooltip(
                                withValidation(
                                        withDefault(FormWidget.numberInput("min_stock", "Minimum Stock Threshold"), 100),
                                        minNumberValidation(0.0, "Minimum stock must be >= 0")),
                                "Passed to sync-inventory-from-search as :min_stock")),
                        FormCell.widget(0, 1, withProps(
                                FormWidget.computed("Current Work Notes", "SUBFORM_COUNT('work-notes-form')"),
                                Map.of("format", "number"))),
                        FormCell.widget(1, 0, withTooltip(
                                FormWidget.runUpdateButton(
                                        "Preview Inventory Sync",
                                        "sync-inventory-from-search",
                                        Map.of("min_stock", "=min_stock"),
                                        true,
                                        false),
                                "Dry-run sync-inventory-from-search using :min_stock from this form")),
                        FormCell.widget(1, 1, withTooltip(
                                withProps(
                                        FormWidget.runUpdateButton(
                                                "Sync Matching Inventory",
                                                "sync-inventory-from-search",
                                                Map.of("min_stock", "=min_stock"),
                                                false,
                                                true),
                                        Map.of(
                                                "confirmMessage", "Merge Inventory items with stock >= {{min_stock}} via sync-inventory-from-search?",
                                                "refreshForm", true,
                                                "showResult", true)),
                                "Execute parameterized MERGE Update sync-inventory-from-search")),
                        FormCell.widget(2, 0, withTooltip(
                                FormWidget.runUpdateButton(
                                        "Preview Low-Stock Alerts",
                                        "log-low-stock-work-notes",
                                        Map.of(),
                                        true,
                                        false),
                                "Preview rows that log-low-stock-work-notes would insert into WorkNotes")),
                        FormCell.widget(2, 1, withTooltip(
                                withProps(
                                        FormWidget.runUpdateButton(
                                                "Log Low-Stock Work Notes",
                                                "log-low-stock-work-notes",
                                                Map.of(),
                                                false,
                                                true),
                                        Map.of(
                                                "confirmMessage", "Insert current low-stock alerts into Operational Work Notes?",
                                                "refreshForm", true,
                                                "showResult", true)),
                                "Insert low-stock alerts into prog:work-notes / WorkNotes and auto-refresh the table below")),
                        FormCell.subform(3, 0, 1, 2, new SubformRef(
                                "work-notes-form",
                                "Operational Work Notes (Auto-Refreshed After Update)",
                                null,
                                null,
                                Map.of(),
                                null,
                                Boolean.TRUE,
                                "TABULAR",
                                "NONE",
                                null,
                                null))),
                Map.of()));

        // 10. Fulfillment Dispatch form bound to H2 fulfillment / Shipments showcasing UUID, DATETIME, RATING, DIVIDER, TEXT_AREA & PROCEDURE endpoint call
        saveIfMissing(formService, new FormDefinition(
                "shipment-dispatch-form",
                "Shipment Dispatch (H2 & Freight API)",
                "Bound to H2 fulfillment / Shipments with auto-UUID, datetime, rating, divider, text area, FK + static lookups, CURRENCY, and hosted PROCEDURE endpoint",
                DEMO_FULFILLMENT_DATASOURCE_ID,
                "Shipments",
                false,
                true,
                true,
                List.of(FormColumn.fr(1), FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, 1, 2, FormWidget.uuidInput("id", "Shipment ID (Auto-UUID)", true)),
                        FormCell.widget(0, 2, required(FormWidget.textInput("tracking_number", "Tracking Number"))),
                        FormCell.widget(1, 0, required(FormWidget.textInput("order_number", "Order Number"))),
                        FormCell.widget(1, 1, required(FormWidget.lookup("carrier_id", "Carrier", DEMO_FULFILLMENT_DATASOURCE_ID, "Carriers", "id", "name"))),
                        FormCell.widget(1, 2, required(FormWidget.textInput("destination_region", "Destination Region"))),
                        FormCell.widget(2, 0, required(FormWidget.numberInput("weight_kg", "Weight (kg)"))),
                        FormCell.widget(2, 1, required(FormWidget.numberInput("shipping_cost", "Shipping Cost"))),
                        FormCell.widget(2, 2, required(FormWidget.textInput("status", "Status"))),
                        FormCell.widget(3, 0, FormWidget.dateTimePicker("shipped_at", "Shipped At")),
                        FormCell.widget(3, 1, FormWidget.rating("priority_rating", "Priority Rating", 5)),
                        FormCell.widget(3, 2, withProps(
                                FormWidget.badge("status", "Status Badge"),
                                Map.of("colorMap", Map.of(
                                        "PENDING", "#64748b",
                                        "IN_TRANSIT", "#0284c7",
                                        "DELIVERED", "#22c55e",
                                        "DELAYED", "#ef4444")))),
                        FormCell.widget(4, 0, 1, 3, FormWidget.divider()),
                        FormCell.widget(5, 0, 1, 2, FormWidget.textArea("notes", "Dispatch Notes", 3)),
                        FormCell.widget(5, 2, withProps(
                                FormWidget.button("Calculate Freight Quote", "CALL_ENDPOINT"),
                                Map.of(
                                        "endpointPath", "/endpoints/fulfillment/freight-quote?P1=EXPRESS&P2={{weight_kg}}&P3=true",
                                        "resultTitle", "Freight Quote (H2 Function)",
                                        "resultFields", List.of(
                                                Map.of("key", "returnValue", "label", "Quoted Freight", "format", "currency", "highlight", true),
                                                Map.of("key", "executionTimeMs", "label", "Execution (ms)", "format", "integer")))))),
                Map.of("recordLabelTemplate", "{{tracking_number}} — {{status}}")));
    }

    private static final Map<String, String> DEMO_FORM_GROUPS = Map.ofEntries(
            Map.entry("order-entry-master-detail", "Procurement/Orders"),
            Map.entry("order-predicate-review", "Procurement/Orders"),
            Map.entry("cost-center-budgets", "Finance/Budgets"),
            Map.entry("inventory-manager-cb", "Inventory/Catalog"),
            Map.entry("stock-search-view-form", "Inventory/Catalog"),
            Map.entry("work-notes-form", "Tools"),
            Map.entry("quick-quote-calculator", "Tools"),
            Map.entry("stock-update-console", "Tools"),
            Map.entry("orderitems-subform", "Subforms"),
            Map.entry("location-detail-subform", "Subforms"),
            Map.entry("invoices-subform", "Subforms"),
            Map.entry("budget-lines-subform", "Subforms"),
            Map.entry("shipment-dispatch-form", "Fulfillment/Dispatch"));

    private static List<Map<String, Object>> quoteResultFields() {
        return List.of(
                Map.of("key", "sku", "label", "SKU"),
                Map.of("key", "name", "label", "Item"),
                Map.of("key", "unitPrice", "label", "Unit Price", "format", "currency"),
                Map.of("key", "quantity", "label", "Quantity", "format", "integer"),
                Map.of("key", "discountRate", "label", "Discount", "format", "percent"),
                Map.of("key", "subtotal", "label", "Subtotal", "format", "currency"),
                Map.of("key", "total", "label", "Quote Total", "format", "currency", "highlight", true),
                Map.of("key", "inStock", "label", "Availability", "trueLabel", "In Stock", "falseLabel", "Out of Stock"),
                Map.of("key", "availableStock", "label", "Available Stock", "format", "integer"));
    }

    /**
     * Seeds curated demo form-only Applications wrapping the demo forms.
     *
     * @return number of newly registered applications
     */
    public static int seedDemoApplications(ApplicationService applicationService) {
        if (applicationService == null) {
            return 0;
        }
        List<ApplicationDefinition> demoApps = List.of(
                demoApplication(
                        "operations-portal",
                        "Operations Portal",
                        "Operational console for Orders, Inventory, Stock Search, Work Notes, Quick Quotes, Update Actions, and Summary Reports",
                        "1.0.0",
                        "manual",
                        List.of(new ApplicationRelease(
                                "1.0.0", "2026-01-15T09:00:00Z",
                                "Initial multi-form operations portal release", "release", null)),
                        "order-entry-master-detail",
                        existingForms(applicationService,
                                "order-entry-master-detail",
                                "inventory-manager-cb",
                                "stock-search-view-form",
                                "work-notes-form",
                                "quick-quote-calculator",
                                "stock-update-console"),
                        existingReports(applicationService,
                                "inventory-executive-summary",
                                "orders-fulfillment-trends"),
                        true,
                        false,
                        new ApplicationIconSupport.IconSpec("badge", "rounded", "boxes", "OP", "#2563EB", "#06B6D4", null),
                        "Workspace Consoles"),
                demoApplication(
                        "finance-console",
                        "Finance Console",
                        "Console for Cost Center Budgets, Order Predicate Review, and Financial Reports",
                        "1.0.0",
                        "manual",
                        List.of(new ApplicationRelease(
                                "1.0.0", "2026-01-20T11:00:00Z",
                                "Initial finance budgets and order predicate review console", "release", null)),
                        "cost-center-budgets",
                        existingForms(applicationService,
                                "cost-center-budgets",
                                "order-predicate-review"),
                        existingReports(applicationService,
                                "finance-budget-analysis",
                                "fx-currency-exposure"),
                        true,
                        false,
                        new ApplicationIconSupport.IconSpec("badge", "rounded", "chart", "FC", "#059669", "#14B8A6", null),
                        "Workspace Consoles"),
                demoApplication(
                        "warehouse-kiosk",
                        "Warehouse Stock Kiosk",
                        "Read-only floor kiosk for parametric stock lookup, inventory metrics, warehouse hub cards, and stock reports",
                        "1.2.0",
                        "patch",
                        List.of(
                                new ApplicationRelease(
                                        "1.0.0", "2026-01-18T08:00:00Z",
                                        "Initial read-only floor stock lookup kiosk", "release", null),
                                new ApplicationRelease(
                                        "1.2.0", "2026-02-12T15:15:00Z",
                                        "Added warehouse location hub card and stock capacity view", "bundle", null)),
                        "stock-search-view-form",
                        existingForms(applicationService,
                                "stock-search-view-form",
                                "inventory-manager-cb",
                                "location-detail-subform"),
                        existingReports(applicationService,
                                "warehouse-stock-heatmap",
                                "pricing-distribution-stats"),
                        true,
                        true,
                        new ApplicationIconSupport.IconSpec("glyph", "circle", "gauge", "WK", "#0284C7", "#38BDF8", null),
                        "Workspace Consoles"),
                demoApplication(
                        "quote-calculator",
                        "Quick Quote Tool",
                        "Focused single-form quote estimator with live SKU lookup, sliders, and server pricing endpoint",
                        "1.0.1",
                        "patch",
                        List.of(
                                new ApplicationRelease(
                                        "1.0.0", "2026-01-22T13:00:00Z",
                                        "Initial standalone quick quote estimator", "release", null),
                                new ApplicationRelease(
                                        "1.0.1", "2026-02-05T16:45:00Z",
                                        "Refined live /endpoints/quotes server calculation integration", "standalone", null)),
                        "quick-quote-calculator",
                        existingForms(applicationService, "quick-quote-calculator"),
                        List.of(),
                        false,
                        false,
                        new ApplicationIconSupport.IconSpec("glyph", "rounded", "calculator", "QQ", "#7C3AED", "#EC4899", null),
                        "Focused Tools"),
                demoApplication(
                        "work-notes-desk",
                        "Work Notes Desk",
                        "Operational task tracker backed by the programmatic WorkNotes datasource and Orders reference form",
                        "1.1.0",
                        "minor",
                        List.of(
                                new ApplicationRelease(
                                        "1.0.0", "2026-01-25T10:00:00Z",
                                        "Initial programmatic Work Notes task tracker", "release", null),
                                new ApplicationRelease(
                                        "1.1.0", "2026-02-14T09:30:00Z",
                                        "Linked master-detail Orders form for fulfillment follow-ups", "release", null)),
                        "work-notes-form",
                        existingForms(applicationService,
                                "work-notes-form",
                                "order-entry-master-detail"),
                        List.of(),
                        true,
                        false,
                        new ApplicationIconSupport.IconSpec("monogram", "square", "clipboard", "WN", "#D97706", "#F59E0B", null),
                        "Focused Tools"),
                demoApplication(
                        "fulfillment-hub",
                        "Fulfillment Dispatch Hub",
                        "Carrier dispatch console backed by H2 SQL views, stored functions, banded grid reports, and report code-behind",
                        "1.0.0",
                        "manual",
                        List.of(new ApplicationRelease(
                                "1.0.0", "2026-04-12T09:00:00Z",
                                "Initial H2 fulfillment dispatch and banded grid reporting console", "release", null)),
                        "shipment-dispatch-form",
                        existingForms(applicationService, "shipment-dispatch-form"),
                        existingReports(applicationService, "fulfillment-dispatch-sheet"),
                        true,
                        false,
                        new ApplicationIconSupport.IconSpec("badge", "rounded", "truck", "FH", "#0F766E", "#14B8A6", null),
                        "Workspace Consoles"));

        int added = 0;
        for (ApplicationDefinition app : demoApps) {
            if (saveAppIfMissing(applicationService, app)) {
                added++;
            }
        }
        return added;
    }

    private static List<String> existingForms(ApplicationService applicationService, String... ids) {
        return java.util.Arrays.stream(ids)
                .filter(applicationService::hasForm)
                .toList();
    }

    private static List<String> existingReports(ApplicationService applicationService, String... ids) {
        return java.util.Arrays.stream(ids)
                .filter(applicationService::hasReport)
                .toList();
    }

    private static ApplicationDefinition demoApplication(
            String id,
            String name,
            String description,
            String version,
            String versionBumpMode,
            List<ApplicationRelease> releases,
            String homeFormId,
            List<String> formIds,
            List<String> reportIds,
            boolean showNavigation,
            boolean readOnly,
            ApplicationIconSupport.IconSpec iconSpec,
            String group) {
        String iconUri = ApplicationIconSupport.generateIcon(id, name, description, iconSpec).dataUri();
        return new ApplicationDefinition(
                id,
                name,
                description,
                version,
                homeFormId,
                formIds,
                reportIds,
                showNavigation,
                readOnly,
                Map.of(),
                iconUri,
                versionBumpMode,
                version,
                releases,
                null,
                null,
                group);
    }

    private static boolean saveAppIfMissing(ApplicationService applicationService, ApplicationDefinition app) {
        if (applicationService.findApplication(app.id()).isPresent()) {
            return false;
        }
        try {
            applicationService.saveApplication(app);
            return true;
        } catch (IllegalArgumentException e) {
            log.debug("Skipped seeding demo application '{}': {}", app.id(), e.getMessage());
            return false;
        }
    }

    private static void saveIfMissing(FormService formService, FormDefinition form) {
        if (formService.findForm(form.id()).isEmpty()) {
            String grp = DEMO_FORM_GROUPS.get(form.id());
            FormDefinition effective = (grp != null && (form.group() == null || form.group().isBlank()))
                    ? new FormDefinition(
                            form.id(), form.title(), form.description(), form.datasourceId(), form.tableName(),
                            form.readOnly(), form.allowFilter(), form.allowSort(), form.columns(), form.rows(),
                            form.cells(), form.properties(), form.viewParameters(), form.writeTargets(), form.codeBehind(), grp)
                    : form;
            formService.saveForm(effective);
        }
    }

    private static FormWidgetValidation minNumberValidation(double min, String message) {
        return new FormWidgetValidation(null, null, min, null, null, null, null, message);
    }

    private static FormWidget required(FormWidget w) {
        return new FormWidget(w.type(), w.widgetId(), w.label(), w.fieldName(), w.placeholder(),
                w.defaultValue(), Boolean.TRUE, w.readOnly(), w.disabled(), w.visible(), w.tooltip(),
                w.options(), w.validation(), w.alignment(), w.properties(), w.lookup());
    }

    private static FormWidget readOnly(FormWidget w) {
        return new FormWidget(w.type(), w.widgetId(), w.label(), w.fieldName(), w.placeholder(),
                w.defaultValue(), w.required(), Boolean.TRUE, w.disabled(), w.visible(), w.tooltip(),
                w.options(), w.validation(), w.alignment(), w.properties(), w.lookup());
    }

    private static FormWidget withDefault(FormWidget w, Object defaultValue) {
        return new FormWidget(w.type(), w.widgetId(), w.label(), w.fieldName(), w.placeholder(),
                defaultValue, w.required(), w.readOnly(), w.disabled(), w.visible(), w.tooltip(),
                w.options(), w.validation(), w.alignment(), w.properties(), w.lookup());
    }

    private static FormWidget withValidation(FormWidget w, FormWidgetValidation validation) {
        return new FormWidget(w.type(), w.widgetId(), w.label(), w.fieldName(), w.placeholder(),
                w.defaultValue(), w.required(), w.readOnly(), w.disabled(), w.visible(), w.tooltip(),
                w.options(), validation, w.alignment(), w.properties(), w.lookup());
    }

    private static FormWidget withWidgetId(FormWidget w, String widgetId) {
        return new FormWidget(w.type(), widgetId, w.label(), w.fieldName(), w.placeholder(),
                w.defaultValue(), w.required(), w.readOnly(), w.disabled(), w.visible(), w.tooltip(),
                w.options(), w.validation(), w.alignment(), w.properties(), w.lookup());
    }

    private static FormWidget withTooltip(FormWidget w, String tooltip) {
        return new FormWidget(w.type(), w.widgetId(), w.label(), w.fieldName(), w.placeholder(),
                w.defaultValue(), w.required(), w.readOnly(), w.disabled(), w.visible(), tooltip,
                w.options(), w.validation(), w.alignment(), w.properties(), w.lookup());
    }

    private static FormWidget withProps(FormWidget w, Map<String, Object> extraProps) {
        Map<String, Object> merged = new LinkedHashMap<>(w.properties());
        if (extraProps != null) {
            merged.putAll(extraProps);
        }
        return w.withPropertiesAndLookup(merged, w.lookup());
    }

    public static int seedDemoUpdates(UpdateService updateService) {
        if (updateService == null) {
            return 0;
        }
        List<UpdateConfig> demoUpdates = List.of(
                new UpdateConfig(
                        "log-low-stock-work-notes",
                        UpdateConfig.UpdateOperation.INSERT,
                        DerivedDatasourceConfig.DATASOURCE_ID,
                        "low-stock-alerts",
                        Map.of(),
                        "prog:work-notes",
                        "WorkNotes",
                        Map.of("name", "title", "location_code", "owner"),
                        List.of(),
                        false,
                        "Insert low-stock alerts from the low-stock-alerts View into the WorkNotes programmatic plugin.",
                        "Inventory/Alerts"),
                buildSyncInventoryUpdateConfig(),
                new UpdateConfig(
                        "delete-orders-from-pipeline",
                        UpdateConfig.UpdateOperation.DELETE,
                        DerivedDatasourceConfig.DATASOURCE_ID,
                        "orders-pipeline",
                        Map.of(),
                        DEMO_DATASOURCE_ID,
                        "Orders",
                        Map.of(),
                        List.of("id"),
                        false,
                        "Delete Orders rows whose id appears in the orders-pipeline View.",
                        "Procurement/Cleanup"),
                new UpdateConfig(
                        "log-delayed-shipments-work-notes",
                        UpdateConfig.UpdateOperation.INSERT,
                        DEMO_FULFILLMENT_DATASOURCE_ID,
                        "ActiveShipments",
                        Map.of(),
                        "prog:work-notes",
                        "WorkNotes",
                        Map.of("tracking_number", "title", "destination_region", "owner"),
                        List.of(),
                        false,
                        "Insert active shipment follow-up tasks from the fulfillment.ActiveShipments SQL view into WorkNotes.",
                        "Fulfillment/Alerts"));
        int count = 0;
        for (UpdateConfig cfg : demoUpdates) {
            try {
                updateService.createOrUpdate(cfg);
                count++;
            } catch (Exception e) {
                log.warn("Skipped seeding demo update '{}': {}", cfg.id(), e.getMessage());
            }
        }
        return count;
    }

    private static DerivedDatasourceConfig buildInventoryStockSearchConfig() {
        return new DerivedDatasourceConfig(
                "inventory-stock-search",
                DerivedDatasourceConfig.DerivationKind.SQL_QUERY,
                DEMO_DATASOURCE_ID,
                List.of(),
                INVENTORY_STOCK_SEARCH_SQL,
                "id",
                false,
                false,
                true,
                "Parameterized live SQL View filtering Inventory by minimum stock level",
                DerivedDefinitionMode.SQL,
                null,
                null,
                List.of(new DerivedDatasourceConfig.ViewParameter(
                        "min_stock", DatasheetType.INTEGER, "Min Stock", "Minimum units in stock", true, "20")),
                "Inventory/Search");
    }

    private static UpdateConfig buildSyncInventoryUpdateConfig() {
        Map<String, String> mappings = new LinkedHashMap<>();
        mappings.put("id", "id");
        mappings.put("sku", "sku");
        mappings.put("name", "name");
        mappings.put("category", "category");
        mappings.put("price", "price");
        mappings.put("stock", "stock");
        mappings.put("synced_status", "status");
        return new UpdateConfig(
                "sync-inventory-from-search",
                UpdateConfig.UpdateOperation.MERGE,
                DerivedDatasourceConfig.DATASOURCE_ID,
                "inventory-stock-search",
                Map.of(),
                DEMO_DATASOURCE_ID,
                "Inventory",
                mappings,
                List.of(),
                false,
                "Merge matching rows from the parameterized inventory-stock-search View (:min_stock) back into Inventory, promoting high-stock items (stock >= 100) from Review to Active.",
                "Inventory/Sync");
    }

    /**
     * Upgrades untouched legacy demo {@code inventory-stock-search} and {@code sync-inventory-from-search}
     * definitions so existing demo workspaces also display real {@code old → new} MERGE diffs out of the box.
     */
    public static boolean upgradeLegacyDemoSyncUpdateIfUntouched(
            DerivedDatasourceCatalog derivedCatalog,
            DerivedDataService derivedDataService,
            UpdateCatalog updateCatalog,
            UpdateService updateService) {
        if (derivedCatalog == null || derivedDataService == null || updateCatalog == null || updateService == null) {
            return false;
        }
        if (!derivedCatalog.contains("inventory-stock-search") || !updateCatalog.contains("sync-inventory-from-search")) {
            return false;
        }
        DerivedDatasourceConfig view = derivedCatalog.get("inventory-stock-search");
        UpdateConfig upd = updateCatalog.get("sync-inventory-from-search");
        boolean isLegacyView = view.sql() != null && LEGACY_INVENTORY_STOCK_SEARCH_SQL.equals(view.sql().trim());
        boolean isLegacyUpdate = upd.columnMappings().isEmpty()
                && "inventory-stock-search".equalsIgnoreCase(upd.sourceTableName())
                && "Inventory".equalsIgnoreCase(upd.targetTableName())
                && LEGACY_SYNC_INVENTORY_DESC.equals(upd.description());
        if (!isLegacyView || !isLegacyUpdate) {
            return false;
        }
        try {
            derivedDataService.createOrUpdate(buildInventoryStockSearchConfig(), false);
            updateService.createOrUpdate(buildSyncInventoryUpdateConfig());
            return true;
        } catch (Exception e) {
            log.warn("Skipped upgrading legacy demo 'sync-inventory-from-search' update: {}", e.getMessage());
            return false;
        }
    }

    public static void seedDemoTypes(DatasheetTypeService typeService) {
        if (typeService == null) {
            return;
        }
        typeService.registerCustomType(new CustomDatasheetTypeConfig(
                "EMAIL",
                DatasheetType.STRING,
                "Validated, normalized email address (lowercase, trimmed)",
                "VARCHAR(320)",
                320,
                null,
                "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$",
                "user@example.com",
                "email",
                "left",
                "EmailTypePlugin",
                "jvm-inprocess",
                null,
                null,
                Map.of(),
                true,
                null,
                null));
        typeService.registerCustomType(new CustomDatasheetTypeConfig(
                "CURRENCY",
                DatasheetType.DECIMAL,
                "Monetary amount rounded to 2 decimal places with currency formatting",
                "DECIMAL(19,4)",
                null,
                "0.00",
                "^-?\\d+(\\.\\d{1,4})?$",
                "0.00",
                "decimal",
                "right",
                "CurrencyTypePlugin",
                "jvm-inprocess",
                null,
                null,
                Map.of("symbol", "$", "scale", 2),
                true,
                null,
                null));
    }

    /**
     * Seeds eight rich demonstration summary reports covering SQL, View (SQL/Graph/QBE/Cross-Source/Parameterized),
     * Programmatic, Git, and System datasources, multi-level &amp; summary-only breakpoints, custom header/footer bands,
     * KPI summary bars, interpolated Markdown narratives, secondary dataset tables, all four themes/three fonts,
     * and all 22 2D and 3D chart types. Idempotent: skips reports that already exist by ID.
     */
    public static int seedDemoReports(ReportService reportService) {
        if (reportService == null) {
            return 0;
        }
        String now = "2026-04-10T09:00:00Z";
        List<ReportDefinition> demoReports = List.of(
                buildInventoryExecutiveSummaryReport(now).withGroup("Executive/Inventory"),
                buildFinanceBudgetAnalysisReport(now).withGroup("Finance/Treasury"),
                buildStock3DAnalyticsReport(now).withGroup("Executive/Inventory"),
                buildWarehouseStockHeatmapReport(now).withGroup("Logistics/Fulfillment"),
                buildOrdersFulfillmentTrendsReport(now).withGroup("Logistics/Fulfillment"),
                buildFxCurrencyExposureReport(now).withGroup("Finance/Treasury"),
                buildPricingDistributionStatsReport(now).withGroup("Executive/Inventory"),
                buildSystemGovernanceCatalogReport(now).withGroup("Governance"),
                buildFulfillmentDispatchSheetReport(now));

        int added = 0;
        for (ReportDefinition r : demoReports) {
            if (reportService.findReport(r.id()).isEmpty()) {
                reportService.saveReport(r);
                added++;
            }
        }
        return added;
    }

    private static ReportDefinition buildInventoryExecutiveSummaryReport(String ts) {
        List<ReportColumn> cols = List.of(
                new ReportColumn("sku", "SKU", null, ReportValueFormat.TEXT, "$", null, "LEFT", 12.0, true, "NONE", null, ReportAggregateType.COUNT),
                new ReportColumn("name", "Item Name", null, ReportValueFormat.TEXT, "$", null, "LEFT", 26.0, true, "ASC", 1, ReportAggregateType.NONE),
                new ReportColumn("category", "Category", null, ReportValueFormat.TEXT, "$", null, "LEFT", 14.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("status", "Status", null, ReportValueFormat.TEXT, "$", null, "CENTER", 12.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("price", "Unit Price", null, ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 12.0, true, "NONE", null, ReportAggregateType.AVG),
                new ReportColumn("stock", "In Stock", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", 10.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("lineValue", "Stock Value", "price * stock", ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 14.0, true, "NONE", null, ReportAggregateType.SUM));

        List<ReportBreakpoint> breakpoints = List.of(
                new ReportBreakpoint(
                        "bp-category",
                        "category",
                        "Category",
                        "ASC",
                        true,
                        "{{label}}: {{value}} ({{count}} SKUs)",
                        true,
                        "Category Total — {{value}}",
                        false,
                        false,
                        true,
                        false,
                        List.of(
                                new ReportSummaryMetric("m-bp-stock", "Units", "stock", ReportAggregateType.SUM, ReportValueFormat.INTEGER, "$", 0, null, null, null),
                                new ReportSummaryMetric("m-bp-val", "Category Value", "lineValue", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, "#1d4ed8")),
                        null),
                new ReportBreakpoint(
                        "bp-status",
                        "status",
                        "Availability",
                        "ASC",
                        true,
                        "{{label}}: {{value}} ({{count}})",
                        false,
                        "Subtotal — {{value}}",
                        false,
                        false,
                        true,
                        false,
                        List.of(),
                        null));

        List<ReportChart> charts = List.of(
                new ReportChart(
                        "inv-val-bar",
                        "Inventory Valuation by Category",
                        "Total stock value (price * stock)",
                        ReportChartType.BAR,
                        null, null, null,
                        "category", null, List.of("lineValue"), null,
                        ReportAggregateType.SUM,
                        "Category", "Stock Value ($)", null,
                        680, 340, false, true, List.of("#1d4ed8", "#0284c7", "#0f766e", "#7c3aed"),
                        null, null, Map.of()),
                new ReportChart(
                        "inv-share-pie3d",
                        "3D Unit Share by Category",
                        "Stock units distribution across product lines",
                        ReportChartType.PIE_3D,
                        null, null, null,
                        "category", null, List.of("stock"), null,
                        ReportAggregateType.SUM,
                        null, null, null,
                        680, 360, true, true, List.of("#2563eb", "#0891b2", "#059669", "#d97706"),
                        32.0, 42.0, Map.of()));

        List<ReportSection> sections = List.of(
                new ReportSection(
                        "sec-inv-banner",
                        ReportSectionType.TITLE_BANNER,
                        ReportSectionPlacement.REPORT_HEADER,
                        "{{report.title}}",
                        "{{report.subtitle}}",
                        null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-exec-narrative",
                        ReportSectionType.RICH_TEXT,
                        ReportSectionPlacement.REPORT_HEADER,
                        "Executive Narrative",
                        "Automated inventory valuation briefing",
                        """
                        This summary covers **{{rowCount}}** active SKU lines totaling **{{agg:SUM(stock)}}** units \
                        with a combined inventory valuation of **{{agg:SUM(lineValue)}}** across all warehouses.

                        - Grouped cleanly by **Category** and **Availability Status** with rolling subtotals
                        - Includes interactive 2D bar valuation and 3D stock share visualizations
                        """,
                        null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-inv-detail",
                        ReportSectionType.DETAIL_TABLE,
                        ReportSectionPlacement.BODY,
                        "Inventory Breakdown by Category & Status",
                        null,
                        null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-inv-charts",
                        ReportSectionType.CHART,
                        ReportSectionPlacement.BODY,
                        "Visual Valuation Breakdown",
                        "2D and 3D category analytics",
                        null, null, null, null, null,
                        List.of("inv-val-bar", "inv-share-pie3d"),
                        List.of(), List.of(),
                        false, false, true, Map.of("columns", 2)),
                new ReportSection(
                        "sec-suppliers-break",
                        ReportSectionType.PAGE_BREAK,
                        ReportSectionPlacement.BODY,
                        "Suppliers Appendix",
                        null, null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-suppliers-table",
                        ReportSectionType.SUB_DATASET_TABLE,
                        ReportSectionPlacement.REPORT_FOOTER,
                        "Approved Suppliers Directory",
                        "Cross-referenced vendor lead times",
                        null,
                        DEMO_DATASOURCE_ID,
                        "Suppliers",
                        null, null, List.of(), List.of(),
                        List.of(
                                new ReportColumn("code", "Code", null, ReportValueFormat.TEXT, "$", null, "LEFT", 16.0, true, "ASC", 1, ReportAggregateType.COUNT),
                                new ReportColumn("name", "Supplier", null, ReportValueFormat.TEXT, "$", null, "LEFT", 36.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("country", "Country", null, ReportValueFormat.TEXT, "$", null, "CENTER", 14.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("lead_time_days", "Lead Days", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", 18.0, true, "NONE", null, ReportAggregateType.AVG),
                                new ReportColumn("active", "Active", null, ReportValueFormat.BOOLEAN, "$", null, "CENTER", 16.0, true, "NONE", null, ReportAggregateType.NONE)),
                        false, false, true, Map.of()));

        ReportSummaryBar summaryBar = new ReportSummaryBar(
                true,
                "Inventory Grand Totals",
                "BOTH",
                true,
                List.of(
                        new ReportSummaryMetric("kpi-skus", "Total SKUs", "sku", ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, "#1d4ed8"),
                        new ReportSummaryMetric("kpi-units", "Total Units", "stock", ReportAggregateType.SUM, ReportValueFormat.INTEGER, "$", 0, null, " units", "#0f766e"),
                        new ReportSummaryMetric("kpi-avg-price", "Avg Unit Price", "price", ReportAggregateType.AVG, ReportValueFormat.CURRENCY, "$", 2, null, null, "#7c3aed"),
                        new ReportSummaryMetric("kpi-total-val", "Total Stock Value", "lineValue", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, "#059669")),
                null);

        return new ReportDefinition(
                "inventory-executive-summary",
                "Inventory Executive Summary",
                "Multi-level grouped stock valuation with supplier appendix",
                "Executive report grouping SKUs by Category and Status with subtotals, narrative summary, supplier appendix, and 2D/3D charts.",
                DEMO_DATASOURCE_ID,
                DEMO_TABLE_NAME,
                Map.of(),
                null,
                ReportPageSetup.defaults(),
                ReportBand.defaultHeader(),
                ReportBand.defaultFooter(),
                cols,
                breakpoints,
                sections,
                charts,
                summaryBar,
                Map.of("category", "Operations"),
                ts,
                ts);
    }

    private static ReportDefinition buildFinanceBudgetAnalysisReport(String ts) {
        List<ReportColumn> cols = List.of(
                new ReportColumn("cost_center_id", "Cost Center", null, ReportValueFormat.INTEGER, "$", 0, "CENTER", 14.0, true, "ASC", 1, ReportAggregateType.COUNT),
                new ReportColumn("fiscal_quarter", "Quarter", null, ReportValueFormat.TEXT, "$", null, "LEFT", 18.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("allocated_usd", "Allocated", null, ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 18.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("spent_usd", "Spent", null, ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 18.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("variance", "Remaining Variance", "allocated_usd - spent_usd", ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 18.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("utilizationPct", "Utilization", "(spent_usd / allocated_usd) * 100", ReportValueFormat.PERCENT, "$", 1, "RIGHT", 14.0, true, "NONE", null, ReportAggregateType.AVG));

        List<ReportBreakpoint> breakpoints = List.of(
                new ReportBreakpoint(
                        "bp-quarter",
                        "fiscal_quarter",
                        "Fiscal Quarter",
                        "ASC",
                        true,
                        "{{label}}: {{value}} ({{count}} Budgets)",
                        true,
                        "Quarter Subtotal — {{value}}",
                        false,
                        false,
                        true,
                        false,
                        List.of(
                                new ReportSummaryMetric("q-alloc", "Allocated", "allocated_usd", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, null),
                                new ReportSummaryMetric("q-spent", "Spent", "spent_usd", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, null),
                                new ReportSummaryMetric("q-var", "Variance", "variance", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, "#059669")),
                        null));

        List<ReportChart> charts = List.of(
                new ReportChart(
                        "fin-stacked",
                        "Allocated vs. Spent by Quarter",
                        "Stacked quarterly allocation comparison",
                        ReportChartType.STACKED_BAR,
                        null, null, null,
                        "fiscal_quarter", null, List.of("allocated_usd", "spent_usd"), null,
                        ReportAggregateType.SUM,
                        "Fiscal Quarter", "USD ($)", null,
                        680, 340, true, true, List.of("#2563eb", "#f59e0b"),
                        null, null, Map.of()),
                new ReportChart(
                        "fin-waterfall",
                        "Budget Variance Waterfall",
                        "Unspent variance contribution per quarter",
                        ReportChartType.WATERFALL,
                        null, null, null,
                        "fiscal_quarter", null, List.of("variance"), null,
                        ReportAggregateType.SUM,
                        "Fiscal Quarter", "Variance ($)", null,
                        680, 340, false, true, List.of("#10b981", "#2563eb"),
                        null, null, Map.of()),
                new ReportChart(
                        "fin-gauge",
                        "Overall Budget Utilization",
                        "Average spend-to-allocation ratio",
                        ReportChartType.GAUGE,
                        null, null, null,
                        "fiscal_quarter", null, List.of("utilizationPct"), null,
                        ReportAggregateType.AVG,
                        null, "Utilization (%)", null,
                        560, 320, false, true, List.of("#0f766e", "#f59e0b", "#ef4444"),
                        null, null, Map.of("min", 0, "max", 100)),
                new ReportChart(
                        "fin-bar3d",
                        "3D Quarterly Spend vs Allocation",
                        "Perspective comparison across budget series",
                        ReportChartType.BAR_3D,
                        null, null, null,
                        "fiscal_quarter", null, List.of("spent_usd", "allocated_usd"), null,
                        ReportAggregateType.SUM,
                        "Quarter", "USD ($)", "Series",
                        680, 360, true, false, List.of("#0284c7", "#7c3aed"),
                        26.0, 38.0, Map.of()));

        List<ReportSection> sections = List.of(
                new ReportSection(
                        "sec-fin-banner",
                        ReportSectionType.TITLE_BANNER,
                        ReportSectionPlacement.REPORT_HEADER,
                        "{{report.title}}",
                        "{{report.subtitle}}",
                        null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-fin-detail",
                        ReportSectionType.DETAIL_TABLE,
                        ReportSectionPlacement.BODY,
                        "Quarterly Cost Center Budget Schedule",
                        null,
                        null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-fin-charts",
                        ReportSectionType.CHART,
                        ReportSectionPlacement.BODY,
                        "Financial Performance Visuals",
                        "2D Stacked Bar, Waterfall, Utilization Gauge & 3D Spend Bars",
                        null, null, null, null, null,
                        List.of("fin-stacked", "fin-waterfall", "fin-gauge", "fin-bar3d"),
                        List.of(), List.of(),
                        false, false, true, Map.of("columns", 2)),
                new ReportSection(
                        "sec-fin-invoices",
                        ReportSectionType.SUB_DATASET_TABLE,
                        ReportSectionPlacement.REPORT_FOOTER,
                        "Supporting Invoices Ledger",
                        "Line-item invoices posted against quarterly budgets",
                        null,
                        DEMO_FINANCE_DATASOURCE_ID,
                        "Invoices",
                        null, null, List.of(), List.of(),
                        List.of(
                                new ReportColumn("invoice_number", "Invoice #", null, ReportValueFormat.TEXT, "$", null, "LEFT", 20.0, true, "ASC", 1, ReportAggregateType.COUNT),
                                new ReportColumn("supplier_code", "Supplier", null, ReportValueFormat.TEXT, "$", null, "LEFT", 18.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("order_number", "Order Ref", null, ReportValueFormat.TEXT, "$", null, "LEFT", 18.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("amount_usd", "Amount (USD)", null, ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 20.0, true, "NONE", null, ReportAggregateType.SUM),
                                new ReportColumn("currency", "Currency", null, ReportValueFormat.TEXT, "$", null, "CENTER", 12.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("paid", "Paid", null, ReportValueFormat.BOOLEAN, "$", null, "CENTER", 12.0, true, "NONE", null, ReportAggregateType.NONE)),
                        false, false, true, Map.of()));

        ReportSummaryBar summaryBar = new ReportSummaryBar(
                true,
                "Finance Summary Totals",
                "BOTH",
                true,
                List.of(
                        new ReportSummaryMetric("fin-kpi-alloc", "Total Allocated", "allocated_usd", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, "#1d4ed8"),
                        new ReportSummaryMetric("fin-kpi-spent", "Total Spent", "spent_usd", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, "#d97706"),
                        new ReportSummaryMetric("fin-kpi-var", "Net Variance", "variance", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, "#059669"),
                        new ReportSummaryMetric("fin-kpi-util", "Avg Utilization", "utilizationPct", ReportAggregateType.AVG, ReportValueFormat.PERCENT, "$", 1, null, null, "#7c3aed")),
                null);

        return new ReportDefinition(
                "finance-budget-analysis",
                "Finance Budget & Variance Analysis",
                "Quarterly cost-center budget execution and invoice reconciliation",
                "Comprehensive finance report with computed variance & utilization columns, quarterly breakpoints, stacked/waterfall/gauge/3D charts, and supporting Invoices table.",
                DEMO_FINANCE_DATASOURCE_ID,
                "Budgets",
                Map.of(),
                null,
                new ReportPageSetup("A4", "LANDSCAPE", 14.0, 14.0, 14.0, 14.0, "MODERN", "#0f766e", "SANS"),
                ReportBand.defaultHeader(),
                ReportBand.defaultFooter(),
                cols,
                breakpoints,
                sections,
                charts,
                summaryBar,
                Map.of("category", "Finance"),
                ts,
                ts);
    }

    private static ReportDefinition buildStock3DAnalyticsReport(String ts) {
        List<ReportColumn> cols = List.of(
                new ReportColumn("sku", "SKU", null, ReportValueFormat.TEXT, "$", null, "LEFT", 14.0, true, "NONE", null, ReportAggregateType.COUNT),
                new ReportColumn("name", "Product", null, ReportValueFormat.TEXT, "$", null, "LEFT", 28.0, true, "ASC", 1, ReportAggregateType.NONE),
                new ReportColumn("category", "Category", null, ReportValueFormat.TEXT, "$", null, "LEFT", 16.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("price", "Unit Price", null, ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 14.0, true, "NONE", null, ReportAggregateType.AVG),
                new ReportColumn("stock", "Stock Qty", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", 12.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("lineValue", "Stock Value", "price * stock", ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 16.0, true, "NONE", null, ReportAggregateType.SUM));

        List<ReportChart> charts = List.of(
                new ReportChart(
                        "stock-scatter3d",
                        "3D Price vs Stock vs Valuation",
                        "Interactive WebGL 3D scatter point cloud & perspective projection",
                        ReportChartType.SCATTER_3D,
                        null, null, null,
                        "price", "category", List.of("stock"), "lineValue",
                        ReportAggregateType.NONE,
                        "Unit Price ($)", "Stock Units", "Stock Value ($)",
                        680, 380, true, false, List.of("#2563eb", "#059669", "#d97706", "#7c3aed"),
                        28.0, 45.0, Map.of()),
                new ReportChart(
                        "stock-surface3d",
                        "3D Valuation Surface by Category & Status",
                        "Height-mapped surface across inventory dimensions",
                        ReportChartType.SURFACE_3D,
                        null, null, null,
                        "category", "status", List.of("lineValue"), null,
                        ReportAggregateType.SUM,
                        "Category", "Status", "Stock Value ($)",
                        680, 380, true, false, List.of("#0ea5e9", "#6366f1", "#10b981"),
                        34.0, 42.0, Map.of()),
                new ReportChart(
                        "stock-radar2d",
                        "Multi-Metric Category Radar Profile",
                        "Normalized average unit price vs stock volume per category",
                        ReportChartType.RADAR,
                        null, null, null,
                        "category", null, List.of("price", "stock"), null,
                        ReportAggregateType.AVG,
                        null, null, null,
                        680, 360, true, false, List.of("#2563eb", "#14b8a6"),
                        null, null, Map.of()));

        List<ReportSection> sections = List.of(
                new ReportSection(
                        "sec-3d-banner",
                        ReportSectionType.TITLE_BANNER,
                        ReportSectionPlacement.REPORT_HEADER,
                        "{{report.title}}",
                        "{{report.subtitle}}",
                        null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-3d-charts",
                        ReportSectionType.CHART,
                        ReportSectionPlacement.BODY,
                        "Interactive 3D & Multivariate Analytics",
                        "Rotate, zoom, and inspect 3D scatter and surface plots in HTML or export static vector-crisp projections to PDF/DOCX",
                        null, null, null, null, null,
                        List.of("stock-scatter3d", "stock-surface3d", "stock-radar2d"),
                        List.of(), List.of(),
                        false, false, true, Map.of("columns", 2)),
                new ReportSection(
                        "sec-3d-detail",
                        ReportSectionType.DETAIL_TABLE,
                        ReportSectionPlacement.BODY,
                        "Underlying Inventory Valuation Schedule",
                        null,
                        null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()));

        ReportSummaryBar summaryBar = new ReportSummaryBar(
                true,
                "3D Analytics Summary",
                "BOTTOM",
                true,
                List.of(
                        new ReportSummaryMetric("s3d-count", "Items Analyzed", "sku", ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, "#0284c7"),
                        new ReportSummaryMetric("s3d-total", "Combined Stock Value", "lineValue", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, "#059669")),
                null);

        return new ReportDefinition(
                "stock-3d-analytics",
                "3D Inventory Multivariate Analytics",
                "3D scatter cloud, surface topography, and category radar profile",
                "Showcases interactive 3D WebGL charts and 2D radar comparisons alongside computed inventory valuations.",
                DEMO_DATASOURCE_ID,
                DEMO_TABLE_NAME,
                Map.of(),
                null,
                new ReportPageSetup("A4", "LANDSCAPE", 14.0, 14.0, 14.0, 14.0, "CORPORATE", "#0284c7", "SANS"),
                ReportBand.defaultHeader(),
                ReportBand.defaultFooter(),
                cols,
                List.of(),
                sections,
                charts,
                summaryBar,
                Map.of("category", "Analytics"),
                ts,
                ts);
    }

    private static ReportDefinition buildWarehouseStockHeatmapReport(String ts) {
        List<ReportColumn> cols = List.of(
                new ReportColumn("sku", "SKU", null, ReportValueFormat.TEXT, "$", null, "LEFT", 14.0, true, "NONE", null, ReportAggregateType.COUNT),
                new ReportColumn("name", "Item Name", null, ReportValueFormat.TEXT, "$", null, "LEFT", 24.0, true, "ASC", 1, ReportAggregateType.NONE),
                new ReportColumn("location_code", "Warehouse", null, ReportValueFormat.TEXT, "$", null, "CENTER", 12.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("bin_code", "Bin", null, ReportValueFormat.TEXT, "$", null, "CENTER", 10.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("quantity", "Qty On Hand", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", 10.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("reorder_point", "Reorder Pt", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", 10.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("surplus", "Buffer Units", "quantity - reorder_point", ReportValueFormat.INTEGER, "$", 0, "RIGHT", 10.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("coverageRatio", "Coverage (x)", "quantity / reorder_point", ReportValueFormat.DECIMAL, "$", 2, "RIGHT", 10.0, true, "NONE", null, ReportAggregateType.AVG));

        List<ReportBreakpoint> breakpoints = List.of(
                new ReportBreakpoint(
                        "bp-wh-loc",
                        "location_code",
                        "Warehouse Location",
                        "ASC",
                        true,
                        "{{label}}: {{value}} ({{count}} bins)",
                        true,
                        "Location Subtotal — {{value}}",
                        false,
                        false,
                        true,
                        false,
                        List.of(
                                new ReportSummaryMetric("wh-m-qty", "Qty", "quantity", ReportAggregateType.SUM, ReportValueFormat.INTEGER, "$", 0, null, null, null),
                                new ReportSummaryMetric("wh-m-surp", "Buffer", "surplus", ReportAggregateType.SUM, ReportValueFormat.INTEGER, "$", 0, null, null, "#0f766e")),
                        null));

        List<ReportChart> charts = List.of(
                new ReportChart(
                        "wh-heatmap",
                        "Stock Intensity Heatmap (Location × SKU)",
                        "Quantity distribution matrix across warehouse bays",
                        ReportChartType.HEATMAP,
                        null, null, null,
                        "location_code", "sku", List.of("quantity"), null,
                        ReportAggregateType.SUM,
                        "Location", "SKU", null,
                        680, 340, true, true, List.of("#0f766e", "#0284c7", "#f59e0b"),
                        null, null, Map.of()),
                new ReportChart(
                        "wh-hbar",
                        "Stock vs Reorder Threshold by SKU",
                        "Horizontal bar comparison against reorder floor",
                        ReportChartType.HORIZONTAL_BAR,
                        null, null, null,
                        "sku", null, List.of("quantity", "reorder_point"), null,
                        ReportAggregateType.SUM,
                        "Units", "SKU", null,
                        680, 340, true, true, List.of("#059669", "#dc2626"),
                        null, null, Map.of()),
                new ReportChart(
                        "wh-stacked3d",
                        "3D Warehouse Quantity vs Reorder Floor",
                        "Stacked 3D bars by location",
                        ReportChartType.STACKED_BAR_3D,
                        null, null, null,
                        "location_code", null, List.of("quantity", "reorder_point"), null,
                        ReportAggregateType.SUM,
                        "Location", "Units", "Metric",
                        680, 360, true, false, List.of("#0284c7", "#f59e0b"),
                        26.0, 38.0, Map.of()));

        List<ReportSection> sections = List.of(
                new ReportSection(
                        "sec-wh-banner",
                        ReportSectionType.TITLE_BANNER,
                        ReportSectionPlacement.REPORT_HEADER,
                        "{{report.title}}",
                        "{{report.subtitle}}",
                        null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-wh-rollup",
                        ReportSectionType.SUMMARY_TABLE,
                        ReportSectionPlacement.REPORT_HEADER,
                        "Warehouse Stock Rollup by Location",
                        "Aggregated inventory buffer directly over materialized View 'low-stock-alerts'",
                        null, null, null, null, "location_code",
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-wh-div",
                        ReportSectionType.DIVIDER,
                        ReportSectionPlacement.BODY,
                        null, null, null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-wh-detail",
                        ReportSectionType.DETAIL_TABLE,
                        ReportSectionPlacement.BODY,
                        "Bin-Level Stock Schedule",
                        null, null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-wh-charts",
                        ReportSectionType.CHART,
                        ReportSectionPlacement.BODY,
                        "Heatmap & Threshold Visuals",
                        "2D Heatmap, Horizontal Bar & 3D Stacked Bar",
                        null, null, null, null, null,
                        List.of("wh-heatmap", "wh-hbar", "wh-stacked3d"),
                        List.of(), List.of(),
                        false, false, true, Map.of("columns", 2)));

        ReportSummaryBar summaryBar = new ReportSummaryBar(
                true,
                "Warehouse Totals",
                "BOTH",
                true,
                List.of(
                        new ReportSummaryMetric("wh-kpi-bins", "Active Alert Bins", "sku", ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, "#0f766e"),
                        new ReportSummaryMetric("wh-kpi-qty", "Total Units", "quantity", ReportAggregateType.SUM, ReportValueFormat.INTEGER, "$", 0, null, null, "#0284c7"),
                        new ReportSummaryMetric("wh-kpi-surp", "Net Buffer", "surplus", ReportAggregateType.SUM, ReportValueFormat.INTEGER, "$", 0, "+", " units", "#059669"),
                        new ReportSummaryMetric("wh-kpi-cov", "Avg Coverage", "coverageRatio", ReportAggregateType.AVG, ReportValueFormat.DECIMAL, "$", 2, null, "x", "#7c3aed")),
                null);

        return new ReportDefinition(
                "warehouse-stock-heatmap",
                "Warehouse Stock & Reorder Heatmap",
                "Materialized SQL View analysis with location rollups and 2D/3D threshold charts",
                "Analyzes the materialized 'low-stock-alerts' Cross-Source View across locations and bins with summary rollup, heatmap, horizontal bar, and 3D stacked bar charts.",
                DerivedDatasourceConfig.DATASOURCE_ID,
                "low-stock-alerts",
                Map.of(),
                null,
                new ReportPageSetup("A4", "PORTRAIT", 15.0, 14.0, 15.0, 14.0, "CORPORATE", "#0f766e", "SANS"),
                ReportBand.defaultHeader(),
                ReportBand.defaultFooter(),
                cols,
                breakpoints,
                sections,
                charts,
                summaryBar,
                Map.of("category", "Logistics"),
                ts,
                ts);
    }

    private static ReportDefinition buildOrdersFulfillmentTrendsReport(String ts) {
        List<ReportColumn> cols = List.of(
                new ReportColumn("id", "Line ID", null, ReportValueFormat.INTEGER, "$", 0, "CENTER", 10.0, true, "ASC", 1, ReportAggregateType.COUNT),
                new ReportColumn("order_id", "Order ID", null, ReportValueFormat.INTEGER, "$", 0, "CENTER", 12.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("inventory_id", "Item ID", null, ReportValueFormat.INTEGER, "$", 0, "CENTER", 12.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("quantity", "Quantity", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", 18.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("unit_price", "Unit Price", null, ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 22.0, true, "NONE", null, ReportAggregateType.AVG),
                new ReportColumn("extPrice", "Extended Value", "quantity * unit_price", ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 26.0, true, "NONE", null, ReportAggregateType.SUM));

        List<ReportBreakpoint> breakpoints = List.of(
                new ReportBreakpoint(
                        "bp-order-id",
                        "order_id",
                        "Purchase Order #",
                        "ASC",
                        true,
                        "{{label}} {{value}} ({{count}} lines)",
                        true,
                        "Order {{value}} Total",
                        false,
                        false,
                        true,
                        false,
                        List.of(
                                new ReportSummaryMetric("ord-m-qty", "Units", "quantity", ReportAggregateType.SUM, ReportValueFormat.INTEGER, "$", 0, null, null, null),
                                new ReportSummaryMetric("ord-m-val", "Order Value", "extPrice", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, "#2563eb")),
                        null));

        List<ReportChart> charts = List.of(
                new ReportChart(
                        "ord-line",
                        "Line Item Quantities Trajectory",
                        "Order line volume progression",
                        ReportChartType.LINE,
                        null, null, null,
                        "id", null, List.of("quantity"), null,
                        ReportAggregateType.SUM,
                        "Line #", "Units", null,
                        680, 320, false, true, List.of("#2563eb"),
                        null, null, Map.of()),
                new ReportChart(
                        "ord-area",
                        "Cumulative Line Spend Curve",
                        "Extended value area trend",
                        ReportChartType.AREA,
                        null, null, null,
                        "id", null, List.of("extPrice"), null,
                        ReportAggregateType.SUM,
                        "Line #", "Value ($)", null,
                        680, 320, false, false, List.of("#0891b2"),
                        null, null, Map.of()),
                new ReportChart(
                        "ord-stacked-area",
                        "Stacked Quantity & Unit Price by Order",
                        "Combined profile across orders",
                        ReportChartType.STACKED_AREA,
                        null, null, null,
                        "order_id", null, List.of("quantity", "unit_price"), null,
                        ReportAggregateType.SUM,
                        "Order ID", "Value", null,
                        680, 320, true, false, List.of("#14b8a6", "#7c3aed"),
                        null, null, Map.of()),
                new ReportChart(
                        "ord-donut",
                        "Order Value Share (Donut)",
                        "Spend breakdown by Order ID",
                        ReportChartType.DONUT,
                        null, null, null,
                        "order_id", null, List.of("extPrice"), null,
                        ReportAggregateType.SUM,
                        null, null, null,
                        620, 320, true, true, List.of("#2563eb", "#059669", "#d97706", "#7c3aed"),
                        null, null, Map.of()),
                new ReportChart(
                        "ord-line3d",
                        "3D Order Fulfillment Curve",
                        "Order ID × Quantity × Extended Value",
                        ReportChartType.LINE_3D,
                        null, null, null,
                        "order_id", null, List.of("quantity"), "extPrice",
                        ReportAggregateType.NONE,
                        "Order ID", "Quantity", "Value ($)",
                        680, 360, false, false, List.of("#4f46e5"),
                        28.0, 42.0, Map.of()));

        List<ReportSection> sections = List.of(
                new ReportSection(
                        "sec-ord-banner",
                        ReportSectionType.TITLE_BANNER,
                        ReportSectionPlacement.REPORT_HEADER,
                        "{{report.title}}",
                        "{{report.subtitle}}",
                        null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-ord-hdr-kpi",
                        ReportSectionType.KPI_SUMMARY_BAR,
                        ReportSectionPlacement.REPORT_HEADER,
                        "Order Header Snapshot",
                        "Evaluated live against inventory.Orders",
                        null,
                        DEMO_DATASOURCE_ID,
                        "Orders",
                        null, null,
                        List.of(),
                        List.of(new ReportSummaryMetric("ord-hdr-cnt", "Total Orders", "order_number", ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, " POs", "#2563eb")),
                        List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-ord-div",
                        ReportSectionType.DIVIDER,
                        ReportSectionPlacement.BODY,
                        null, null, null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-ord-charts",
                        ReportSectionType.CHART,
                        ReportSectionPlacement.BODY,
                        "Order Trend & Distribution Charts",
                        "Line, Area, Stacked Area, Donut & 3D Line",
                        null, null, null, null, null,
                        List.of("ord-line", "ord-area", "ord-stacked-area", "ord-donut", "ord-line3d"),
                        List.of(), List.of(),
                        false, false, true, Map.of("columns", 2)),
                new ReportSection(
                        "sec-ord-detail",
                        ReportSectionType.DETAIL_TABLE,
                        ReportSectionPlacement.BODY,
                        "Order Line Items by Purchase Order",
                        null, null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-ord-pipeline",
                        ReportSectionType.SUB_DATASET_TABLE,
                        ReportSectionPlacement.REPORT_FOOTER,
                        "Orders Pipeline (Live Relational Graph View)",
                        "Cross-referenced from live View 'orders-pipeline'",
                        null,
                        DerivedDatasourceConfig.DATASOURCE_ID,
                        "orders-pipeline",
                        null, null, List.of(), List.of(),
                        List.of(
                                new ReportColumn("order_number", "Order #", null, ReportValueFormat.TEXT, "$", null, "LEFT", 20.0, true, "ASC", 1, ReportAggregateType.COUNT),
                                new ReportColumn("order_type", "Type", null, ReportValueFormat.TEXT, "$", null, "CENTER", 20.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("name", "Destination", null, ReportValueFormat.TEXT, "$", null, "LEFT", 28.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("status", "Status", null, ReportValueFormat.TEXT, "$", null, "CENTER", 14.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("order_date", "Order Date", null, ReportValueFormat.DATE, "$", null, "CENTER", 18.0, true, "NONE", null, ReportAggregateType.NONE)),
                        false, false, true, Map.of()));

        ReportSummaryBar summaryBar = new ReportSummaryBar(
                true,
                "Order Fulfillment Totals",
                "BOTTOM",
                true,
                List.of(
                        new ReportSummaryMetric("ord-kpi-lines", "Order Lines", "id", ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, "#2563eb"),
                        new ReportSummaryMetric("ord-kpi-qty", "Total Units Ordered", "quantity", ReportAggregateType.SUM, ReportValueFormat.INTEGER, "$", 0, null, null, "#059669"),
                        new ReportSummaryMetric("ord-kpi-val", "Total Spend", "extPrice", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, "#7c3aed")),
                null);

        return new ReportDefinition(
                "orders-fulfillment-trends",
                "Orders & Fulfillment Trends",
                "Line-item breakdown joined with the Relational Graph 'orders-pipeline' View",
                "Demonstrates KPI_SUMMARY_BAR over secondary table, Line, Area, Stacked Area, Donut, and 3D Line visualizations.",
                DEMO_DATASOURCE_ID,
                "OrderItems",
                Map.of(),
                null,
                new ReportPageSetup("A4", "LANDSCAPE", 14.0, 14.0, 14.0, 14.0, "MODERN", "#2563eb", "SANS"),
                ReportBand.defaultHeader(),
                ReportBand.defaultFooter(),
                cols,
                breakpoints,
                sections,
                charts,
                summaryBar,
                Map.of("category", "Procurement"),
                ts,
                ts);
    }

    private static ReportDefinition buildFxCurrencyExposureReport(String ts) {
        List<ReportColumn> cols = List.of(
                new ReportColumn("pair", "Currency Pair", null, ReportValueFormat.TEXT, "$", null, "LEFT", 24.0, true, "ASC", 1, ReportAggregateType.COUNT),
                new ReportColumn("base_currency", "Base", null, ReportValueFormat.TEXT, "$", null, "CENTER", 14.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("quote_currency", "Quote", null, ReportValueFormat.TEXT, "$", null, "CENTER", 14.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("rate", "Spot Rate", null, ReportValueFormat.DECIMAL, "$", 4, "RIGHT", 24.0, true, "NONE", null, ReportAggregateType.AVG),
                new ReportColumn("inverse_rate", "Inverse Rate", null, ReportValueFormat.DECIMAL, "$", 4, "RIGHT", 24.0, true, "NONE", null, ReportAggregateType.AVG));

        ReportBand customHeader = new ReportBand(
                true,
                "{{report.title}}",
                "{{report.subtitle}}",
                "FX Treasury · {{datasource}}",
                "CONFIDENTIAL — TREASURY BRIEF",
                "As of {{date}}",
                null, true, false, false, true, "#1e293b", "#f8fafc");
        ReportBand customFooter = new ReportBand(
                true,
                null, null,
                "Source: Programmatic Plugin ({{table}})",
                "{{rowCount}} FX pairs evaluated",
                "Page {{page}} of {{pages}}",
                null, true, true, true, false, null, null);

        List<ReportChart> charts = List.of(
                new ReportChart(
                        "fx-pie",
                        "Inverse Rate Weighting by Currency",
                        "Relative USD-per-unit weight",
                        ReportChartType.PIE,
                        null, null, null,
                        "quote_currency", null, List.of("inverse_rate"), null,
                        ReportAggregateType.SUM,
                        null, null, null,
                        640, 320, true, true, List.of("#1d4ed8", "#059669", "#d97706", "#7c3aed", "#0891b2", "#be123c"),
                        null, null, Map.of()),
                new ReportChart(
                        "fx-scatter",
                        "Spot vs Inverse Rate Dispersion",
                        "Pair distribution curve",
                        ReportChartType.SCATTER,
                        null, null, null,
                        "rate", null, List.of("inverse_rate"), null,
                        ReportAggregateType.NONE,
                        "Spot Rate", "Inverse Rate", null,
                        640, 320, false, false, List.of("#2563eb"),
                        null, null, Map.of()),
                new ReportChart(
                        "fx-bubble",
                        "USD vs EUR Catalog Pricing (Stock Bubble Size)",
                        "Evaluated from Cross-Source View 'inventory-eur-rates'",
                        ReportChartType.BUBBLE,
                        DerivedDatasourceConfig.DATASOURCE_ID,
                        "inventory-eur-rates",
                        null,
                        "price_usd", null, List.of("price_eur", "stock"), null,
                        ReportAggregateType.NONE,
                        "USD Price", "EUR Price", "Stock",
                        640, 340, false, false, List.of("#0f766e"),
                        null, null, Map.of()));

        List<ReportSection> sections = List.of(
                new ReportSection(
                        "sec-fx-banner",
                        ReportSectionType.TITLE_BANNER,
                        ReportSectionPlacement.REPORT_HEADER,
                        "{{report.title}}",
                        "{{report.subtitle}}",
                        null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-fx-narrative",
                        ReportSectionType.RICH_TEXT,
                        ReportSectionPlacement.REPORT_HEADER,
                        "Treasury Commentary",
                        "Programmatic FX feed blended with EUR SKU pricing",
                        """
                        Reporting across **{{rowCount}}** quoted currency pairs from `FxRatesDatasourcePlugin` \
                        (spot range **{{agg:MIN(rate)}}** to **{{agg:MAX(rate)}}** per USD).
                        """,
                        null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-fx-detail",
                        ReportSectionType.DETAIL_TABLE,
                        ReportSectionPlacement.BODY,
                        "Reference Spot & Inverse Exchange Rates",
                        null, null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-fx-charts",
                        ReportSectionType.CHART,
                        ReportSectionPlacement.BODY,
                        "Currency & Dual-Currency Pricing Visuals",
                        "Pie, XY Scatter & Multi-Metric Bubble",
                        null, null, null, null, null,
                        List.of("fx-pie", "fx-scatter", "fx-bubble"),
                        List.of(), List.of(),
                        false, false, true, Map.of("columns", 2)),
                new ReportSection(
                        "sec-fx-eur-items",
                        ReportSectionType.SUB_DATASET_TABLE,
                        ReportSectionPlacement.REPORT_FOOTER,
                        "Inventory Catalog Converted to EUR (Cross-Source View)",
                        "Joined via SQL + Programmatic ExchangeRates",
                        null,
                        DerivedDatasourceConfig.DATASOURCE_ID,
                        "inventory-eur-rates",
                        null, null, List.of(), List.of(),
                        List.of(
                                new ReportColumn("sku", "SKU", null, ReportValueFormat.TEXT, "$", null, "LEFT", 16.0, true, "ASC", 1, ReportAggregateType.COUNT),
                                new ReportColumn("name", "Product", null, ReportValueFormat.TEXT, "$", null, "LEFT", 32.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("price_usd", "USD Price", null, ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 16.0, true, "NONE", null, ReportAggregateType.AVG),
                                new ReportColumn("price_eur", "EUR Price", null, ReportValueFormat.CURRENCY, "€", 2, "RIGHT", 16.0, true, "NONE", null, ReportAggregateType.AVG),
                                new ReportColumn("stock", "Stock", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", 10.0, true, "NONE", null, ReportAggregateType.SUM),
                                new ReportColumn("status", "Status", null, ReportValueFormat.TEXT, "$", null, "CENTER", 10.0, true, "NONE", null, ReportAggregateType.NONE)),
                        false, false, true, Map.of()));

        ReportSummaryBar summaryBar = new ReportSummaryBar(
                true,
                "FX Feed Bounds",
                "BOTTOM",
                true,
                List.of(
                        new ReportSummaryMetric("fx-kpi-cnt", "Quoted Pairs", "pair", ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, "#334155"),
                        new ReportSummaryMetric("fx-kpi-min", "Min Rate", "rate", ReportAggregateType.MIN, ReportValueFormat.DECIMAL, "$", 4, null, null, "#059669"),
                        new ReportSummaryMetric("fx-kpi-max", "Max Rate", "rate", ReportAggregateType.MAX, ReportValueFormat.DECIMAL, "$", 4, null, null, "#be123c")),
                null);

        return new ReportDefinition(
                "fx-currency-exposure",
                "Treasury FX & Dual-Currency Pricing",
                "Programmatic FxRates plugin paired with EUR cross-source catalog conversion",
                "Editorial serif MINIMAL-theme report backed by programmatic datasource 'prog:fx-rates', custom styled header/footer bands, Pie/Scatter/Bubble charts, and EUR View appendix.",
                "prog:fx-rates",
                "ExchangeRates",
                Map.of(),
                null,
                new ReportPageSetup("LETTER", "PORTRAIT", 18.0, 16.0, 18.0, 16.0, "MINIMAL", "#334155", "SERIF"),
                customHeader,
                customFooter,
                cols,
                List.of(),
                sections,
                charts,
                summaryBar,
                Map.of("category", "Treasury"),
                ts,
                ts);
    }

    private static ReportDefinition buildPricingDistributionStatsReport(String ts) {
        List<ReportColumn> cols = List.of(
                new ReportColumn("sku", "SKU", null, ReportValueFormat.TEXT, "$", null, "LEFT", 14.0, true, "NONE", null, ReportAggregateType.COUNT),
                new ReportColumn("name", "Product", null, ReportValueFormat.TEXT, "$", null, "LEFT", 28.0, true, "ASC", 1, ReportAggregateType.NONE),
                new ReportColumn("category", "Category", null, ReportValueFormat.TEXT, "$", null, "LEFT", 16.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("status", "Status", null, ReportValueFormat.TEXT, "$", null, "CENTER", 12.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("price", "Unit Price", null, ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 14.0, true, "NONE", null, ReportAggregateType.AVG),
                new ReportColumn("stock", "Stock", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", 10.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("lineValue", "Stock Value", "price * stock", ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 16.0, true, "NONE", null, ReportAggregateType.SUM));

        List<ReportBreakpoint> breakpoints = List.of(
                new ReportBreakpoint(
                        "bp-cat-summary-only",
                        "category",
                        "Category Summary",
                        "ASC",
                        true,
                        "{{label}}: {{value}} ({{count}} qualifying SKUs)",
                        true,
                        "Summary — {{value}}",
                        false,
                        false,
                        true,
                        true,
                        List.of(
                                new ReportSummaryMetric("p-m-avg", "Avg Price", "price", ReportAggregateType.AVG, ReportValueFormat.CURRENCY, "$", 2, null, null, null),
                                new ReportSummaryMetric("p-m-stk", "Units", "stock", ReportAggregateType.SUM, ReportValueFormat.INTEGER, "$", 0, null, null, null),
                                new ReportSummaryMetric("p-m-val", "Total Value", "lineValue", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, "#7c3aed")),
                        null));

        List<ReportChart> charts = List.of(
                new ReportChart(
                        "price-hist",
                        "Unit Price Distribution Histogram",
                        "Frequency across qualifying stock tiers",
                        ReportChartType.HISTOGRAM,
                        null, null, null,
                        "sku", null, List.of("price"), null,
                        ReportAggregateType.NONE,
                        "Price Range ($)", "SKU Count", null,
                        660, 340, false, false, List.of("#7c3aed"),
                        null, null, Map.of()),
                new ReportChart(
                        "price-box",
                        "Price Quartile Box Plot by Category",
                        "Spread, median, and range comparison",
                        ReportChartType.BOX,
                        null, null, null,
                        "category", null, List.of("price"), null,
                        ReportAggregateType.NONE,
                        "Category", "Unit Price ($)", null,
                        660, 340, true, false, List.of("#2563eb", "#059669"),
                        null, null, Map.of()));

        List<ReportSection> sections = List.of(
                new ReportSection(
                        "sec-stat-banner",
                        ReportSectionType.TITLE_BANNER,
                        ReportSectionPlacement.REPORT_HEADER,
                        "{{report.title}}",
                        "{{report.subtitle}}",
                        null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-stat-note",
                        ReportSectionType.RICH_TEXT,
                        ReportSectionPlacement.REPORT_HEADER,
                        "Parameterized Statistical Digest (min_stock >= {{param.min_stock}})",
                        "Demonstrates DISTINCT_COUNT, MIN, MAX, AVG & hideDetailRows summary mode",
                        """
                        Evaluated **{{rowCount}}** SKUs across **{{agg:DISTINCT_COUNT(category)}}** categories matching \
                        `min_stock >= {{param.min_stock}}` (price range **{{agg:MIN(price)}}** to **{{agg:MAX(price)}}**, \
                        average **{{agg:AVG(price)}}**).
                        """,
                        null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-stat-groups",
                        ReportSectionType.DETAIL_TABLE,
                        ReportSectionPlacement.BODY,
                        "Category Summary Rollups (Detail Rows Hidden)",
                        null, null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-stat-status-tbl",
                        ReportSectionType.SUMMARY_TABLE,
                        ReportSectionPlacement.BODY,
                        "Stock Rollup by Status",
                        null, null, null, null, null, "status",
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-stat-charts",
                        ReportSectionType.CHART,
                        ReportSectionPlacement.BODY,
                        "Price Distribution Analytics",
                        "Histogram & Box Plot",
                        null, null, null, null, null,
                        List.of("price-hist", "price-box"),
                        List.of(), List.of(),
                        false, false, true, Map.of("columns", 2)));

        ReportSummaryBar summaryBar = new ReportSummaryBar(
                true,
                "Statistical Key Figures",
                "TOP",
                true,
                List.of(
                        new ReportSummaryMetric("st-cnt", "Matching SKUs", "sku", ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, "#7c3aed"),
                        new ReportSummaryMetric("st-cats", "Categories", "category", ReportAggregateType.DISTINCT_COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, "#2563eb"),
                        new ReportSummaryMetric("st-min", "Min Price", "price", ReportAggregateType.MIN, ReportValueFormat.CURRENCY, "$", 2, null, null, "#059669"),
                        new ReportSummaryMetric("st-max", "Max Price", "price", ReportAggregateType.MAX, ReportValueFormat.CURRENCY, "$", 2, null, null, "#dc2626")),
                null);

        return new ReportDefinition(
                "pricing-distribution-stats",
                "Pricing Statistical Digest (Parametric)",
                "Parameterized View report with summary-only breakpoints, Histogram & Box Plot",
                "Queries parameterized View 'inventory-stock-search' (default :min_stock=10), suppresses raw detail rows in favor of category rollups, and renders Histogram + Box Plot charts.",
                DerivedDatasourceConfig.DATASOURCE_ID,
                "inventory-stock-search",
                Map.of("min_stock", "10"),
                null,
                new ReportPageSetup("A4", "LANDSCAPE", 14.0, 14.0, 14.0, 14.0, "EXECUTIVE", "#7c3aed", "SANS"),
                ReportBand.defaultHeader(),
                ReportBand.defaultFooter(),
                cols,
                breakpoints,
                sections,
                charts,
                summaryBar,
                Map.of("category", "Statistics"),
                ts,
                ts);
    }

    private static ReportDefinition buildSystemGovernanceCatalogReport(String ts) {
        List<ReportColumn> cols = List.of(
                new ReportColumn("id", "Datasource ID", null, ReportValueFormat.TEXT, "$", null, "LEFT", 24.0, true, "ASC", 1, ReportAggregateType.COUNT),
                new ReportColumn("kind", "Provider Kind", null, ReportValueFormat.TEXT, "$", null, "CENTER", 16.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("system", "System", null, ReportValueFormat.BOOLEAN, "$", null, "CENTER", 10.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("readOnly", "Read-Only", null, ReportValueFormat.BOOLEAN, "$", null, "CENTER", 12.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("supportsQuery", "SQL Query", null, ReportValueFormat.BOOLEAN, "$", null, "CENTER", 12.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("details", "Details", null, ReportValueFormat.TEXT, "$", null, "LEFT", 26.0, true, "NONE", null, ReportAggregateType.NONE));

        List<ReportBreakpoint> breakpoints = List.of(
                new ReportBreakpoint(
                        "bp-sys-kind",
                        "kind",
                        "Provider Kind",
                        "ASC",
                        true,
                        "{{label}}: {{value}} ({{count}} registered)",
                        true,
                        "Count — {{value}}",
                        false,
                        false,
                        true,
                        false,
                        List.of(new ReportSummaryMetric("sys-m-cnt", "Registered", "id", ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, "#475569")),
                        null));

        List<ReportChart> charts = List.of(
                new ReportChart(
                        "gov-donut",
                        "Datasources by Provider Kind",
                        "Active Site registry composition",
                        ReportChartType.DONUT,
                        null, null, null,
                        "kind", null, List.of("id"), null,
                        ReportAggregateType.COUNT,
                        null, null, null,
                        640, 320, true, true, List.of("#1d4ed8", "#0f766e", "#7c3aed", "#d97706", "#be123c", "#0891b2"),
                        null, null, Map.of()),
                new ReportChart(
                        "gov-hbar",
                        "Provider Footprint Comparison",
                        "Datasource count per engine provider",
                        ReportChartType.HORIZONTAL_BAR,
                        null, null, null,
                        "kind", null, List.of("id"), null,
                        ReportAggregateType.COUNT,
                        "Datasources", "Kind", null,
                        640, 320, false, true, List.of("#475569"),
                        null, null, Map.of()));

        List<ReportSection> sections = List.of(
                new ReportSection(
                        "sec-gov-banner",
                        ReportSectionType.TITLE_BANNER,
                        ReportSectionPlacement.REPORT_HEADER,
                        "{{report.title}}",
                        "{{report.subtitle}}",
                        null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-gov-summary",
                        ReportSectionType.SUMMARY_TABLE,
                        ReportSectionPlacement.REPORT_HEADER,
                        "Provider Kind Rollup",
                        null, null, null, null, null, "kind",
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-gov-charts",
                        ReportSectionType.CHART,
                        ReportSectionPlacement.BODY,
                        "Registry Composition Charts",
                        null, null, null, null, null, null,
                        List.of("gov-donut", "gov-hbar"),
                        List.of(), List.of(),
                        false, false, true, Map.of("columns", 2)),
                new ReportSection(
                        "sec-gov-detail",
                        ReportSectionType.DETAIL_TABLE,
                        ReportSectionPlacement.BODY,
                        "Registered Datasources Inventory",
                        null, null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-gov-break",
                        ReportSectionType.PAGE_BREAK,
                        ReportSectionPlacement.BODY,
                        "Operational Work Notes & Git Commits",
                        null, null, null, null, null, null,
                        List.of(), List.of(), List.of(),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-gov-notes",
                        ReportSectionType.SUB_DATASET_TABLE,
                        ReportSectionPlacement.REPORT_FOOTER,
                        "Operational Work Notes (prog:work-notes)",
                        "Update-able programmatic datasource",
                        null,
                        "prog:work-notes",
                        "WorkNotes",
                        null, null, List.of(), List.of(),
                        List.of(
                                new ReportColumn("title", "Task Title", null, ReportValueFormat.TEXT, "$", null, "LEFT", 44.0, true, "NONE", null, ReportAggregateType.COUNT),
                                new ReportColumn("owner", "Owner", null, ReportValueFormat.TEXT, "$", null, "CENTER", 18.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("priority", "Priority", null, ReportValueFormat.TEXT, "$", null, "CENTER", 18.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("completed", "Done", null, ReportValueFormat.BOOLEAN, "$", null, "CENTER", 20.0, true, "NONE", null, ReportAggregateType.NONE)),
                        false, false, true, Map.of()),
                new ReportSection(
                        "sec-gov-git",
                        ReportSectionType.SUB_DATASET_TABLE,
                        ReportSectionPlacement.REPORT_FOOTER,
                        "Code Repository Git History (git:code)",
                        "Version-controlled plugins, unit tests & REST endpoints.json",
                        null,
                        "git:" + DEMO_REPO_NAME,
                        "Commits",
                        null, null, List.of(), List.of(),
                        List.of(
                                new ReportColumn("short_hash", "Commit", null, ReportValueFormat.TEXT, "$", null, "CENTER", 16.0, true, "NONE", null, ReportAggregateType.COUNT),
                                new ReportColumn("author", "Author", null, ReportValueFormat.TEXT, "$", null, "LEFT", 22.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("timestamp", "Committed At", null, ReportValueFormat.TIMESTAMP, "$", null, "CENTER", 22.0, true, "NONE", null, ReportAggregateType.NONE),
                                new ReportColumn("message", "Message", null, ReportValueFormat.TEXT, "$", null, "LEFT", 40.0, true, "NONE", null, ReportAggregateType.NONE)),
                        false, false, true, Map.of()));

        ReportSummaryBar summaryBar = new ReportSummaryBar(
                true,
                "Site Governance Totals",
                "BOTH",
                true,
                List.of(
                        new ReportSummaryMetric("gov-kpi-ds", "Total Datasources", "id", ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, "#0f172a"),
                        new ReportSummaryMetric("gov-kpi-kinds", "Provider Kinds", "kind", ReportAggregateType.DISTINCT_COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, "#0284c7")),
                null);

        return new ReportDefinition(
                "system-governance-catalog",
                "Site Governance & Audit Report",
                "System registry inventory combined with programmatic Work Notes and Git commit log",
                "Monospace CORPORATE-theme governance report inspecting site:system/Datasources alongside prog:work-notes and git:code/Commits.",
                SystemSchemas.SYSTEM_DATASOURCE_ID,
                SystemSchemas.TABLE_DATASOURCES,
                Map.of(),
                null,
                new ReportPageSetup("A4", "PORTRAIT", 15.0, 14.0, 15.0, 14.0, "CORPORATE", "#475569", "MONO"),
                ReportBand.defaultHeader(),
                ReportBand.defaultFooter(),
                cols,
                breakpoints,
                sections,
                charts,
                summaryBar,
                Map.of("category", "Governance"),
                ts,
                ts);
    }

    private static ReportDefinition buildFulfillmentDispatchSheetReport(String ts) {
        List<ReportColumn> cols = List.of(
                new ReportColumn("tracking_number", "Tracking #", null, ReportValueFormat.TEXT, "$", null, "LEFT", 15.0, true, "ASC", 1, ReportAggregateType.COUNT),
                new ReportColumn("order_number", "Order #", null, ReportValueFormat.TEXT, "$", null, "LEFT", 13.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("carrier_name", "Carrier", null, ReportValueFormat.TEXT, "$", null, "LEFT", 20.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("destination_region", "Region", null, ReportValueFormat.TEXT, "$", null, "CENTER", 10.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("weight_kg", "Weight (kg)", null, ReportValueFormat.DECIMAL, "$", 1, "RIGHT", 11.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("shipping_cost", "Freight Cost", null, ReportValueFormat.CURRENCY, "$", 2, "RIGHT", 12.0, true, "NONE", null, ReportAggregateType.SUM),
                new ReportColumn("status", "Status", null, ReportValueFormat.TEXT, "$", null, "CENTER", 10.0, true, "NONE", null, ReportAggregateType.NONE),
                new ReportColumn("sla_flag", "SLA Flag", null, ReportValueFormat.TEXT, "$", null, "CENTER", 9.0, true, "NONE", null, ReportAggregateType.NONE));

        List<ReportChart> charts = List.of(
                new ReportChart(
                        "ship-cost-bar",
                        "Active Freight Cost by Region",
                        "Aggregated across fulfillment.ActiveShipments",
                        ReportChartType.BAR,
                        null, null, null,
                        "destination_region", null, List.of("shipping_cost"), null,
                        ReportAggregateType.SUM,
                        "Region", "Freight Cost ($)", null,
                        680, 280, false, true, List.of("#0f766e"),
                        null, null, Map.of()));

        List<ReportGridTrack> gridCols = List.of(
                new ReportGridTrack("Tracking #", 15.0, "PERCENT", null, null, true),
                new ReportGridTrack("Order #", 13.0, "PERCENT", null, null, true),
                new ReportGridTrack("Carrier", 20.0, "PERCENT", null, null, true),
                new ReportGridTrack("Weight (kg)", 11.0, "PERCENT", null, null, true),
                new ReportGridTrack("Freight Cost", 12.0, "PERCENT", null, null, true),
                new ReportGridTrack("Status", 14.0, "PERCENT", null, null, true),
                new ReportGridTrack("SLA Flag", 15.0, "PERCENT", null, null, true));
        ReportGridTrack autoRow = ReportGridTrack.defaultRow();

        ReportGridBand reportHeader = new ReportGridBand(
                "rh-dispatch", true, gridCols, List.of(autoRow, autoRow),
                List.of(
                        new ReportGridCell(0, 0, 1, 7, ReportGridCellType.LABEL, null, "{{report.title}}",
                                null, null, null, null, null, null, null, null, null, null,
                                "LEFT", "MIDDLE", 16, "BOLD", "NORMAL", "#FFFFFF", "#0F766E", "NONE", null, 10, Map.of()),
                        new ReportGridCell(1, 0, 1, 7, ReportGridCellType.LABEL, null, "{{report.subtitle}}",
                                null, null, null, null, null, null, null, null, null, null,
                                "LEFT", "MIDDLE", 9, "NORMAL", "ITALIC", "#334155", "#F0FDFA", "BOTTOM", "#0F766E", 6, Map.of())),
                null, "#0F766E", false, null, false, false, true, false, 0, 0);

        ReportGridBand pageHeader = new ReportGridBand(
                "ph-dispatch", true, gridCols, List.of(autoRow),
                List.of(
                        new ReportGridCell(0, 0, 1, 1, ReportGridCellType.LABEL, null, "Tracking #", null, null, null, null, null, null, null, null, null, null, "LEFT", "MIDDLE", 8, "BOLD", "NORMAL", "#0F172A", "#E2E8F0", "BOTTOM", "#94A3B8", 4, Map.of()),
                        new ReportGridCell(0, 1, 1, 1, ReportGridCellType.LABEL, null, "Order #", null, null, null, null, null, null, null, null, null, null, "LEFT", "MIDDLE", 8, "BOLD", "NORMAL", "#0F172A", "#E2E8F0", "BOTTOM", "#94A3B8", 4, Map.of()),
                        new ReportGridCell(0, 2, 1, 1, ReportGridCellType.LABEL, null, "Carrier", null, null, null, null, null, null, null, null, null, null, "LEFT", "MIDDLE", 8, "BOLD", "NORMAL", "#0F172A", "#E2E8F0", "BOTTOM", "#94A3B8", 4, Map.of()),
                        new ReportGridCell(0, 3, 1, 1, ReportGridCellType.LABEL, null, "Weight (kg)", null, null, null, null, null, null, null, null, null, null, "RIGHT", "MIDDLE", 8, "BOLD", "NORMAL", "#0F172A", "#E2E8F0", "BOTTOM", "#94A3B8", 4, Map.of()),
                        new ReportGridCell(0, 4, 1, 1, ReportGridCellType.LABEL, null, "Freight Cost", null, null, null, null, null, null, null, null, null, null, "RIGHT", "MIDDLE", 8, "BOLD", "NORMAL", "#0F172A", "#E2E8F0", "BOTTOM", "#94A3B8", 4, Map.of()),
                        new ReportGridCell(0, 5, 1, 1, ReportGridCellType.LABEL, null, "Status", null, null, null, null, null, null, null, null, null, null, "CENTER", "MIDDLE", 8, "BOLD", "NORMAL", "#0F172A", "#E2E8F0", "BOTTOM", "#94A3B8", 4, Map.of()),
                        new ReportGridCell(0, 6, 1, 1, ReportGridCellType.LABEL, null, "SLA Flag", null, null, null, null, null, null, null, null, null, null, "CENTER", "MIDDLE", 8, "BOLD", "NORMAL", "#0F172A", "#E2E8F0", "BOTTOM", "#94A3B8", 4, Map.of())),
                null, "#94A3B8", false, null, false, false, true, true, 0, 0);

        ReportGridBreakSection regionBreak = new ReportGridBreakSection(
                "brk-region",
                "destination_region",
                "Destination Region",
                "ASC",
                false,
                false,
                false,
                true,
                new ReportGridBand(
                        "bh-region", true, gridCols, List.of(autoRow),
                        List.of(new ReportGridCell(0, 0, 1, 7, ReportGridCellType.LABEL, null, "Region: {{value}} ({{count}} active)",
                                null, null, null, null, null, null, null, null, null, null,
                                "LEFT", "MIDDLE", 9, "BOLD", "NORMAL", "#0F766E", "#CCFBF1", "BOTTOM", "#5EEAD4", 5, Map.of())),
                        null, "#5EEAD4", false, null, false, false, true, false, 0, 0),
                new ReportGridBand(
                        "bf-region", true, gridCols, List.of(autoRow),
                        List.of(
                                new ReportGridCell(0, 0, 1, 3, ReportGridCellType.LABEL, null, "Region Subtotal", null, null, null, null, null, null, null, null, null, null, "RIGHT", "MIDDLE", 8, "SEMIBOLD", "NORMAL", "#334155", "#F8FAFC", "TOP_BOTTOM", "#CBD5E1", 4, Map.of()),
                                new ReportGridCell(0, 3, 1, 1, ReportGridCellType.AGGREGATE, null, null, "weight_kg", null, ReportAggregateType.SUM, ReportValueFormat.DECIMAL, "$", 1, null, " kg", null, null, "RIGHT", "MIDDLE", 8, "BOLD", "NORMAL", "#0F172A", "#F8FAFC", "TOP_BOTTOM", "#CBD5E1", 4, Map.of()),
                                new ReportGridCell(0, 4, 1, 1, ReportGridCellType.AGGREGATE, null, null, "shipping_cost", null, ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, null, null, "RIGHT", "MIDDLE", 8, "BOLD", "NORMAL", "#0F766E", "#F8FAFC", "TOP_BOTTOM", "#CBD5E1", 4, Map.of()),
                                new ReportGridCell(0, 5, 1, 2, ReportGridCellType.AGGREGATE, null, null, "tracking_number", null, ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, " shipments", null, null, "CENTER", "MIDDLE", 8, "SEMIBOLD", "NORMAL", "#334155", "#F8FAFC", "TOP_BOTTOM", "#CBD5E1", 4, Map.of())),
                        null, "#CBD5E1", false, null, false, false, true, false, 0, 0));

        ReportGridBand bodyBand = new ReportGridBand(
                "body-dispatch", true, gridCols, List.of(autoRow),
                List.of(
                        new ReportGridCell(0, 0, 1, 1, ReportGridCellType.FIELD, null, null, "tracking_number", null, null, ReportValueFormat.TEXT, "$", null, null, null, null, null, "LEFT", "MIDDLE", 8, "NORMAL", "NORMAL", "#0F172A", null, "INHERIT", null, 4, Map.of()),
                        new ReportGridCell(0, 1, 1, 1, ReportGridCellType.FIELD, null, null, "order_number", null, null, ReportValueFormat.TEXT, "$", null, null, null, null, null, "LEFT", "MIDDLE", 8, "NORMAL", "NORMAL", "#0F172A", null, "INHERIT", null, 4, Map.of()),
                        new ReportGridCell(0, 2, 1, 1, ReportGridCellType.FIELD, null, null, "carrier_name", null, null, ReportValueFormat.TEXT, "$", null, null, null, null, null, "LEFT", "MIDDLE", 8, "NORMAL", "NORMAL", "#0F172A", null, "INHERIT", null, 4, Map.of()),
                        new ReportGridCell(0, 3, 1, 1, ReportGridCellType.FIELD, null, null, "weight_kg", null, null, ReportValueFormat.DECIMAL, "$", 1, null, null, null, null, "RIGHT", "MIDDLE", 8, "NORMAL", "NORMAL", "#0F172A", null, "INHERIT", null, 4, Map.of()),
                        new ReportGridCell(0, 4, 1, 1, ReportGridCellType.FIELD, null, null, "shipping_cost", null, null, ReportValueFormat.CURRENCY, "$", 2, null, null, null, null, "RIGHT", "MIDDLE", 8, "NORMAL", "NORMAL", "#0F172A", null, "INHERIT", null, 4, Map.of()),
                        new ReportGridCell(0, 5, 1, 1, ReportGridCellType.FIELD, null, null, "status", null, null, ReportValueFormat.TEXT, "$", null, null, null, null, null, "CENTER", "MIDDLE", 8, "NORMAL", "NORMAL", "#0F172A", null, "INHERIT", null, 4, Map.of()),
                        new ReportGridCell(0, 6, 1, 1, ReportGridCellType.FIELD, null, null, "sla_flag", null, null, ReportValueFormat.TEXT, "$", null, null, null, null, null, "CENTER", "MIDDLE", 8, "BOLD", "NORMAL", "#B91C1C", null, "INHERIT", null, 4, Map.of())),
                null, "#E2E8F0", true, "#F8FAFC", false, false, true, false, 0, 0);

        ReportGridBand pageFooter = new ReportGridBand(
                "pf-dispatch", true, gridCols, List.of(autoRow),
                List.of(
                        new ReportGridCell(0, 0, 1, 5, ReportGridCellType.LABEL, null, "Source: H2 fulfillment.ActiveShipments · Enriched by FulfillmentReportCodeBehindPlugin",
                                null, null, null, null, null, null, null, null, null, null, "LEFT", "MIDDLE", 7, "NORMAL", "NORMAL", "#64748B", null, "TOP", "#CBD5E1", 4, Map.of()),
                        new ReportGridCell(0, 5, 1, 2, ReportGridCellType.PAGE_NUMBER, null, "Page {{page}} of {{pages}}",
                                null, null, null, null, null, null, null, null, null, null, "RIGHT", "MIDDLE", 7, "NORMAL", "NORMAL", "#64748B", null, "TOP", "#CBD5E1", 4, Map.of())),
                null, "#CBD5E1", false, null, false, false, true, true, 0, 0);

        ReportGridBand reportFooter = new ReportGridBand(
                "rf-dispatch", true, gridCols, List.of(autoRow, autoRow),
                List.of(
                        new ReportGridCell(0, 0, 1, 2, ReportGridCellType.AGGREGATE, "Active Shipments", null, "tracking_number", null, ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, null, null, "CENTER", "MIDDLE", 10, "BOLD", "NORMAL", "#0F172A", "#F0FDFA", "BOX", "#99F6E4", 6, Map.of()),
                        new ReportGridCell(0, 2, 1, 3, ReportGridCellType.AGGREGATE, "Total Weight (kg)", null, "weight_kg", null, ReportAggregateType.SUM, ReportValueFormat.DECIMAL, "$", 1, null, " kg", null, null, "CENTER", "MIDDLE", 10, "BOLD", "NORMAL", "#0F172A", "#F0FDFA", "BOX", "#99F6E4", 6, Map.of()),
                        new ReportGridCell(0, 5, 1, 2, ReportGridCellType.AGGREGATE, "Total Freight Cost", null, "shipping_cost", null, ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, null, null, "CENTER", "MIDDLE", 10, "BOLD", "NORMAL", "#0F766E", "#F0FDFA", "BOX", "#99F6E4", 6, Map.of()),
                        new ReportGridCell(1, 0, 1, 7, ReportGridCellType.CHART, null, null, null, null, null, null, null, null, null, null, "ship-cost-bar", null, "CENTER", "MIDDLE", 9, "NORMAL", "NORMAL", "#0F172A", "#FFFFFF", "NONE", null, 8, Map.of())),
                null, "#99F6E4", false, null, false, false, true, false, 0, 0);

        ReportGridLayout gridLayout = new ReportGridLayout(
                reportHeader, pageHeader, List.of(regionBreak), bodyBand, pageFooter, reportFooter, true);

        ReportSummaryBar summaryBar = new ReportSummaryBar(
                true,
                "Active Dispatch Totals",
                "BOTTOM",
                true,
                List.of(
                        new ReportSummaryMetric("dsp-cnt", "Active Shipments", "tracking_number", ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, "#0f766e"),
                        new ReportSummaryMetric("dsp-wt", "Total Weight", "weight_kg", ReportAggregateType.SUM, ReportValueFormat.DECIMAL, "$", 1, null, " kg", "#0284c7"),
                        new ReportSummaryMetric("dsp-cost", "Total Freight", "shipping_cost", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, "#7c3aed")),
                null);

        ReportCodeBehindConfig codeBehind = new ReportCodeBehindConfig(
                true,
                "FulfillmentReportCodeBehindPlugin",
                "jvm-inprocess",
                null,
                null,
                "java/src/main/java/org/reldb/datasheet/workspace/reports/logistics/fulfillment/FulfillmentReportCodeBehindPlugin.java",
                List.of("BEFORE_EXECUTE", "TRANSFORM_ROWS", "AFTER_EVALUATE"),
                Map.of());

        return new ReportDefinition(
                "fulfillment-dispatch-sheet",
                "Fulfillment Dispatch Sheet (Grid + Code-Behind)",
                "Banded grid layout over H2 ActiveShipments view enriched with SLA flags",
                "Demonstrates ReportDefinitionMode.GRID banded design, physical H2 SQL View input, and ReportCodeBehindPlugin SLA enrichment (AT_RISK vs ON_TRACK).",
                DEMO_FULFILLMENT_DATASOURCE_ID,
                "ActiveShipments",
                Map.of(),
                null,
                new ReportPageSetup("A4", "LANDSCAPE", 14.0, 14.0, 14.0, 14.0, "MODERN", "#0f766e", "SANS"),
                ReportBand.defaultHeader(),
                ReportBand.defaultFooter(),
                cols,
                List.of(),
                List.of(),
                charts,
                summaryBar,
                Map.of("category", "Fulfillment"),
                ts,
                ts,
                "Logistics/Fulfillment",
                codeBehind,
                ReportDefinitionMode.GRID,
                gridLayout);
    }

    /**
     * Seeds all editable demo plugins (Java hooks, form code-behind, REST endpoints, programmatic datasources,
     * custom types, Python hook, JS hook), their unit tests, and {@code endpoints.json} from classpath resources
     * under {@code /demo-code/} into the default datasheet's canonical {@code code/} workspace.
     */
    public static void seedDemoCodeWorkspace(CodeWorkspaceManager codeWorkspaceManager) {
        if (codeWorkspaceManager == null) {
            return;
        }
        Map<String, String> files = new LinkedHashMap<>();
        for (String relPath : DEMO_CODE_RESOURCE_PATHS) {
            String resourcePath = "/demo-code/" + relPath;
            try (var in = DemoBootstrapper.class.getResourceAsStream(resourcePath)) {
                if (in == null) {
                    throw new IllegalStateException("Missing demo-code classpath resource: " + resourcePath);
                }
                files.put(relPath, new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception e) {
                throw new IllegalStateException("Failed reading demo-code resource " + resourcePath + ": " + e.getMessage(), e);
            }
        }
        codeWorkspaceManager.seedFilesIfMissingAndCommitInitial(
                files, "Initial demo code workspace: plugins, unit tests, and REST endpoints.json");
    }
}
