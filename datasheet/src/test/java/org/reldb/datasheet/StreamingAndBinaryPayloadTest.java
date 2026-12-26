package org.reldb.datasheet;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.PayloadCodec;
import org.reldb.datasheet.config.SiteConfig;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

/**
 * Integration tests for Milestone 5: SSE/WebSocket live grid streaming and binary
 * CBOR / MessagePack payload negotiation.
 */
class StreamingAndBinaryPayloadTest {

    @Test
    void streamsLiveGridEventsViaSseAndWebSocketAndNegotiatesCborMsgPack(@TempDir Path tempDir) throws Exception {
        SiteConfig config = new SiteConfig("stream-cell", "127.0.0.1", 0, tempDir, true, null);
        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<InputStream> sseResp = null;
        WebSocket ws = null;
        try (SiteEngineServer server = new SiteEngineServer(config)) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            String wsUrl = "ws://127.0.0.1:" + server.getActualPort() + "/datasheets/default/ws/grid";

            // 1. Open SSE subscription for inventory / Inventory
            BlockingQueue<String> sseEvents = new LinkedBlockingQueue<>();
            CompletableFuture<HttpResponse<InputStream>> sseFuture = http.sendAsync(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/stream/events?datasourceId=inventory&tableName=Inventory"))
                            .header("Accept", "text/event-stream")
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            sseResp = sseFuture.get(5, TimeUnit.SECONDS);
            assertEquals(200, sseResp.statusCode());

            final HttpResponse<InputStream> activeSseResp = sseResp;
            Thread sseReader = new Thread(() -> {
                try (InputStream sseBody = activeSseResp.body();
                     BufferedReader br = new BufferedReader(new InputStreamReader(sseBody, StandardCharsets.UTF_8))) {
                    StringBuilder frame = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.isEmpty()) {
                            if (!frame.isEmpty()) {
                                sseEvents.add(frame.toString());
                                frame.setLength(0);
                            }
                        } else if (!line.startsWith(":")) {
                            frame.append(line).append('\n');
                        }
                    }
                } catch (Exception ignored) {
                }
            }, "sse-test-reader");
            sseReader.setDaemon(true);
            sseReader.start();

            String connectedSse = sseEvents.poll(5, TimeUnit.SECONDS);
            assertNotNull(connectedSse, "Expected initial SSE connected frame");
            assertTrue(connectedSse.contains("event: connected"), connectedSse);

            // 2. Open WebSocket client (initially JSON)
            BlockingQueue<Object> wsMessages = new LinkedBlockingQueue<>();
            ws = http.newWebSocketBuilder()
                    .buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
                        @Override
                        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                            wsMessages.add(data.toString());
                            webSocket.request(1);
                            return null;
                        }

                        @Override
                        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
                            byte[] bytes = new byte[data.remaining()];
                            data.get(bytes);
                            wsMessages.add(bytes);
                            webSocket.request(1);
                            return null;
                        }
                    })
                    .get(5, TimeUnit.SECONDS);

            Object firstWs = wsMessages.poll(5, TimeUnit.SECONDS);
            assertTrue(firstWs instanceof String && ((String) firstWs).contains("CONNECTED"), "WS connected frame: " + firstWs);

            // Ping / Pong over WebSocket
            ws.sendText("{\"type\":\"ping\"}", true).get(5, TimeUnit.SECONDS);
            Object pong = wsMessages.poll(5, TimeUnit.SECONDS);
            assertTrue(pong instanceof String && ((String) pong).contains("PONG"), "WS pong frame: " + pong);

            // Switch WebSocket subscription to binary CBOR format filtered to inventory/Inventory
            ws.sendText("{\"type\":\"subscribe\",\"datasourceId\":\"inventory\",\"tableName\":\"Inventory\",\"format\":\"cbor\"}", true)
                    .get(5, TimeUnit.SECONDS);
            byte[] subAckBytes = assertInstanceOf(byte[].class, wsMessages.poll(5, TimeUnit.SECONDS), "Expected binary CBOR SUBSCRIBED frame");
            Map<String, Object> subAck = PayloadCodec.decode(PayloadCodec.Format.CBOR, subAckBytes, new TypeReference<>() {});
            assertEquals("SUBSCRIBED", subAck.get("eventType"));
            assertEquals("cbor", subAck.get("format"));

            // 3. Insert a row via Content-Type: application/cbor & Accept: application/msgpack
            byte[] cborInsertBody = PayloadCodec.encode(PayloadCodec.Format.CBOR, Map.of(
                    "sku", "SKU-BIN-1",
                    "name", "CBOR Actuator",
                    "category", "Robotics",
                    "price", 320,
                    "stock", 15,
                    "status", "Active"));
            HttpResponse<byte[]> insertRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows"))
                            .header("Content-Type", "application/cbor")
                            .header("Accept", "application/msgpack")
                            .POST(HttpRequest.BodyPublishers.ofByteArray(cborInsertBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(201, insertRes.statusCode(), () -> new String(insertRes.body(), StandardCharsets.UTF_8));
            assertTrue(insertRes.headers().firstValue("Content-Type").orElse("").contains("msgpack"));
            Map<String, Object> decodedInsert = PayloadCodec.decode(
                    PayloadCodec.Format.MSGPACK, insertRes.body(), new TypeReference<>() {});
            assertEquals("APPROVED", decodedInsert.get("status"));

            // Verify both SSE and binary CBOR WebSocket receive ROW_INSERTED
            String sseInsert = sseEvents.poll(5, TimeUnit.SECONDS);
            assertNotNull(sseInsert, "Expected SSE ROW_INSERTED event");
            assertTrue(sseInsert.contains("ROW_INSERTED") && sseInsert.contains("SKU-BIN-1"), sseInsert);

            byte[] wsInsertBytes = assertInstanceOf(byte[].class, wsMessages.poll(5, TimeUnit.SECONDS), "Expected binary CBOR WS ROW_INSERTED frame");
            Map<String, Object> wsInsert = PayloadCodec.decode(
                    PayloadCodec.Format.CBOR, wsInsertBytes, new TypeReference<>() {});
            assertEquals("ROW_INSERTED", wsInsert.get("eventType"));
            assertEquals("Inventory", wsInsert.get("tableName"));

            // 4. Switch WebSocket to binary MessagePack format & update row -> verify binary MsgPack WS event
            ws.sendText("{\"type\":\"subscribe\",\"format\":\"msgpack\"}", true).get(5, TimeUnit.SECONDS);
            byte[] subMsgPackBytes = assertInstanceOf(byte[].class, wsMessages.poll(5, TimeUnit.SECONDS));
            Map<String, Object> subMsgPack = PayloadCodec.decode(
                    PayloadCodec.Format.MSGPACK, subMsgPackBytes, new TypeReference<>() {});
            assertEquals("msgpack", subMsgPack.get("format"));

            // Find pk of inserted row via ?format=cbor
            HttpResponse<byte[]> rowsCbor = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows?format=cbor"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, rowsCbor.statusCode());
            assertTrue(rowsCbor.headers().firstValue("Content-Type").orElse("").contains("cbor"));
            JsonNode rowsNode = PayloadCodec.decodeTree(PayloadCodec.Format.CBOR, rowsCbor.body());
            int newId = -1;
            for (JsonNode row : rowsNode.get("rows")) {
                if ("SKU-BIN-1".equals(row.path("sku").asText())) {
                    newId = row.path("id").asInt();
                }
            }
            assertTrue(newId > 0, "Expected inserted CBOR row to be present in ?format=cbor rows response");

            byte[] msgPackPatch = PayloadCodec.encode(PayloadCodec.Format.MSGPACK, Map.of("stock", 42));
            HttpResponse<byte[]> patchRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows/" + newId))
                            .header("Content-Type", "application/msgpack")
                            .header("Accept", "application/cbor")
                            .method("PATCH", HttpRequest.BodyPublishers.ofByteArray(msgPackPatch))
                            .build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, patchRes.statusCode());
            assertTrue(patchRes.headers().firstValue("Content-Type").orElse("").contains("cbor"));

            byte[] wsUpdateBytes = assertInstanceOf(byte[].class, wsMessages.poll(5, TimeUnit.SECONDS), "Expected binary MessagePack WS ROW_UPDATED frame");
            Map<String, Object> wsUpdate = PayloadCodec.decode(
                    PayloadCodec.Format.MSGPACK, wsUpdateBytes, new TypeReference<>() {});
            assertEquals("ROW_UPDATED", wsUpdate.get("eventType"));
        } finally {
            if (ws != null) {
                try {
                    ws.abort();
                } catch (Exception ignored) {
                }
            }
            if (sseResp != null) {
                try {
                    sseResp.body().close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
