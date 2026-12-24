package org.reldb.datasheet.catalog;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.sdk.DatasheetType;

import java.sql.Types;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlObjectServiceUnitTest {

    @Test
    void classifiesScalarAndVoidReturnTypesAcrossDialects() {
        // PostgreSQL non-scalar / void
        assertFalse(SqlObjectService.isScalarReturnType("TABLE(id integer, name text)"));
        assertFalse(SqlObjectService.isScalarReturnType("table (id integer)"));
        assertFalse(SqlObjectService.isScalarReturnType("TABLE foo"));
        assertFalse(SqlObjectService.isScalarReturnType("TABLE"));
        assertFalse(SqlObjectService.isScalarReturnType("SETOF integer"));
        assertFalse(SqlObjectService.isScalarReturnType("setof record"));
        assertFalse(SqlObjectService.isScalarReturnType("record"));
        assertFalse(SqlObjectService.isScalarReturnType("trigger"));
        assertFalse(SqlObjectService.isScalarReturnType("event_trigger"));
        assertFalse(SqlObjectService.isScalarReturnType("void"));
        assertTrue(SqlObjectService.isVoidReturnType("void"));
        assertTrue(SqlObjectService.isVoidReturnType("  VOID  "));

        // PostgreSQL scalars
        assertTrue(SqlObjectService.isScalarReturnType("numeric"));
        assertTrue(SqlObjectService.isScalarReturnType("text"));
        assertTrue(SqlObjectService.isScalarReturnType("integer[]"));
        assertTrue(SqlObjectService.isScalarReturnType("character varying"));
        assertFalse(SqlObjectService.isVoidReturnType("numeric"));

        // H2
        assertTrue(SqlObjectService.isScalarReturnType("NUMERIC"));
        assertTrue(SqlObjectService.isScalarReturnType("CHARACTER VARYING"));
        assertFalse(SqlObjectService.isScalarReturnType("RESULT_SET"));
        assertFalse(SqlObjectService.isScalarReturnType("VOID"));
        assertTrue(SqlObjectService.isVoidReturnType("VOID"));

        // MySQL / Oracle
        assertTrue(SqlObjectService.isScalarReturnType("VARCHAR(255)"));
        assertTrue(SqlObjectService.isScalarReturnType("INT"));

        // Null / blank
        assertFalse(SqlObjectService.isScalarReturnType(null));
        assertFalse(SqlObjectService.isScalarReturnType(""));
        assertFalse(SqlObjectService.isScalarReturnType("   "));
        assertFalse(SqlObjectService.isVoidReturnType(null));
        assertFalse(SqlObjectService.isVoidReturnType(""));
    }

    @Test
    void parsesH2CodeParameterNames() {
        assertEquals(
                List.of("serviceTier", "weightKg", "express"),
                SqlObjectService.parseH2CodeParameterNames("""
                        CREATE ALIAS "CalculateFreightQuote" AS $$
                        import java.math.BigDecimal;
                        @CODE
                        BigDecimal calculateFreightQuote(String serviceTier, Double weightKg, Boolean express) {
                            return BigDecimal.ZERO;
                        }
                        $$"""));

        assertEquals(
                List.of("region"),
                SqlObjectService.parseH2CodeParameterNames("""
                        @CODE
                        ResultSet getShipmentsByRegion(Connection conn, String region) throws SQLException {
                            return null;
                        }"""));

        assertEquals(
                List.of("id", "tags"),
                SqlObjectService.parseH2CodeParameterNames("""
                        @code
                        String fn(final java.sql.Connection c, @Deprecated Map<String, Object> id, @SuppressWarnings("a,b") int... tags) {
                            return null;
                        }"""));

        assertEquals(
                List.of("args", "limit"),
                SqlObjectService.parseH2CodeParameterNames("""
                        @CODE
                        String fn(String args[] /* first */, // second
                                  int limit) {
                            return null;
                        }"""));

        assertEquals(
                List.of(),
                SqlObjectService.parseH2CodeParameterNames("@CODE\nint zeroArg() { return 1; }"));

        assertEquals(
                List.of(),
                SqlObjectService.parseH2CodeParameterNames("CREATE ALIAS foo FOR \"com.example.Foo.bar\""));
    }

    @Test
    void mapsCharacterAndTextNativeTypesWithTypesOther() {
        assertEquals(DatasheetType.STRING, SchemaIntrospector.mapType(Types.OTHER, "CHARACTER VARYING"));
        assertEquals(DatasheetType.STRING, SchemaIntrospector.mapType(Types.OTHER, "VARCHAR"));
        assertEquals(DatasheetType.STRING, SchemaIntrospector.mapType(Types.OTHER, "VARCHAR2"));
        assertEquals(DatasheetType.STRING, SchemaIntrospector.mapType(Types.OTHER, "NVARCHAR"));
        assertEquals(DatasheetType.STRING, SchemaIntrospector.mapType(Types.OTHER, "CHAR"));
        assertEquals(DatasheetType.STRING, SchemaIntrospector.mapType(Types.OTHER, "BPCHAR"));
        assertEquals(DatasheetType.STRING, SchemaIntrospector.mapType(Types.OTHER, "STRING"));
        assertEquals(DatasheetType.TEXT, SchemaIntrospector.mapType(Types.OTHER, "CHARACTER LARGE OBJECT"));
        assertEquals(DatasheetType.TEXT, SchemaIntrospector.mapType(Types.OTHER, "LONGVARCHAR"));
        assertEquals(DatasheetType.TEXT, SchemaIntrospector.mapType(Types.OTHER, "LONGNVARCHAR"));
        assertEquals(DatasheetType.BINARY, SchemaIntrospector.mapType(Types.OTHER, "VARBINARY"));
        assertEquals(DatasheetType.TEXT, SchemaIntrospector.mapType(Types.OTHER, "CLOB"));
    }
}
