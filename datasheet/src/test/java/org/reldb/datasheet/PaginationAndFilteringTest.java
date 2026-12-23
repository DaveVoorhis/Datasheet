package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.catalog.PageCursor;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.sdk.QueryResult;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

class PaginationAndFilteringTest {

    @Test
    void pageCursorRoundTripsKeysetOffsetAndRemoteAndRejectsInvalid() {
        String keysetToken = PageCursor.keyset(PageCursor.DIR_NEXT, 42, 1001L).encode();
        PageCursor keyset = PageCursor.decode(keysetToken);
        assertNotNull(keyset);
        assertEquals(PageCursor.MODE_KEYSET, keyset.mode());
        assertEquals(PageCursor.DIR_NEXT, keyset.dir());
        assertEquals(42, ((Number) keyset.sortValue()).intValue());
        assertEquals(1001L, ((Number) keyset.pkValue()).longValue());

        String nullSortToken = PageCursor.keyset(PageCursor.DIR_PREV, null, "pk-9").encode();
        PageCursor nullSort = PageCursor.decode(nullSortToken);
        assertNotNull(nullSort);
        assertEquals(PageCursor.DIR_PREV, nullSort.dir());
        assertNull(nullSort.sortValue());
        assertEquals("pk-9", nullSort.pkValue());

        String offsetToken = PageCursor.offset(250).encode();
        PageCursor offset = PageCursor.decode(offsetToken);
        assertNotNull(offset);
        assertEquals(PageCursor.MODE_OFFSET, offset.mode());
        assertEquals(250, offset.offset());

        String remoteToken = PageCursor.remote("model-last-42").encode();
        PageCursor remote = PageCursor.decode(remoteToken);
        assertNotNull(remote);
        assertEquals(PageCursor.MODE_REMOTE, remote.mode());
        assertEquals("model-last-42", remote.token());

        assertNull(PageCursor.decode(""));
        assertNull(PageCursor.decode(null));
        assertThrows(IllegalArgumentException.class, () -> PageCursor.decode("not-a-valid-cursor!!!"));
    }

    @Test
    void sqlKeysetPaginationNavigatesForwardBackwardWithDuplicatesNullsAndFilters(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("paging-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Seed a 27-row SQLite table with duplicate scores, NULL scores, and a keyless VIEW
            Path dbPath = tempDir.resolve("datasheets/default/db/inventory.db");
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                 Statement st = conn.createStatement()) {
                st.execute("""
                        CREATE TABLE Metrics (
                            id INTEGER PRIMARY KEY,
                            label TEXT NOT NULL,
                            category TEXT NOT NULL,
                            score INTEGER
                        )
                        """);
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO Metrics (id, label, category, score) VALUES (?, ?, ?, ?)")) {
                    for (int i = 1; i <= 27; i++) {
                        ps.setInt(1, i);
                        ps.setString(2, "Metric-" + String.format("%02d", i));
                        ps.setString(3, (i % 3 == 0) ? "Alpha" : (i % 3 == 1 ? "Beta" : "Gamma"));
                        if (i % 7 == 0) {
                            ps.setNull(4, java.sql.Types.INTEGER);
                        } else {
                            // Deliberate duplicate scores across multiple rows
                            ps.setInt(4, (i % 5) * 10);
                        }
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                st.execute("CREATE VIEW MetricsView AS SELECT id, label, category, score FROM Metrics");
            }

            // 1. Walk forward across all pages (default PK keyset order, limit=10 -> 10, 10, 7)
            QueryResult page1 = getQueryResult(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Metrics/rows?limit=10");
            assertEquals(10, page1.rowCount());
            assertNotNull(page1.getPageInfo());
            assertEquals(27L, page1.getPageInfo().totalCount());
            assertFalse(page1.getPageInfo().hasPrev());
            assertTrue(page1.getPageInfo().hasMore());
            assertNotNull(page1.getPageInfo().nextCursor());

            QueryResult page2 = getQueryResult(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Metrics/rows?limit=10&cursor="
                    + enc(page1.getPageInfo().nextCursor()));
            assertEquals(10, page2.rowCount());
            assertTrue(page2.getPageInfo().hasPrev());
            assertTrue(page2.getPageInfo().hasMore());

            QueryResult page3 = getQueryResult(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Metrics/rows?limit=10&cursor="
                    + enc(page2.getPageInfo().nextCursor()));
            assertEquals(7, page3.rowCount());
            assertTrue(page3.getPageInfo().hasPrev());
            assertFalse(page3.getPageInfo().hasMore());
            assertNull(page3.getPageInfo().nextCursor());

            Set<Integer> forwardIds = new LinkedHashSet<>();
            List<Integer> p1Ids = extractIds(page1);
            List<Integer> p2Ids = extractIds(page2);
            List<Integer> p3Ids = extractIds(page3);
            forwardIds.addAll(p1Ids);
            forwardIds.addAll(p2Ids);
            forwardIds.addAll(p3Ids);
            assertEquals(27, forwardIds.size());
            assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), p1Ids);
            assertEquals(List.of(11, 12, 13, 14, 15, 16, 17, 18, 19, 20), p2Ids);
            assertEquals(List.of(21, 22, 23, 24, 25, 26, 27), p3Ids);

            // 2. Walk backward from page 3 -> page 2 -> page 1 via prevCursor
            QueryResult backTo2 = getQueryResult(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Metrics/rows?limit=10&cursor="
                    + enc(page3.getPageInfo().prevCursor()));
            assertEquals(p2Ids, extractIds(backTo2));
            assertTrue(backTo2.getPageInfo().hasPrev());
            assertTrue(backTo2.getPageInfo().hasMore());

            QueryResult backTo1 = getQueryResult(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Metrics/rows?limit=10&cursor="
                    + enc(backTo2.getPageInfo().prevCursor()));
            assertEquals(p1Ids, extractIds(backTo1));
            assertFalse(backTo1.getPageInfo().hasPrev());
            assertTrue(backTo1.getPageInfo().hasMore());

            // 3. Sort DESC on nullable column with duplicate values; verify NULLs stay last across forward & backward pages
            List<Map<String, Object>> sortedAll = new ArrayList<>();
            List<QueryResult> sortedPages = new ArrayList<>();
            String cursor = null;
            while (true) {
                String url = baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Metrics/rows?limit=8&sortBy=score&sortDir=DESC"
                        + (cursor != null ? "&cursor=" + enc(cursor) : "");
                QueryResult qr = getQueryResult(http, url);
                sortedPages.add(qr);
                sortedAll.addAll(qr.getRows());
                if (!qr.getPageInfo().hasMore()) {
                    break;
                }
                cursor = qr.getPageInfo().nextCursor();
            }
            assertEquals(27, sortedAll.size());
            // Verify non-nulls descend monotonically, then all NULLs appear at the end (ids 7, 14, 21)
            boolean seenNull = false;
            Integer prevScore = null;
            for (Map<String, Object> row : sortedAll) {
                Object rawScore = row.get("score");
                if (rawScore == null) {
                    seenNull = true;
                } else {
                    assertFalse(seenNull, "Non-null score appeared after NULL score");
                    int sc = ((Number) rawScore).intValue();
                    if (prevScore != null) {
                        assertTrue(sc <= prevScore, "Expected descending scores");
                    }
                    prevScore = sc;
                }
            }
            assertTrue(seenNull, "Expected NULL scores at the tail");
            // Walk backward from last sorted page (which holds NULL scores) to previous page
            QueryResult lastSorted = sortedPages.getLast();
            QueryResult prevSorted = getQueryResult(http, baseUrl
                    + "/datasheets/default/api/v1/datasources/inventory/tables/Metrics/rows?limit=8&sortBy=score&sortDir=DESC&cursor="
                    + enc(lastSorted.getPageInfo().prevCursor()));
            assertEquals(extractIds(sortedPages.get(sortedPages.size() - 2)), extractIds(prevSorted));

            // 4. Server-side filter + filterColumn + includeTotal=false
            QueryResult alphaFiltered = getQueryResult(http, baseUrl
                    + "/datasheets/default/api/v1/datasources/inventory/tables/Metrics/rows?limit=5&filter=Alpha&filterColumn=category");
            assertEquals(5, alphaFiltered.rowCount());
            assertEquals(9L, alphaFiltered.getPageInfo().totalCount());
            assertTrue(alphaFiltered.getPageInfo().hasMore());
            assertTrue(alphaFiltered.getRows().stream().allMatch(r -> "Alpha".equals(r.get("category"))));

            QueryResult noTotal = getQueryResult(http, baseUrl
                    + "/datasheets/default/api/v1/datasources/inventory/tables/Metrics/rows?limit=5&includeTotal=false");
            assertEquals(5, noTotal.rowCount());
            assertNull(noTotal.getPageInfo().totalCount());

            // 5. Keyless SQL VIEW falls back cleanly to offset cursor pagination
            QueryResult viewPage1 = getQueryResult(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/MetricsView/rows?limit=12");
            assertEquals(12, viewPage1.rowCount());
            assertTrue(viewPage1.getPageInfo().hasMore());
            assertFalse(viewPage1.getPageInfo().hasPrev());
            assertEquals(PageCursor.MODE_OFFSET, PageCursor.decode(viewPage1.getPageInfo().nextCursor()).mode());

            QueryResult viewPage2 = getQueryResult(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/MetricsView/rows?limit=12&cursor="
                    + enc(viewPage1.getPageInfo().nextCursor()));
            assertEquals(12, viewPage2.rowCount());
            assertTrue(viewPage2.getPageInfo().hasPrev());
            assertTrue(viewPage2.getPageInfo().hasMore());
        }
    }

    @Test
    void restPaginationSupportsInMemoryCursorFilterSortAndUpstreamRemoteCursorForwarding(@TempDir Path tempDir) throws Exception {
        // Embedded mock upstream REST server with both full-array endpoint (/items) and OpenAI-style cursor endpoint (/v1/models)
        List<Map<String, Object>> allModels = List.of(
                Map.of("id", "m-01", "owned_by", "openai"),
                Map.of("id", "m-02", "owned_by", "openai"),
                Map.of("id", "m-03", "owned_by", "system"),
                Map.of("id", "m-04", "owned_by", "openai"),
                Map.of("id", "m-05", "owned_by", "system"));

        HttpServer mockUpstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockUpstream.createContext("/items", exchange -> {
            List<Map<String, Object>> items = new ArrayList<>();
            for (int i = 1; i <= 12; i++) {
                Map<String, Object> item = new HashMap<>();
                item.put("id", i);
                item.put("name", "Item-" + i);
                item.put("group", i % 2 == 0 ? "Even" : "Odd");
                item.put("amount", i * 10);
                items.add(item);
            }
            byte[] bytes = JsonSupport.MAPPER.writeValueAsBytes(items);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        mockUpstream.createContext("/v1/models", exchange -> {
            Map<String, String> qp = parseQuery(exchange.getRequestURI().getRawQuery());
            int limit = Integer.parseInt(qp.getOrDefault("limit", "2"));
            String after = qp.get("after");
            int start = 0;
            if (after != null && !after.isBlank()) {
                for (int i = 0; i < allModels.size(); i++) {
                    if (after.equals(allModels.get(i).get("id"))) {
                        start = i + 1;
                        break;
                    }
                }
            }
            int end = Math.min(allModels.size(), start + limit);
            List<Map<String, Object>> slice = allModels.subList(start, end);
            boolean hasMore = end < allModels.size();
            Map<String, Object> envelope = new HashMap<>();
            envelope.put("data", slice);
            envelope.put("has_more", hasMore);
            envelope.put("last_id", slice.isEmpty() ? null : slice.getLast().get("id"));
            byte[] bytes = JsonSupport.MAPPER.writeValueAsBytes(envelope);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        mockUpstream.start();

        CellConfig config = new CellConfig("rest-paging-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            String upstreamBase = "http://127.0.0.1:" + mockUpstream.getAddress().getPort();

            String mountPayload = """
                    {
                      "id": "mock-api",
                      "baseUrl": "%s",
                      "authType": "NONE",
                      "resources": [
                        {
                          "name": "Items",
                          "listPath": "/items",
                          "primaryKeyField": "id"
                        },
                        {
                          "name": "Models",
                          "listPath": "/v1/models",
                          "primaryKeyField": "id",
                          "itemsPointer": "/data",
                          "queryParams": [
                            {"name": "after", "description": "Cursor after ID", "defaultValue": ""},
                            {"name": "limit", "description": "Page size", "defaultValue": ""}
                          ]
                        }
                      ]
                    }
                    """.formatted(upstreamBase);
            HttpResponse<String> mountRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/rest"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(mountPayload))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, mountRes.statusCode(), mountRes.body());

            // 1. In-memory offset cursor pagination + numeric sort DESC + filter on /items
            QueryResult itemsP1 = getQueryResult(http, baseUrl
                    + "/datasheets/default/api/v1/rest/mock-api/resources/Items/rows?limit=4&sortBy=amount&sortDir=DESC&filter=Even&filterColumn=group");
            assertEquals(4, itemsP1.rowCount());
            assertEquals(6L, itemsP1.getPageInfo().totalCount());
            assertTrue(itemsP1.getPageInfo().hasMore());
            assertFalse(itemsP1.getPageInfo().hasPrev());
            assertEquals(List.of(12, 10, 8, 6), extractIds(itemsP1));

            QueryResult itemsP2 = getQueryResult(http, baseUrl
                    + "/datasheets/default/api/v1/rest/mock-api/resources/Items/rows?limit=4&sortBy=amount&sortDir=DESC&filter=Even&filterColumn=group&cursor="
                    + enc(itemsP1.getPageInfo().nextCursor()));
            assertEquals(2, itemsP2.rowCount());
            assertFalse(itemsP2.getPageInfo().hasMore());
            assertTrue(itemsP2.getPageInfo().hasPrev());
            assertEquals(List.of(4, 2), extractIds(itemsP2));

            // 2. Upstream OpenAI-style remote cursor forwarding (after + has_more + last_id)
            QueryResult modelsP1 = getQueryResult(http, baseUrl + "/datasheets/default/api/v1/rest/mock-api/resources/Models/rows?limit=2");
            assertEquals(2, modelsP1.rowCount());
            assertTrue(modelsP1.getPageInfo().hasMore());
            assertEquals(PageCursor.MODE_REMOTE, PageCursor.decode(modelsP1.getPageInfo().nextCursor()).mode());
            assertEquals(List.of("m-01", "m-02"), modelsP1.getRows().stream().map(r -> String.valueOf(r.get("id"))).toList());

            QueryResult modelsP2 = getQueryResult(http, baseUrl + "/datasheets/default/api/v1/rest/mock-api/resources/Models/rows?limit=2&cursor="
                    + enc(modelsP1.getPageInfo().nextCursor()));
            assertEquals(2, modelsP2.rowCount());
            assertTrue(modelsP2.getPageInfo().hasMore());
            assertEquals(List.of("m-03", "m-04"), modelsP2.getRows().stream().map(r -> String.valueOf(r.get("id"))).toList());

            QueryResult modelsP3 = getQueryResult(http, baseUrl + "/datasheets/default/api/v1/rest/mock-api/resources/Models/rows?limit=2&cursor="
                    + enc(modelsP2.getPageInfo().nextCursor()));
            assertEquals(1, modelsP3.rowCount());
            assertFalse(modelsP3.getPageInfo().hasMore());
            assertEquals(List.of("m-05"), modelsP3.getRows().stream().map(r -> String.valueOf(r.get("id"))).toList());
        } finally {
            mockUpstream.stop(0);
        }
    }

    private static QueryResult getQueryResult(HttpClient http, String url) throws Exception {
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res.statusCode(), () -> "HTTP " + res.statusCode() + " for " + url + ": " + res.body());
        JsonNode root = JsonSupport.MAPPER.readTree(res.body());
        assertNotNull(root.get("rows"), "Missing rows in response: " + res.body());
        return JsonSupport.MAPPER.treeToValue(root, QueryResult.class);
    }

    private static List<Integer> extractIds(QueryResult qr) {
        return qr.getRows().stream()
                .map(r -> ((Number) r.get("id")).intValue())
                .toList();
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> out = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return out;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                out.put(pair.substring(0, eq), pair.substring(eq + 1));
            }
        }
        return out;
    }
}
