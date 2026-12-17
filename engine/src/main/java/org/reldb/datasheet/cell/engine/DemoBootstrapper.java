package org.reldb.datasheet.cell.engine;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.app.ApplicationDefinition;
import org.reldb.datasheet.cell.engine.app.ApplicationIconSupport;
import org.reldb.datasheet.cell.engine.app.ApplicationRelease;
import org.reldb.datasheet.cell.engine.app.ApplicationService;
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
import org.reldb.datasheet.cell.engine.form.FormCell;
import org.reldb.datasheet.cell.engine.form.FormCodeBehindConfig;
import org.reldb.datasheet.cell.engine.form.FormColumn;
import org.reldb.datasheet.cell.engine.form.FormDefinition;
import org.reldb.datasheet.cell.engine.form.FormFieldLookup;
import org.reldb.datasheet.cell.engine.form.FormRow;
import org.reldb.datasheet.cell.engine.form.FormService;
import org.reldb.datasheet.cell.engine.form.FormWidget;
import org.reldb.datasheet.cell.engine.form.FormWidgetOption;
import org.reldb.datasheet.cell.engine.form.FormWidgetType;
import org.reldb.datasheet.cell.engine.form.FormWidgetValidation;
import org.reldb.datasheet.cell.engine.form.FormWriteTarget;
import org.reldb.datasheet.cell.engine.form.SubformRef;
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
 *     <li>Derived Views across SQL, Graph, QBE, live, materialized, parameterized, and SQL+Programmatic joins.</li>
 *     <li>Predefined Forms across master-detail (inbound FK, outbound FK, cross-DB attribute mapping, and predicate expressions), code-behind, parametric View write targets, programmatic datasources, read-only cards, and unbound calculators.</li>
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

        if (!derivedCatalog.contains("inventory-stock-search")) {
            ctx.derivedDataService().createOrUpdate(new DerivedDatasourceConfig(
                    "inventory-stock-search",
                    DerivedDatasourceConfig.DerivationKind.SQL_QUERY,
                    DEMO_DATASOURCE_ID,
                    List.of(),
                    "SELECT id, sku, name, category, price, stock, status FROM Inventory WHERE stock >= :min_stock ORDER BY id ASC",
                    "id",
                    false,
                    false,
                    true,
                    "Parameterized live SQL View filtering Inventory by minimum stock level",
                    DerivedDefinitionMode.SQL,
                    null,
                    null,
                    List.of(new DerivedDatasourceConfig.ViewParameter(
                            "min_stock", DatasheetType.INTEGER, "Min Stock", "Minimum units in stock", true, "20"))),
                    false);
        }
    }

    /**
     * Seeds a curated set of demo Forms covering reusable subforms, master-detail linking modes
     * (inbound FK, outbound FK, cross-database attribute mapping, and predicate expression),
     * code-behind event handlers, parameterized View write targets, programmatic datasources,
     * read-only inspection cards, and unbound calculated forms.
     */
    public static void seedDemoForms(FormService formService, String runtimeMode) {
        if (formService == null) {
            return;
        }
        String effectiveRuntime = (runtimeMode == null || runtimeMode.isBlank()) ? "jvm-inprocess" : runtimeMode;
        FormFieldLookup staticCategoryLookup = new FormFieldLookup(
                "STATIC", true, null, null, null, List.of(), null, null, null, null,
                List.of(
                        new org.reldb.datasheet.cell.sdk.LookupOption("Hardware", "Hardware"),
                        new org.reldb.datasheet.cell.sdk.LookupOption("Electronics", "Electronics"),
                        new org.reldb.datasheet.cell.sdk.LookupOption("Chassis", "Chassis"),
                        new org.reldb.datasheet.cell.sdk.LookupOption("Optics", "Optics")));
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
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, required(FormWidget.textInput("invoice_number", "Invoice #"))),
                        FormCell.widget(0, 1, required(FormWidget.textInput("order_number", "Order #"))),
                        FormCell.widget(1, 0, required(FormWidget.textInput("supplier_code", "Supplier Code"))),
                        FormCell.widget(1, 1, required(FormWidget.numberInput("amount_usd", "Amount (USD)"))),
                        FormCell.widget(2, 0, FormWidget.select("currency", "Currency", List.of(
                                FormWidgetOption.of("USD"),
                                FormWidgetOption.of("EUR"),
                                FormWidgetOption.of("GBP"),
                                FormWidgetOption.of("JPY")))),
                        FormCell.widget(2, 1, FormWidget.checkbox("paid", "Paid"))),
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
                                Map.of("endpointPath", "/endpoints/quotes/{{sku}}")))),
                Map.of("recordLabelTemplate", "{{sku}} — {{name}}"),
                Map.of(),
                List.of(),
                new FormCodeBehindConfig(
                        true,
                        "InventoryFormCodeBehindPlugin",
                        effectiveRuntime,
                        null,
                        null,
                        null,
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
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, readOnly(FormWidget.textInput("sku", "SKU"))),
                        FormCell.widget(0, 1, required(FormWidget.textInput("name", "Item Name"))),
                        FormCell.widget(1, 0, FormWidget.textInput("category", "Category")),
                        FormCell.widget(1, 1, FormWidget.select("status", "Status", List.of(
                                FormWidgetOption.of("Active"),
                                FormWidgetOption.of("Review"),
                                FormWidgetOption.of("Discontinued")))),
                        FormCell.widget(2, 0, withValidation(
                                required(FormWidget.numberInput("price", "Unit Price")),
                                minNumberValidation(0.0, "Price must be >= 0"))),
                        FormCell.widget(2, 1, withValidation(
                                required(FormWidget.numberInput("stock", "Stock")),
                                minNumberValidation(0.0, "Stock must be >= 0"))),
                        FormCell.widget(3, 0, 1, 2, withProps(
                                FormWidget.computed("On-Hand Value", "price * stock"),
                                Map.of("format", "currency")))),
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
                                Map.of("endpointPath", "/endpoints/quotes/{{sku}}?qty={{qty}}&discount={{discount}}"))),
                        FormCell.widget(3, 1, FormWidget.button("Reset", "RESET"))),
                Map.of()));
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
                        "Form-only operational console for Orders, Inventory, Stock Search, Work Notes, and Quick Quotes",
                        "1.0.0",
                        "manual",
                        List.of(new ApplicationRelease(
                                "1.0.0", "2026-01-15T09:00:00Z",
                                "Initial multi-form operations portal release", "release", null)),
                        "order-entry-master-detail",
                        List.of(
                                "order-entry-master-detail",
                                "inventory-manager-cb",
                                "stock-search-view-form",
                                "work-notes-form",
                                "quick-quote-calculator"),
                        true,
                        false,
                        new ApplicationIconSupport.IconSpec("badge", "rounded", "boxes", "OP", "#2563EB", "#06B6D4", null)),
                demoApplication(
                        "finance-console",
                        "Finance Console",
                        "Form-only console for Cost Center Budgets and Order Predicate Review",
                        "1.0.0",
                        "manual",
                        List.of(new ApplicationRelease(
                                "1.0.0", "2026-01-20T11:00:00Z",
                                "Initial finance budgets and order predicate review console", "release", null)),
                        "cost-center-budgets",
                        List.of(
                                "cost-center-budgets",
                                "order-predicate-review"),
                        true,
                        false,
                        new ApplicationIconSupport.IconSpec("badge", "rounded", "chart", "FC", "#059669", "#14B8A6", null)),
                demoApplication(
                        "warehouse-kiosk",
                        "Warehouse Stock Kiosk",
                        "Read-only floor kiosk for parametric stock lookup, inventory metrics, and warehouse hub cards",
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
                        List.of(
                                "stock-search-view-form",
                                "inventory-manager-cb",
                                "location-detail-subform"),
                        true,
                        true,
                        new ApplicationIconSupport.IconSpec("glyph", "circle", "gauge", "WK", "#0284C7", "#38BDF8", null)),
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
                        List.of("quick-quote-calculator"),
                        false,
                        false,
                        new ApplicationIconSupport.IconSpec("glyph", "rounded", "calculator", "QQ", "#7C3AED", "#EC4899", null)),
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
                        List.of(
                                "work-notes-form",
                                "order-entry-master-detail"),
                        true,
                        false,
                        new ApplicationIconSupport.IconSpec("monogram", "square", "clipboard", "WN", "#D97706", "#F59E0B", null)));

        int added = 0;
        for (ApplicationDefinition app : demoApps) {
            if (saveAppIfMissing(applicationService, app)) {
                added++;
            }
        }
        return added;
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
            boolean showNavigation,
            boolean readOnly,
            ApplicationIconSupport.IconSpec iconSpec) {
        String iconUri = ApplicationIconSupport.generateIcon(id, name, description, iconSpec).dataUri();
        return new ApplicationDefinition(
                id,
                name,
                description,
                version,
                homeFormId,
                formIds,
                showNavigation,
                readOnly,
                Map.of(),
                iconUri,
                versionBumpMode,
                version,
                releases,
                null,
                null);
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
            formService.saveForm(form);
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

    private static FormWidget withProps(FormWidget w, Map<String, Object> extraProps) {
        Map<String, Object> merged = new LinkedHashMap<>(w.properties());
        if (extraProps != null) {
            merged.putAll(extraProps);
        }
        return w.withPropertiesAndLookup(merged, w.lookup());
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
