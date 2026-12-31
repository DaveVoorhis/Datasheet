package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.app.ApplicationPackageService;
import org.reldb.datasheet.code.LocalIdeLauncher;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.sdk.SdkVersion;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

class CodeWorkspaceIntegrationTest {

    private static String previousDisableIdeProp;

    @TempDir
    Path tempDir;

    @BeforeAll
    static void disableRealIdeLaunches() {
        previousDisableIdeProp = System.getProperty("datasheet.disable.ide.launch");
        System.setProperty("datasheet.disable.ide.launch", "true");
    }

    @AfterAll
    static void restoreIdeLaunchProperty() {
        if (previousDisableIdeProp == null) {
            System.clearProperty("datasheet.disable.ide.launch");
        } else {
            System.setProperty("datasheet.disable.ide.launch", previousDisableIdeProp);
        }
    }

    private static boolean isToolAvailable(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            boolean finished = p.waitFor(10, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static HttpResponse<String> get(HttpClient http, String url, String bearer) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).GET();
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> sendJson(
            HttpClient http, String method, String url, Object body, String bearer) throws Exception {
        String json = body == null ? "" : JsonSupport.MAPPER.writeValueAsString(body);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void materializesDefaultLayoutAndBuildsExternallyWithMaven() throws Exception {
        Path dataDir = tempDir.resolve("layout-cell");
        SiteConfig cfg = new SiteConfig("code-layout-cell", "127.0.0.1", 0, dataDir, true, null);
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            Path codeDir = dataDir.resolve("datasheets").resolve("default").resolve("code");
            String sdkVer = SdkVersion.versionString();

            assertTrue(Files.isDirectory(codeDir), "code/ directory should be created under datasheets/default/code");
            Path mavenDir = codeDir.resolve(".sdk/maven-repo/org/reldb/datasheet/datasheet-sdk").resolve(sdkVer);
            assertTrue(Files.isRegularFile(mavenDir.resolve("datasheet-sdk-" + sdkVer + ".jar")));
            assertTrue(Files.isRegularFile(mavenDir.resolve("datasheet-sdk-" + sdkVer + "-sources.jar")));
            assertTrue(Files.isRegularFile(mavenDir.resolve("datasheet-sdk-" + sdkVer + ".pom")));
            assertTrue(Files.isDirectory(codeDir.resolve(".sdk/lib")));
            try (var libs = Files.list(codeDir.resolve(".sdk/lib"))) {
                assertTrue(libs.anyMatch(p -> p.getFileName().toString().startsWith("datasheet-sdk-")));
            }
            assertTrue(Files.isRegularFile(codeDir.resolve(".sdk/python/datasheet_sdk/__init__.py")));
            assertTrue(Files.isRegularFile(codeDir.resolve(".sdk/js/datasheet-sdk/index.js")));
            assertTrue(Files.isRegularFile(codeDir.resolve("java/pom.xml")));
            assertTrue(Files.isRegularFile(codeDir.resolve("python/pyproject.toml")));
            assertTrue(Files.isRegularFile(codeDir.resolve("js/package.json")));
            assertTrue(Files.isRegularFile(codeDir.resolve("datasheet.code-workspace")));
            assertTrue(Files.isRegularFile(codeDir.resolve(".vscode/launch.json")));
            assertTrue(Files.isRegularFile(codeDir.resolve("endpoints.json")));
            assertTrue(Files.isRegularFile(codeDir.resolve(
                    "java/src/main/java/org/reldb/datasheet/workspace/generated/WorkspaceSchema.java")));

            if (isToolAvailable("mvn", "-v")) {
                ProcessBuilder pb = new ProcessBuilder("mvn", "-B", "-q", "test")
                        .directory(codeDir.resolve("java").toFile())
                        .redirectErrorStream(true);
                Process proc = pb.start();
                String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(proc.waitFor(120, TimeUnit.SECONDS), "External mvn test timed out: " + output);
                assertEquals(0, proc.exitValue(), "External mvn test inside code/java failed:\n" + output);
            }
        }
    }

    @Test
    void unifiesAllDemoPluginsInCodeWorkspacePersistsAcrossRestartAndLeavesBlankDatasheetClean() throws Exception {
        Path dataDir = tempDir.resolve("isolation-cell");
        SiteConfig cfg = new SiteConfig("code-isolation-cell", "127.0.0.1", 0, dataDir, true, null);
        HttpClient http = HttpClient.newHttpClient();

        Set<String> expectedDemoComponents = Set.of(
                "CurrencyTypePlugin",
                "EmailTypePlugin",
                "FulfillmentReportCodeBehindPlugin",
                "FxRatesDatasourcePlugin",
                "InventoryFormCodeBehindPlugin",
                "InventoryQuotePlugin",
                "PriceGuardPlugin",
                "PromoDiscountGuard",
                "SkuBadgeRule",
                "WorkNotesDatasourcePlugin");

        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            JsonNode ws = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/code/workspace", null).body());
            Path codeDir = server.getCodeWorkspaceManager().getActiveCodeDir();
            assertWorkspaceComponentsOnlyLocal(ws, codeDir, Set.of(), expectedDemoComponents);

            // Live workspace PriceGuardPlugin executes through InProcessLogicExecutor
            HttpResponse<String> builtinInvoke = sendJson(http, "POST", base + "/datasheets/default/api/v1/logic/invoke/PriceGuardPlugin", Map.of(
                    "eventType", "INSERT",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "newValues", Map.of("price", 42.0)
            ), null);
            assertEquals(200, builtinInvoke.statusCode(), builtinInvoke.body());

            // Add Java plugin whose Javadoc mentions "class Something" before the actual class declaration
            String docRelPath = "java/src/main/java/org/reldb/datasheet/workspace/hooks/DocCommentHook.java";
            String docSource = """
                    package org.reldb.datasheet.workspace.hooks;

                    import org.reldb.datasheet.sdk.ActionResponse;
                    import org.reldb.datasheet.sdk.SiteContext;
                    import org.reldb.datasheet.sdk.SitePlugin;
                    import org.reldb.datasheet.sdk.TriggerEvent;

                    /**
                     * Example helper class MentionedInJavadoc that should not confuse source mapping.
                     */
                    public class DocCommentHook implements SitePlugin {
                        @Override
                        public String getName() {
                            return "DocCommentHook";
                        }

                        @Override
                        public void onAttach(SiteContext context) {
                        }

                        @Override
                        public ActionResponse handleTrigger(TriggerEvent event) {
                            return ActionResponse.approve();
                        }
                    }
                    """;
            HttpResponse<String> putDoc = sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/" + docRelPath, Map.of(
                    "content", docSource,
                    "autoBuild", true
            ), null);
            assertEquals(200, putDoc.statusCode(), putDoc.body());

            JsonNode afterDoc = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/code/workspace", null).body());
            assertEquals("OK", afterDoc.path("status").asText(), afterDoc.toPrettyString());
            String mappedDocPath = null;
            for (JsonNode comp : afterDoc.path("components")) {
                if ("DocCommentHook".equals(comp.path("pluginName").asText())) {
                    mappedDocPath = comp.path("relativePath").asText(null);
                }
            }
            assertEquals(docRelPath, mappedDocPath, "Javadoc 'class' text must not break relativePath mapping");

            // Exercise Maven build endpoint when mvn is available
            if (isToolAvailable("mvn", "-v")) {
                HttpResponse<String> mvnBuild = sendJson(http, "POST", base + "/datasheets/default/api/v1/code/build", Map.of(
                        "language", "java",
                        "useMaven", true
                ), null);
                assertEquals(200, mvnBuild.statusCode(), mvnBuild.body());
                JsonNode mvnJson = JsonSupport.MAPPER.readTree(mvnBuild.body());
                assertEquals("OK", mvnJson.path("status").asText(), mvnBuild.body());
            }
        }

        // Restart against same dataDir (reusing .built/java-workspace.jar) and confirm components remain populated
        try (SiteEngineServer restarted = new SiteEngineServer(cfg)) {
            restarted.start();
            String base = "http://127.0.0.1:" + restarted.getActualPort();
            JsonNode ws = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/code/workspace", null).body());
            Path codeDir = restarted.getCodeWorkspaceManager().getActiveCodeDir();
            Set<String> expectedAfterDoc = new LinkedHashSet<>(expectedDemoComponents);
            expectedAfterDoc.add("DocCommentHook");
            assertWorkspaceComponentsOnlyLocal(ws, codeDir, Set.of(), expectedAfterDoc);
        }

        // Verify a blank datasheet (bootstrapDemo=false) has zero hidden classpath plugins
        Path blankDir = tempDir.resolve("blank-cell");
        SiteConfig blankCfg = new SiteConfig("code-blank-cell", "127.0.0.1", 0, blankDir, false, null);
        try (SiteEngineServer blank = new SiteEngineServer(blankCfg)) {
            blank.start();
            String base = "http://127.0.0.1:" + blank.getActualPort();
            JsonNode blankWs = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/code/workspace", null).body());
            assertEquals(0, blankWs.path("components").size(), "Blank datasheet must have zero code components");
            JsonNode blankPlugins = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/logic/plugins", null).body());
            assertEquals(0, blankPlugins.path("plugins").size(), "Blank datasheet must have zero hidden plugins");
        }
    }

    private static void assertWorkspaceComponentsOnlyLocal(
            JsonNode ws,
            Path codeDir,
            Set<String> excludedBuiltins,
            Set<String> expectedPresent) {
        Set<String> foundNames = new LinkedHashSet<>();
        for (JsonNode comp : ws.path("components")) {
            String name = comp.path("pluginName").asText();
            String relPath = comp.path("relativePath").asText("");
            foundNames.add(name);
            assertFalse(excludedBuiltins.contains(name),
                    "Built-in sample plugin leaked into codeWorkspace.components: " + name);
            assertFalse(relPath.isBlank(),
                    "Expected non-blank relativePath for workspace component: " + name);
            assertTrue(Files.isRegularFile(codeDir.resolve(relPath)),
                    "Component relativePath must exist under code/: " + relPath);
        }
        for (String expected : expectedPresent) {
            assertTrue(foundNames.contains(expected),
                    "Expected workspace component '" + expected + "' in " + foundNames);
        }
        assertEquals(expectedPresent.size(), foundNames.size(),
                "Unexpected extra components in codeWorkspace.components: " + foundNames);
    }

    @Test
    void scaffoldsExecutesLiveHotReloadsAndRetainsLastKnownGood() throws Exception {
        Path dataDir = tempDir.resolve("hot-reload-cell");
        SiteConfig cfg = new SiteConfig("code-hot-cell", "127.0.0.1", 0, dataDir, true, null);
        HttpClient http = HttpClient.newHttpClient();
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // Scaffold live Java hook without committing to Git
            HttpResponse<String> scaffoldResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/code/scaffold", Map.of(
                    "kind", "HOOK",
                    "language", "java",
                    "pluginName", "LiveEchoHook",
                    "withTest", true,
                    "bind", false
            ), null);
            assertEquals(201, scaffoldResp.statusCode(), scaffoldResp.body());
            JsonNode scaffold = JsonSupport.MAPPER.readTree(scaffoldResp.body());
            assertTrue(scaffold.path("workspaceLive").asBoolean());
            String relPath = scaffold.path("filePath").asText();
            assertNotNull(relPath);

            // Replace plugin with version 1 returning MODIFIED message "v1"
            Path javaFile = server.getCodeWorkspaceManager().getActiveCodeDir().resolve(relPath);
            String v1Source = """
                    package org.reldb.datasheet.workspace.hooks;

                    import org.reldb.datasheet.sdk.ActionResponse;
                    import org.reldb.datasheet.sdk.SiteContext;
                    import org.reldb.datasheet.sdk.SitePlugin;
                    import org.reldb.datasheet.sdk.TriggerEvent;
                    import java.util.Map;

                    public class LiveEchoHook implements SitePlugin {
                        @Override
                        public String getName() {
                            return "LiveEchoHook";
                        }

                        @Override
                        public void onAttach(SiteContext context) {
                        }

                        @Override
                        public ActionResponse handleTrigger(TriggerEvent event) {
                            return ActionResponse.modify(Map.of("echo", "v1"));
                        }
                    }
                    """;
            HttpResponse<String> readResp = get(http, base + "/datasheets/default/api/v1/code/files/" + relPath, null);
            assertEquals(200, readResp.statusCode(), readResp.body());
            String sha = JsonSupport.MAPPER.readTree(readResp.body()).path("sha256").asText();

            HttpResponse<String> putV1 = sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/" + relPath, Map.of(
                    "content", v1Source,
                    "expectedSha256", sha,
                    "autoBuild", true
            ), null);
            assertEquals(200, putV1.statusCode(), putV1.body());
            assertEquals("OK", JsonSupport.MAPPER.readTree(putV1.body()).path("workspace").path("status").asText(), putV1.body());

            // Execute live plugin without Git commit or SHA pin
            HttpResponse<String> inv1 = sendJson(http, "POST", base + "/datasheets/default/api/v1/logic/invoke/LiveEchoHook", Map.of(
                    "eventType", "INSERT",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "newValues", Map.of("sku", "SKU-1")
            ), null);
            assertEquals(200, inv1.statusCode(), inv1.body());
            assertEquals("v1", JsonSupport.MAPPER.readTree(inv1.body()).path("modifiedValue").path("echo").asText());

            // External disk edit -> watcher hot-reload -> v2
            String v2Source = v1Source.replace("\"v1\"", "\"v2\"");
            Files.writeString(javaFile, v2Source, StandardCharsets.UTF_8);

            boolean sawV2 = false;
            long deadline = System.currentTimeMillis() + 8000;
            while (System.currentTimeMillis() < deadline) {
                HttpResponse<String> inv2 = sendJson(http, "POST", base + "/datasheets/default/api/v1/logic/invoke/LiveEchoHook", Map.of(
                        "eventType", "INSERT",
                        "datasourceId", "inventory",
                        "tableName", "Inventory",
                        "newValues", Map.of("sku", "SKU-1")
                ), null);
                if (inv2.statusCode() == 200
                        && "v2".equals(JsonSupport.MAPPER.readTree(inv2.body()).path("modifiedValue").path("echo").asText())) {
                    sawV2 = true;
                    break;
                }
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(250));
            }
            assertTrue(sawV2, "Expected watcher to hot-reload external disk edit from v1 to v2");

            // Introduce syntax error -> structured diagnostic AND last-known-good (v2) remains active
            Files.writeString(javaFile, "package org.reldb.datasheet.workspace.hooks;\npublic class LiveEchoHook { BROKEN !!!\n", StandardCharsets.UTF_8);

            boolean sawError = false;
            deadline = System.currentTimeMillis() + 8000;
            JsonNode wsErr = null;
            while (System.currentTimeMillis() < deadline) {
                HttpResponse<String> wsResp = get(http, base + "/datasheets/default/api/v1/code/workspace", null);
                wsErr = JsonSupport.MAPPER.readTree(wsResp.body());
                if ("ERROR".equals(wsErr.path("status").asText()) && !wsErr.path("diagnostics").isEmpty()) {
                    sawError = true;
                    break;
                }
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(250));
            }
            assertTrue(sawError, "Expected workspace ERROR status and structured diagnostic on syntax error");
            JsonNode firstDiag = wsErr.path("diagnostics").get(0);
            assertEquals(relPath, firstDiag.path("file").asText());
            assertTrue(firstDiag.path("line").asInt() >= 1);
            assertFalse(firstDiag.path("message").asText("").isBlank());

            // Last-known-good v2 still responds
            HttpResponse<String> invLkg = sendJson(http, "POST", base + "/datasheets/default/api/v1/logic/invoke/LiveEchoHook", Map.of(
                    "eventType", "INSERT",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "newValues", Map.of("sku", "SKU-1")
            ), null);
            assertEquals(200, invLkg.statusCode(), invLkg.body());
            assertEquals("v2", JsonSupport.MAPPER.readTree(invLkg.body()).path("modifiedValue").path("echo").asText());

            // Conflict check: stale SHA -> HTTP 409 with diskSha256 & diskContent
            HttpResponse<String> conflictResp = sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/" + relPath, Map.of(
                    "content", v1Source,
                    "expectedSha256", "0000000000000000000000000000000000000000000000000000000000000000",
                    "autoBuild", false
            ), null);
            assertEquals(409, conflictResp.statusCode(), conflictResp.body());
            JsonNode conflictJson = JsonSupport.MAPPER.readTree(conflictResp.body());
            assertTrue(conflictJson.path("conflict").asBoolean());
            assertFalse(conflictJson.path("diskSha256").asText().isBlank());
            assertTrue(conflictJson.path("diskContent").asText().contains("BROKEN"));

            // Traversal / protected path guards
            HttpResponse<String> traversalResp = get(http, base + "/datasheets/default/api/v1/code/files/%2e%2e/secret.txt", null);
            assertTrue(traversalResp.statusCode() == 400 || traversalResp.statusCode() == 403 || traversalResp.statusCode() == 404,
                    "Expected traversal rejection, got " + traversalResp.statusCode());
            HttpResponse<String> encodedTraversal = get(http, base + "/datasheets/default/api/v1/code/files/..%2F..%2Fsecret.txt", null);
            assertTrue(encodedTraversal.statusCode() == 400 || encodedTraversal.statusCode() == 403,
                    "Expected encoded traversal rejection, got " + encodedTraversal.statusCode());
            HttpResponse<String> sdkResp = sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/.sdk/version.txt", Map.of(
                    "content", "tampered"
            ), null);
            assertTrue(sdkResp.statusCode() == 400 || sdkResp.statusCode() == 403,
                    "Expected .sdk protection, got " + sdkResp.statusCode());

            // Symlink escape guard
            Path outsideFile = tempDir.resolve("outside-secret.txt");
            Files.writeString(outsideFile, "top-secret", StandardCharsets.UTF_8);
            Path linkPath = server.getCodeWorkspaceManager().getActiveCodeDir().resolve("escape-link.txt");
            try {
                Files.createSymbolicLink(linkPath, outsideFile);
                HttpResponse<String> symResp = get(http, base + "/datasheets/default/api/v1/code/files/escape-link.txt", null);
                assertTrue(symResp.statusCode() == 400 || symResp.statusCode() == 403,
                        "Expected symlink escape rejection, got " + symResp.statusCode());
            } catch (UnsupportedOperationException ignored) {
                // Filesystem does not support symlinks
            }

            // Restore valid code -> OK again
            String brokenSha = conflictJson.path("diskSha256").asText();
            HttpResponse<String> restoreResp = sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/" + relPath, Map.of(
                    "content", v2Source,
                    "expectedSha256", brokenSha,
                    "autoBuild", true
            ), null);
            assertEquals(200, restoreResp.statusCode(), restoreResp.body());
            assertEquals("OK", JsonSupport.MAPPER.readTree(restoreResp.body()).path("workspace").path("status").asText());
        }
    }

    @Test
    void executesSeededPolyglotPluginsViaAutoStartedLocalWorkers() throws Exception {
        Path dataDir = tempDir.resolve("polyglot-local-site");
        SiteConfig cfg = new SiteConfig("polyglot-local", "127.0.0.1", 0, dataDir, true, null);
        HttpClient http = HttpClient.newHttpClient();
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            if (isToolAvailable("python3", "--version")) {
                HttpResponse<String> pyResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/logic/invoke/PromoDiscountGuard", Map.of(
                        "eventType", "INSERT",
                        "datasourceId", "inventory",
                        "tableName", "Inventory",
                        "newValues", Map.of("sku", "SKU-PY")
                ), null);
                assertEquals(200, pyResp.statusCode(), "Python auto-worker failed: " + pyResp.body());
                assertEquals("APPROVED", JsonSupport.MAPPER.readTree(pyResp.body()).path("status").asText());
            }

            if (isToolAvailable("node", "--version")) {
                HttpResponse<String> jsResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/logic/invoke/SkuBadgeRule", Map.of(
                        "eventType", "INSERT",
                        "datasourceId", "inventory",
                        "tableName", "Inventory",
                        "newValues", Map.of("sku", "SKU-JS")
                ), null);
                assertEquals(200, jsResp.statusCode(), "JS auto-worker failed: " + jsResp.body());
                assertEquals("APPROVED", JsonSupport.MAPPER.readTree(jsResp.body()).path("status").asText());
            }
        }
    }

    @Test
    void supportsCustomCodeDirNonAdminRedactionOpenIdeAndMcpTool() throws Exception {
        Path dataDir = tempDir.resolve("custom-dir-cell");
        Path customDir1 = tempDir.resolve("external-code-1");
        Path customDir2 = tempDir.resolve("external-code-2");
        String secret = "code-ws-iam-secret-at-least-32-bytes-long";
        SiteConfig cfg = new SiteConfig("custom-code-cell", "127.0.0.1", 0, dataDir, true, null)
                .withAuth(true, secret, null, null, "https://idp.code.local", "datasheet-code");
        String adminToken = JwtVerifier.signHs256(secret, Map.of(
                "sub", "admin-user",
                "iss", "https://idp.code.local",
                "aud", "datasheet-code",
                "exp", Instant.now().getEpochSecond() + 600,
                "roles", List.of("admin")));
        String readerToken = JwtVerifier.signHs256(secret, Map.of(
                "sub", "reader-user",
                "iss", "https://idp.code.local",
                "aud", "datasheet-code",
                "exp", Instant.now().getEpochSecond() + 600,
                "roles", List.of("viewer")));

        HttpClient http = HttpClient.newHttpClient();
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // Create datasheet with custom codeDir (lazy-loaded: workspace initializes on first access)
            HttpResponse<String> createResp = sendJson(http, "POST", base + "/api/v1/datasheets", Map.of(
                    "id", "ext-ws",
                    "name", "External Workspace",
                    "codeDir", customDir1.toString()
            ), adminToken);
            assertEquals(201, createResp.statusCode(), createResp.body());

            // Admin sees codeDir (and first access hydrates workspace); non-admin does NOT
            JsonNode adminWs = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/ext-ws/api/v1/code/workspace", adminToken).body());
            assertTrue(Files.isRegularFile(customDir1.resolve("java/pom.xml")));
            assertEquals(customDir1.toAbsolutePath().normalize().toString(), adminWs.path("codeDir").asText());

            JsonNode readerWs = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/ext-ws/api/v1/code/workspace", readerToken).body());
            assertTrue(readerWs.path("codeDir").isMissingNode() || readerWs.path("codeDir").isNull());
            assertTrue(readerWs.path("customCodeDir").isMissingNode() || readerWs.path("customCodeDir").isNull());

            JsonNode readerInfo = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/ext-ws/api/v1/info", readerToken).body());
            assertTrue(readerInfo.path("datasheet").path("codeDir").isMissingNode());
            assertTrue(readerInfo.path("datasheet").path("customCodeDir").isMissingNode());

            // Update codeDir via PUT /datasheets/ext-ws/api/v1/code/workspace/settings
            HttpResponse<String> settingsResp = sendJson(http, "PUT", base + "/datasheets/ext-ws/api/v1/code/workspace/settings", Map.of(
                    "codeDir", customDir2.toString()
            ), adminToken);
            assertEquals(200, settingsResp.statusCode(), settingsResp.body());
            assertTrue(Files.isRegularFile(customDir2.resolve("java/pom.xml")));

            // Loopback open-ide returns disabled=true (never launches real IDE in tests)
            HttpResponse<String> ideResp = sendJson(http, "POST", base + "/datasheets/ext-ws/api/v1/code/open-ide", Map.of(
                    "target", "reveal"
            ), adminToken);
            assertEquals(200, ideResp.statusCode(), ideResp.body());
            JsonNode ideJson = JsonSupport.MAPPER.readTree(ideResp.body());
            assertTrue(ideJson.path("disabled").asBoolean());
            assertFalse(ideJson.path("launched").asBoolean());

            // Non-admin rejected from open-ide
            HttpResponse<String> ideDenied = sendJson(http, "POST", base + "/datasheets/ext-ws/api/v1/code/open-ide", Map.of(
                    "target", "reveal"
            ), readerToken);
            assertEquals(403, ideDenied.statusCode());

            // MCP manage_code_workspace tool (invoked directly through McpServerService in admin context)
            String rpc = JsonSupport.MAPPER.writeValueAsString(Map.of(
                    "jsonrpc", "2.0",
                    "id", 1,
                    "method", "tools/call",
                    "params", Map.of(
                            "name", "manage_code_workspace",
                            "arguments", Map.of("action", "list_files")
                    )
            ));
            var adminPrincipal = server.getIamService().authenticateRequest(adminToken, null);
            org.reldb.datasheet.iam.IamContext.set(adminPrincipal, adminToken);
            final org.reldb.datasheet.mcp.McpServerService.DispatchResult mcpRes;
            try {
                mcpRes = server.getMcpService().handleJsonRpc(rpc);
            } finally {
                org.reldb.datasheet.iam.IamContext.clear();
            }
            assertNotNull(mcpRes.responseJson());
            assertTrue(mcpRes.responseJson().contains("java/pom.xml"),
                    "MCP list_files should include java/pom.xml: " + mcpRes.responseJson());
        }
    }

    @Test
    void localIdeLauncherBuildsCommandsSafelyWithoutShell() {
        List<List<String>> captured = new ArrayList<>();
        LocalIdeLauncher launcher = new LocalIdeLauncher(
                () -> "Mac OS X",
                name -> "code".equals(name) ? "/usr/local/bin/code" : null,
                _ -> true,
                cmd -> {
                    captured.add(cmd);
                    return true;
                });

        Path fakeDir = tempDir.resolve("fake-code");
        Map<String, Object> reveal = launcher.open(fakeDir, "reveal", null, null, null);
        assertInstanceOf(List.class, reveal.get("command"));
        assertTrue(reveal.containsKey("codeDir"));

        // Path traversal rejected
        assertThrows(IllegalArgumentException.class,
                () -> launcher.open(fakeDir, "vscode", "../etc/passwd", null, null));

        // Custom executable with spaces/metacharacters passed as argv element (no shell)
        Map<String, Object> custom = launcher.open(fakeDir, "custom", null, null, "/opt/my-ide");
        @SuppressWarnings("unchecked")
        List<String> cmd = (List<String>) custom.get("command");
        assertEquals("/opt/my-ide", cmd.get(0));
        assertEquals(fakeDir.toAbsolutePath().normalize().toString(), cmd.get(1));
        assertTrue(captured.isEmpty(), "Real runner should not execute while datasheet.disable.ide.launch=true");
    }

    @Test
    void localIdeLauncherHandlesMacRevealForegroundAndIntelliJArgsAndFailures() {
        String prev = System.getProperty("datasheet.disable.ide.launch");
        System.clearProperty("datasheet.disable.ide.launch");
        try {
            List<List<String>> executed = new ArrayList<>();
            Path fakeDir = tempDir.resolve("mac-code");
            Path regularFile = fakeDir.resolve("java/Foo.java");
            Path hiddenFile = fakeDir.resolve(".gitignore");
            Path ideaApp = Path.of("/Applications/IntelliJ IDEA.app");

            LocalIdeLauncher macLauncher = new LocalIdeLauncher(
                    () -> "Mac OS X",
                    _ -> null,
                    path -> path.equals(Path.of("/usr/bin/open"))
                            || path.equals(fakeDir)
                            || path.equals(regularFile)
                            || path.equals(hiddenFile)
                            || path.equals(Path.of("/Applications"))
                            || path.equals(ideaApp),
                    cmd -> {
                        executed.add(cmd);
                        return true;
                    });

            // 1. Regular file reveal uses open -R <file> followed by Finder activation
            Map<String, Object> revealFile = macLauncher.open(fakeDir, "reveal", "java/Foo.java", null, null);
            assertEquals(Boolean.TRUE, revealFile.get("launched"));
            assertEquals(List.of("/usr/bin/open", "-R", regularFile.toString()), executed.get(0));
            assertEquals(List.of("/usr/bin/open", "-a", "Finder"), executed.get(1));

            // 2. Directory reveal uses open -a Finder <dir>
            executed.clear();
            Map<String, Object> revealDir = macLauncher.open(fakeDir, "reveal", null, null, null);
            assertEquals(Boolean.TRUE, revealDir.get("launched"));
            assertEquals(List.of(List.of("/usr/bin/open", "-a", "Finder", fakeDir.toString())), executed);

            // 3. Hidden dot-file reveal opens its parent directory in Finder
            executed.clear();
            Map<String, Object> revealHidden = macLauncher.open(fakeDir, "reveal", ".gitignore", null, null);
            assertEquals(Boolean.TRUE, revealHidden.get("launched"));
            assertEquals(List.of(List.of("/usr/bin/open", "-a", "Finder", fakeDir.toString())), executed);

            // 4. IntelliJ IDEA .app launch uses official open -na <app> --args <dir> --line <N> <file>
            executed.clear();
            Map<String, Object> ideaRes = macLauncher.open(fakeDir, "intellij", "java/Foo.java", 42, null);
            assertEquals(Boolean.TRUE, ideaRes.get("launched"));
            assertEquals(List.of(List.of(
                    "/usr/bin/open", "-na", ideaApp.toString(), "--args",
                    fakeDir.toString(), "--line", "42", regularFile.toString())), executed);

            // 5. Non-zero exit populates launched=false and non-blank error
            LocalIdeLauncher failingLauncher = new LocalIdeLauncher(
                    () -> "Mac OS X",
                    name -> "idea".equals(name) ? "/usr/local/bin/idea" : null,
                    path -> path.equals(fakeDir) || path.equals(regularFile),
                    _ -> false);
            Map<String, Object> failRes = failingLauncher.open(fakeDir, "intellij", "java/Foo.java", null, null);
            assertEquals(Boolean.FALSE, failRes.get("launched"));
            String err = String.valueOf(failRes.getOrDefault("error", ""));
            assertFalse(err.isBlank(), "Expected non-blank error message when launch fails");
        } finally {
            if (prev == null) {
                System.clearProperty("datasheet.disable.ide.launch");
            } else {
                System.setProperty("datasheet.disable.ide.launch", prev);
            }
        }
    }

    @Test
    void packagesPortableCodeExcludesCachesAndBlocksCodeApiInStandaloneMode() throws Exception {
        Path dataDir = tempDir.resolve("pkg-cell");
        Path extCodeDir = tempDir.resolve("pkg-external-code");
        SiteConfig cfg = new SiteConfig("pkg-cell", "127.0.0.1", 0, dataDir, true, null);
        HttpClient http = HttpClient.newHttpClient();

        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // Move default datasheet codeDir to external directory and scaffold a Java plugin so java-workspace.jar is built
            HttpResponse<String> setDir = sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/workspace/settings", Map.of(
                    "codeDir", extCodeDir.toString()
            ), null);
            assertEquals(200, setDir.statusCode(), setDir.body());
            HttpResponse<String> scResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/code/scaffold", Map.of(
                    "kind", "HOOK",
                    "language", "java",
                    "pluginName", "PackagedSmokeHook",
                    "withTest", false,
                    "bind", false
            ), null);
            assertEquals(201, scResp.statusCode(), scResp.body());

            // Seed cache/junk directories that must be excluded from packages
            Files.createDirectories(extCodeDir.resolve("js/node_modules/pkg"));
            Files.writeString(extCodeDir.resolve("js/node_modules/pkg/index.js"), "junk", StandardCharsets.UTF_8);
            Files.createDirectories(extCodeDir.resolve("python/__pycache__"));
            Files.writeString(extCodeDir.resolve("python/__pycache__/foo.pyc"), "junk", StandardCharsets.UTF_8);

            // Pick first seeded app
            String appId = server.getApplicationService().listApplications().getFirst().id();
            ApplicationPackageService.BundlePackage bundle = server.getApplicationPackageService()
                    .exportBundleZip(appId, true);
            Set<String> bundleEntries = readZipEntries(bundle.zipBytes());

            assertTrue(bundleEntries.stream().anyMatch(e -> e.contains("code/java/pom.xml")),
                    "Bundle should include portable code/java/pom.xml: " + bundleEntries);
            assertTrue(bundleEntries.stream().anyMatch(e -> e.endsWith("code/.built/java-workspace.jar")),
                    "Bundle should include prebuilt java-workspace.jar: " + bundleEntries);
            assertFalse(bundleEntries.stream().anyMatch(e -> e.contains("code/.sdk/")),
                    "Bundle must exclude code/.sdk/");
            assertFalse(bundleEntries.stream().anyMatch(e -> e.contains("node_modules/")),
                    "Bundle must exclude node_modules/");
            assertFalse(bundleEntries.stream().anyMatch(e -> e.contains("__pycache__/")),
                    "Bundle must exclude __pycache__/");

            // Check exported datasheet manifest cleared external codeDir
            String dsManifestJson = readDatasheetManifestFromZip(bundle.zipBytes());
            if (dsManifestJson != null) {
                JsonNode dsNode = JsonSupport.MAPPER.readTree(dsManifestJson);
                assertTrue(dsNode.path("codeDir").isMissingNode() || dsNode.path("codeDir").isNull()
                        || dsNode.path("codeDir").asText().isBlank(),
                        "Exported datasheet manifest must clear external codeDir");
            }

            // Standalone mode blocks /api/v1/code/* with 403
            Path standaloneDir = tempDir.resolve("standalone-cell");
            try (SiteEngineServer sa = new SiteEngineServer(
                    new SiteConfig("sa-code-cell", "127.0.0.1", 0, standaloneDir, true, null)
                            .withStandaloneApp(appId))) {
                sa.start();
                HttpResponse<String> blocked = get(http,
                        "http://127.0.0.1:" + sa.getActualPort() + "/datasheets/default/api/v1/code/workspace", null);
                assertEquals(403, blocked.statusCode(), "Standalone mode must block /api/v1/code/workspace");
            }
        }
    }

    @Test
    void searchesWorkspaceFilesAcrossLanguagesWithRegexAndExcludesInternals() throws Exception {
        Path dataDir = tempDir.resolve("search-cell");
        SiteConfig cfg = new SiteConfig("code-search-cell", "127.0.0.1", 0, dataDir, true, null);
        HttpClient http = HttpClient.newHttpClient();
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // Plain case-insensitive search finds "APPROVED" across Python & JS (and Java if present)
            HttpResponse<String> allResp = get(http, base + "/datasheets/default/api/v1/code/search?q=approved", null);
            assertEquals(200, allResp.statusCode(), allResp.body());
            JsonNode allJson = JsonSupport.MAPPER.readTree(allResp.body());
            assertTrue(allJson.path("totalMatches").asInt() >= 2, "Expected hits across multiple languages: " + allResp.body());
            List<String> allPaths = new ArrayList<>();
            for (JsonNode hit : allJson.path("matches")) {
                String p = hit.path("path").asText();
                allPaths.add(p);
                assertFalse(p.startsWith(".sdk/"), "Must exclude .sdk/ files");
                assertFalse(p.startsWith(".git/"), "Must exclude .git/ files");
            }
            assertTrue(allPaths.stream().anyMatch(p -> p.startsWith("python/")), "Expected Python hit: " + allPaths);
            assertTrue(allPaths.stream().anyMatch(p -> p.startsWith("js/")), "Expected JS hit: " + allPaths);

            // Case-sensitive search for lowercase "approved" finds no uppercase "APPROVED" hits
            HttpResponse<String> csResp = get(http, base + "/datasheets/default/api/v1/code/search?q=approved&caseSensitive=true", null);
            assertEquals(200, csResp.statusCode(), csResp.body());
            assertEquals(0, JsonSupport.MAPPER.readTree(csResp.body()).path("totalMatches").asInt());

            // Language filter: python only
            HttpResponse<String> pyResp = get(http, base + "/datasheets/default/api/v1/code/search?q=PromoDiscountGuard&lang=python", null);
            assertEquals(200, pyResp.statusCode(), pyResp.body());
            JsonNode pyJson = JsonSupport.MAPPER.readTree(pyResp.body());
            assertTrue(pyJson.path("totalMatches").asInt() >= 1);
            for (JsonNode hit : pyJson.path("matches")) {
                assertTrue(hit.path("path").asText().startsWith("python/"));
            }

            // Language filter: js only
            HttpResponse<String> jsResp = get(http, base + "/datasheets/default/api/v1/code/search?q=SkuBadgeRule&lang=js", null);
            assertEquals(200, jsResp.statusCode(), jsResp.body());
            JsonNode jsJson = JsonSupport.MAPPER.readTree(jsResp.body());
            assertTrue(jsJson.path("totalMatches").asInt() >= 1);
            for (JsonNode hit : jsJson.path("matches")) {
                assertTrue(hit.path("path").asText().startsWith("js/"));
            }

            // Language filter: java only
            HttpResponse<String> javaResp = get(http, base + "/datasheets/default/api/v1/code/search?q=InventoryFormCodeBehindPlugin&lang=java", null);
            assertEquals(200, javaResp.statusCode(), javaResp.body());
            JsonNode javaJson = JsonSupport.MAPPER.readTree(javaResp.body());
            assertTrue(javaJson.path("totalMatches").asInt() >= 1);
            for (JsonNode hit : javaJson.path("matches")) {
                assertTrue(hit.path("path").asText().startsWith("java/"));
            }

            // Valid regex search
            HttpResponse<String> rxOk = get(http,
                    base + "/datasheets/default/api/v1/code/search?q=Promo%5BA-Za-z%5D%2BGuard&regex=true", null);
            assertEquals(200, rxOk.statusCode(), rxOk.body());
            assertTrue(JsonSupport.MAPPER.readTree(rxOk.body()).path("totalMatches").asInt() >= 1);

            // Invalid regex returns HTTP 400
            HttpResponse<String> rxBad = get(http, base + "/datasheets/default/api/v1/code/search?q=%5Bunclosed&regex=true", null);
            assertEquals(400, rxBad.statusCode(), rxBad.body());
        }
    }

    @Test
    void invalidatesStalePrebuiltJarAndRetainsEditableComponentsOnCompileError() throws Exception {
        Path dataDir = tempDir.resolve("stale-jar-site");
        SiteConfig cfg = new SiteConfig("stale-jar-site", "127.0.0.1", 0, dataDir, true, null);
        HttpClient http = HttpClient.newHttpClient();
        Path codeDir = dataDir.resolve("datasheets").resolve("default").resolve("code");
        Path builtJar = codeDir.resolve(".built/java-workspace.jar");
        Path priceGuardPath = codeDir.resolve("java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java");
        String priceGuardRel = "java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java";

        // 1. Seed initial demo workspace
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
        }
        assertTrue(Files.isRegularFile(builtJar), "Expected initial .built/java-workspace.jar");

        // 2. Legacy CellPlugin JAR with future mtime must NOT be reused as OK
        writeLegacyCellPluginJar(builtJar);
        Files.setLastModifiedTime(builtJar, FileTime.fromMillis(System.currentTimeMillis() + 60_000L));
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            JsonNode ws = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/code/workspace", null).body());
            assertEquals("OK", ws.path("status").asText(), ws.toPrettyString());
            JsonNode javaProject = findJavaProject(ws);
            assertNotNull(javaProject, "Expected java project status");
            assertEquals("javac", javaProject.path("buildTool").asText(), ws.toPrettyString());
            JsonNode comp = findPriceGuardComponent(ws);
            assertNotNull(comp, "Expected PriceGuardPlugin component after recompile");
            assertEquals(priceGuardRel, comp.path("relativePath").asText());

            JsonNode pluginsJson = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/logic/plugins", null).body());
            assertTrue(containsPriceGuardPlugin(pluginsJson.path("plugins")), pluginsJson.toPrettyString());
        }

        // 3. Updated .sdk/ timestamps newer than .built/java-workspace.jar must force recompile
        long jarMtime = Files.getLastModifiedTime(builtJar).toMillis();
        FileTime newerSdkTime = FileTime.fromMillis(jarMtime + 5_000L);
        Files.setLastModifiedTime(codeDir.resolve(".sdk/version.txt"), newerSdkTime);
        try (Stream<Path> libs = Files.list(codeDir.resolve(".sdk/lib"))) {
            for (Path jar : libs.filter(p -> p.getFileName().toString().startsWith("datasheet-sdk-")).toList()) {
                Files.setLastModifiedTime(jar, newerSdkTime);
            }
        }
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            JsonNode ws = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/code/workspace", null).body());
            assertEquals("OK", ws.path("status").asText(), ws.toPrettyString());
            JsonNode javaProject = findJavaProject(ws);
            assertNotNull(javaProject);
            assertEquals("javac", javaProject.path("buildTool").asText(), ws.toPrettyString());
        }

        // 4. Legacy CellPlugin source failing compilation must still expose PriceGuardPlugin as editable
        String legacySource = """
                package org.reldb.datasheet.workspace.hooks;

                import org.reldb.datasheet.sdk.ActionResponse;
                import org.reldb.datasheet.sdk.CellContext;
                import org.reldb.datasheet.sdk.CellPlugin;
                import org.reldb.datasheet.sdk.TriggerEvent;

                public class PriceGuardPlugin implements CellPlugin {
                    @Override
                    public String getName() { return "PriceGuardPlugin"; }
                    @Override
                    public void onAttach(CellContext context) {}
                    @Override
                    public ActionResponse handleTrigger(TriggerEvent event) { return ActionResponse.approve(); }
                }
                """;
        Files.writeString(priceGuardPath, legacySource, StandardCharsets.UTF_8);
        writeLegacyCellPluginJar(builtJar);
        Files.setLastModifiedTime(builtJar, FileTime.fromMillis(System.currentTimeMillis() + 60_000L));

        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            JsonNode ws = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/code/workspace", null).body());
            assertEquals("ERROR", ws.path("status").asText(), ws.toPrettyString());
            assertTrue(ws.path("errorCount").asInt() > 0, ws.toPrettyString());
            boolean hasPriceGuardDiag = false;
            for (JsonNode d : ws.path("diagnostics")) {
                if (d.path("file").asText("").contains("PriceGuardPlugin.java")) {
                    hasPriceGuardDiag = true;
                    break;
                }
            }
            assertTrue(hasPriceGuardDiag, "Expected diagnostic referencing PriceGuardPlugin.java: " + ws.toPrettyString());

            JsonNode comp = findPriceGuardComponent(ws);
            assertNotNull(comp, "Expected PriceGuardPlugin fallback component on compile error: " + ws.toPrettyString());
            assertEquals("HOOK", comp.path("kind").asText());
            assertEquals(priceGuardRel, comp.path("relativePath").asText());

            JsonNode pluginsJson = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/logic/plugins", null).body());
            assertFalse(containsPriceGuardPlugin(pluginsJson.path("plugins")),
                    "Broken Java plugin must not be reported as loaded: " + pluginsJson.toPrettyString());
        }
    }

    private static void writeLegacyCellPluginJar(Path jarPath) throws Exception {
        Files.createDirectories(jarPath.getParent());
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarPath))) {
            jos.putNextEntry(new JarEntry("META-INF/services/org.reldb.datasheet.sdk.CellPlugin"));
            jos.write("org.reldb.datasheet.workspace.hooks.PriceGuardPlugin\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
    }

    private static JsonNode findJavaProject(JsonNode ws) {
        for (JsonNode p : ws.path("projects")) {
            if ("java".equalsIgnoreCase(p.path("language").asText())) {
                return p;
            }
        }
        return null;
    }

    private static JsonNode findPriceGuardComponent(JsonNode ws) {
        for (JsonNode c : ws.path("components")) {
            if ("PriceGuardPlugin".equalsIgnoreCase(c.path("pluginName").asText())) {
                return c;
            }
        }
        return null;
    }

    private static boolean containsPriceGuardPlugin(JsonNode pluginsNode) {
        for (JsonNode p : pluginsNode) {
            if (p.isTextual() && "PriceGuardPlugin".equalsIgnoreCase(p.asText())) {
                return true;
            }
            if ("PriceGuardPlugin".equalsIgnoreCase(p.path("pluginName").asText())
                    || "PriceGuardPlugin".equalsIgnoreCase(p.path("name").asText())) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> readZipEntries(byte[] zipBytes) throws Exception {
        Set<String> names = new LinkedHashSet<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                names.add(e.getName());
            }
        }
        return names;
    }

    private static String readDatasheetManifestFromZip(byte[] zipBytes) throws Exception {
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if ("datasheet/datasheet.json".equals(e.getName())) {
                    return new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        return null;
    }
}
