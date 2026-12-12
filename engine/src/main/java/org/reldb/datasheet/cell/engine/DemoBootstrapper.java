package org.reldb.datasheet.cell.engine;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Seeds the prototype vertical slice described in the Datasheet architecture discussion:
 * <ul>
 *     <li>A local SQLite datasource ({@code demo-sqlite}) with an {@code Inventory} table.</li>
 *     <li>A local Git logic repository ({@code cell-logic}) containing {@code PriceGuardPlugin.java}
 *         and a versioned {@code endpoints.json} REST manifest.</li>
 *     <li>An active {@link PluginHook} pinning {@code PriceGuardPlugin} to {@code Inventory.price}.</li>
 * </ul>
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DemoBootstrapper {

    public static final String DEMO_DATASOURCE_ID = "demo-sqlite";
    public static final String DEMO_TABLE_NAME = "Inventory";
    public static final String DEMO_REPO_NAME = "cell-logic";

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
                  "datasourceId": "demo-sqlite",
                  "defaultParams": { "qty": "1", "discount": "0" },
                  "description": "Compute itemized quote for a SKU using InventoryQuotePlugin"
                },
                {
                  "endpointId": "ep-patch-quote-price",
                  "method": "PATCH",
                  "pathTemplate": "/quotes/:sku/price",
                  "handlerKind": "PLUGIN",
                  "pluginName": "InventoryQuotePlugin",
                  "datasourceId": "demo-sqlite",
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
                  "datasourceId": "demo-sqlite",
                  "sqlTemplate": "SELECT id, sku, name, category, price, stock, status FROM Inventory WHERE stock <= :threshold ORDER BY stock ASC",
                  "defaultParams": { "threshold": 50 },
                  "description": "Declarative SQL endpoint returning items with stock <= :threshold"
                },
                {
                  "endpointId": "ep-inventory-list",
                  "method": "GET",
                  "pathTemplate": "/inventory/items",
                  "handlerKind": "TABLE_RESOURCE",
                  "datasourceId": "demo-sqlite",
                  "tableName": "Inventory",
                  "description": "List Inventory rows as a REST collection"
                },
                {
                  "endpointId": "ep-inventory-get",
                  "method": "GET",
                  "pathTemplate": "/inventory/items/:id",
                  "handlerKind": "TABLE_RESOURCE",
                  "datasourceId": "demo-sqlite",
                  "tableName": "Inventory",
                  "description": "Fetch a single Inventory row by primary key"
                },
                {
                  "endpointId": "ep-inventory-create",
                  "method": "POST",
                  "pathTemplate": "/inventory/items",
                  "handlerKind": "TABLE_RESOURCE",
                  "datasourceId": "demo-sqlite",
                  "tableName": "Inventory",
                  "description": "Create an Inventory item through hook-guarded INSERT"
                },
                {
                  "endpointId": "ep-inventory-put",
                  "method": "PUT",
                  "pathTemplate": "/inventory/items/:id",
                  "handlerKind": "TABLE_RESOURCE",
                  "datasourceId": "demo-sqlite",
                  "tableName": "Inventory",
                  "description": "Update an Inventory item through hook-guarded PUT"
                },
                {
                  "endpointId": "ep-inventory-delete",
                  "method": "DELETE",
                  "pathTemplate": "/inventory/items/:id",
                  "handlerKind": "TABLE_RESOURCE",
                  "datasourceId": "demo-sqlite",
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
            String runtimeMode) throws Exception {
        Path normalizedDir = datasheetDataDir.toAbsolutePath().normalize();
        Files.createDirectories(normalizedDir);

        // 1. Seed SQLite Inventory database inside this datasheet's data directory
        Path dbFile = normalizedDir.resolve("db").resolve("inventory.db");
        Files.createDirectories(dbFile.getParent());
        catalog.register(DatasourceConfig.sqlite(DEMO_DATASOURCE_ID, "db/inventory.db"));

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

        var countResult = dataService.executeQuery(DEMO_DATASOURCE_ID, "SELECT COUNT(*) AS cnt FROM Inventory");
        long existingCount = countResult.getValue(0, "cnt").asLong();
        if (existingCount == 0) {
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Inventory (sku, name, category, price, stock, status) VALUES (?, ?, ?, ?, ?, ?)",
                    "SKU-1001", "Precision Caliper", "Hardware", 45.00, 120, "Active");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Inventory (sku, name, category, price, stock, status) VALUES (?, ?, ?, ?, ?, ?)",
                    "SKU-1002", "Thermal Sensor Array", "Electronics", 120.00, 48, "Active");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Inventory (sku, name, category, price, stock, status) VALUES (?, ?, ?, ?, ?, ?)",
                    "SKU-1003", "Carbon Fiber Enclosure", "Chassis", 250.00, 15, "Active");
            dataService.executeUpdate(DEMO_DATASOURCE_ID,
                    "INSERT INTO Inventory (sku, name, category, price, stock, status) VALUES (?, ?, ?, ?, ?, ?)",
                    "SKU-1004", "Industrial Relay Pack", "Electronics", 80.00, 210, "Review");
            log.info("Seeded sample Inventory rows in {}", dbFile);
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

        log.info("Demo vertical slice ready: datasource='{}', table='{}', gitRepo='{}' @ {}",
                DEMO_DATASOURCE_ID, DEMO_TABLE_NAME, DEMO_REPO_NAME, commitHash.substring(0, 8));
    }
}
