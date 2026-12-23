package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.server.CellEngineServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodeDebuggerIntegrationTest {

    @TempDir
    Path tempDir;

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private static HttpResponse<String> get(String url, String bearer) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).GET().timeout(Duration.ofSeconds(15));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> sendJson(String method, String url, Object body, String bearer) throws Exception {
        String json = body == null ? "" : JsonSupport.MAPPER.writeValueAsString(body);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(30))
                .method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static final class DebugWsClient implements AutoCloseable {
        final WebSocket ws;
        final BlockingQueue<JsonNode> events = new LinkedBlockingQueue<>();

        DebugWsClient(String wsUrl) throws Exception {
            StringBuilder buf = new StringBuilder();
            this.ws = HTTP.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
                        @Override
                        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                            buf.append(data);
                            if (last) {
                                try {
                                    events.put(JsonSupport.MAPPER.readTree(buf.toString()));
                                } catch (Exception ignored) {
                                }
                                buf.setLength(0);
                            }
                            webSocket.request(1);
                            return null;
                        }
                    }).get(10, TimeUnit.SECONDS);
        }

        JsonNode awaitEvent(String label, Predicate<JsonNode> pred, long timeoutSec) throws Exception {
            long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
            while (true) {
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0) {
                    throw new AssertionError("Timed out waiting for debug event: " + label);
                }
                JsonNode next = events.poll(rem, TimeUnit.MILLISECONDS);
                if (next != null && pred.test(next)) {
                    return next;
                }
            }
        }

        @Override
        public void close() {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }
        }
    }

    @Test
    void debugsJavaScriptPluginWithBreakpointsConditionLogpointSteppingAndReload() throws Exception {
        CellConfig cfg = new CellConfig("dbg-js-cell", "127.0.0.1", 0, tempDir.resolve("js"), true, null);
        try (CellEngineServer server = new CellEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String wsUrl = "ws://127.0.0.1:" + server.getActualPort() + "/datasheets/default/api/v1/ws/code/debug";

            String relPath = "js/hooks/dbg-calc.js";
            String src = String.join("\n",
                    "\"use strict\";",                                            // 1
                    "function doubleIt(n) {",                                   // 2
                    "    return n * 2;",                                        // 3
                    "}",                                                        // 4
                    "class DbgCalcHook {",                                      // 5
                    "    getName() { return \"DbgCalcHook\"; }",                // 6
                    "    handleTrigger(event) {",                               // 7
                    "        const val = Number(event.newValue || 0);",         // 8
                    "        const doubled = doubleIt(val);",                   // 9
                    "        const finalVal = doubled + 1;",                    // 10
                    "        console.log(\"calc\", finalVal);",                 // 11
                    "        return { status: \"MODIFIED\", modifiedValue: finalVal };", // 12
                    "    }",                                                    // 13
                    "}",                                                        // 14
                    "module.exports = { DbgCalcHook };"                         // 15
            );
            assertEquals(200, sendJson("PUT", base + "/datasheets/default/api/v1/code/files/" + relPath,
                    Map.of("content", src, "autoBuild", true), null).statusCode());

            try (DebugWsClient ws = new DebugWsClient(wsUrl)) {
                ws.awaitEvent("CONNECTED", e -> "CONNECTED".equals(e.path("eventType").asText()), 5);

                // Start JS debug session
                HttpResponse<String> startResp = sendJson("POST", base + "/datasheets/default/api/v1/code/debug/start",
                        Map.of("runtime", "js"), null);
                assertEquals(200, startResp.statusCode(), startResp.body());
                JsonNode startJson = JsonSupport.MAPPER.readTree(startResp.body());
                assertTrue(startJson.path("active").asBoolean(), startResp.body());

                // Set conditional breakpoint on line 9, logpoint on line 10
                HttpResponse<String> bpResp = sendJson("PUT", base + "/datasheets/default/api/v1/code/debug/breakpoints", Map.of(
                        "file", relPath,
                        "breakpoints", List.of(
                                Map.of("file", relPath, "line", 9, "enabled", true, "condition", "val > 10"),
                                Map.of("file", relPath, "line", 10, "enabled", true, "logMessage", "doubled={doubled}")
                        )
                ), null);
                assertEquals(200, bpResp.statusCode(), bpResp.body());

                // First call: val=5 (condition false) -> must NOT pause, must still emit logpoint
                HttpResponse<String> skipCall = sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                        "pluginName", "DbgCalcHook", "kind", "HOOK",
                        "payload", Map.of("eventType", "UPDATE", "newValue", 5)
                ), null);
                assertEquals(200, skipCall.statusCode(), skipCall.body());
                JsonNode skipJson = JsonSupport.MAPPER.readTree(skipCall.body());
                assertTrue(skipJson.path("ok").asBoolean(), skipCall.body());
                assertEquals(11, skipJson.path("result").path("modifiedValue").asInt());
                JsonNode lpEvt = ws.awaitEvent("JS logpoint",
                        e -> "CONSOLE".equals(e.path("eventType").asText())
                                && "logpoint".equals(e.path("entry").path("level").asText()), 5);
                assertTrue(lpEvt.path("entry").path("message").asText().contains("doubled=10"), lpEvt.toString());

                // Second call: val=20 (condition true) -> pauses at line 9
                CompletableFuture<HttpResponse<String>> pausedCall = CompletableFuture.supplyAsync(() -> {
                    try {
                        return sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                                "pluginName", "DbgCalcHook", "kind", "HOOK",
                                "payload", Map.of("eventType", "UPDATE", "newValue", 20)
                        ), null);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });

                JsonNode paused = ws.awaitEvent("JS PAUSED line 9",
                        e -> "PAUSED".equals(e.path("eventType").asText()), 10);
                JsonNode ps = paused.path("pausedState");
                assertEquals("js", ps.path("runtime").asText());
                assertEquals(relPath, ps.path("file").asText());
                assertEquals(9, ps.path("line").asInt());
                String frameId = ps.path("frames").get(0).path("frameId").asText();

                // Evaluate expression in paused frame
                JsonNode evalJson = JsonSupport.MAPPER.readTree(sendJson("POST", base + "/datasheets/default/api/v1/code/debug/evaluate",
                        Map.of("runtime", "js", "frameId", frameId, "expression", "val + 5"), null).body());
                assertTrue(evalJson.path("ok").asBoolean(), evalJson.toString());
                assertEquals("25", evalJson.path("value").asText());

                // Step Into doubleIt -> line 3
                assertEquals(200, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command",
                        Map.of("action", "stepInto", "runtime", "js"), null).statusCode());
                JsonNode steppedIn = ws.awaitEvent("JS stepInto line 3",
                        e -> "PAUSED".equals(e.path("eventType").asText()), 10);
                assertEquals(3, steppedIn.path("pausedState").path("line").asInt());

                // Step Out -> back in handleTrigger
                assertEquals(200, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command",
                        Map.of("action", "stepOut", "runtime", "js"), null).statusCode());
                ws.awaitEvent("JS stepOut",
                        e -> "PAUSED".equals(e.path("eventType").asText()), 10);

                // Continue -> finishes invocation
                assertEquals(200, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command",
                        Map.of("action", "continue", "runtime", "js"), null).statusCode());
                HttpResponse<String> finishedResp = pausedCall.get(10, TimeUnit.SECONDS);
                JsonNode finishedJson = JsonSupport.MAPPER.readTree(finishedResp.body());
                assertEquals(41, finishedJson.path("result").path("modifiedValue").asInt(), finishedResp.body());

                // Hot-reload file & verify breakpoint still hits after reload
                String updatedSrc = src.replace("doubled + 1", "doubled + 7");
                assertEquals(200, sendJson("PUT", base + "/datasheets/default/api/v1/code/files/" + relPath,
                        Map.of("content", updatedSrc, "autoBuild", true), null).statusCode());
                CompletableFuture<HttpResponse<String>> reloadCall = CompletableFuture.supplyAsync(() -> {
                    try {
                        return sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                                "pluginName", "DbgCalcHook", "kind", "HOOK",
                                "payload", Map.of("eventType", "UPDATE", "newValue", 20)
                        ), null);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
                JsonNode reloadedPause = ws.awaitEvent("JS reload pause",
                        e -> "PAUSED".equals(e.path("eventType").asText()), 10);
                assertEquals(9, reloadedPause.path("pausedState").path("line").asInt());
                assertEquals(200, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command",
                        Map.of("action", "continue", "runtime", "js"), null).statusCode());
                assertEquals(47, JsonSupport.MAPPER.readTree(reloadCall.get(10, TimeUnit.SECONDS).body())
                        .path("result").path("modifiedValue").asInt());

                assertEquals(200, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/stop", Map.of("runtime", "js"), null).statusCode());
            }
        }
    }

    @Test
    void debugsPythonPluginWithBreakpointsVariablesExpansionLogpointSteppingAndReload() throws Exception {
        CellConfig cfg = new CellConfig("dbg-py-cell", "127.0.0.1", 0, tempDir.resolve("py"), true, null);
        try (CellEngineServer server = new CellEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String wsUrl = "ws://127.0.0.1:" + server.getActualPort() + "/datasheets/default/api/v1/ws/code/debug";

            String relPath = "python/hooks/dbg_py.py";
            String src = String.join("\n",
                    "def triple(x):",                                    // 1
                    "    return x * 3",                                  // 2
                    "",                                                  // 3
                    "class DbgPyHook:",                                  // 4
                    "    def get_name(self):",                           // 5
                    "        return \"DbgPyHook\"",                      // 6
                    "",                                                  // 7
                    "    def handle_trigger(self, event):",              // 8
                    "        val = int(event.get(\"newValue\", 0))",     // 9
                    "        info = {\"raw\": val, \"nested\": [1, 2]}", // 10
                    "        res = triple(val)",                         // 11
                    "        out = res + 2",                             // 12
                    "        print(\"py_out\", out)",                    // 13
                    "        return {\"status\": \"MODIFIED\", \"modifiedValue\": out}" // 14
            );
            assertEquals(200, sendJson("PUT", base + "/datasheets/default/api/v1/code/files/" + relPath,
                    Map.of("content", src, "autoBuild", true), null).statusCode());

            try (DebugWsClient ws = new DebugWsClient(wsUrl)) {
                ws.awaitEvent("CONNECTED", e -> "CONNECTED".equals(e.path("eventType").asText()), 5);

                HttpResponse<String> startResp = sendJson("POST", base + "/datasheets/default/api/v1/code/debug/start",
                        Map.of("runtime", "python"), null);
                assertEquals(200, startResp.statusCode(), startResp.body());
                assertTrue(JsonSupport.MAPPER.readTree(startResp.body()).path("active").asBoolean(), startResp.body());

                sendJson("PUT", base + "/datasheets/default/api/v1/code/debug/breakpoints", Map.of(
                        "file", relPath,
                        "breakpoints", List.of(
                                Map.of("file", relPath, "line", 11, "enabled", true, "condition", "val >= 10"),
                                Map.of("file", relPath, "line", 12, "enabled", true, "logMessage", "py_res={res}")
                        )
                ), null);

                // Condition false -> no pause, logpoint emitted
                JsonNode skipJson = JsonSupport.MAPPER.readTree(sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                        "pluginName", "DbgPyHook", "kind", "HOOK",
                        "payload", Map.of("eventType", "UPDATE", "newValue", 3)
                ), null).body());
                assertEquals(11, skipJson.path("result").path("modifiedValue").asInt(), skipJson.toString());
                JsonNode lp = ws.awaitEvent("Python logpoint",
                        e -> "CONSOLE".equals(e.path("eventType").asText())
                                && "logpoint".equals(e.path("entry").path("level").asText()), 5);
                assertTrue(lp.path("entry").path("message").asText().contains("py_res=9"), lp.toString());

                // Condition true -> pause at line 11
                CompletableFuture<HttpResponse<String>> pausedCall = CompletableFuture.supplyAsync(() -> {
                    try {
                        return sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                                "pluginName", "DbgPyHook", "kind", "HOOK",
                                "payload", Map.of("eventType", "UPDATE", "newValue", 10)
                        ), null);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });

                JsonNode paused = ws.awaitEvent("Python PAUSED line 11",
                        e -> "PAUSED".equals(e.path("eventType").asText()), 10);
                JsonNode ps = paused.path("pausedState");
                assertEquals("python", ps.path("runtime").asText());
                assertEquals(relPath, ps.path("file").asText());
                assertEquals(11, ps.path("line").asInt());
                String frameId = ps.path("frames").get(0).path("frameId").asText();

                // Verify local dict 'info' is expandable via variablesReference
                long infoRef = 0;
                for (JsonNode v : ps.path("variables")) {
                    if ("info".equals(v.path("name").asText())) {
                        infoRef = v.path("variablesReference").asLong(0);
                    }
                }
                assertTrue(infoRef > 0, "Expected expandable dict 'info' in Python locals: " + ps.path("variables"));
                JsonNode expanded = JsonSupport.MAPPER.readTree(sendJson("POST", base + "/datasheets/default/api/v1/code/debug/variables",
                        Map.of("runtime", "python", "frameId", frameId, "variablesReference", infoRef), null).body());
                assertTrue(expanded.path("variables").toString().contains("raw"), expanded.toString());

                // Evaluate expression
                JsonNode evalRes = JsonSupport.MAPPER.readTree(sendJson("POST", base + "/datasheets/default/api/v1/code/debug/evaluate",
                        Map.of("runtime", "python", "frameId", frameId, "expression", "val * 5"), null).body());
                assertTrue(evalRes.path("ok").asBoolean(), evalRes.toString());
                assertEquals("50", evalRes.path("value").asText());

                // Step Into triple() -> line 2
                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command", Map.of("action", "stepInto", "runtime", "python"), null);
                JsonNode stepIn = ws.awaitEvent("Python stepInto",
                        e -> "PAUSED".equals(e.path("eventType").asText()), 10);
                assertEquals(2, stepIn.path("pausedState").path("line").asInt());

                // Step Out -> back to handle_trigger
                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command", Map.of("action", "stepOut", "runtime", "python"), null);
                ws.awaitEvent("Python stepOut",
                        e -> "PAUSED".equals(e.path("eventType").asText()), 10);

                // Continue -> finishes and emits stdout print capture
                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command", Map.of("action", "continue", "runtime", "python"), null);
                assertEquals(32, JsonSupport.MAPPER.readTree(pausedCall.get(10, TimeUnit.SECONDS).body())
                        .path("result").path("modifiedValue").asInt());
                JsonNode stdoutEvt = ws.awaitEvent("Python stdout",
                        e -> "CONSOLE".equals(e.path("eventType").asText())
                                && e.path("entry").path("message").asText().contains("py_out 32"), 5);
                assertNotNull(stdoutEvt);

                // Hot-reload Python file & verify breakpoint rebinds
                String reloadedSrc = src.replace("res + 2", "res + 9");
                assertEquals(200, sendJson("PUT", base + "/datasheets/default/api/v1/code/files/" + relPath,
                        Map.of("content", reloadedSrc, "autoBuild", true), null).statusCode());
                CompletableFuture<HttpResponse<String>> reloadCall = CompletableFuture.supplyAsync(() -> {
                    try {
                        return sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                                "pluginName", "DbgPyHook", "kind", "HOOK",
                                "payload", Map.of("eventType", "UPDATE", "newValue", 10)
                        ), null);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
                JsonNode reloadedPause = ws.awaitEvent("Python reload pause",
                        e -> "PAUSED".equals(e.path("eventType").asText()), 10);
                assertEquals(11, reloadedPause.path("pausedState").path("line").asInt());
                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command", Map.of("action", "continue", "runtime", "python"), null);
                assertEquals(39, JsonSupport.MAPPER.readTree(reloadCall.get(10, TimeUnit.SECONDS).body())
                        .path("result").path("modifiedValue").asInt());

                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/stop", Map.of("runtime", "python"), null);
            }
        }
    }

    @Test
    void debugsJavaPluginWithJdiBreakpointsLocalsEvalSteppingAndHotReload() throws Exception {
        CellConfig cfg = new CellConfig("dbg-java-cell", "127.0.0.1", 0, tempDir.resolve("java"), true, null);
        try (CellEngineServer server = new CellEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String wsUrl = "ws://127.0.0.1:" + server.getActualPort() + "/datasheets/default/api/v1/ws/code/debug";

            String relPath = "java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java";
            try (DebugWsClient ws = new DebugWsClient(wsUrl)) {
                ws.awaitEvent("CONNECTED", e -> "CONNECTED".equals(e.path("eventType").asText()), 5);

                HttpResponse<String> startResp = sendJson("POST", base + "/datasheets/default/api/v1/code/debug/start",
                        Map.of("runtime", "java"), null);
                assertEquals(200, startResp.statusCode(), startResp.body());
                assertTrue(JsonSupport.MAPPER.readTree(startResp.body()).path("active").asBoolean(), startResp.body());

                // Line 56 in PriceGuardPlugin.java is: if (Double.isFinite(oldPrice) && oldPrice > 0 && newPrice > oldPrice * MAX_INCREASE_FACTOR)
                // Put conditional breakpoint at line 56 (newPrice > 100) and logpoint at line 46 (if newPrice < 0)
                HttpResponse<String> bpResp = sendJson("PUT", base + "/datasheets/default/api/v1/code/debug/breakpoints", Map.of(
                        "file", relPath,
                        "breakpoints", List.of(
                                Map.of("file", relPath, "line", 56, "enabled", true, "condition", "newPrice > 100"),
                                Map.of("file", relPath, "line", 46, "enabled", true, "logMessage", "checking={newPrice}")
                        )
                ), null);
                assertEquals(200, bpResp.statusCode(), bpResp.body());

                // Call 1: newPrice=50 (condition false at line 56) -> must NOT pause, must emit logpoint at line 46
                HttpResponse<String> skipResp = sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                        "pluginName", "PriceGuardPlugin", "kind", "HOOK",
                        "payload", Map.of("eventType", "UPDATE", "datasourceId", "inventory", "tableName", "Inventory",
                                "columnName", "price", "oldValue", 45.0, "newValue", 50.0)
                ), null);
                assertEquals(200, skipResp.statusCode(), skipResp.body());
                assertEquals("APPROVED", JsonSupport.MAPPER.readTree(skipResp.body()).path("result").path("status").asText());
                JsonNode lp = ws.awaitEvent("Java logpoint",
                        e -> "CONSOLE".equals(e.path("eventType").asText())
                                && "logpoint".equals(e.path("entry").path("level").asText()), 5);
                assertTrue(lp.path("entry").path("message").asText().contains("checking=50.0"), lp.toString());

                // Call 2: newPrice=150, oldPrice=100 -> pauses at line 56
                CompletableFuture<HttpResponse<String>> pausedCall = CompletableFuture.supplyAsync(() -> {
                    try {
                        return sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                                "pluginName", "PriceGuardPlugin", "kind", "HOOK",
                                "payload", Map.of("eventType", "UPDATE", "datasourceId", "inventory", "tableName", "Inventory",
                                        "columnName", "price", "oldValue", 100.0, "newValue", 150.0)
                        ), null);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });

                JsonNode paused = ws.awaitEvent("Java PAUSED line 56",
                        e -> "PAUSED".equals(e.path("eventType").asText()), 15);
                JsonNode ps = paused.path("pausedState");
                assertEquals("java", ps.path("runtime").asText());
                assertEquals(relPath, ps.path("file").asText());
                assertEquals(56, ps.path("line").asInt());
                String frameId = ps.path("frames").get(0).path("frameId").asText();

                // Verify real local variable names from javac -g (newPrice, oldPrice, event, this)
                String varsStr = ps.path("variables").toString();
                assertTrue(varsStr.contains("newPrice") && varsStr.contains("oldPrice") && varsStr.contains("event"),
                        "Expected local variables in JDI frame: " + varsStr);

                // Evaluate expressions in paused JDI frame
                JsonNode evalNum = JsonSupport.MAPPER.readTree(sendJson("POST", base + "/datasheets/default/api/v1/code/debug/evaluate",
                        Map.of("runtime", "java", "frameId", frameId, "expression", "newPrice > oldPrice"), null).body());
                assertTrue(evalNum.path("ok").asBoolean(), evalNum.toString());
                assertEquals("true", evalNum.path("value").asText());

                JsonNode evalCall = JsonSupport.MAPPER.readTree(sendJson("POST", base + "/datasheets/default/api/v1/code/debug/evaluate",
                        Map.of("runtime", "java", "frameId", frameId, "expression", "event.getColumnName()"), null).body());
                assertTrue(evalCall.path("ok").asBoolean(), evalCall.toString());
                assertTrue(evalCall.path("value").asText().contains("price"), evalCall.toString());

                // Step Over -> line 57
                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command", Map.of("action", "stepOver", "runtime", "java"), null);
                JsonNode stepped = ws.awaitEvent("Java stepOver",
                        e -> "PAUSED".equals(e.path("eventType").asText()), 10);
                assertTrue(stepped.path("pausedState").path("line").asInt() >= 57, stepped.toString());

                // Continue -> finishes with REJECTED
                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command", Map.of("action", "continue", "runtime", "java"), null);
                JsonNode finished = JsonSupport.MAPPER.readTree(pausedCall.get(15, TimeUnit.SECONDS).body());
                assertEquals("REJECTED", finished.path("result").path("status").asText(), finished.toString());

                // Hot-reload Java plugin (bump MAX_INCREASE_FACTOR to 2.00) -> breakpoint must rebind via ClassPrepareRequest
                String original = JsonSupport.MAPPER.readTree(get(base + "/datasheets/default/api/v1/code/files/" + relPath, null).body())
                        .path("content").asText();
                String modified = original.replace("1.20", "2.00");
                assertEquals(200, sendJson("PUT", base + "/datasheets/default/api/v1/code/files/" + relPath,
                        Map.of("content", modified, "autoBuild", true), null).statusCode());

                CompletableFuture<HttpResponse<String>> reloadCall = CompletableFuture.supplyAsync(() -> {
                    try {
                        return sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                                "pluginName", "PriceGuardPlugin", "kind", "HOOK",
                                "payload", Map.of("eventType", "UPDATE", "datasourceId", "inventory", "tableName", "Inventory",
                                        "columnName", "price", "oldValue", 100.0, "newValue", 150.0)
                        ), null);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
                JsonNode reloadedPause = ws.awaitEvent("Java reload PAUSED",
                        e -> "PAUSED".equals(e.path("eventType").asText()), 15);
                assertEquals(56, reloadedPause.path("pausedState").path("line").asInt());
                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command", Map.of("action", "continue", "runtime", "java"), null);
                JsonNode reloadedDone = JsonSupport.MAPPER.readTree(reloadCall.get(15, TimeUnit.SECONDS).body());
                assertEquals("APPROVED", reloadedDone.path("result").path("status").asText(), reloadedDone.toString());

                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/stop", Map.of("runtime", "java"), null);
            }
        }
    }

    @Test
    void enforcesAdminAndStrictContainerSecurityGates() throws Exception {
        String secret = "super-secret-debug-test-key-1234567890";
        CellConfig authCfg = new CellConfig("dbg-auth-cell", "127.0.0.1", 0, tempDir.resolve("auth"), true, null)
                .withAuth(true, secret, null, null, "https://idp.dbg.local", "datasheet-dbg");
        String userToken = JwtVerifier.signHs256(secret, Map.of(
                "sub", "viewer",
                "iss", "https://idp.dbg.local",
                "aud", "datasheet-dbg",
                "exp", Instant.now().getEpochSecond() + 3600,
                "roles", List.of("viewer")));

        try (CellEngineServer server = new CellEngineServer(authCfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            assertEquals(403, get(base + "/datasheets/default/api/v1/code/debug/status", userToken).statusCode());
            assertEquals(403, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/start", Map.of("runtime", "js"), userToken).statusCode());
            assertEquals(403, sendJson("PUT", base + "/datasheets/default/api/v1/code/debug/breakpoints", Map.of("breakpoints", List.of()), userToken).statusCode());
        }

        // Strict container mode must report supported=false and reject /start with 403
        CellConfig containerCfg = new CellConfig(
                "dbg-container-cell", "127.0.0.1", 0, tempDir.resolve("container"), false,
                "http://127.0.0.1:19999");
        try (CellEngineServer server = new CellEngineServer(containerCfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            JsonNode status = JsonSupport.MAPPER.readTree(get(base + "/datasheets/default/api/v1/code/debug/status", null).body());
            assertFalse(status.path("supported").asBoolean(), status.toString());
            assertEquals(403, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/start", Map.of("runtime", "js"), null).statusCode());
        }
    }

    @Test
    void supportsMuteAllBreakpointsRunToCursorExceptionsAndRestartAcrossRuntimes() throws Exception {
        CellConfig cfg = new CellConfig("dbg-ext-cell", "127.0.0.1", 0, tempDir.resolve("ext"), true, null);
        try (CellEngineServer server = new CellEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String wsUrl = "ws://127.0.0.1:" + server.getActualPort() + "/datasheets/default/api/v1/ws/code/debug";

            String jsPath = "js/hooks/dbg-ext.js";
            String jsSrc = String.join("\n",
                    "\"use strict\";",                                               // 1
                    "class DbgExtJsHook {",                                         // 2
                    "    getName() { return \"DbgExtJsHook\"; }",                   // 3
                    "    handleTrigger(event) {",                                  // 4
                    "        const val = Number(event.newValue || 0);",            // 5
                    "        if (val < 0) { throw new Error(\"neg-js\"); }",       // 6
                    "        const doubled = val * 2;",                            // 7
                    "        const finalVal = doubled + 10;",                      // 8
                    "        return { status: \"MODIFIED\", modifiedValue: finalVal };", // 9
                    "    }",                                                       // 10
                    "}",                                                           // 11
                    "module.exports = { DbgExtJsHook };"                           // 12
            );
            assertEquals(200, sendJson("PUT", base + "/datasheets/default/api/v1/code/files/" + jsPath,
                    Map.of("content", jsSrc, "autoBuild", true), null).statusCode());

            String pyPath = "python/hooks/dbg_ext.py";
            String pySrc = String.join("\n",
                    "class DbgExtPyHook:",                                          // 1
                    "    def get_name(self):",                                      // 2
                    "        return \"DbgExtPyHook\"",                              // 3
                    "    def handle_trigger(self, event):",                         // 4
                    "        val = int(event.get(\"newValue\", 0))",                // 5
                    "        try:",                                                 // 6
                    "            _ = 1 / (1 if val != -2 else 0)",                  // 7
                    "        except ZeroDivisionError:",                            // 8
                    "            pass",                                             // 9
                    "        if val == -1:",                                        // 10
                    "            raise ValueError(\"neg-py\")",                     // 11
                    "        doubled = val * 2",                                    // 12
                    "        final_val = doubled + 5",                              // 13
                    "        return {\"status\": \"MODIFIED\", \"modifiedValue\": final_val}" // 14
            );
            assertEquals(200, sendJson("PUT", base + "/datasheets/default/api/v1/code/files/" + pyPath,
                    Map.of("content", pySrc, "autoBuild", true), null).statusCode());

            String javaPath = "java/src/main/java/org/reldb/datasheet/workspace/hooks/DbgExtJavaHook.java";
            String javaSrc = String.join("\n",
                    "package org.reldb.datasheet.workspace.hooks;",                 // 1
                    "import org.reldb.datasheet.sdk.ActionResponse;",               // 2
                    "import org.reldb.datasheet.sdk.CellContext;",                  // 3
                    "import org.reldb.datasheet.sdk.CellPlugin;",                   // 4
                    "import org.reldb.datasheet.sdk.TriggerEvent;",                 // 5
                    "public class DbgExtJavaHook implements CellPlugin {",          // 6
                    "    @Override public String getName() { return \"DbgExtJavaHook\"; }", // 7
                    "    @Override public void onAttach(CellContext c) {}",         // 8
                    "    @Override public ActionResponse handleTrigger(TriggerEvent event) {", // 9
                    "        int val = (int) Math.round(event.getNewValue().asDouble());", // 10
                    "        try { if (val == -2) throw new IllegalStateException(\"caught\"); } catch (IllegalStateException ignored) {}", // 11
                    "        if (val == -1) throw new IllegalArgumentException(\"neg-java\");", // 12
                    "        int doubled = val * 2;",                               // 13
                    "        int finalVal = doubled + 3;",                          // 14
                    "        return ActionResponse.modify(finalVal);",              // 15
                    "    }",                                                        // 16
                    "}"                                                             // 17
            );
            assertEquals(200, sendJson("PUT", base + "/datasheets/default/api/v1/code/files/" + javaPath,
                    Map.of("content", javaSrc, "autoBuild", true), null).statusCode());

            try (DebugWsClient ws = new DebugWsClient(wsUrl)) {
                ws.awaitEvent("CONNECTED", e -> "CONNECTED".equals(e.path("eventType").asText()), 5);

                // Start all three runtimes
                JsonNode startJson = JsonSupport.MAPPER.readTree(
                        sendJson("POST", base + "/datasheets/default/api/v1/code/debug/start",
                                Map.of("runtimes", List.of("java", "python", "js")), null).body());
                assertTrue(startJson.path("active").asBoolean(), startJson.toString());

                // Set breakpoints across all three
                assertEquals(200, sendJson("PUT", base + "/datasheets/default/api/v1/code/debug/breakpoints", Map.of(
                        "file", jsPath,
                        "breakpoints", List.of(Map.of("file", jsPath, "line", 5, "enabled", true, "condition", "true"))
                ), null).statusCode());
                assertEquals(200, sendJson("PUT", base + "/datasheets/default/api/v1/code/debug/breakpoints", Map.of(
                        "file", pyPath,
                        "breakpoints", List.of(Map.of("file", pyPath, "line", 5, "enabled", true))
                ), null).statusCode());
                assertEquals(200, sendJson("PUT", base + "/datasheets/default/api/v1/code/debug/breakpoints", Map.of(
                        "file", javaPath,
                        "breakpoints", List.of(Map.of("file", javaPath, "line", 10, "enabled", true))
                ), null).statusCode());

                // 1. Mute all breakpoints -> invocations complete without pausing, preserving metadata
                JsonNode mutedStatus = JsonSupport.MAPPER.readTree(
                        sendJson("PUT", base + "/datasheets/default/api/v1/code/debug/options",
                                Map.of("breakpointsMuted", true), null).body());
                assertTrue(mutedStatus.path("breakpointsMuted").asBoolean(), mutedStatus.toString());
                assertEquals(3, mutedStatus.path("breakpoints").size(), mutedStatus.toString());

                assertEquals(20, JsonSupport.MAPPER.readTree(sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                        "pluginName", "DbgExtJsHook", "kind", "HOOK",
                        "payload", Map.of("eventType", "UPDATE", "newValue", 5)
                ), null).body()).path("result").path("modifiedValue").asInt());
                assertEquals(15, JsonSupport.MAPPER.readTree(sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                        "pluginName", "DbgExtPyHook", "kind", "HOOK",
                        "payload", Map.of("eventType", "UPDATE", "newValue", 5)
                ), null).body()).path("result").path("modifiedValue").asInt());
                assertEquals(13, JsonSupport.MAPPER.readTree(sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                        "pluginName", "DbgExtJavaHook", "kind", "HOOK",
                        "payload", Map.of("eventType", "UPDATE", "newValue", 5)
                ), null).body()).path("result").path("modifiedValue").asInt());

                // Unmute -> breakpoints preserved and hit again
                JsonNode unmutedStatus = JsonSupport.MAPPER.readTree(
                        sendJson("PUT", base + "/datasheets/default/api/v1/code/debug/options",
                                Map.of("breakpointsMuted", false), null).body());
                assertFalse(unmutedStatus.path("breakpointsMuted").asBoolean());
                assertTrue(unmutedStatus.path("breakpoints").toString().contains("\"condition\":\"true\""));

                // 2. Restart single runtime (js) preserves breakpoints
                JsonNode restarted = JsonSupport.MAPPER.readTree(
                        sendJson("POST", base + "/datasheets/default/api/v1/code/debug/restart",
                                Map.of("runtime", "js"), null).body());
                assertTrue(restarted.path("active").asBoolean(), restarted.toString());
                assertEquals(3, restarted.path("breakpoints").size());

                // 3. Run to Cursor across JS, Python, Java (and verify one-shot)
                // JS: pause at line 5, runToCursor -> line 8
                CompletableFuture<HttpResponse<String>> jsCall = invokeAsync(base, "DbgExtJsHook", 6);
                JsonNode jsPaused = ws.awaitEvent("JS pause 5", e -> "PAUSED".equals(e.path("eventType").asText())
                        && "js".equals(e.path("pausedState").path("runtime").asText()), 10);
                assertEquals(5, jsPaused.path("pausedState").path("line").asInt());
                assertEquals(200, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command",
                        Map.of("action", "runToCursor", "runtime", "js", "file", jsPath, "line", 8), null).statusCode());
                JsonNode jsCursor = ws.awaitEvent("JS runToCursor 8", e -> "PAUSED".equals(e.path("eventType").asText())
                        && "js".equals(e.path("pausedState").path("runtime").asText()), 10);
                assertEquals(8, jsCursor.path("pausedState").path("line").asInt());
                assertEquals(200, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command",
                        Map.of("action", "continue", "runtime", "js"), null).statusCode());
                assertEquals(22, JsonSupport.MAPPER.readTree(jsCall.get(10, TimeUnit.SECONDS).body())
                        .path("result").path("modifiedValue").asInt());

                // Python: pause at line 5, runToCursor -> line 13
                CompletableFuture<HttpResponse<String>> pyCall = invokeAsync(base, "DbgExtPyHook", 6);
                JsonNode pyPaused = ws.awaitEvent("PY pause 5", e -> "PAUSED".equals(e.path("eventType").asText())
                        && "python".equals(e.path("pausedState").path("runtime").asText()), 10);
                assertEquals(5, pyPaused.path("pausedState").path("line").asInt());
                assertEquals(200, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command",
                        Map.of("action", "runToCursor", "runtime", "python", "file", pyPath, "line", 13), null).statusCode());
                JsonNode pyCursor = ws.awaitEvent("PY runToCursor 13", e -> "PAUSED".equals(e.path("eventType").asText())
                        && "python".equals(e.path("pausedState").path("runtime").asText()), 10);
                assertEquals(13, pyCursor.path("pausedState").path("line").asInt());
                assertEquals(200, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command",
                        Map.of("action", "continue", "runtime", "python"), null).statusCode());
                assertEquals(17, JsonSupport.MAPPER.readTree(pyCall.get(10, TimeUnit.SECONDS).body())
                        .path("result").path("modifiedValue").asInt());

                // Java: pause at line 10, runToCursor -> line 14
                CompletableFuture<HttpResponse<String>> javaCall = invokeAsync(base, "DbgExtJavaHook", 6);
                JsonNode javaPaused = ws.awaitEvent("JAVA pause 10", e -> "PAUSED".equals(e.path("eventType").asText())
                        && "java".equals(e.path("pausedState").path("runtime").asText()), 15);
                assertEquals(10, javaPaused.path("pausedState").path("line").asInt());
                assertEquals(200, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command",
                        Map.of("action", "runToCursor", "runtime", "java", "file", javaPath, "line", 14), null).statusCode());
                JsonNode javaCursor = ws.awaitEvent("JAVA runToCursor 14", e -> "PAUSED".equals(e.path("eventType").asText())
                        && "java".equals(e.path("pausedState").path("runtime").asText()), 10);
                assertEquals(14, javaCursor.path("pausedState").path("line").asInt());
                assertEquals(200, sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command",
                        Map.of("action", "continue", "runtime", "java"), null).statusCode());
                assertEquals(15, JsonSupport.MAPPER.readTree(javaCall.get(10, TimeUnit.SECONDS).body())
                        .path("result").path("modifiedValue").asInt());

                // 4. Mute breakpoints & enable Break on Uncaught Exceptions
                sendJson("PUT", base + "/datasheets/default/api/v1/code/debug/options",
                        Map.of("breakpointsMuted", true, "breakOnUncaughtExceptions", true), null);

                // Caught exceptions in Python and Java must NOT pause
                assertEquals(1, JsonSupport.MAPPER.readTree(
                        sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                                "pluginName", "DbgExtPyHook", "kind", "HOOK",
                                "payload", Map.of("eventType", "UPDATE", "newValue", -2)
                        ), null).body()).path("result").path("modifiedValue").asInt());
                assertEquals(-1, JsonSupport.MAPPER.readTree(
                        sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                                "pluginName", "DbgExtJavaHook", "kind", "HOOK",
                                "payload", Map.of("eventType", "UPDATE", "newValue", -2)
                        ), null).body()).path("result").path("modifiedValue").asInt());

                // Uncaught exception in JS pauses with reason=exception
                CompletableFuture<HttpResponse<String>> jsExc = invokeAsync(base, "DbgExtJsHook", -1);
                JsonNode jsExcPaused = ws.awaitEvent("JS exception pause", e -> "PAUSED".equals(e.path("eventType").asText())
                        && "js".equals(e.path("pausedState").path("runtime").asText())
                        && "exception".equals(e.path("pausedState").path("reason").asText()), 10);
                assertEquals(jsPath, jsExcPaused.path("pausedState").path("file").asText());
                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command", Map.of("action", "continue", "runtime", "js"), null);
                assertNotNull(jsExc.get(10, TimeUnit.SECONDS));

                // Uncaught exception in Python pauses with reason=exception
                CompletableFuture<HttpResponse<String>> pyExc = invokeAsync(base, "DbgExtPyHook", -1);
                JsonNode pyExcPaused = ws.awaitEvent("PY exception pause", e -> "PAUSED".equals(e.path("eventType").asText())
                        && "python".equals(e.path("pausedState").path("runtime").asText())
                        && "exception".equals(e.path("pausedState").path("reason").asText()), 10);
                assertEquals(pyPath, pyExcPaused.path("pausedState").path("file").asText());
                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command", Map.of("action", "continue", "runtime", "python"), null);
                assertNotNull(pyExc.get(10, TimeUnit.SECONDS));

                // Uncaught exception in Java pauses with reason=exception
                CompletableFuture<HttpResponse<String>> javaExc = invokeAsync(base, "DbgExtJavaHook", -1);
                JsonNode javaExcPaused = ws.awaitEvent("JAVA exception pause", e -> "PAUSED".equals(e.path("eventType").asText())
                        && "java".equals(e.path("pausedState").path("runtime").asText())
                        && "exception".equals(e.path("pausedState").path("reason").asText()), 10);
                assertEquals(javaPath, javaExcPaused.path("pausedState").path("file").asText());
                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/command", Map.of("action", "continue", "runtime", "java"), null);
                assertNotNull(javaExc.get(10, TimeUnit.SECONDS));

                sendJson("POST", base + "/datasheets/default/api/v1/code/debug/stop", Map.of("runtime", "all"), null);
            }
        }
    }

    private static CompletableFuture<HttpResponse<String>> invokeAsync(String base, String pluginName, int newValue) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return sendJson("POST", base + "/datasheets/default/api/v1/code/debug/invoke", Map.of(
                        "pluginName", pluginName, "kind", "HOOK",
                        "payload", Map.of("eventType", "UPDATE", "newValue", newValue)
                ), null);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }
}
