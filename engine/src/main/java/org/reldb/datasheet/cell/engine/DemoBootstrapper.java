package org.reldb.datasheet.cell.engine;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.cell.engine.derived.DerivedDefinitionMode;
import org.reldb.datasheet.cell.engine.derived.DerivedDefinitionTranslator;
import org.reldb.datasheet.cell.engine.derived.DerivedQbeSpec;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceRequest;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceService;
import org.reldb.datasheet.cell.engine.resource.ExternalDsCatalog;
import org.reldb.datasheet.cell.engine.resource.ExternalDsConfig;
import org.reldb.datasheet.cell.engine.rest.RestActionMapping;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceCatalog;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceConfig;
import org.reldb.datasheet.cell.engine.rest.RestQueryParamSpec;
import org.reldb.datasheet.cell.engine.rest.RestResourceMapping;
import org.reldb.datasheet.cell.engine.type.CustomDatasheetTypeConfig;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
import org.reldb.datasheet.cell.sdk.CellUri;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Seeds the multi-datasource default Datasheet vertical slice covering every datasource type:
 * <ul>
 *     <li>SQL ({@code inventory} with 6 FK-linked tables and {@code finance} with 3 FK-linked tables).</li>
 *     <li>Git-as-a-Database ({@code git:cell-logic} and {@code git:ops-policies}).</li>
 *     <li>Hosted REST endpoints + {@link PluginHook} ({@code PriceGuardPlugin} on {@code Inventory.price}).</li>
 *     <li>Programmatic datasources ({@code prog:fx-rates} [RO USD], {@code prog:fx-rates-eur} [RO EUR], and {@code prog:work-notes} [RW]).</li>
 *     <li>External REST datasources ({@code rest:inventory-api} [RW] and {@code rest:cell-directory} [RO]).</li>
 *     <li>Exposed {@code ds://} resources and linked {@code ds://} datasources ({@code ds:shared-finance}, {@code ds:shared-notes}).</li>
 *     <li>Derived Views across SQL, Graph, QBE, live, materialized, and SQL+Programmatic joins.</li>
 * </ul>
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DemoBootstrapper {

    public static final String DEMO_DATASOURCE_ID = "inventory";
    public static final String DEMO_FINANCE_DATASOURCE_ID = "finance";
    public static final String DEMO_TABLE_NAME = "Inventory";
    public static final String DEMO_REPO_NAME = "cell-logic";
    public static final String DEMO_POLICIES_REPO_NAME = "ops-policies";

    public record BootstrapContext(
            Path datasheetDataDir,
            String cellId,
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
    }

    private static final String PRICE_GUARD_SOURCE = """
            package org.reldb.datasheet.plugins;

            import org.reldb.datasheet.cell.sdk.ActionResponse;
            import org.reldb.datasheet.cell.sdk.CellContext;
            import org.reldb.datasheet.cell.sdk.CellPlugin;
            import org.reldb.datasheet.cell.sdk.TriggerEvent;

            public class PriceGuardPlugin implements CellPlugin {
                private CellContext ctx;

                @Override
                public String getName() {
                    return "PriceGuardPlugin";
                }

                @Override
                public void onAttach(CellContext context) {
                    this.ctx = context;
                }

                @Override
                public ActionResponse handleTrigger(TriggerEvent event) {
                    if ("Price".equalsIgnoreCase(event.getColumnName())) {
                        if (event.getNewValue() == null || event.getNewValue().isNull()
                                || event.getOldValue() == null || event.getOldValue().isNull()) {
                            return ActionResponse.approve();
                        }
                        double oldPrice = event.getOldValue().asDouble();
                        double newPrice = event.getNewValue().asDouble();
                        if (oldPrice > 0 && newPrice > oldPrice * 1.20) {
                            return ActionResponse.reject("Price increase exceeds 20% limit.");
                        }
                    }
                    return ActionResponse.approve();
                }
            }
            """;

    private static final String DEMO_ENDPOINTS_MANIFEST = """
            {
              "endpoints": [
                {
                  "endpointId": "ep-get-quote",
                  "method": "GET",
                  "pathTemplate": "/quotes/:sku",
                  "handlerKind": "PLUGIN",
                  "pluginName": "InventoryQuotePlugin",
                  "datasourceId": "inventory",
                  "defaultParams": { "qty": "1", "discount": "0" },
                  "description": "Compute itemized quote for a SKU using InventoryQuotePlugin"
                },
                {
                  "endpointId": "ep-patch-quote-price",
                  "method": "PATCH",
                  "pathTemplate": "/quotes/:sku/price",
                  "handlerKind": "PLUGIN",
                  "pluginName": "InventoryQuotePlugin",
                  "datasourceId": "inventory",
                  "description": "Update SKU price through hook-guarded CellContext.updateRow",
                  "requestSchema": {
                    "type": "object",
                    "required": ["price"],
                    "properties": {
                      "price": { "type": "number" }
                    }
                  }
                },
                {
                  "endpointId": "ep-low-stock",
                  "method": "GET",
                  "pathTemplate": "/inventory/low-stock",
                  "handlerKind": "SQL",
                  "datasourceId": "inventory",
                  "sqlTemplate": "SELECT id, sku, name, category, price, stock, status FROM Inventory WHERE stock <= :threshold ORDER BY stock ASC",
                  "defaultParams": { "threshold": 50 },
                  "description": "Declarative SQL endpoint returning items with stock <= :threshold"
                },
                {
                  "endpointId": "ep-inventory-list",
                  "method": "GET",
                  "pathTemplate": "/inventory/items",
                  "handlerKind": "TABLE_RESOURCE",
                  "datasourceId": "inventory",
                  "tableName": "Inventory",
                  "description": "List Inventory rows as a REST collection"
                },
                {
                  "endpointId": "ep-inventory-get",
                  "method": "GET",
                  "pathTemplate": "/inventory/items/:id",
                  "handlerKind": "TABLE_RESOURCE",
                  "datasourceId": "inventory",
                  "tableName": "Inventory",
                  "description": "Fetch a single Inventory row by primary key"
                },
                {
                  "endpointId": "ep-inventory-create",
                  "method": "POST",
                  "pathTemplate": "/inventory/items",
                  "handlerKind": "TABLE_RESOURCE",
                  "datasourceId": "inventory",
                  "tableName": "Inventory",
                  "description": "Create an Inventory item through hook-guarded INSERT"
                },
                {
                  "endpointId": "ep-inventory-put",
                  "method": "PUT",
                  "pathTemplate": "/inventory/items/:id",
                  "handlerKind": "TABLE_RESOURCE",
                  "datasourceId": "inventory",
                  "tableName": "Inventory",
                  "description": "Update an Inventory item through hook-guarded PUT"
                },
                {
                  "endpointId": "ep-inventory-delete",
                  "method": "DELETE",
                  "pathTemplate": "/inventory/items/:id",
                  "handlerKind": "TABLE_RESOURCE",
                  "datasourceId": "inventory",
                  "tableName": "Inventory",
                  "description": "Delete an Inventory item through hook-guarded DELETE"
                }
              ]
            }
            """;

    public static void bootstrap(
            Path datasheetDataDir,
            DatasourceCatalog catalog,
            JdbcDataService dataService,
            GitRepositoryManager gitManager,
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

        // 2. Seed Git-as-a-Database logic repository inside this datasheet's data directory
        Path repoDir = normalizedDir.resolve("repos").resolve(DEMO_REPO_NAME);
        gitManager.registerOrInitRepo(DEMO_REPO_NAME, repoDir);
        String commitHash = gitManager.getHeadCommitHash(DEMO_REPO_NAME).orElse(null);
        if (commitHash == null) {
            Map<String, String> initialFiles = new LinkedHashMap<>();
            initialFiles.put("plugins/PriceGuardPlugin.java", PRICE_GUARD_SOURCE);
            initialFiles.put(GitEndpointManifestLoader.DEFAULT_MANIFEST_PATH, DEMO_ENDPOINTS_MANIFEST);
            commitHash = gitManager.upsertFilesAndCommit(
                    DEMO_REPO_NAME,
                    initialFiles,
                    "Initial commit: add PriceGuardPlugin and REST endpoints.json manifest",
                    "Datasheet System",
                    "system@datasheet.local");
        }

        // 3. Attach PriceGuardPlugin hook to Inventory.price pinned to the Git commit hash
        hookRegistry.register(new PluginHook(
                "hook-price-guard",
                DEMO_DATASOURCE_ID,
                DEMO_TABLE_NAME,
                "price",
                "PriceGuardPlugin",
                "org.reldb.datasheet.plugins.PriceGuardPlugin",
                DEMO_REPO_NAME,
                commitHash,
                runtimeMode));

        // 4. Load hosted REST endpoints from Git manifest
        if (manifestLoader != null) {
            manifestLoader.loadAllRepos();
        }

        // 5. Seed example programmatic datasources (both read-only and update-able)
        if (programmaticCatalog != null) {
            seedProgrammaticDatasources(programmaticCatalog, runtimeMode);
        }

        log.info("Demo vertical slice ready: datasource='{}' (Inventory, Locations, Suppliers, StockLevels, Orders, OrderItems), gitRepo='{}' @ {}",
                DEMO_DATASOURCE_ID, DEMO_REPO_NAME, commitHash.substring(0, 8));
    }

    public static void bootstrap(BootstrapContext ctx) throws Exception {
        bootstrap(
                ctx.datasheetDataDir(),
                ctx.catalog(),
                ctx.dataService(),
                ctx.gitManager(),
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
        v1Files.put("plugins/promo_guard.py", """
                class PromoDiscountGuard:
                    def get_name(self):
                        return "PromoDiscountGuard"

                    def handle_trigger(self, event):
                        return {"verdict": "APPROVED"}
                """);
        v1Files.put("plugins/sku_badge.js", """
                class SkuBadgeRule {
                    getName() { return "SkuBadgeRule"; }
                    handleTrigger() { return { verdict: "APPROVED" }; }
                }
                module.exports = { SkuBadgeRule };
                """);
        gitManager.upsertFilesAndCommit(
                DEMO_POLICIES_REPO_NAME,
                v1Files,
                "Initial commit: add operational reorder policy and polyglot rule templates",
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
                                    new RestQueryParamSpec("qty", "2", "Requested unit quantity", false),
                                    new RestQueryParamSpec("discount", "0.05", "Fractional discount rate", false)),
                            null),
                    new RestActionMapping(
                            "adjustSkuPrice",
                            "PATCH",
                            "/quotes/{sku}/price",
                            "Update unit price through hook-guarded PriceGuardPlugin endpoint",
                            List.of(),
                            Map.of("price", 48.00)));
            restCatalog.register(new RestDatasourceConfig(
                    "inventory-api",
                    "${DATASHEET_SELF_URL:http://127.0.0.1:8080}/endpoints",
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

        if (!restCatalog.contains("cell-directory")) {
            restCatalog.register(new RestDatasourceConfig(
                    "cell-directory",
                    "${DATASHEET_SELF_URL:http://127.0.0.1:8080}/api/v1",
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
                            "Fetch live OpenAPI 3.1.0 document for this Cell",
                            List.of(),
                            null)),
                    true));
        }
    }

    private static void seedExposedAndLinkedDs(BootstrapContext ctx) throws Exception {
        String cellId = (ctx.cellId() == null || ctx.cellId().isBlank()) ? "local-cell" : ctx.cellId();
        ExposedResourceService exposed = ctx.exposedResourceService();
        if (exposed != null) {
            // Keep inventory unexposed by default so inventory UI workflows keep direct SQL sharing semantics,
            // while exposing finance and programmatic prog:work-notes as ready-to-use ds:// feeds.
            if (exposed.listAll().stream().noneMatch(r -> "finance-feed".equalsIgnoreCase(r.resourceName()))) {
                exposed.expose(cellId, new ExposedResourceRequest(
                        "finance-feed",
                        DEMO_FINANCE_DATASOURCE_ID,
                        "Read-only shared feed of CostCenters, Budgets, and Invoices",
                        List.of("CostCenters", "Budgets", "Invoices"),
                        true,
                        true,
                        true));
            }
            if (exposed.listAll().stream().noneMatch(r -> "work-notes-feed".equalsIgnoreCase(r.resourceName()))) {
                exposed.expose(cellId, new ExposedResourceRequest(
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
                        CellUri.forResource(cellId, "finance-feed").toString(),
                        cellId,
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
                        CellUri.forResource(cellId, "work-notes-feed").toString(),
                        cellId,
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

    @SuppressWarnings("resource") // DerivedDataService lifecycle is managed by CellEngineServer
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
                    null), true);
        }

        if (!derivedCatalog.contains("orders-pipeline")) {
            DerivedDefinitionTranslator.SchemaResolver schemaResolver = (ds, tbl) -> switch (tbl) {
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
                    null), false);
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
                    qbeSpec), true);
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
                    null), true);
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
}
