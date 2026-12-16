package org.reldb.datasheet.cell.engine.derived;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DerivedDefinitionTranslatorTest {

    private static final DerivedDefinitionTranslator.SchemaResolver TEST_SCHEMAS = (ds, tbl) -> switch (tbl) {
        case "Inventory" -> List.of("id", "sku", "name", "category", "price", "stock", "status");
        case "Suppliers" -> List.of("sku", "supplier", "leadDays");
        case "Orders" -> List.of("id", "sku", "qty");
        case "Sales_Transactions" -> List.of("Transaction ID", "Order Count", "Unit Price ($)");
        default -> List.of();
    };

    @Test
    void compilesGraphWithRelationalOperators() {
        DerivedGraphSpec graph = new DerivedGraphSpec(
                List.of(
                        new DerivedGraphSpec.GraphNode("n1", DerivedGraphSpec.NodeOp.RELATION, null, 20, 40,
                                Map.of("datasourceId", "inventory", "tableName", "Inventory", "alias", "inv")),
                        new DerivedGraphSpec.GraphNode("n2", DerivedGraphSpec.NodeOp.RELATION, null, 20, 160,
                                Map.of("datasourceId", "rest:vendors", "tableName", "Suppliers", "alias", "sup")),
                        new DerivedGraphSpec.GraphNode("n3", DerivedGraphSpec.NodeOp.JOIN, null, 240, 80,
                                Map.of("joinType", "LEFT", "conditions", List.of(
                                        Map.of("leftColumn", "sku", "op", "=", "rightColumn", "sku")))),
                        new DerivedGraphSpec.GraphNode("n4", DerivedGraphSpec.NodeOp.EXTEND, null, 460, 80,
                                Map.of("extensions", List.of(
                                        Map.of("alias", "stock_value", "expression", "price * stock")))),
                        new DerivedGraphSpec.GraphNode("n5", DerivedGraphSpec.NodeOp.PROJECT, null, 680, 80,
                                Map.of("mode", "EXCLUDE", "columns", List.of("status"), "distinct", false)),
                        new DerivedGraphSpec.GraphNode("n6", DerivedGraphSpec.NodeOp.ORDER, null, 900, 80,
                                Map.of("orderBy", List.of(Map.of("column", "id", "direction", "ASC")), "limit", 25))
                ),
                List.of(
                        new DerivedGraphSpec.GraphEdge(null, "n1", "out", "n3", "left"),
                        new DerivedGraphSpec.GraphEdge(null, "n2", "out", "n3", "right"),
                        new DerivedGraphSpec.GraphEdge(null, "n3", "out", "n4", "in"),
                        new DerivedGraphSpec.GraphEdge(null, "n4", "out", "n5", "in"),
                        new DerivedGraphSpec.GraphEdge(null, "n5", "out", "n6", "in")
                ),
                "n6");

        DerivedDefinitionTranslator.GraphCompileResult res = DerivedDefinitionTranslator.compileGraph(
                graph, TEST_SCHEMAS, DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL, null);

        assertEquals(DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL, res.kind());
        assertEquals(2, res.inputs().size());
        assertTrue(res.sql().contains("LEFT JOIN"), res.sql());
        assertTrue(res.sql().contains("price * stock AS stock_value"), res.sql());
        assertTrue(res.sql().contains("_n3 AS (SELECT id, sku, name, category, price, stock, supplier, leadDays, stock_value FROM _n2)"), res.sql());
        assertTrue(res.sql().contains("ORDER BY id ASC LIMIT 25"), res.sql());
        assertTrue(res.tutorialD().contains("LEFT JOIN"));
        assertTrue(res.tutorialD().contains("EXTEND"));
        assertTrue(res.tutorialD().contains("ALL BUT status"));
        assertEquals(List.of("id", "sku", "name", "category", "price", "stock", "supplier", "leadDays", "stock_value"),
                res.nodeSchemas().get("n5"));
    }

    @Test
    void compilesMatchingNotMatchingRenameSummarizeAndSetOps() {
        DerivedGraphSpec graph = new DerivedGraphSpec(
                List.of(
                        new DerivedGraphSpec.GraphNode("r1", DerivedGraphSpec.NodeOp.RELATION, null, 0, 0,
                                Map.of("datasourceId", "inventory", "tableName", "Inventory", "alias", "inv")),
                        new DerivedGraphSpec.GraphNode("r2", DerivedGraphSpec.NodeOp.RELATION, null, 0, 100,
                                Map.of("datasourceId", "rest:vendors", "tableName", "Suppliers", "alias", "sup")),
                        new DerivedGraphSpec.GraphNode("m1", DerivedGraphSpec.NodeOp.NOT_MATCHING, null, 200, 40,
                                Map.of()),
                        new DerivedGraphSpec.GraphNode("rn", DerivedGraphSpec.NodeOp.RENAME, null, 400, 40,
                                Map.of("renames", List.of(Map.of("from", "category", "to", "dept")))),
                        new DerivedGraphSpec.GraphNode("sm", DerivedGraphSpec.NodeOp.SUMMARIZE, null, 600, 40,
                                Map.of("groupBy", List.of("dept"),
                                        "summaries", List.of(Map.of("alias", "item_cnt", "func", "COUNT", "column", "*"))))
                ),
                List.of(
                        new DerivedGraphSpec.GraphEdge(null, "r1", "out", "m1", "left"),
                        new DerivedGraphSpec.GraphEdge(null, "r2", "out", "m1", "right"),
                        new DerivedGraphSpec.GraphEdge(null, "m1", "out", "rn", "in"),
                        new DerivedGraphSpec.GraphEdge(null, "rn", "out", "sm", "in")
                ),
                "sm");

        DerivedDefinitionTranslator.GraphCompileResult res = DerivedDefinitionTranslator.compileGraph(
                graph, TEST_SCHEMAS, DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL, null);

        assertTrue(res.sql().contains("NOT EXISTS"), res.sql());
        assertTrue(res.sql().contains("category AS dept"), res.sql());
        assertTrue(res.sql().contains("COUNT(*) AS item_cnt"), res.sql());
        assertTrue(res.sql().contains("GROUP BY dept"), res.sql());
        assertTrue(res.tutorialD().contains("NOT MATCHING"));
        assertTrue(res.tutorialD().contains("RENAME"));
        assertTrue(res.tutorialD().contains("SUMMARIZE"));
    }

    @Test
    void detectsCyclesInGraph() {
        DerivedGraphSpec cyclic = new DerivedGraphSpec(
                List.of(
                        new DerivedGraphSpec.GraphNode("n1", DerivedGraphSpec.NodeOp.RESTRICT, null, 0, 0, Map.of("predicate", "1=1")),
                        new DerivedGraphSpec.GraphNode("n2", DerivedGraphSpec.NodeOp.PROJECT, null, 100, 0, Map.of("columns", List.of("id")))
                ),
                List.of(
                        new DerivedGraphSpec.GraphEdge(null, "n1", "out", "n2", "in"),
                        new DerivedGraphSpec.GraphEdge(null, "n2", "out", "n1", "in")
                ),
                "n2");

        assertThrows(IllegalArgumentException.class, () ->
                DerivedDefinitionTranslator.compileGraph(cyclic, TEST_SCHEMAS, DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL, null));
    }

    @Test
    void compilesQbeWithExampleJoinsAggregatesConditionBoxAndNegation() {
        DerivedQbeSpec qbe = new DerivedQbeSpec(
                List.of(
                        new DerivedQbeSpec.QbeTable("t1", "inv", "inventory", "Inventory",
                                List.of("id", "sku", "name", "price", "stock"), false,
                                List.of(new DerivedQbeSpec.QbeRow(false, Map.of(
                                        "id", "P.AO.",
                                        "sku", "P._s",
                                        "name", "P.",
                                        "price", "_p",
                                        "stock", "P. < 100")))),
                        new DerivedQbeSpec.QbeTable("t2", "sup", "rest:vendors", "Suppliers",
                                List.of("sku", "supplier", "leadDays"), true,
                                List.of(new DerivedQbeSpec.QbeRow(false, Map.of(
                                        "sku", "_s",
                                        "supplier", "P.")))),
                        new DerivedQbeSpec.QbeTable("t3", "ord", "inventory", "Orders",
                                List.of("id", "sku", "qty"), false,
                                List.of(new DerivedQbeSpec.QbeRow(true, Map.of(
                                        "sku", "_s",
                                        "qty", "> 10"))))
                ),
                List.of(new DerivedQbeSpec.QbeComputedColumn("val", "_p * inv.stock", null, true)),
                List.of("_p > 5"),
                true,
                50);

        DerivedDefinitionTranslator.QbeCompileResult res = DerivedDefinitionTranslator.compileQbe(
                qbe, DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL, null);

        assertTrue(res.sql().startsWith("SELECT DISTINCT "), res.sql());
        assertTrue(res.sql().contains("LEFT JOIN sup ON inv.sku = sup.sku"), res.sql());
        assertTrue(res.sql().contains("inv.stock < 100"), res.sql());
        assertTrue(res.sql().contains("inv.price > 5"), res.sql());
        assertTrue(res.sql().contains("NOT EXISTS (SELECT 1 FROM ord _neg_ord"), res.sql());
        assertTrue(res.sql().contains("inv.price * inv.stock AS val"), res.sql());
        assertTrue(res.sql().contains("ORDER BY inv.id ASC LIMIT 50"), res.sql());
    }

    @Test
    void translatesInterchangeablyBetweenSqlGraphAndQbe() {
        String sql = "SELECT inv.id, inv.sku, inv.name, sup.supplier FROM inv LEFT JOIN sup ON inv.sku = sup.sku WHERE inv.stock < 100 ORDER BY inv.id ASC";
        List<DerivedDatasourceConfig.DerivedInput> inputs = List.of(
                new DerivedDatasourceConfig.DerivedInput("inv", "inventory", "Inventory", Map.of()),
                new DerivedDatasourceConfig.DerivedInput("sup", "rest:vendors", "Suppliers", Map.of()));

        // SQL -> GRAPH
        DerivedDefinitionTranslator.TranslationResult toGraph = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.SQL, DerivedDefinitionMode.GRAPH,
                DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL, null, inputs, sql, null, null, TEST_SCHEMAS);
        assertTrue(toGraph.lossless());
        assertNotNull(toGraph.graph());
        assertTrue(toGraph.graph().nodes().stream().anyMatch(n -> n.op() == DerivedGraphSpec.NodeOp.JOIN));
        assertTrue(toGraph.graph().nodes().stream().anyMatch(n -> n.op() == DerivedGraphSpec.NodeOp.RESTRICT));
        assertTrue(toGraph.graph().nodes().stream().anyMatch(n -> n.op() == DerivedGraphSpec.NodeOp.PROJECT));
        assertTrue(toGraph.graph().nodes().stream().anyMatch(n -> n.op() == DerivedGraphSpec.NodeOp.ORDER));

        // GRAPH -> QBE
        DerivedDefinitionTranslator.TranslationResult toQbe = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.GRAPH, DerivedDefinitionMode.QBE,
                toGraph.kind(), toGraph.sourceDatasourceId(), toGraph.inputs(), null, toGraph.graph(), null, TEST_SCHEMAS);
        assertTrue(toQbe.lossless());
        assertNotNull(toQbe.qbe());
        assertEquals(2, toQbe.qbe().tables().size());
        assertTrue(toQbe.qbe().tables().get(1).outerJoin());
        String invSkuCell = toQbe.qbe().tables().getFirst().rows().getFirst().cells().get("sku");
        String supSkuCell = toQbe.qbe().tables().get(1).rows().getFirst().cells().get("sku");
        assertTrue(invSkuCell.contains("_sku"), invSkuCell);
        assertTrue(supSkuCell.contains("_sku"), supSkuCell);
        assertTrue(toQbe.qbe().tables().getFirst().rows().getFirst().cells().get("stock").contains("< 100"));
        assertTrue(toQbe.qbe().tables().getFirst().rows().getFirst().cells().get("id").contains("AO."));

        // QBE -> SQL
        DerivedDefinitionTranslator.TranslationResult backToSql = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.QBE, DerivedDefinitionMode.SQL,
                toQbe.kind(), toQbe.sourceDatasourceId(), toQbe.inputs(), null, null, toQbe.qbe(), TEST_SCHEMAS);
        assertTrue(backToSql.sql().contains("LEFT JOIN sup ON inv.sku = sup.sku"), backToSql.sql());
        assertTrue(backToSql.sql().contains("inv.stock < 100"), backToSql.sql());
        assertTrue(backToSql.sql().contains("ORDER BY inv.id ASC"), backToSql.sql());
    }

    @Test
    void handlesSetOperationsInGraphAndReportsLossyWarningInQbe() {
        String unionSql = "SELECT id, sku FROM a UNION SELECT id, sku FROM b";
        List<DerivedDatasourceConfig.DerivedInput> inputs = List.of(
                new DerivedDatasourceConfig.DerivedInput("a", "inventory", "Inventory", Map.of()),
                new DerivedDatasourceConfig.DerivedInput("b", "inventory", "Orders", Map.of()));

        DerivedDefinitionTranslator.TranslationResult g = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.SQL, DerivedDefinitionMode.GRAPH,
                DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL, null, inputs, unionSql, null, null, TEST_SCHEMAS);
        assertTrue(g.lossless());
        assertTrue(g.graph().nodes().stream().anyMatch(n -> n.op() == DerivedGraphSpec.NodeOp.UNION));

        DerivedDefinitionTranslator.TranslationResult q = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.GRAPH, DerivedDefinitionMode.QBE,
                g.kind(), null, g.inputs(), null, g.graph(), null, TEST_SCHEMAS);
        assertFalse(q.lossless());
        assertFalse(q.warnings().isEmpty());
    }

    @Test
    void usesViewIdDirectlyAndFlagsLossyHavingOrDisconnectedNodes() {
        DerivedDatasourceConfig cfg = new DerivedDatasourceConfig(
                "low-stock", DerivedDatasourceConfig.DerivationKind.SQL_QUERY,
                "inventory", List.of(), "SELECT * FROM Inventory",
                null, false, false, true, null);
        assertEquals("low-stock", cfg.id());

        DerivedDefinitionTranslator.TranslationResult havingToQbe = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.SQL, DerivedDefinitionMode.QBE,
                DerivedDatasourceConfig.DerivationKind.SQL_QUERY, "inventory", List.of(),
                "SELECT category, COUNT(*) AS cnt FROM Inventory GROUP BY category HAVING COUNT(*) > 1",
                null, null, TEST_SCHEMAS);
        assertFalse(havingToQbe.lossless());
        assertTrue(havingToQbe.warnings().stream().anyMatch(w -> w.contains("HAVING")));

        DerivedGraphSpec disconnected = new DerivedGraphSpec(
                List.of(
                        new DerivedGraphSpec.GraphNode("n1", DerivedGraphSpec.NodeOp.RELATION, null, 0, 0,
                                Map.of("datasourceId", "inventory", "tableName", "Inventory", "alias", "inv")),
                        new DerivedGraphSpec.GraphNode("n2", DerivedGraphSpec.NodeOp.RELATION, null, 0, 120,
                                Map.of("datasourceId", "inventory", "tableName", "Orders", "alias", "ord"))
                ),
                List.of(),
                "n1");
        DerivedDefinitionTranslator.TranslationResult graphToSql = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.GRAPH, DerivedDefinitionMode.SQL,
                DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL, null, List.of(),
                null, disconnected, null, TEST_SCHEMAS);
        assertFalse(graphToSql.lossless());
        assertTrue(graphToSql.warnings().stream().anyMatch(w -> w.contains("disconnected")));
    }

    @Test
    void translatesColumnNamesWithSpacesBetweenSqlGraphAndQbe() {
        String sql = "SELECT \"Transaction ID\", \"Order Count\" FROM test WHERE \"Order Count\" > 5 ORDER BY \"Order Count\" DESC";
        List<DerivedDatasourceConfig.DerivedInput> inputs = List.of(
                new DerivedDatasourceConfig.DerivedInput("test", "file:sample_test_workbook", "Sales_Transactions", Map.of()));

        DerivedDefinitionTranslator.TranslationResult toGraph = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.SQL, DerivedDefinitionMode.GRAPH,
                DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL, null, inputs, sql, null, null, TEST_SCHEMAS);
        assertTrue(toGraph.lossless(), () -> String.valueOf(toGraph.warnings()));
        assertNotNull(toGraph.graph());

        DerivedDefinitionTranslator.TranslationResult toQbe = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.GRAPH, DerivedDefinitionMode.QBE,
                toGraph.kind(), toGraph.sourceDatasourceId(), toGraph.inputs(), null, toGraph.graph(), null, TEST_SCHEMAS);
        assertTrue(toQbe.lossless(), () -> String.valueOf(toQbe.warnings()));
        Map<String, String> cells = toQbe.qbe().tables().getFirst().rows().getFirst().cells();
        assertEquals("P.", cells.get("Transaction ID"));
        assertTrue(cells.get("Order Count").contains("P.DO."), cells.get("Order Count"));
        assertTrue(cells.get("Order Count").contains("> 5"), cells.get("Order Count"));

        DerivedDefinitionTranslator.TranslationResult backToSql = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.QBE, DerivedDefinitionMode.SQL,
                toQbe.kind(), toQbe.sourceDatasourceId(), toQbe.inputs(), null, null, toQbe.qbe(), TEST_SCHEMAS);
        assertTrue(backToSql.sql().contains("\"Transaction ID\""), backToSql.sql());
        assertTrue(backToSql.sql().contains("\"Order Count\" > 5"), backToSql.sql());
        assertTrue(backToSql.sql().contains("ORDER BY \"Order Count\" DESC"), backToSql.sql());

        String aliasedSql = "SELECT \"Transaction ID\", \"Order Count\" AS \"Total Orders\" FROM test WHERE \"Order Count\" > 5 ORDER BY \"Total Orders\" DESC";
        DerivedDefinitionTranslator.TranslationResult aliasedQbe = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.SQL, DerivedDefinitionMode.QBE,
                DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL, null, inputs, aliasedSql, null, null, TEST_SCHEMAS);
        assertTrue(aliasedQbe.lossless(), () -> String.valueOf(aliasedQbe.warnings()));
        String orderCell = aliasedQbe.qbe().tables().getFirst().rows().getFirst().cells().get("Order Count");
        assertTrue(orderCell.contains("AS \"Total Orders\""), orderCell);

        DerivedDefinitionTranslator.TranslationResult aliasedBack = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.QBE, DerivedDefinitionMode.SQL,
                aliasedQbe.kind(), aliasedQbe.sourceDatasourceId(), aliasedQbe.inputs(), null, null, aliasedQbe.qbe(), TEST_SCHEMAS);
        assertTrue(aliasedBack.sql().contains("\"Order Count\" AS \"Total Orders\""), aliasedBack.sql());
        assertTrue(aliasedBack.sql().contains("ORDER BY \"Total Orders\" DESC"), aliasedBack.sql());
    }

    @Test
    void translatesParameterizedSqlBetweenSqlGraphAndQbe() {
        String sql = "SELECT sku, name, stock FROM Inventory WHERE category = :category AND stock <= :max_stock ORDER BY stock ASC";
        DerivedDefinitionTranslator.TranslationResult toGraph = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.SQL, DerivedDefinitionMode.GRAPH,
                DerivedDatasourceConfig.DerivationKind.SQL_QUERY, "inventory", List.of(), sql, null, null, TEST_SCHEMAS);
        assertTrue(toGraph.lossless(), () -> String.valueOf(toGraph.warnings()));
        assertTrue(toGraph.sql().contains(":category"), toGraph.sql());
        assertTrue(toGraph.sql().contains(":max_stock"), toGraph.sql());

        DerivedDefinitionTranslator.TranslationResult toQbe = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.GRAPH, DerivedDefinitionMode.QBE,
                toGraph.kind(), toGraph.sourceDatasourceId(), toGraph.inputs(), null, toGraph.graph(), null, TEST_SCHEMAS);
        assertTrue(toQbe.lossless(), () -> String.valueOf(toQbe.warnings()));
        Map<String, String> cells = toQbe.qbe().tables().getFirst().rows().getFirst().cells();
        assertEquals("= :category", cells.get("category"));
        assertTrue(cells.get("stock").contains("<= :max_stock"), cells.get("stock"));

        DerivedDefinitionTranslator.TranslationResult backToSql = DerivedDefinitionTranslator.translate(
                DerivedDefinitionMode.QBE, DerivedDefinitionMode.SQL,
                toQbe.kind(), toQbe.sourceDatasourceId(), toQbe.inputs(), null, null, toQbe.qbe(), TEST_SCHEMAS);
        assertTrue(backToSql.sql().contains(":category"), backToSql.sql());
        assertTrue(backToSql.sql().contains(":max_stock"), backToSql.sql());
    }
}
