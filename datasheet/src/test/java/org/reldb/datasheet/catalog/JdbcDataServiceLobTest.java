package org.reldb.datasheet.catalog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.sdk.QueryResult;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JdbcDataServiceLobTest {

    @Test
    void materializesClobAndBlobValuesBeforeConnectionClose(@TempDir Path tempDir) throws Exception {
        String dsId = "lob_h2";
        String dbPath = tempDir.resolve("lobtest").toAbsolutePath().normalize().toString();
        try (DatasourceCatalog catalog = new DatasourceCatalog()) {
            catalog.setSqliteBaseDir(tempDir);
            catalog.register(DatasourceConfig.h2File(dsId, dbPath));
            SchemaIntrospector introspector = new SchemaIntrospector(catalog, new HookRegistry());
            JdbcDataService dataService = new JdbcDataService(catalog, introspector);

            try (Connection conn = catalog.getConnection(dsId);
                 Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE \"LobItems\" (\"id\" INT PRIMARY KEY, \"notes\" CLOB, \"payload\" BLOB)");
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO \"LobItems\" (\"id\", \"notes\", \"payload\") VALUES (?, ?, ?)")) {
                    ps.setInt(1, 1);
                    ps.setString(2, "hello");
                    ps.setBytes(3, new byte[]{1, 2, 3});
                    ps.executeUpdate();

                    ps.setInt(1, 2);
                    ps.setString(2, "");
                    ps.setBytes(3, new byte[0]);
                    ps.executeUpdate();

                    ps.setInt(1, 3);
                    ps.setNull(2, java.sql.Types.CLOB);
                    ps.setNull(3, java.sql.Types.BLOB);
                    ps.executeUpdate();
                }
            }

            QueryResult result = dataService.executeQuery(
                    dsId, "SELECT \"id\", \"notes\", \"payload\" FROM \"LobItems\" ORDER BY \"id\"");
            List<Map<String, Object>> rows = result.getRows();
            assertEquals(3, rows.size());

            Map<String, Object> firstRow = rows.getFirst();
            assertInstanceOf(String.class, firstRow.get("notes"));
            assertEquals("hello", firstRow.get("notes"));
            assertInstanceOf(byte[].class, firstRow.get("payload"));
            assertArrayEquals(new byte[]{1, 2, 3}, (byte[]) firstRow.get("payload"));

            assertInstanceOf(String.class, rows.get(1).get("notes"));
            assertEquals("", rows.get(1).get("notes"));
            assertInstanceOf(byte[].class, rows.get(1).get("payload"));
            assertArrayEquals(new byte[0], (byte[]) rows.get(1).get("payload"));

            assertNull(rows.get(2).get("notes"));
            assertNull(rows.get(2).get("payload"));

            List<String> etags = HttpEtagSupport.strongRowEtags(rows);
            assertEquals(3, etags.size());
            for (String etag : etags) {
                assertNotNull(etag);
                assertFalse(etag.isBlank());
                assertTrue(HttpEtagSupport.isStrongEtag(etag), "Expected strong ETag, got: " + etag);
            }

            assertDoesNotThrow(() -> JsonSupport.MAPPER.writeValueAsString(rows));
        }
    }
}
