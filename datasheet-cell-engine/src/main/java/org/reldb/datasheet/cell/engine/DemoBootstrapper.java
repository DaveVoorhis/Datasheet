package org.reldb.datasheet.cell.engine;

import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Seeds the prototype vertical slice described in the Datasheet architecture discussion:
 * <ul>
 *     <li>A local SQLite datasource ({@code demo-sqlite}) with an {@code Inventory} table.</li>
 *     <li>A local Git logic repository ({@code cell-logic}) containing {@code PriceGuardPlugin.java}.</li>
 *     <li>An active {@link PluginHook} pinning {@code PriceGuardPlugin} to {@code Inventory.Price}.</li>
 * </ul>
 */
public final class DemoBootstrapper {

    private static final Logger log = LoggerFactory.getLogger(DemoBootstrapper.class);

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
                public void onAttach(CellContext context) {
                    this.ctx = context;
                }

                @Override
                public ActionResponse handleTrigger(TriggerEvent event) {
                    if ("Price".equalsIgnoreCase(event.getColumnName())) {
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

    private DemoBootstrapper() {
    }

    public static void bootstrap(
            Path dataDir,
            DatasourceCatalog catalog,
            JdbcDataService dataService,
            GitRepositoryManager gitManager,
            HookRegistry hookRegistry,
            String runtimeMode) throws Exception {
        Files.createDirectories(dataDir);

        // 1. Seed SQLite Inventory database
        Path dbFile = dataDir.resolve("inventory.db");
        catalog.register(DatasourceConfig.sqlite(DEMO_DATASOURCE_ID, dbFile.toAbsolutePath().toString()));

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

        // 2. Seed Git-as-a-Database logic repository
        Path repoDir = dataDir.resolve("repos").resolve(DEMO_REPO_NAME);
        gitManager.registerOrInitRepo(DEMO_REPO_NAME, repoDir);
        String commitHash = gitManager.getHeadCommitHash(DEMO_REPO_NAME).orElse(null);
        if (commitHash == null) {
            commitHash = gitManager.upsertFileAndCommit(
                    DEMO_REPO_NAME,
                    "plugins/PriceGuardPlugin.java",
                    PRICE_GUARD_SOURCE,
                    "Initial commit: add PriceGuardPlugin (20% price hike guard)",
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

        log.info("Demo vertical slice ready: datasource='{}', table='{}', gitRepo='{}' @ {}",
                DEMO_DATASOURCE_ID, DEMO_TABLE_NAME, DEMO_REPO_NAME, commitHash.substring(0, 8));
    }
}
