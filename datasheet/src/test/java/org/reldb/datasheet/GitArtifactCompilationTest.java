package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;

import java.io.File;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

/**
 * Integration tests for Milestone 1: Dynamic Git commit artifact compilation,
 * commit-hash pinned URLClassLoader execution, and worker artifact distribution.
 */
class GitArtifactCompilationTest {

    private static final String GUARD_SOURCE_TEMPLATE = """
            package org.reldb.datasheet.dynamic;

            import org.reldb.datasheet.sdk.ActionResponse;
            import org.reldb.datasheet.sdk.SiteContext;
            import org.reldb.datasheet.sdk.SitePlugin;
            import org.reldb.datasheet.sdk.TriggerEvent;

            public class CustomMarginGuard implements SitePlugin {
                @Override
                public String getName() {
                    return "CustomMarginGuard";
                }

                @Override
                public void onAttach(SiteContext context) {
                }

                @Override
                public ActionResponse handleTrigger(TriggerEvent event) {
                    if (event.getNewValue() != null && !event.getNewValue().isNull()
                            && event.getNewValue().asDouble() < %d) {
                        return ActionResponse.reject("%s");
                    }
                    return ActionResponse.approve();
                }
            }
            """;

    private static final String WORKER_ENDPOINT_SOURCE = """
            package org.reldb.datasheet.dynamic;

            import org.reldb.datasheet.sdk.ActionResponse;
            import org.reldb.datasheet.sdk.SiteContext;
            import org.reldb.datasheet.sdk.EndpointRequest;
            import org.reldb.datasheet.sdk.EndpointResponse;
            import org.reldb.datasheet.sdk.QueryResult;
            import org.reldb.datasheet.sdk.RestEndpointPlugin;
            import org.reldb.datasheet.sdk.TriggerEvent;

            import java.util.LinkedHashMap;
            import java.util.Map;

            public class WorkerGitQuotePlugin implements RestEndpointPlugin {
                private SiteContext context;

                @Override
                public String getName() {
                    return "WorkerGitQuotePlugin";
                }

                @Override
                public void onAttach(SiteContext context) {
                    this.context = context;
                }

                @Override
                public ActionResponse handleTrigger(TriggerEvent event) {
                    return ActionResponse.approve();
                }

                @Override
                public EndpointResponse handleRequest(EndpointRequest request) {
                    QueryResult qr = context.executeQuery("SELECT COUNT(*) AS cnt FROM Inventory");
                    Object count = qr.getRows().isEmpty() ? 0 : qr.getRows().get(0).get("cnt");
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("plugin", "WorkerGitQuotePlugin");
                    body.put("siteId", context.getSiteId());
                    body.put("inventoryCount", count);
                    return EndpointResponse.ok(body);
                }
            }
            """;

    @Test
    void compilesTwoGitCommitsOfJavaPluginAndIsolatesByCommitHash(@TempDir Path tempDir) throws Exception {
        SiteConfig config = new SiteConfig("git-art-cell", "127.0.0.1", 0, tempDir, true, null);
        try (SiteEngineServer server = new SiteEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Commit v1: reject values < 100
            HttpResponse<String> c1 = putJson(http,
                    baseUrl + "/datasheets/default/api/v1/logic/repos/code/files/plugins/CustomMarginGuard.java",
                    Map.of(
                            "content", String.format(GUARD_SOURCE_TEMPLATE, 100, "v1 min 100"),
                            "message", "CustomMarginGuard v1"));
            assertEquals(200, c1.statusCode(), c1.body());
            String commitV1 = JsonSupport.MAPPER.readTree(c1.body()).get("commitHash").asText();

            // Commit v2: reject values < 50
            HttpResponse<String> c2 = putJson(http,
                    baseUrl + "/datasheets/default/api/v1/logic/repos/code/files/plugins/CustomMarginGuard.java",
                    Map.of(
                            "content", String.format(GUARD_SOURCE_TEMPLATE, 50, "v2 min 50"),
                            "message", "CustomMarginGuard v2"));
            assertEquals(200, c2.statusCode(), c2.body());
            String commitV2 = JsonSupport.MAPPER.readTree(c2.body()).get("commitHash").asText();
            assertNotEquals(commitV1, commitV2);

            // Explicitly build both artifacts
            HttpResponse<String> b1 = postJson(http, baseUrl + "/datasheets/default/api/v1/logic/artifacts/build",
                    Map.of("gitRepo", "code", "commitHash", commitV1, "runtime", "jvm-inprocess"));
            assertEquals(200, b1.statusCode(), b1.body());
            JsonNode b1Json = JsonSupport.MAPPER.readTree(b1.body());
            assertEquals("BUILT", b1Json.get("status").asText());
            assertEquals("git-compiled", b1Json.get("artifact").get("sourceKind").asText());
            assertTrue(b1Json.get("artifact").get("pluginNames").toString().contains("CustomMarginGuard"));

            HttpResponse<String> b2 = postJson(http, baseUrl + "/datasheets/default/api/v1/logic/artifacts/build",
                    Map.of("gitRepo", "code", "commitHash", commitV2, "runtime", "jvm-inprocess"));
            assertEquals(200, b2.statusCode(), b2.body());

            // Invoke exact same plugin name pinned to commitV1 vs commitV2 concurrently
            Map<String, Object> invokeV1Body = Map.of(
                    "gitRepo", "code",
                    "gitCommitHash", commitV1,
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columnName", "price",
                    "eventType", "INSERT",
                    "newValue", 75);
            HttpResponse<String> r1 = postJson(http, baseUrl + "/datasheets/default/api/v1/logic/invoke/CustomMarginGuard", invokeV1Body);
            assertEquals(200, r1.statusCode(), r1.body());
            JsonNode j1 = JsonSupport.MAPPER.readTree(r1.body());
            assertEquals("REJECTED", j1.get("status").asText());
            assertEquals("v1 min 100", j1.get("reason").asText());

            Map<String, Object> invokeV2Body = Map.of(
                    "gitRepo", "code",
                    "gitCommitHash", commitV2,
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columnName", "price",
                    "eventType", "INSERT",
                    "newValue", 75);
            HttpResponse<String> r2 = postJson(http, baseUrl + "/datasheets/default/api/v1/logic/invoke/CustomMarginGuard", invokeV2Body);
            assertEquals(200, r2.statusCode(), r2.body());
            JsonNode j2 = JsonSupport.MAPPER.readTree(r2.body());
            assertEquals("APPROVED", j2.get("status").asText());

            // Register a Table Hook pinned to commitV1 -> blocks price=75 insert (422)
            HttpResponse<String> hookV1Res = postJson(http, baseUrl + "/datasheets/default/api/v1/logic/hooks", Map.of(
                    "hookId", "hook-margin-v1",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columnName", "price",
                    "pluginName", "CustomMarginGuard",
                    "gitRepo", "code",
                    "gitCommitHash", commitV1,
                    "runtime", "jvm-inprocess"));
            assertEquals(201, hookV1Res.statusCode(), hookV1Res.body());

            HttpResponse<String> blockedInsert = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows",
                    Map.of("sku", "SKU-901", "name", "Mid Sensor", "category", "Hardware", "price", 75, "stock", 10, "status", "Active"));
            assertEquals(422, blockedInsert.statusCode(), blockedInsert.body());
            assertTrue(blockedInsert.body().contains("v1 min 100"));

            // Re-pin hook to commitV2 -> price=75 insert succeeds (201)
            assertEquals(200, delete(http, baseUrl + "/datasheets/default/api/v1/logic/hooks/hook-margin-v1").statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/logic/hooks", Map.of(
                    "hookId", "hook-margin-v2",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columnName", "price",
                    "pluginName", "CustomMarginGuard",
                    "gitRepo", "code",
                    "gitCommitHash", commitV2,
                    "runtime", "jvm-inprocess")).statusCode());

            HttpResponse<String> allowedInsert = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows",
                    Map.of("sku", "SKU-901", "name", "Mid Sensor", "category", "Hardware", "price", 75, "stock", 10, "status", "Active"));
            assertEquals(201, allowedInsert.statusCode(), allowedInsert.body());
        }
    }

    @Test
    void buildsAndPushesGitArtifactToJvmContainerWorkerProcess(@TempDir Path tempDir) throws Exception {
        int workerPort = findFreePort();
        Path workerPluginDir = tempDir.resolve("worker-plugins");
        Files.createDirectories(workerPluginDir);

        Path cellDir = tempDir.resolve("cell");
        SiteConfig config = new SiteConfig("git-worker-site", "127.0.0.1", 0, cellDir, true, null);

        Process workerProc = null;
        try (SiteEngineServer server = new SiteEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            workerProc = startJvmWorker(workerPort, baseUrl, workerPluginDir, tempDir.resolve("worker.log"));
            waitForHealth(http, "http://127.0.0.1:" + workerPort + "/health");

            // Register containerized JVM worker dynamically
            HttpResponse<String> regWorker = postJson(http, baseUrl + "/api/v1/logic/workers", Map.of(
                    "id", "jvm-w1",
                    "runtime", "jvm-container",
                    "baseUrl", "http://127.0.0.1:" + workerPort));
            assertEquals(201, regWorker.statusCode(), regWorker.body());

            // Commit WorkerGitQuotePlugin.java to Git
            HttpResponse<String> committed = putJson(http,
                    baseUrl + "/datasheets/default/api/v1/logic/repos/code/files/plugins/WorkerGitQuotePlugin.java",
                    Map.of("content", WORKER_ENDPOINT_SOURCE, "message", "Add WorkerGitQuotePlugin"));
            assertEquals(200, committed.statusCode(), committed.body());
            String commitHash = JsonSupport.MAPPER.readTree(committed.body()).get("commitHash").asText();

            // Build & push artifact to jvm-container worker
            HttpResponse<String> built = postJson(http, baseUrl + "/datasheets/default/api/v1/logic/artifacts/build", Map.of(
                    "gitRepo", "code",
                    "commitHash", commitHash,
                    "runtime", "jvm-container",
                    "loadWorkers", true));
            assertEquals(200, built.statusCode(), built.body());
            JsonNode builtJson = JsonSupport.MAPPER.readTree(built.body());
            assertEquals(1, builtJson.get("loadResult").get("workersUpdated").asInt());

            // Verify worker /health shows the loaded Git artifact
            HttpResponse<String> workerHealth = get(http, "http://127.0.0.1:" + workerPort + "/health");
            assertEquals(200, workerHealth.statusCode());
            assertTrue(workerHealth.body().contains("WorkerGitQuotePlugin"));
            assertTrue(workerHealth.body().contains("code@" + commitHash));

            // Register hosted endpoint pinned to this Git commit on jvm-container runtime
            HttpResponse<String> epReg = postJson(http, baseUrl + "/datasheets/default/api/v1/endpoints", Map.of(
                    "endpointId", "worker-git-quote",
                    "method", "GET",
                    "pathTemplate", "/worker-git-quote",
                    "handlerKind", "PLUGIN",
                    "pluginName", "WorkerGitQuotePlugin",
                    "datasourceId", "inventory",
                    "runtime", "jvm-container",
                    "gitRepo", "code",
                    "gitCommitHash", commitHash));
            assertEquals(201, epReg.statusCode(), epReg.body());

            HttpResponse<String> epCall = get(http, baseUrl + "/datasheets/default/endpoints/worker-git-quote");
            assertEquals(200, epCall.statusCode(), epCall.body());
            JsonNode epJson = JsonSupport.MAPPER.readTree(epCall.body());
            assertEquals("WorkerGitQuotePlugin", epJson.get("plugin").asText());
            assertEquals("git-worker-site", epJson.get("siteId").asText());
            assertEquals(4, epJson.get("inventoryCount").asInt());
        } finally {
            if (workerProc != null) {
                workerProc.destroyForcibly();
            }
        }
    }

    private static Process startJvmWorker(int port, String cellApiUrl, Path pluginDir, Path logFile) throws Exception {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Path workerClasses = Path.of("worker", "target", "classes").toAbsolutePath().normalize();
        if (!Files.isDirectory(workerClasses)) {
            workerClasses = Path.of("..", "worker", "target", "classes").toAbsolutePath().normalize();
        }
        Path sdkClasses = Path.of("sdk", "target", "classes").toAbsolutePath().normalize();
        if (!Files.isDirectory(sdkClasses)) {
            sdkClasses = Path.of("..", "sdk", "target", "classes").toAbsolutePath().normalize();
        }
        String cp = workerClasses + File.pathSeparator + sdkClasses + File.pathSeparator + System.getProperty("java.class.path");
        ProcessBuilder pb = new ProcessBuilder(javaBin, "-cp", cp, "org.reldb.datasheet.worker.SiteWorkerMain");
        pb.environment().put("DATASHEET_WORKER_PORT", String.valueOf(port));
        pb.environment().put("DATASHEET_SITE_ID", "git-worker-site");
        pb.environment().put("DATASHEET_SITE_API_URL", cellApiUrl);
        pb.environment().put("DATASHEET_PLUGIN_DIR", pluginDir.toString());
        pb.redirectErrorStream(true);
        pb.redirectOutput(logFile.toFile());
        return pb.start();
    }

    private static void waitForHealth(HttpClient http, String url) {
        long deadline = System.currentTimeMillis() + 15_000L;
        Throwable lastErr = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpResponse<String> res = http.send(
                        HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() == 200) {
                    return;
                }
            } catch (Throwable t) {
                lastErr = t;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
        }
        throw new AssertionError("Worker did not become healthy at " + url, lastErr);
    }

    private static int findFreePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> putJson(HttpClient http, String url, Object body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> delete(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).DELETE().build(), HttpResponse.BodyHandlers.ofString());
    }
}
