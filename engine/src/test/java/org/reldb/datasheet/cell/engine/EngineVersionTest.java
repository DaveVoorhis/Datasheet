package org.reldb.datasheet.cell.engine;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.app.ApplicationDefinition;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.execution.LocalCellContext;
import org.reldb.datasheet.cell.engine.form.FormCell;
import org.reldb.datasheet.cell.engine.form.FormColumn;
import org.reldb.datasheet.cell.engine.form.FormDefinition;
import org.reldb.datasheet.cell.engine.form.FormRow;
import org.reldb.datasheet.cell.engine.form.FormWidget;
import org.reldb.datasheet.cell.sdk.SdkVersion;
import org.reldb.datasheet.cell.sdk.SemanticVersion;
import org.reldb.datasheet.cell.sdk.http.RestCellContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EngineVersionTest {

    @Test
    void exposesEngineAndSdkSemanticVersionsAcrossCliRestMcpAndContexts(@TempDir Path tempDir) throws Exception {
        SemanticVersion engineVer = EngineVersion.current();
        SemanticVersion sdkVer = SdkVersion.current();
        assertNotNull(engineVer);
        assertNotNull(sdkVer);
        assertTrue(EngineVersion.isSdkCompatible());
        assertEquals("Datasheet Cell Engine " + engineVer + " (SDK " + sdkVer + ")",
                CellEngineMain.formatVersionBanner());

        try (CellEngineServer server = new CellEngineServer(
                new CellConfig("ver-cell", "127.0.0.1", 0, tempDir.resolve("normal"), false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Dedicated /api/v1/version endpoint
            HttpResponse<String> verRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/version")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, verRes.statusCode());
            JsonNode verJson = JsonSupport.MAPPER.readTree(verRes.body());
            assertEquals(engineVer.toString(), verJson.path("engineVersion").asText());
            assertEquals(sdkVer.toString(), verJson.path("sdkVersion").asText());
            assertTrue(verJson.path("sdkCompatible").asBoolean());
            assertEquals("datasheet-engine", verJson.path("engine").path("component").asText());
            assertEquals(engineVer.major(), verJson.path("engine").path("major").asInt());
            assertEquals(engineVer.minor(), verJson.path("engine").path("minor").asInt());
            assertEquals(engineVer.patch(), verJson.path("engine").path("patch").asInt());
            assertEquals("datasheet-sdk", verJson.path("sdk").path("component").asText());

            // 2. /api/v1/health and /api/v1/cell/info expose version metadata
            JsonNode healthJson = JsonSupport.MAPPER.readTree(http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).body());
            assertEquals("UP", healthJson.path("status").asText());
            assertEquals(engineVer.toString(), healthJson.path("version").asText());
            assertEquals(sdkVer.toString(), healthJson.path("sdkVersion").asText());

            JsonNode infoJson = JsonSupport.MAPPER.readTree(http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/cell/info")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).body());
            assertEquals(engineVer.toString(), infoJson.path("engineVersion").asText());
            assertEquals(sdkVer.toString(), infoJson.path("sdkVersion").asText());
            assertTrue(infoJson.path("versions").path("sdkCompatible").asBoolean());

            // 3. MCP initialize serverInfo.version and get_cell_info use EngineVersion / SdkVersion
            HttpResponse<String> mcpInit = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/mcp"))
                            .header("Content-Type", "application/json")
                            .header("Accept", "application/json, text/event-stream")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "jsonrpc", "2.0",
                                    "id", 1,
                                    "method", "initialize",
                                    "params", Map.of(
                                            "protocolVersion", "2025-03-26",
                                            "capabilities", Map.of(),
                                            "clientInfo", Map.of("name", "ver-test", "version", "1.0.0"))))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, mcpInit.statusCode());
            JsonNode initJson = JsonSupport.MAPPER.readTree(mcpInit.body());
            assertEquals(engineVer.toString(),
                    initJson.path("result").path("serverInfo").path("version").asText());

            String sessionId = mcpInit.headers().firstValue("Mcp-Session-Id").orElseThrow();
            HttpResponse<String> mcpInfo = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/mcp"))
                            .header("Content-Type", "application/json")
                            .header("Accept", "application/json, text/event-stream")
                            .header("Mcp-Session-Id", sessionId)
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "jsonrpc", "2.0",
                                    "id", 2,
                                    "method", "tools/call",
                                    "params", Map.of("name", "get_cell_info", "arguments", Map.of())))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, mcpInfo.statusCode());
            JsonNode mcpCellInfo = JsonSupport.MAPPER.readTree(mcpInfo.body())
                    .path("result").path("structuredContent");
            assertEquals(engineVer.toString(), mcpCellInfo.path("engineVersion").asText());
            assertEquals(sdkVer.toString(), mcpCellInfo.path("sdkVersion").asText());

            // 4. LocalCellContext and RestCellContext expose SDK and Engine versions
            LocalCellContext localCtx = new LocalCellContext(
                    "ver-cell", null, server.getDataService(), server.getExternalDsDataService(),
                    server.getProviderRegistry(), null, null);
            assertEquals(sdkVer, localCtx.getSdkVersion());
            assertEquals(Optional.of(engineVer), localCtx.getEngineVersion());

            RestCellContext restCtx = new RestCellContext("ver-cell", baseUrl, null);
            assertEquals(sdkVer, restCtx.getSdkVersion());
            assertEquals(Optional.of(engineVer), restCtx.getEngineVersion());
        }

        // 5. Standalone app mode permits /api/v1/version while blocking workbench /api/v1/cell/info
        Path standaloneDir = tempDir.resolve("standalone");
        try (CellEngineServer setup = new CellEngineServer(
                new CellConfig("sa-ver-cell", "127.0.0.1", 0, standaloneDir, false, null))) {
            setup.start();
            setup.getFormService().saveForm(new FormDefinition(
                    "home", "Home", null, null, null, false,
                    List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                    List.of(FormCell.widget(0, 0, FormWidget.textInput("x", "X"))), Map.of()));
            setup.getApplicationService().saveApplication(new ApplicationDefinition(
                    "ver-app", "Ver App", null, "1.0.0", "home", List.of("home"), true, false, Map.of()));
            setup.getDatasheetManager().persistActive();
        }
        try (CellEngineServer standalone = new CellEngineServer(
                CellConfig.from(new String[]{"--app", "ver-app", "--data-dir", standaloneDir.toString(),
                        "--port", "0", "--host", "127.0.0.1", "--no-bootstrap"}, Map.of(), System.getProperties()));
             HttpClient http = HttpClient.newHttpClient()) {
            standalone.start();
            String baseUrl = "http://127.0.0.1:" + standalone.getActualPort();
            HttpResponse<String> verRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/version")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, verRes.statusCode());
            assertEquals(engineVer.toString(),
                    JsonSupport.MAPPER.readTree(verRes.body()).path("engineVersion").asText());

            HttpResponse<String> blockedInfo = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/cell/info")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, blockedInfo.statusCode());
            assertFalse(blockedInfo.body().isBlank());
        }
    }
}
