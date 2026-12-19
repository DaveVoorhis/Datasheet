package org.reldb.datasheet.cell.engine.derived;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bidirectional translator and compiler between the three interchangeable derived datasource
 * definition modes:
 * <ul>
 *     <li>{@link DerivedDefinitionMode#SQL} ({@code SQL_QUERY} / {@code CROSS_SOURCE_SQL})</li>
 *     <li>{@link DerivedDefinitionMode#GRAPH} (icons-on-strings relational graph)</li>
 *     <li>{@link DerivedDefinitionMode#QBE} (Zloof Query-by-Example tabular specification)</li>
 * </ul>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DerivedDefinitionTranslator {

    private static final SchemaResolver EMPTY_SCHEMA_RESOLVER = (ds, tbl) -> List.of();
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern DOT_COMMAND = Pattern.compile(
            "^(P|AO|DO|G|SUM|COUNT|AVG|MIN|MAX)(?:\\((\\d+)\\))?\\.(.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EXAMPLE_VAR_LEAD = Pattern.compile("^(_[A-Za-z][A-Za-z0-9_]*)(?:\\s+(.*))?$");
    private static final Pattern EXAMPLE_VAR_TOKEN = Pattern.compile("(?<![A-Za-z0-9_'])(_[A-Za-z][A-Za-z0-9_]*)(?![A-Za-z0-9_'])");
    private static final String IDENT_PART = "[A-Za-z_][A-Za-z0-9_]*|\"(?:\"\"|[^\"])+\"|`[^`]+`|\\[[^]]+]";
    private static final Pattern AS_ALIAS_SUFFIX = Pattern.compile("^(.*?)\\s+AS\\s+(" + IDENT_PART + ")$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIMPLE_COL_REF = Pattern.compile("^(?:(" + IDENT_PART + ")\\.)?(" + IDENT_PART + ")$");
    private static final Pattern AGG_CALL = Pattern.compile("^(COUNT|SUM|AVG|MIN|MAX)\\s*\\(\\s*(DISTINCT\\s+)?(.+?)\\s*\\)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIMPLE_CMP = Pattern.compile(
            "^(?:(" + IDENT_PART + ")\\.)?(" + IDENT_PART + ")\\s*(=|!=|<>|<=|>=|<|>|\\bNOT\\s+LIKE\\b|\\bLIKE\\b|\\bIS\\s+NOT\\s+NULL\\b|\\bIS\\s+NULL\\b|\\bNOT\\s+IN\\b|\\bIN\\b|\\bBETWEEN\\b)(.*)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern EQUI_JOIN_PRED = Pattern.compile(
            "^(" + IDENT_PART + ")\\.(" + IDENT_PART + ")\\s*=\\s*(" + IDENT_PART + ")\\.(" + IDENT_PART + ")$");

    @FunctionalInterface
    public interface SchemaResolver {
        List<String> columnsFor(String datasourceId, String tableName);
    }

    public record TranslationResult(
            DerivedDefinitionMode mode,
            DerivedDatasourceConfig.DerivationKind kind,
            String sourceDatasourceId,
            List<DerivedDatasourceConfig.DerivedInput> inputs,
            String sql,
            DerivedGraphSpec graph,
            DerivedQbeSpec qbe,
            String tutorialD,
            Map<String, List<String>> nodeSchemas,
            boolean lossless,
            List<String> warnings) {
    }

    // ==================== Public Entrypoints ====================

    public static TranslationResult translate(
            DerivedDefinitionMode sourceMode,
            DerivedDefinitionMode targetMode,
            DerivedDatasourceConfig.DerivationKind kind,
            String sourceDatasourceId,
            List<DerivedDatasourceConfig.DerivedInput> inputs,
            String sql,
            DerivedGraphSpec graph,
            DerivedQbeSpec qbe,
            SchemaResolver schemaResolver) {
        SchemaResolver resolver = schemaResolver != null ? schemaResolver : EMPTY_SCHEMA_RESOLVER;
        DerivedDefinitionMode effectiveSource = sourceMode != null ? sourceMode : DerivedDefinitionMode.SQL;
        DerivedDefinitionMode effectiveTarget = targetMode != null ? targetMode : effectiveSource;

        List<String> warnings = new ArrayList<>();
        boolean lossless = true;

        // Step 1: Compile source definition into canonical SQL + inputs + kind
        DerivedDatasourceConfig.DerivationKind resolvedKind = kind != null
                ? kind
                : DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL;
        String resolvedSourceDsId = sourceDatasourceId;
        List<DerivedDatasourceConfig.DerivedInput> resolvedInputs = inputs != null ? inputs : List.of();
        String resolvedSql = sql != null ? sql.trim() : "";
        String tutorialD = null;
        Map<String, List<String>> nodeSchemas = Map.of();
        DerivedGraphSpec resolvedGraph = graph;
        DerivedQbeSpec resolvedQbe = qbe;

        if (effectiveSource == DerivedDefinitionMode.GRAPH) {
            if (graph == null) {
                throw new IllegalArgumentException("Graph specification is required when sourceMode is GRAPH");
            }
            GraphCompileResult compiled = compileGraph(graph, resolver, resolvedKind, resolvedSourceDsId);
            resolvedKind = compiled.kind();
            resolvedSourceDsId = compiled.sourceDatasourceId();
            resolvedInputs = compiled.inputs();
            resolvedSql = compiled.sql();
            tutorialD = compiled.tutorialD();
            nodeSchemas = compiled.nodeSchemas();
            if (!compiled.warnings().isEmpty()) {
                lossless = false;
            }
            warnings.addAll(compiled.warnings());
        } else if (effectiveSource == DerivedDefinitionMode.QBE) {
            if (qbe == null) {
                throw new IllegalArgumentException("QBE specification is required when sourceMode is QBE");
            }
            QbeCompileResult compiled = compileQbe(qbe, resolvedKind, resolvedSourceDsId);
            resolvedKind = compiled.kind();
            resolvedSourceDsId = compiled.sourceDatasourceId();
            resolvedInputs = compiled.inputs();
            resolvedSql = compiled.sql();
            if (!compiled.warnings().isEmpty()) {
                lossless = false;
            }
            warnings.addAll(compiled.warnings());
        }

        // Step 2: Convert canonical SQL + inputs into target representation
        if (effectiveTarget == DerivedDefinitionMode.GRAPH) {
            if (effectiveSource != DerivedDefinitionMode.GRAPH) {
                ConvertToGraphResult gRes = sqlToGraph(
                        resolvedSourceDsId, resolvedInputs, resolvedSql, graph);
                resolvedGraph = gRes.graph();
                lossless &= gRes.lossless();
                warnings.addAll(gRes.warnings());
            }
            if (resolvedGraph != null && !resolvedGraph.nodes().isEmpty()) {
                try {
                    GraphCompileResult compiled = compileGraph(resolvedGraph, resolver, resolvedKind, resolvedSourceDsId);
                    tutorialD = compiled.tutorialD();
                    nodeSchemas = compiled.nodeSchemas();
                } catch (Exception ignored) {
                    // Best-effort schema enrichment when graph is partially wired
                }
            }
        } else if (effectiveTarget == DerivedDefinitionMode.QBE) {
            if (effectiveSource != DerivedDefinitionMode.QBE) {
                ConvertToQbeResult qRes = sqlToQbe(
                        resolvedSourceDsId, resolvedInputs, resolvedSql, resolver);
                resolvedQbe = qRes.qbe();
                lossless &= qRes.lossless();
                warnings.addAll(qRes.warnings());
            }
        } else {
            // Target is SQL: also compute Tutorial D if available from graph or parsed SQL
            if (tutorialD == null && !resolvedSql.isBlank()) {
                try {
                    ConvertToGraphResult gRes = sqlToGraph(
                            resolvedSourceDsId, resolvedInputs, resolvedSql, null);
                    if (!gRes.graph().nodes().isEmpty()) {
                        tutorialD = compileGraph(gRes.graph(), resolver, resolvedKind, resolvedSourceDsId).tutorialD();
                    }
                } catch (Exception ignored) {
                }
            }
        }

        return new TranslationResult(
                effectiveTarget,
                resolvedKind,
                resolvedSourceDsId,
                resolvedInputs,
                resolvedSql,
                resolvedGraph,
                resolvedQbe,
                tutorialD,
                nodeSchemas,
                lossless,
                List.copyOf(new LinkedHashSet<>(warnings)));
    }

    /**
     * Ensures a {@link DerivedDatasourceConfig} created or updated in GRAPH or QBE mode has
     * synchronized {@code kind}, {@code sourceDatasourceId}, {@code inputs}, and {@code sql}.
     */
    public static DerivedDatasourceConfig synchronizeConfig(
            DerivedDatasourceConfig cfg,
            SchemaResolver schemaResolver) {
        SchemaResolver resolver = schemaResolver != null ? schemaResolver : EMPTY_SCHEMA_RESOLVER;
        if (cfg.definitionMode() == DerivedDefinitionMode.GRAPH && cfg.graph() != null) {
            GraphCompileResult compiled = compileGraph(
                    cfg.graph(),
                    resolver,
                    cfg.kind(),
                    cfg.sourceDatasourceId());
            return cfg.withCompiledSql(
                    compiled.kind(),
                    compiled.sourceDatasourceId(),
                    compiled.inputs(),
                    compiled.sql());
        }
        if (cfg.definitionMode() == DerivedDefinitionMode.QBE && cfg.qbe() != null) {
            QbeCompileResult compiled = compileQbe(
                    cfg.qbe(),
                    cfg.kind(),
                    cfg.sourceDatasourceId());
            return cfg.withCompiledSql(
                    compiled.kind(),
                    compiled.sourceDatasourceId(),
                    compiled.inputs(),
                    compiled.sql());
        }
        return cfg;
    }

    // ==================== GRAPH -> SQL ====================

    public record GraphCompileResult(
            DerivedDatasourceConfig.DerivationKind kind,
            String sourceDatasourceId,
            List<DerivedDatasourceConfig.DerivedInput> inputs,
            String sql,
            String tutorialD,
            Map<String, List<String>> nodeSchemas,
            List<String> warnings) {}

    public static GraphCompileResult compileGraph(
            DerivedGraphSpec graph,
            SchemaResolver resolver,
            DerivedDatasourceConfig.DerivationKind preferredKind,
            String preferredSourceDsId) {
        if (graph == null || graph.nodes().isEmpty()) {
            throw new IllegalArgumentException("Relational graph must contain at least one node");
        }
        Map<String, DerivedGraphSpec.GraphNode> nodeMap = new LinkedHashMap<>();
        for (DerivedGraphSpec.GraphNode n : graph.nodes()) {
            if (nodeMap.put(n.id(), n) != null) {
                throw new IllegalArgumentException("Duplicate graph node id: " + n.id());
            }
        }

        // Map incoming edges per node
        Map<String, List<DerivedGraphSpec.GraphEdge>> incoming = new LinkedHashMap<>();
        Map<String, Integer> outDegree = new LinkedHashMap<>();
        for (String id : nodeMap.keySet()) {
            incoming.put(id, new ArrayList<>());
            outDegree.put(id, 0);
        }
        for (DerivedGraphSpec.GraphEdge e : graph.edges()) {
            if (!nodeMap.containsKey(e.fromNodeId()) || !nodeMap.containsKey(e.toNodeId())) {
                throw new IllegalArgumentException("Graph edge references unknown node: " + e.id());
            }
            incoming.get(e.toNodeId()).add(e);
            outDegree.merge(e.fromNodeId(), 1, Integer::sum);
        }

        // Determine output node
        String outId = graph.outputNodeId();
        if (outId == null || !nodeMap.containsKey(outId)) {
            List<DerivedGraphSpec.GraphNode> sinks = graph.nodes().stream()
                    .filter(n -> outDegree.getOrDefault(n.id(), 0) == 0)
                    .toList();
            if (sinks.isEmpty()) {
                throw new IllegalArgumentException("Relational graph contains a cycle and has no terminal node");
            }
            outId = sinks.stream()
                    .max(Comparator.comparingDouble(DerivedGraphSpec.GraphNode::x))
                    .map(DerivedGraphSpec.GraphNode::id)
                    .orElse(sinks.getLast().id());
        }

        // Topological sort of reachable subgraph ending at outId (detects cycles)
        List<String> topo = new ArrayList<>();
        Map<String, Integer> visitState = new HashMap<>(); // 0=unvisited, 1=visiting, 2=done
        topoSort(outId, incoming, visitState, topo);

        List<String> warnings = new ArrayList<>();
        if (topo.size() < graph.nodes().size()) {
            warnings.add((graph.nodes().size() - topo.size()) + " disconnected node(s) are not connected to the output node.");
        }

        // Assign unique aliases to RELATION nodes
        Map<String, DerivedDatasourceConfig.DerivedInput> relationInputs = new LinkedHashMap<>();
        Set<String> usedAliases = new HashSet<>();
        for (String nid : topo) {
            DerivedGraphSpec.GraphNode node = nodeMap.get(nid);
            if (node.op() == DerivedGraphSpec.NodeOp.RELATION) {
                String dsId = strParam(node.params(), "datasourceId");
                String tbl = strParam(node.params(), "tableName");
                if (dsId.isBlank() || tbl.isBlank()) {
                    throw new IllegalArgumentException("RELATION node '" + node.id() + "' requires datasourceId and tableName");
                }
                String rawAlias = strParam(node.params(), "alias");
                if (rawAlias.isBlank()) {
                    rawAlias = sanitizeAlias(tbl);
                } else {
                    rawAlias = sanitizeAlias(rawAlias);
                }
                String alias = rawAlias;
                int suffix = 2;
                while (!usedAliases.add(alias.toLowerCase(Locale.ROOT))) {
                    alias = rawAlias + "_" + suffix++;
                }
                Map<String, String> qp = node.params().get("queryParams") instanceof Map<?, ?> m
                        ? castStringMap(m)
                        : Collections.emptyMap();
                relationInputs.put(nid, new DerivedDatasourceConfig.DerivedInput(alias, dsId, tbl, qp));
            }
        }
        if (relationInputs.isEmpty()) {
            throw new IllegalArgumentException("Relational graph must include at least one RELATION source node");
        }

        // Determine SQL_QUERY vs CROSS_SOURCE_SQL
        List<DerivedDatasourceConfig.DerivedInput> inputList = new ArrayList<>(relationInputs.values());
        boolean keepSqlQuery = preferredKind == DerivedDatasourceConfig.DerivationKind.SQL_QUERY
                && preferredSourceDsId != null && !preferredSourceDsId.isBlank()
                && inputList.stream().allMatch(i -> i.datasourceId().equalsIgnoreCase(preferredSourceDsId));

        Map<String, List<String>> nodeSchemas = new LinkedHashMap<>();
        Map<String, String> nodeTutorialD = new LinkedHashMap<>();
        Map<String, String> nodeCteSql = new LinkedHashMap<>();
        Map<String, String> nodeRefName = new LinkedHashMap<>();

        int cteIdx = 1;
        for (String nid : topo) {
            DerivedGraphSpec.GraphNode node = nodeMap.get(nid);
            List<DerivedGraphSpec.GraphEdge> inEdges = incoming.get(nid);
            switch (node.op()) {
                case RELATION -> {
                    DerivedDatasourceConfig.DerivedInput inp = relationInputs.get(nid);
                    String ref = keepSqlQuery ? quoteIfNeeded(inp.tableName()) : quoteIfNeeded(inp.alias());
                    nodeRefName.put(nid, ref);
                    List<String> cols = resolver.columnsFor(inp.datasourceId(), inp.tableName());
                    nodeSchemas.put(nid, cols);
                    nodeTutorialD.put(nid, inp.alias());
                }
                case RESTRICT -> {
                    String inId = requireSingleInput(node, inEdges);
                    List<String> inCols = nodeSchemas.getOrDefault(inId, List.of());
                    String rawPred = buildRestrictPredicate(node.params());
                    String inRef = nodeRefName.get(inId);
                    String pred = inRef.startsWith("_n")
                            ? stripRelationQualifiers(rawPred, relationInputs.values())
                            : rawPred;
                    String cte = "_n" + cteIdx++;
                    nodeCteSql.put(cte, "SELECT * FROM " + inRef + (pred.isBlank() ? "" : " WHERE " + pred));
                    nodeRefName.put(nid, cte);
                    nodeSchemas.put(nid, inCols);
                    nodeTutorialD.put(nid, rawPred.isBlank()
                            ? nodeTutorialD.get(inId)
                            : wrapParens(nodeTutorialD.get(inId)) + " WHERE " + rawPred);
                }
                case PROJECT -> {
                    String inId = requireSingleInput(node, inEdges);
                    List<String> inCols = nodeSchemas.getOrDefault(inId, List.of());
                    String mode = strParam(node.params(), "mode", "INCLUDE").toUpperCase(Locale.ROOT);
                    List<String> cols = strListParam(node.params(), "columns");
                    boolean distinct = isDistinctParam(node.params(), false);

                    List<String> selected;
                    if ("EXCLUDE".equals(mode)) {
                        if (inCols.isEmpty()) {
                            throw new IllegalArgumentException(
                                    "PROJECT (ALL BUT) on node '" + node.id() + "' requires known upstream columns");
                        }
                        Set<String> excludedLower = new HashSet<>();
                        for (String c : cols) excludedLower.add(c.toLowerCase(Locale.ROOT));
                        selected = inCols.stream()
                                .filter(c -> !excludedLower.contains(c.toLowerCase(Locale.ROOT)))
                                .toList();
                        if (selected.isEmpty()) {
                            throw new IllegalArgumentException("PROJECT (ALL BUT) excluded all columns");
                        }
                    } else {
                        selected = cols.isEmpty() ? inCols : cols;
                    }
                    String selectColsSql = selected.isEmpty()
                            ? "*"
                            : String.join(", ", selected.stream().map(DerivedDefinitionTranslator::quoteIfNeeded).toList());
                    String cte = "_n" + cteIdx++;
                    nodeCteSql.put(cte, "SELECT " + (distinct ? "DISTINCT " : "") + selectColsSql
                            + " FROM " + nodeRefName.get(inId));
                    nodeRefName.put(nid, cte);
                    nodeSchemas.put(nid, selected);

                    String tdCols = "EXCLUDE".equals(mode)
                            ? "ALL BUT " + String.join(", ", cols)
                            : String.join(", ", selected);
                    nodeTutorialD.put(nid, wrapParens(nodeTutorialD.get(inId)) + " { " + tdCols + " }");
                }
                case RENAME -> {
                    String inId = requireSingleInput(node, inEdges);
                    List<String> inCols = nodeSchemas.getOrDefault(inId, List.of());
                    List<Map<String, Object>> renames = mapListParam(node.params(), "renames");
                    Map<String, String> renameMap = new LinkedHashMap<>();
                    List<String> tdPairs = new ArrayList<>();
                    for (Map<String, Object> r : renames) {
                        String from = strObj(r.get("from"));
                        String to = strObj(r.get("to"));
                        if (!from.isBlank() && !to.isBlank()) {
                            renameMap.put(from.toLowerCase(Locale.ROOT), to);
                            tdPairs.add(from + " AS " + to);
                        }
                    }
                    if (inCols.isEmpty() && renameMap.isEmpty()) {
                        String cte = "_n" + cteIdx++;
                        nodeCteSql.put(cte, "SELECT * FROM " + nodeRefName.get(inId));
                        nodeRefName.put(nid, cte);
                        nodeSchemas.put(nid, List.of());
                    } else {
                        List<String> outCols = new ArrayList<>();
                        List<String> exprs = new ArrayList<>();
                        Set<String> handled = new HashSet<>();
                        for (String col : inCols) {
                            String renamed = renameMap.get(col.toLowerCase(Locale.ROOT));
                            if (renamed != null) {
                                exprs.add(quoteIfNeeded(col) + " AS " + quoteIfNeeded(renamed));
                                outCols.add(renamed);
                                handled.add(col.toLowerCase(Locale.ROOT));
                            } else {
                                exprs.add(quoteIfNeeded(col));
                                outCols.add(col);
                            }
                        }
                        for (Map<String, Object> r : renames) {
                            String from = strObj(r.get("from"));
                            String to = strObj(r.get("to"));
                            if (!from.isBlank() && !to.isBlank() && !handled.contains(from.toLowerCase(Locale.ROOT))) {
                                exprs.add(quoteIfNeeded(from) + " AS " + quoteIfNeeded(to));
                                outCols.add(to);
                            }
                        }
                        String cte = "_n" + cteIdx++;
                        nodeCteSql.put(cte, "SELECT " + String.join(", ", exprs) + " FROM " + nodeRefName.get(inId));
                        nodeRefName.put(nid, cte);
                        nodeSchemas.put(nid, outCols);
                    }
                    nodeTutorialD.put(nid, tdPairs.isEmpty()
                            ? nodeTutorialD.get(inId)
                            : wrapParens(nodeTutorialD.get(inId)) + " RENAME { " + String.join(", ", tdPairs) + " }");
                }
                case EXTEND -> {
                    String inId = requireSingleInput(node, inEdges);
                    List<String> inCols = nodeSchemas.getOrDefault(inId, List.of());
                    List<Map<String, Object>> exts = mapListParam(node.params(), "extensions");
                    List<String> extSql = new ArrayList<>();
                    List<String> tdPairs = new ArrayList<>();
                    Set<String> extAliasesLower = new HashSet<>();
                    List<String> addedCols = new ArrayList<>();
                    for (Map<String, Object> ext : exts) {
                        String alias = strObj(ext.get("alias"));
                        String expr = strObj(ext.get("expression"));
                        if (!alias.isBlank() && !expr.isBlank()) {
                            extSql.add(expr + " AS " + quoteIfNeeded(alias));
                            tdPairs.add(alias + " := " + expr);
                            extAliasesLower.add(alias.toLowerCase(Locale.ROOT));
                            addedCols.add(alias);
                        }
                    }
                    List<String> selectParts = new ArrayList<>();
                    List<String> outCols = new ArrayList<>();
                    if (inCols.isEmpty()) {
                        selectParts.add("*");
                    } else {
                        for (String c : inCols) {
                            if (!extAliasesLower.contains(c.toLowerCase(Locale.ROOT))) {
                                selectParts.add(quoteIfNeeded(c));
                                outCols.add(c);
                            }
                        }
                    }
                    selectParts.addAll(extSql);
                    outCols.addAll(addedCols);

                    String cte = "_n" + cteIdx++;
                    nodeCteSql.put(cte, "SELECT " + String.join(", ", selectParts) + " FROM " + nodeRefName.get(inId));
                    nodeRefName.put(nid, cte);
                    nodeSchemas.put(nid, outCols);
                    nodeTutorialD.put(nid, tdPairs.isEmpty()
                            ? nodeTutorialD.get(inId)
                            : "EXTEND " + wrapParens(nodeTutorialD.get(inId)) + " : { " + String.join(", ", tdPairs) + " }");
                }
                case SUMMARIZE -> {
                    String inId = requireSingleInput(node, inEdges);
                    List<String> groupBy = strListParam(node.params(), "groupBy");
                    List<Map<String, Object>> sums = mapListParam(node.params(), "summaries");
                    String having = strParam(node.params(), "having");

                    List<String> selectParts = new ArrayList<>();
                    List<String> outCols = new ArrayList<>();
                    for (String g : groupBy) {
                        selectParts.add(quoteIfNeeded(g));
                        outCols.add(g);
                    }
                    List<String> tdAggs = new ArrayList<>();
                    for (Map<String, Object> s : sums) {
                        String alias = strObj(s.get("alias"));
                        String func = strObj(s.get("func")).toUpperCase(Locale.ROOT);
                        String col = strObj(s.get("column"));
                        if (alias.isBlank() || func.isBlank()) continue;
                        String aggExpr = switch (func) {
                            case "COUNT" -> (col.isBlank() || "*".equals(col)) ? "COUNT(*)" : "COUNT(" + quoteIfNeeded(col) + ")";
                            case "COUNT_DISTINCT" -> "COUNT(DISTINCT " + quoteIfNeeded(col) + ")";
                            case "SUM", "AVG", "MIN", "MAX" -> func + "(" + quoteIfNeeded(col) + ")";
                            default -> throw new IllegalArgumentException("Unsupported aggregate function: " + func);
                        };
                        selectParts.add(aggExpr + " AS " + quoteIfNeeded(alias));
                        outCols.add(alias);
                        tdAggs.add(alias + " := " + func + "(" + (col.isBlank() ? "" : col) + ")");
                    }
                    if (selectParts.isEmpty()) {
                        selectParts.add("COUNT(*) AS row_count");
                        outCols.add("row_count");
                        tdAggs.add("row_count := COUNT()");
                    }
                    StringBuilder sb = new StringBuilder("SELECT ").append(String.join(", ", selectParts))
                            .append(" FROM ").append(nodeRefName.get(inId));
                    if (!groupBy.isEmpty()) {
                        sb.append(" GROUP BY ").append(String.join(", ", groupBy.stream().map(DerivedDefinitionTranslator::quoteIfNeeded).toList()));
                    }
                    if (!having.isBlank()) {
                        sb.append(" HAVING ").append(having);
                    }
                    String cte = "_n" + cteIdx++;
                    nodeCteSql.put(cte, sb.toString());
                    nodeRefName.put(nid, cte);
                    nodeSchemas.put(nid, outCols);
                    nodeTutorialD.put(nid, "SUMMARIZE " + wrapParens(nodeTutorialD.get(inId))
                            + " BY { " + String.join(", ", groupBy) + " } : { " + String.join(", ", tdAggs) + " }");
                }
                case JOIN -> {
                    String[] lr = requireBinaryInputs(node, inEdges);
                    String lId = lr[0], rId = lr[1];
                    List<String> lCols = nodeSchemas.getOrDefault(lId, List.of());
                    List<String> rCols = nodeSchemas.getOrDefault(rId, List.of());
                    String joinType = strParam(node.params(), "joinType", "INNER").toUpperCase(Locale.ROOT);
                    List<Map<String, Object>> conds = mapListParam(node.params(), "conditions");
                    String condExpr = strParam(node.params(), "conditionExpr");

                    StringBuilder sql = new StringBuilder();
                    List<String> outCols = new ArrayList<>();
                    if ("NATURAL".equals(joinType)) {
                        sql.append("SELECT * FROM ").append(nodeRefName.get(lId))
                                .append(" NATURAL JOIN ").append(nodeRefName.get(rId));
                        Set<String> seen = new LinkedHashSet<>(lCols);
                        outCols.addAll(lCols);
                        for (String rc : rCols) {
                            if (seen.add(rc)) outCols.add(rc);
                        }
                    } else if ("CROSS".equals(joinType)) {
                        buildJoinSelectCols(lCols, rCols, Set.of(), sql, outCols);
                        sql.append(" FROM ").append(nodeRefName.get(lId)).append(" _l CROSS JOIN ")
                                .append(nodeRefName.get(rId)).append(" _r");
                    } else {
                        String kw = "LEFT".equals(joinType) ? "LEFT JOIN" : "INNER JOIN";
                        Set<String> equiSameNameCols = new HashSet<>();
                        List<String> onParts = new ArrayList<>();
                        for (Map<String, Object> c : conds) {
                            String lc = strObj(c.get("leftColumn"));
                            String rc = strObj(c.get("rightColumn"));
                            String op = strObj(c.get("op"));
                            if (op.isBlank()) op = "=";
                            if (!lc.isBlank() && !rc.isBlank()) {
                                onParts.add("_l." + quoteIfNeeded(lc) + " " + op + " _r." + quoteIfNeeded(rc));
                                if ("=".equals(op) && lc.equalsIgnoreCase(rc)) {
                                    equiSameNameCols.add(lc.toLowerCase(Locale.ROOT));
                                }
                            }
                        }
                        if (!condExpr.isBlank()) {
                            onParts.add(condExpr);
                        }
                        if (onParts.isEmpty() && !lCols.isEmpty() && !rCols.isEmpty()) {
                            // Fall back to common columns (natural join semantics)
                            Set<String> rLower = new HashSet<>();
                            for (String rc : rCols) rLower.add(rc.toLowerCase(Locale.ROOT));
                            for (String lc : lCols) {
                                if (rLower.contains(lc.toLowerCase(Locale.ROOT))) {
                                    String rc = findIgnoreCase(rCols, lc);
                                    onParts.add("_l." + quoteIfNeeded(lc) + " = _r." + quoteIfNeeded(rc));
                                    equiSameNameCols.add(lc.toLowerCase(Locale.ROOT));
                                }
                            }
                        }
                        if (onParts.isEmpty()) {
                            onParts.add("1 = 1");
                        }
                        buildJoinSelectCols(lCols, rCols, equiSameNameCols, sql, outCols);
                        sql.append(" FROM ").append(nodeRefName.get(lId)).append(" _l ")
                                .append(kw).append(" ").append(nodeRefName.get(rId)).append(" _r ON ")
                                .append(String.join(" AND ", onParts));
                    }
                    String cte = "_n" + cteIdx++;
                    nodeCteSql.put(cte, sql.toString());
                    nodeRefName.put(nid, cte);
                    nodeSchemas.put(nid, outCols);
                    String tdJoin = "LEFT".equals(joinType) ? "LEFT JOIN" : ("CROSS".equals(joinType) ? "TIMES" : "JOIN");
                    nodeTutorialD.put(nid, wrapParens(nodeTutorialD.get(lId)) + " " + tdJoin + " " + wrapParens(nodeTutorialD.get(rId)));
                }
                case MATCHING, NOT_MATCHING -> {
                    String[] lr = requireBinaryInputs(node, inEdges);
                    String lId = lr[0], rId = lr[1];
                    List<String> lCols = nodeSchemas.getOrDefault(lId, List.of());
                    List<String> rCols = nodeSchemas.getOrDefault(rId, List.of());
                    List<Map<String, Object>> conds = mapListParam(node.params(), "conditions");
                    String condExpr = strParam(node.params(), "conditionExpr");

                    List<String> matchParts = new ArrayList<>();
                    for (Map<String, Object> c : conds) {
                        String lc = strObj(c.get("leftColumn"));
                        String rc = strObj(c.get("rightColumn"));
                        String op = strObj(c.get("op"));
                        if (op.isBlank()) op = "=";
                        if (!lc.isBlank() && !rc.isBlank()) {
                            matchParts.add("_l." + quoteIfNeeded(lc) + " " + op + " _r." + quoteIfNeeded(rc));
                        }
                    }
                    if (!condExpr.isBlank()) {
                        matchParts.add(condExpr);
                    }
                    if (matchParts.isEmpty() && !lCols.isEmpty() && !rCols.isEmpty()) {
                        for (String lc : lCols) {
                            String rc = findIgnoreCase(rCols, lc);
                            if (rc != null) {
                                matchParts.add("_l." + quoteIfNeeded(lc) + " = _r." + quoteIfNeeded(rc));
                            }
                        }
                    }
                    String existsKw = node.op() == DerivedGraphSpec.NodeOp.MATCHING ? "EXISTS" : "NOT EXISTS";
                    String whereClause = matchParts.isEmpty() ? "" : " WHERE " + String.join(" AND ", matchParts);
                    String cte = "_n" + cteIdx++;
                    nodeCteSql.put(cte, "SELECT _l.* FROM " + nodeRefName.get(lId) + " _l WHERE "
                            + existsKw + " (SELECT 1 FROM " + nodeRefName.get(rId) + " _r" + whereClause + ")");
                    nodeRefName.put(nid, cte);
                    nodeSchemas.put(nid, lCols);
                    String tdOp = node.op() == DerivedGraphSpec.NodeOp.MATCHING ? "MATCHING" : "NOT MATCHING";
                    nodeTutorialD.put(nid, wrapParens(nodeTutorialD.get(lId)) + " " + tdOp + " " + wrapParens(nodeTutorialD.get(rId)));
                }
                case UNION, INTERSECT, MINUS -> {
                    String[] lr = requireBinaryInputs(node, inEdges);
                    String lId = lr[0], rId = lr[1];
                    boolean distinct = isDistinctParam(node.params(), true);
                    String opSql = switch (node.op()) {
                        case UNION -> distinct ? "UNION" : "UNION ALL";
                        case INTERSECT -> "INTERSECT";
                        case MINUS -> "EXCEPT";
                        default -> throw new IllegalStateException();
                    };
                    String cte = "_n" + cteIdx++;
                    nodeCteSql.put(cte, "SELECT * FROM " + nodeRefName.get(lId) + " " + opSql + " SELECT * FROM " + nodeRefName.get(rId));
                    nodeRefName.put(nid, cte);
                    nodeSchemas.put(nid, nodeSchemas.getOrDefault(lId, List.of()));
                    nodeTutorialD.put(nid, wrapParens(nodeTutorialD.get(lId)) + " " + node.op().name() + " " + wrapParens(nodeTutorialD.get(rId)));
                }
                case ORDER -> {
                    String inId = requireSingleInput(node, inEdges);
                    List<Map<String, Object>> orders = mapListParam(node.params(), "orderBy");
                    Integer limit = intParam(node.params(), "limit");
                    Integer offset = intParam(node.params(), "offset");
                    List<String> orderParts = new ArrayList<>();
                    List<String> tdParts = new ArrayList<>();
                    for (Map<String, Object> o : orders) {
                        String col = strObj(o.get("column"));
                        String dir = "DESC".equalsIgnoreCase(strObj(o.get("direction"))) ? "DESC" : "ASC";
                        if (!col.isBlank()) {
                            orderParts.add(quoteIfNeeded(col) + " " + dir);
                            tdParts.add(dir + " " + col);
                        }
                    }
                    StringBuilder sb = new StringBuilder("SELECT * FROM ").append(nodeRefName.get(inId));
                    if (!orderParts.isEmpty()) {
                        sb.append(" ORDER BY ").append(String.join(", ", orderParts));
                    }
                    if (limit != null && limit > 0) {
                        sb.append(" LIMIT ").append(limit);
                        if (offset != null && offset > 0) {
                            sb.append(" OFFSET ").append(offset);
                        }
                    }
                    String cte = "_n" + cteIdx++;
                    nodeCteSql.put(cte, sb.toString());
                    nodeRefName.put(nid, cte);
                    nodeSchemas.put(nid, nodeSchemas.getOrDefault(inId, List.of()));
                    nodeTutorialD.put(nid, tdParts.isEmpty()
                            ? nodeTutorialD.get(inId)
                            : wrapParens(nodeTutorialD.get(inId)) + " ORDER ( " + String.join(", ", tdParts) + " )");
                }
            }
        }

        // Try emitting clean flat SQL for common linear / simple-join pipelines
        String finalSql = tryFlatSql(outId, nodeMap, incoming, relationInputs, keepSqlQuery, resolver);
        if (finalSql == null) {
            if (nodeCteSql.isEmpty()) {
                finalSql = "SELECT * FROM " + nodeRefName.get(outId);
            } else if (nodeCteSql.size() == 1) {
                finalSql = nodeCteSql.values().iterator().next();
            } else {
                List<String> entries = new ArrayList<>();
                List<Map.Entry<String, String>> all = new ArrayList<>(nodeCteSql.entrySet());
                for (int i = 0; i < all.size() - 1; i++) {
                    entries.add(all.get(i).getKey() + " AS (" + all.get(i).getValue() + ")");
                }
                finalSql = "WITH " + String.join(", ", entries) + " " + all.getLast().getValue();
            }
        }

        return new GraphCompileResult(
                keepSqlQuery ? DerivedDatasourceConfig.DerivationKind.SQL_QUERY : DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL,
                keepSqlQuery ? preferredSourceDsId : null,
                keepSqlQuery ? List.of() : inputList,
                finalSql,
                nodeTutorialD.getOrDefault(outId, ""),
                nodeSchemas,
                warnings);
    }

    /**
     * Attempts to emit a clean single {@code SELECT ... FROM ... [JOIN ...] [WHERE ...] [GROUP BY ...] [ORDER BY ...] [LIMIT ...]}
     * for straightforward pipelines so switching between Graph, QBE, and SQL produces human-friendly SQL.
     */
    private static String tryFlatSql(
            String outId,
            Map<String, DerivedGraphSpec.GraphNode> nodeMap,
            Map<String, List<DerivedGraphSpec.GraphEdge>> incoming,
            Map<String, DerivedDatasourceConfig.DerivedInput> relationInputs,
            boolean keepSqlQuery,
            SchemaResolver resolver) {
        // Check that all nodes form a clean linear chain ending at outId, optionally starting with a single JOIN of 2 RELATIONs
        List<DerivedGraphSpec.GraphNode> chain = new ArrayList<>();
        String cur = outId;
        while (cur != null) {
            DerivedGraphSpec.GraphNode n = nodeMap.get(cur);
            chain.add(n);
            List<DerivedGraphSpec.GraphEdge> in = incoming.get(cur);
            if (n.op() == DerivedGraphSpec.NodeOp.RELATION) {
                cur = null;
            } else if (n.op() == DerivedGraphSpec.NodeOp.JOIN) {
                String[] lr = requireBinaryInputs(n, in);
                if (nodeMap.get(lr[0]).op() != DerivedGraphSpec.NodeOp.RELATION
                        || nodeMap.get(lr[1]).op() != DerivedGraphSpec.NodeOp.RELATION) {
                    return null;
                }
                chain.add(nodeMap.get(lr[0]));
                chain.add(nodeMap.get(lr[1]));
                cur = null;
            } else if (in.size() == 1) {
                cur = in.getFirst().fromNodeId();
            } else {
                return null;
            }
        }
        Collections.reverse(chain);

        // Verify phase ordering: [RELATION(s) + optional JOIN] -> optional RESTRICT -> optional SUMMARIZE -> optional PROJECT -> optional ORDER
        boolean hasJoin = chain.stream().anyMatch(n -> n.op() == DerivedGraphSpec.NodeOp.JOIN);
        int restrictCount = 0, projectCount = 0, summarizeCount = 0, orderCount = 0;
        for (DerivedGraphSpec.GraphNode n : chain) {
            switch (n.op()) {
                case RELATION, JOIN -> {}
                case RESTRICT -> {
                    if (summarizeCount > 0 || projectCount > 0 || orderCount > 0) return null;
                    restrictCount++;
                }
                case SUMMARIZE -> {
                    if (projectCount > 0 || orderCount > 0 || summarizeCount > 0) return null;
                    summarizeCount++;
                }
                case PROJECT -> {
                    if (orderCount > 0 || projectCount > 0) return null;
                    projectCount++;
                }
                case ORDER -> {
                    if (orderCount > 0) return null;
                    orderCount++;
                }
                case RENAME, EXTEND, MATCHING, NOT_MATCHING, UNION, INTERSECT, MINUS -> {
                    return null;
                }
            }
        }
        if (restrictCount > 1) return null;
        if (hasJoin && summarizeCount > 0) return null;

        String fromSql;
        List<String> availableCols = new ArrayList<>();
        List<String> flatLCols = List.of();
        List<String> flatRCols = List.of();
        String flatLAlias = null;
        String flatRAlias = null;

        DerivedGraphSpec.GraphNode joinNode = chain.stream().filter(n -> n.op() == DerivedGraphSpec.NodeOp.JOIN).findFirst().orElse(null);
        if (joinNode != null) {
            String[] lr = requireBinaryInputs(joinNode, incoming.get(joinNode.id()));
            DerivedDatasourceConfig.DerivedInput lInp = relationInputs.get(lr[0]);
            DerivedDatasourceConfig.DerivedInput rInp = relationInputs.get(lr[1]);
            String lRef = keepSqlQuery ? quoteIfNeeded(lInp.tableName()) : quoteIfNeeded(lInp.alias());
            String rRef = keepSqlQuery ? quoteIfNeeded(rInp.tableName()) : quoteIfNeeded(rInp.alias());
            String lAlias = lInp.alias();
            String rAlias = rInp.alias();
            flatLAlias = lAlias;
            flatRAlias = rAlias;
            String jType = strParam(joinNode.params(), "joinType", "INNER").toUpperCase(Locale.ROOT);
            List<Map<String, Object>> conds = mapListParam(joinNode.params(), "conditions");
            String condExpr = strParam(joinNode.params(), "conditionExpr");

            List<String> lCols = resolver.columnsFor(lInp.datasourceId(), lInp.tableName());
            List<String> rCols = resolver.columnsFor(rInp.datasourceId(), rInp.tableName());
            flatLCols = lCols;
            flatRCols = rCols;
            if (!"NATURAL".equals(jType)) {
                if (lCols.isEmpty() || rCols.isEmpty()) {
                    return null;
                }
                Set<String> lSet = new HashSet<>(lCols.stream().map(c -> c.toLowerCase(Locale.ROOT)).toList());
                boolean joinHasCollision = rCols.stream().anyMatch(c -> lSet.contains(c.toLowerCase(Locale.ROOT)));
                DerivedGraphSpec.GraphNode proj = chain.stream().filter(n -> n.op() == DerivedGraphSpec.NodeOp.PROJECT).findFirst().orElse(null);
                if (joinHasCollision && proj == null) {
                    return null;
                }
            }

            if ("NATURAL".equals(jType)) {
                fromSql = lRef + " NATURAL JOIN " + rRef;
            } else if ("CROSS".equals(jType)) {
                fromSql = lRef + (lRef.equalsIgnoreCase(lAlias) ? "" : " " + quoteIfNeeded(lAlias))
                        + " CROSS JOIN " + rRef + (rRef.equalsIgnoreCase(rAlias) ? "" : " " + quoteIfNeeded(rAlias));
            } else {
                String kw = "LEFT".equals(jType) ? "LEFT JOIN" : "INNER JOIN";
                List<String> onParts = new ArrayList<>();
                for (Map<String, Object> c : conds) {
                    String lc = strObj(c.get("leftColumn"));
                    String rc = strObj(c.get("rightColumn"));
                    String op = strObj(c.get("op"));
                    if (op.isBlank()) op = "=";
                    if (!lc.isBlank() && !rc.isBlank()) {
                        onParts.add(quoteIfNeeded(lAlias) + "." + quoteIfNeeded(lc) + " " + op + " " + quoteIfNeeded(rAlias) + "." + quoteIfNeeded(rc));
                    }
                }
                if (!condExpr.isBlank()) onParts.add(condExpr);
                if (onParts.isEmpty()) onParts.add("1 = 1");
                fromSql = lRef + (lRef.equalsIgnoreCase(lAlias) ? "" : " " + quoteIfNeeded(lAlias))
                        + " " + kw + " " + rRef + (rRef.equalsIgnoreCase(rAlias) ? "" : " " + quoteIfNeeded(rAlias))
                        + " ON " + String.join(" AND ", onParts);
            }
            availableCols.addAll(lCols);
            for (String rc : rCols) {
                if (availableCols.stream().noneMatch(c -> c.equalsIgnoreCase(rc))) {
                    availableCols.add(rc);
                }
            }
        } else {
            DerivedGraphSpec.GraphNode rel = chain.getFirst();
            DerivedDatasourceConfig.DerivedInput inp = relationInputs.get(rel.id());
            fromSql = keepSqlQuery ? quoteIfNeeded(inp.tableName()) : quoteIfNeeded(inp.alias());
            availableCols.addAll(resolver.columnsFor(inp.datasourceId(), inp.tableName()));
        }

        String selectSql = "*";
        boolean distinct = false;
        String whereSql = "";
        String groupBySql = "";
        String havingSql = "";
        String orderSql = "";
        String limitSql = "";

        for (DerivedGraphSpec.GraphNode n : chain) {
            switch (n.op()) {
                case RESTRICT -> whereSql = buildRestrictPredicate(n.params());
                case SUMMARIZE -> {
                    List<String> gCols = strListParam(n.params(), "groupBy");
                    List<Map<String, Object>> sums = mapListParam(n.params(), "summaries");
                    List<String> parts = new ArrayList<>();
                    for (String g : gCols) parts.add(quoteIfNeeded(g));
                    for (Map<String, Object> s : sums) {
                        String alias = strObj(s.get("alias"));
                        String func = strObj(s.get("func")).toUpperCase(Locale.ROOT);
                        String col = strObj(s.get("column"));
                        if (alias.isBlank() || func.isBlank()) continue;
                        String aggExpr = switch (func) {
                            case "COUNT" -> (col.isBlank() || "*".equals(col)) ? "COUNT(*)" : "COUNT(" + quoteIfNeeded(col) + ")";
                            case "COUNT_DISTINCT" -> "COUNT(DISTINCT " + quoteIfNeeded(col) + ")";
                            default -> func + "(" + quoteIfNeeded(col) + ")";
                        };
                        parts.add(aggExpr + " AS " + quoteIfNeeded(alias));
                    }
                    if (!parts.isEmpty()) selectSql = String.join(", ", parts);
                    if (!gCols.isEmpty()) {
                        groupBySql = String.join(", ", gCols.stream().map(DerivedDefinitionTranslator::quoteIfNeeded).toList());
                    }
                    havingSql = strParam(n.params(), "having");
                }
                case PROJECT -> {
                    distinct = isDistinctParam(n.params(), false);
                    String mode = strParam(n.params(), "mode", "INCLUDE").toUpperCase(Locale.ROOT);
                    List<String> cols = strListParam(n.params(), "columns");
                    List<String> selected;
                    if ("EXCLUDE".equals(mode)) {
                        if (availableCols.isEmpty()) return null;
                        Set<String> excl = new HashSet<>();
                        for (String c : cols) excl.add(c.toLowerCase(Locale.ROOT));
                        selected = availableCols.stream().filter(c -> !excl.contains(c.toLowerCase(Locale.ROOT))).toList();
                    } else {
                        selected = cols;
                    }
                    if (!selected.isEmpty()) {
                        List<String> projSqlCols = new ArrayList<>(selected.size());
                        for (String c : selected) {
                            projSqlCols.add(qualifyFlatJoinCol(c, joinNode != null, flatLAlias, flatRAlias, flatLCols, flatRCols));
                        }
                        selectSql = String.join(", ", projSqlCols);
                    }
                }
                case ORDER -> {
                    List<Map<String, Object>> orders = mapListParam(n.params(), "orderBy");
                    List<String> oParts = new ArrayList<>();
                    for (Map<String, Object> o : orders) {
                        String col = strObj(o.get("column"));
                        String dir = "DESC".equalsIgnoreCase(strObj(o.get("direction"))) ? "DESC" : "ASC";
                        if (!col.isBlank()) {
                            String qCol = qualifyFlatJoinCol(col, joinNode != null, flatLAlias, flatRAlias, flatLCols, flatRCols);
                            oParts.add(qCol + " " + dir);
                        }
                    }
                    if (!oParts.isEmpty()) orderSql = String.join(", ", oParts);
                    Integer lim = intParam(n.params(), "limit");
                    Integer off = intParam(n.params(), "offset");
                    if (lim != null && lim > 0) {
                        limitSql = "LIMIT " + lim + (off != null && off > 0 ? " OFFSET " + off : "");
                    }
                }
                default -> {}
            }
        }

        StringBuilder sb = new StringBuilder("SELECT ");
        if (distinct) sb.append("DISTINCT ");
        sb.append(selectSql).append(" FROM ").append(fromSql);
        if (!whereSql.isBlank()) sb.append(" WHERE ").append(whereSql);
        if (!groupBySql.isBlank()) sb.append(" GROUP BY ").append(groupBySql);
        if (!havingSql.isBlank()) sb.append(" HAVING ").append(havingSql);
        if (!orderSql.isBlank()) sb.append(" ORDER BY ").append(orderSql);
        if (!limitSql.isBlank()) sb.append(" ").append(limitSql);
        return sb.toString();
    }

    private static String qualifyFlatJoinCol(
            String col,
            boolean hasJoin,
            String lAlias,
            String rAlias,
            List<String> lCols,
            List<String> rCols) {
        if (!hasJoin || col.contains(".")) {
            return col.contains(".") ? col : quoteIfNeeded(col);
        }
        if (lAlias != null && lCols.stream().anyMatch(c -> c.equalsIgnoreCase(col))) {
            return quoteIfNeeded(lAlias) + "." + quoteIfNeeded(col);
        }
        if (rAlias != null && rCols.stream().anyMatch(c -> c.equalsIgnoreCase(col))) {
            return quoteIfNeeded(rAlias) + "." + quoteIfNeeded(col);
        }
        return quoteIfNeeded(col);
    }

    private static String stripRelationQualifiers(
            String expr,
            java.util.Collection<DerivedDatasourceConfig.DerivedInput> inputs) {
        if (expr == null || expr.isBlank() || inputs == null || inputs.isEmpty()) {
            return expr == null ? "" : expr;
        }
        Set<String> aliases = new HashSet<>();
        for (DerivedDatasourceConfig.DerivedInput inp : inputs) {
            if (inp.alias() != null && !inp.alias().isBlank()) {
                aliases.add(inp.alias().toLowerCase(Locale.ROOT));
            }
        }
        if (aliases.isEmpty()) {
            return expr;
        }
        StringBuilder out = new StringBuilder(expr.length());
        int n = expr.length();
        int i = 0;
        while (i < n) {
            char c = expr.charAt(i);
            if (c == '\'') {
                int start = i++;
                while (i < n) {
                    if (expr.charAt(i) == '\'') {
                        if (i + 1 < n && expr.charAt(i + 1) == '\'') {
                            i += 2;
                        } else {
                            i++;
                            break;
                        }
                    } else {
                        i++;
                    }
                }
                out.append(expr, start, i);
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int start = i++;
                while (i < n && (Character.isLetterOrDigit(expr.charAt(i)) || expr.charAt(i) == '_')) {
                    i++;
                }
                String word = expr.substring(start, i);
                if (i < n && expr.charAt(i) == '.' && aliases.contains(word.toLowerCase(Locale.ROOT))) {
                    i++; // drop qualifier and '.'
                } else {
                    out.append(word);
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static void buildJoinSelectCols(
            List<String> lCols,
            List<String> rCols,
            Set<String> equiSameNameCols,
            StringBuilder sql,
            List<String> outCols) {
        if (lCols.isEmpty() && rCols.isEmpty()) {
            sql.append("SELECT *");
            return;
        }
        List<String> exprs = new ArrayList<>();
        Set<String> usedLower = new HashSet<>();
        for (String c : lCols) {
            exprs.add("_l." + quoteIfNeeded(c));
            outCols.add(c);
            usedLower.add(c.toLowerCase(Locale.ROOT));
        }
        for (String c : rCols) {
            String low = c.toLowerCase(Locale.ROOT);
            if (equiSameNameCols.contains(low)) {
                continue;
            }
            if (usedLower.contains(low)) {
                String disamb = "right_" + c;
                int k = 2;
                while (usedLower.contains(disamb.toLowerCase(Locale.ROOT))) {
                    disamb = "right_" + c + "_" + k++;
                }
                exprs.add("_r." + quoteIfNeeded(c) + " AS " + quoteIfNeeded(disamb));
                outCols.add(disamb);
                usedLower.add(disamb.toLowerCase(Locale.ROOT));
            } else {
                exprs.add("_r." + quoteIfNeeded(c));
                outCols.add(c);
                usedLower.add(low);
            }
        }
        sql.append("SELECT ").append(String.join(", ", exprs));
    }

    private static void topoSort(
            String nodeId,
            Map<String, List<DerivedGraphSpec.GraphEdge>> incoming,
            Map<String, Integer> state,
            List<String> out) {
        int st = state.getOrDefault(nodeId, 0);
        if (st == 2) return;
        if (st == 1) {
            throw new IllegalArgumentException("Relational graph contains a cycle involving node '" + nodeId + "'");
        }
        state.put(nodeId, 1);
        for (DerivedGraphSpec.GraphEdge e : incoming.getOrDefault(nodeId, List.of())) {
            topoSort(e.fromNodeId(), incoming, state, out);
        }
        state.put(nodeId, 2);
        out.add(nodeId);
    }

    private static String requireSingleInput(DerivedGraphSpec.GraphNode node, List<DerivedGraphSpec.GraphEdge> inEdges) {
        if (inEdges.isEmpty()) {
            throw new IllegalArgumentException(node.op() + " node '" + node.id() + "' requires an input connection");
        }
        return inEdges.getFirst().fromNodeId();
    }

    private static String[] requireBinaryInputs(DerivedGraphSpec.GraphNode node, List<DerivedGraphSpec.GraphEdge> inEdges) {
        if (inEdges.size() < 2) {
            throw new IllegalArgumentException(node.op() + " node '" + node.id() + "' requires two input connections (left and right)");
        }
        String left = null;
        String right = null;
        for (DerivedGraphSpec.GraphEdge e : inEdges) {
            if ("right".equalsIgnoreCase(e.toPort()) || "r".equalsIgnoreCase(e.toPort())) {
                right = e.fromNodeId();
            } else if ("left".equalsIgnoreCase(e.toPort()) || "l".equalsIgnoreCase(e.toPort())) {
                left = e.fromNodeId();
            }
        }
        if (left == null) left = inEdges.get(0).fromNodeId();
        if (right == null) {
            right = inEdges.get(0).fromNodeId().equals(left) ? inEdges.get(1).fromNodeId() : inEdges.get(0).fromNodeId();
        }
        return new String[]{left, right};
    }

    private static String buildRestrictPredicate(Map<String, Object> params) {
        String pred = strParam(params, "predicate");
        if (!pred.isBlank()) {
            return pred;
        }
        List<Map<String, Object>> conds = mapListParam(params, "conditions");
        List<String> parts = new ArrayList<>();
        for (Map<String, Object> c : conds) {
            String col = strObj(c.get("column"));
            String op = strObj(c.get("op")).toUpperCase(Locale.ROOT);
            String val = strObj(c.get("value"));
            if (col.isBlank() || op.isBlank()) continue;
            if ("IS NULL".equals(op) || "IS NOT NULL".equals(op)) {
                parts.add(quoteIfNeeded(col) + " " + op);
            } else if (!val.isBlank()) {
                parts.add(quoteIfNeeded(col) + " " + op + " " + formatLiteralIfNeeded(val));
            }
        }
        return String.join(" AND ", parts);
    }

    // ==================== QBE -> SQL ====================

    public record QbeCompileResult(
            DerivedDatasourceConfig.DerivationKind kind,
            String sourceDatasourceId,
            List<DerivedDatasourceConfig.DerivedInput> inputs,
            String sql,
            List<String> warnings) {}

    private record ParsedQbeCell(
            boolean project,
            String sortDir,
            int sortOrder,
            boolean groupBy,
            String aggFunc,
            String outputAlias,
            String exampleVar,
            String condition) {}

    public static QbeCompileResult compileQbe(
            DerivedQbeSpec qbe,
            DerivedDatasourceConfig.DerivationKind preferredKind,
            String preferredSourceDsId) {
        if (qbe == null || qbe.tables().isEmpty()) {
            throw new IllegalArgumentException("QBE definition must include at least one table skeleton");
        }
        List<String> warnings = new ArrayList<>();
        List<DerivedDatasourceConfig.DerivedInput> inputs = new ArrayList<>();
        Set<String> usedAliases = new HashSet<>();
        Map<String, String> tableAliasById = new LinkedHashMap<>();

        for (DerivedQbeSpec.QbeTable t : qbe.tables()) {
            if (t.datasourceId().isBlank() || t.tableName().isBlank()) {
                throw new IllegalArgumentException("QBE table skeleton requires datasourceId and tableName");
            }
            String rawAlias = t.alias().isBlank() ? sanitizeAlias(t.tableName()) : sanitizeAlias(t.alias());
            String alias = rawAlias;
            int idx = 2;
            while (!usedAliases.add(alias.toLowerCase(Locale.ROOT))) {
                alias = rawAlias + "_" + idx++;
            }
            tableAliasById.put(t.id(), alias);
            inputs.add(new DerivedDatasourceConfig.DerivedInput(alias, t.datasourceId(), t.tableName(), Collections.emptyMap()));
        }

        boolean keepSqlQuery = preferredKind == DerivedDatasourceConfig.DerivationKind.SQL_QUERY
                && preferredSourceDsId != null && !preferredSourceDsId.isBlank()
                && inputs.stream().allMatch(i -> i.datasourceId().equalsIgnoreCase(preferredSourceDsId));
        boolean multiTable = qbe.tables().size() > 1;

        // Track bound example variables (_var -> tableAlias.col) from first positive occurrence
        Map<String, String> varBindings = new LinkedHashMap<>();
        List<String> selectItems = new ArrayList<>();
        List<String> groupByItems = new ArrayList<>();
        List<String> aggSelectAliases = new ArrayList<>();
        List<String> nonAggSelectRefs = new ArrayList<>();
        record SortEntry(String expr, String dir, int order, int seq) {}
        List<SortEntry> sortEntries = new ArrayList<>();
        int sortSeq = 0;

        // Per-table negated clauses
        List<String> negatedExistsClauses = new ArrayList<>();

        // First pass: bind all example variables in positive rows
        for (int ti = 0; ti < qbe.tables().size(); ti++) {
            DerivedQbeSpec.QbeTable t = qbe.tables().get(ti);
            String alias = tableAliasById.get(t.id());
            String refPrefix = multiTable ? quoteIfNeeded(alias) + "." : "";
            for (DerivedQbeSpec.QbeRow row : t.rows()) {
                if (row.negated()) continue;
                for (Map.Entry<String, String> e : row.cells().entrySet()) {
                    ParsedQbeCell cell = parseQbeCell(e.getValue());
                    if (cell.exampleVar() != null) {
                        varBindings.putIfAbsent(cell.exampleVar(), refPrefix + quoteIfNeeded(e.getKey()));
                    }
                }
            }
        }

        // Second pass: collect projections, joins, filters, groups, sorts
        Set<String> tableAliasesAdded = new HashSet<>();
        Map<String, List<String>> joinConditionsByTableAlias = new LinkedHashMap<>();
        List<String> extraWhereConditions = new ArrayList<>();

        for (int ti = 0; ti < qbe.tables().size(); ti++) {
            DerivedQbeSpec.QbeTable t = qbe.tables().get(ti);
            String alias = tableAliasById.get(t.id());
            String refPrefix = multiTable ? quoteIfNeeded(alias) + "." : "";
            List<String> positiveRows = new ArrayList<>();
            List<String> tableJoinConds = new ArrayList<>();

            for (DerivedQbeSpec.QbeRow row : t.rows()) {
                if (row.negated()) {
                    // Build NOT EXISTS subquery for negated row
                    String negAlias = "_neg_" + alias;
                    List<String> negPreds = new ArrayList<>();
                    for (Map.Entry<String, String> e : row.cells().entrySet()) {
                        String col = e.getKey();
                        ParsedQbeCell cell = parseQbeCell(e.getValue());
                        String negColRef = negAlias + "." + quoteIfNeeded(col);
                        if (cell.exampleVar() != null) {
                            String bound = varBindings.get(cell.exampleVar());
                            if (bound != null) {
                                negPreds.add(negColRef + " = " + bound);
                            }
                        }
                        if (cell.condition() != null) {
                            negPreds.add(negColRef + " " + substituteExampleVars(cell.condition(), varBindings));
                        }
                    }
                    String tblSql = keepSqlQuery ? quoteIfNeeded(t.tableName()) : quoteIfNeeded(alias);
                    negatedExistsClauses.add("NOT EXISTS (SELECT 1 FROM " + tblSql + " " + negAlias
                            + (negPreds.isEmpty() ? "" : " WHERE " + String.join(" AND ", negPreds)) + ")");
                    continue;
                }

                List<String> rowPreds = new ArrayList<>();
                for (Map.Entry<String, String> e : row.cells().entrySet()) {
                    String col = e.getKey();
                    ParsedQbeCell cell = parseQbeCell(e.getValue());
                    String colRef = refPrefix + quoteIfNeeded(col);

                    if (cell.exampleVar() != null) {
                        String bound = varBindings.get(cell.exampleVar());
                        if (bound != null && !bound.equals(colRef)) {
                            // Equi-join / equality link
                            if (ti > 0 && tableAliasesAdded.stream().anyMatch(a -> bound.startsWith(quoteIfNeeded(a) + "."))) {
                                tableJoinConds.add(bound + " = " + colRef);
                            } else {
                                rowPreds.add(bound + " = " + colRef);
                            }
                        }
                    }
                    if (cell.condition() != null) {
                        rowPreds.add(colRef + " " + substituteExampleVars(cell.condition(), varBindings));
                    }
                    if (cell.groupBy()) {
                        if (!groupByItems.contains(colRef)) {
                            groupByItems.add(colRef);
                        }
                    }
                    if (cell.aggFunc() != null) {
                        String aggExpr = "COUNT".equals(cell.aggFunc()) && "*".equals(col)
                                ? "COUNT(*)"
                                : cell.aggFunc() + "(" + colRef + ")";
                        String outName = cell.outputAlias() != null ? cell.outputAlias() : (cell.aggFunc().toLowerCase(Locale.ROOT) + "_" + col);
                        String item = aggExpr + " AS " + quoteIfNeeded(outName);
                        if (!selectItems.contains(item)) {
                            selectItems.add(item);
                            aggSelectAliases.add(outName);
                        }
                        if (cell.sortDir() != null) {
                            sortEntries.add(new SortEntry(quoteIfNeeded(outName), cell.sortDir(), cell.sortOrder(), sortSeq++));
                        }
                    } else if (cell.project()) {
                        String item = cell.outputAlias() != null
                                ? colRef + " AS " + quoteIfNeeded(cell.outputAlias())
                                : colRef;
                        if (!selectItems.contains(item)) {
                            selectItems.add(item);
                            nonAggSelectRefs.add(colRef);
                        }
                        if (cell.sortDir() != null) {
                            sortEntries.add(new SortEntry(
                                    cell.outputAlias() != null ? quoteIfNeeded(cell.outputAlias()) : colRef,
                                    cell.sortDir(), cell.sortOrder(), sortSeq++));
                        }
                    } else if (cell.sortDir() != null) {
                        sortEntries.add(new SortEntry(colRef, cell.sortDir(), cell.sortOrder(), sortSeq++));
                    }
                }
                if (!rowPreds.isEmpty()) {
                    positiveRows.add(rowPreds.size() == 1 ? rowPreds.getFirst() : "(" + String.join(" AND ", rowPreds) + ")");
                }
            }

            tableAliasesAdded.add(alias);
            joinConditionsByTableAlias.put(alias, tableJoinConds);
            if (positiveRows.size() == 1) {
                extraWhereConditions.add(positiveRows.getFirst());
            } else if (positiveRows.size() > 1) {
                extraWhereConditions.add("(" + String.join(" OR ", positiveRows) + ")");
            }
        }

        // Computed output columns
        for (DerivedQbeSpec.QbeComputedColumn cc : qbe.computedColumns()) {
            if (cc.expression().isBlank()) continue;
            String expr = substituteExampleVars(cc.expression(), varBindings);
            if (!Boolean.FALSE.equals(cc.include())) {
                String item = cc.alias().isBlank() ? expr : expr + " AS " + quoteIfNeeded(cc.alias());
                selectItems.add(item);
                if (!isAggregateExpression(expr)) {
                    nonAggSelectRefs.add(expr);
                } else {
                    aggSelectAliases.add(cc.alias().isBlank() ? expr : cc.alias());
                }
            }
            if (cc.sort() != null && ("ASC".equalsIgnoreCase(cc.sort()) || "DESC".equalsIgnoreCase(cc.sort())
                    || "AO".equalsIgnoreCase(cc.sort()) || "DO".equalsIgnoreCase(cc.sort()))) {
                String dir = (cc.sort().startsWith("D")) ? "DESC" : "ASC";
                String sortExpr = !cc.alias().isBlank() ? quoteIfNeeded(cc.alias()) : expr;
                sortEntries.add(new SortEntry(sortExpr, dir, Integer.MAX_VALUE, sortSeq++));
            }
        }

        // Condition box
        for (String cond : qbe.conditionBox()) {
            if (cond != null && !cond.isBlank()) {
                extraWhereConditions.add(substituteExampleVars(cond.trim(), varBindings));
            }
        }
        extraWhereConditions.addAll(negatedExistsClauses);

        // If aggregates exist and non-aggregated projected columns exist without explicit G., auto-group them
        if (!aggSelectAliases.isEmpty() && groupByItems.isEmpty() && !nonAggSelectRefs.isEmpty()) {
            groupByItems.addAll(nonAggSelectRefs);
        }

        if (selectItems.isEmpty()) {
            selectItems.add("*");
        }

        // Build FROM / JOIN clause
        StringBuilder fromSql = new StringBuilder();
        for (int ti = 0; ti < qbe.tables().size(); ti++) {
            DerivedQbeSpec.QbeTable t = qbe.tables().get(ti);
            String alias = tableAliasById.get(t.id());
            String tblRef = keepSqlQuery ? quoteIfNeeded(t.tableName()) : quoteIfNeeded(alias);
            String tblWithAlias = (keepSqlQuery && !t.tableName().equalsIgnoreCase(alias))
                    ? tblRef + " " + quoteIfNeeded(alias)
                    : tblRef;
            if (ti == 0) {
                fromSql.append(tblWithAlias);
            } else {
                List<String> jConds = joinConditionsByTableAlias.getOrDefault(alias, List.of());
                if (t.outerJoin()) {
                    fromSql.append(" LEFT JOIN ").append(tblWithAlias)
                            .append(" ON ").append(jConds.isEmpty() ? "1 = 1" : String.join(" AND ", jConds));
                } else if (!jConds.isEmpty()) {
                    fromSql.append(" INNER JOIN ").append(tblWithAlias)
                            .append(" ON ").append(String.join(" AND ", jConds));
                } else {
                    fromSql.append(" CROSS JOIN ").append(tblWithAlias);
                }
            }
        }

        StringBuilder sql = new StringBuilder("SELECT ");
        if (qbe.distinct()) sql.append("DISTINCT ");
        sql.append(String.join(", ", selectItems)).append(" FROM ").append(fromSql);
        if (!extraWhereConditions.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", extraWhereConditions));
        }
        if (!groupByItems.isEmpty()) {
            sql.append(" GROUP BY ").append(String.join(", ", groupByItems));
        }
        if (!sortEntries.isEmpty()) {
            sortEntries.sort(Comparator.comparingInt(SortEntry::order).thenComparingInt(SortEntry::seq));
            sql.append(" ORDER BY ").append(String.join(", ",
                    sortEntries.stream().map(s -> s.expr() + " " + s.dir()).toList()));
        }
        if (qbe.limit() != null && qbe.limit() > 0) {
            sql.append(" LIMIT ").append(qbe.limit());
        }

        return new QbeCompileResult(
                keepSqlQuery ? DerivedDatasourceConfig.DerivationKind.SQL_QUERY : DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL,
                keepSqlQuery ? preferredSourceDsId : null,
                keepSqlQuery ? List.of() : inputs,
                sql.toString(),
                warnings);
    }

    static ParsedQbeCell parseQbeCell(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return new ParsedQbeCell(false, null, Integer.MAX_VALUE, false, null, null, null, null);
        }
        String rest = rawText.trim();
        boolean project = false;
        String sortDir = null;
        int sortOrder = Integer.MAX_VALUE;
        boolean groupBy = false;
        String aggFunc = null;
        String outputAlias = null;

        // Parse trailing "AS alias"
        Matcher asM = AS_ALIAS_SUFFIX.matcher(rest);
        if (asM.matches()) {
            rest = asM.group(1).trim();
            outputAlias = DerivedSqlParser.unquoteIdent(asM.group(2));
        }

        // Parse leading QBE dot commands: P., AO., DO., G., SUM., COUNT., AVG., MIN., MAX.
        while (true) {
            Matcher m = DOT_COMMAND.matcher(rest);
            if (!m.matches()) break;
            String cmd = m.group(1).toUpperCase(Locale.ROOT);
            String ordStr = m.group(2);
            rest = m.group(3).trim();
            switch (cmd) {
                case "P" -> project = true;
                case "AO" -> {
                    sortDir = "ASC";
                    if (ordStr != null) sortOrder = Integer.parseInt(ordStr);
                }
                case "DO" -> {
                    sortDir = "DESC";
                    if (ordStr != null) sortOrder = Integer.parseInt(ordStr);
                }
                case "G" -> groupBy = true;
                case "SUM", "COUNT", "AVG", "MIN", "MAX" -> aggFunc = cmd;
            }
        }

        String exampleVar = null;
        if (!rest.isBlank()) {
            Matcher vm = EXAMPLE_VAR_LEAD.matcher(rest);
            if (vm.matches()) {
                exampleVar = vm.group(1);
                rest = vm.group(2) == null ? "" : vm.group(2).trim();
            }
        }

        String condition = null;
        if (!rest.isBlank()) {
            condition = normalizeQbeCondition(rest);
        }
        return new ParsedQbeCell(project, sortDir, sortOrder, groupBy, aggFunc, outputAlias, exampleVar, condition);
    }

    private static String normalizeQbeCondition(String raw) {
        String s = raw.trim();
        String up = s.toUpperCase(Locale.ROOT);
        if (up.equals("IS NULL") || up.equals("IS NOT NULL")) {
            return up;
        }
        if (up.startsWith("NOT LIKE ") || up.startsWith("LIKE ")
                || up.startsWith("NOT IN ") || up.startsWith("IN ")
                || up.startsWith("BETWEEN ")) {
            return s;
        }
        for (String op : List.of("!=", "<>", "<=", ">=", "=", "<", ">")) {
            if (s.startsWith(op)) {
                String rhs = s.substring(op.length()).trim();
                return op + " " + formatLiteralIfNeeded(rhs);
            }
        }
        // Bare literal -> = <literal>
        return "= " + formatLiteralIfNeeded(s);
    }

    private static String formatLiteralIfNeeded(String rhs) {
        if (rhs == null || rhs.isBlank()) return "''";
        String s = rhs.trim();
        if ((s.length() >= 2 && s.startsWith("'") && s.endsWith("'"))
                || s.equalsIgnoreCase("NULL")
                || s.equalsIgnoreCase("TRUE")
                || s.equalsIgnoreCase("FALSE")) {
            return s;
        }
        if (s.matches("-?\\d+(?:\\.\\d+)?")) {
            return s;
        }
        if (s.startsWith("_") && SAFE_ID.matcher(s).matches()) {
            return s; // Example variable reference!
        }
        if (s.startsWith(":") && s.length() > 1 && SAFE_ID.matcher(s.substring(1)).matches()) {
            return s; // Named View parameter reference!
        }
        return "'" + s.replace("'", "''") + "'";
    }

    private static String substituteExampleVars(String expr, Map<String, String> varBindings) {
        if (expr == null || expr.isBlank() || varBindings.isEmpty()) return expr;
        Matcher m = EXAMPLE_VAR_TOKEN.matcher(expr);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String var = m.group(1);
            String replacement = varBindings.get(var);
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement != null ? replacement : var));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // ==================== SQL -> GRAPH ====================

    public record ConvertToGraphResult(DerivedGraphSpec graph, boolean lossless, List<String> warnings) {}

    public static ConvertToGraphResult sqlToGraph(
            String sourceDatasourceId,
            List<DerivedDatasourceConfig.DerivedInput> inputs,
            String sql,
            DerivedGraphSpec previousGraph) {
        if (sql == null || sql.isBlank()) {
            return new ConvertToGraphResult(new DerivedGraphSpec(List.of(), List.of(), null), true, List.of());
        }
        DerivedSqlParser.QueryNode ast = DerivedSqlParser.parse(sql);

        Map<String, DerivedDatasourceConfig.DerivedInput> inputByAlias = new LinkedHashMap<>();
        if (inputs != null) {
            for (DerivedDatasourceConfig.DerivedInput inp : inputs) {
                inputByAlias.put(inp.alias().toLowerCase(Locale.ROOT), inp);
            }
        }

        GraphBuilder gb = new GraphBuilder(sourceDatasourceId, inputByAlias);
        String outNodeId = gb.build(ast, new HashMap<>());
        List<DerivedGraphSpec.GraphNode> laidOut = assignLayout(gb.nodes, gb.edges, previousGraph);
        return new ConvertToGraphResult(
                new DerivedGraphSpec(laidOut, gb.edges, outNodeId),
                gb.lossless,
                gb.warnings);
    }

    @RequiredArgsConstructor
    private static final class GraphBuilder {
        final String sourceDatasourceId;
        final Map<String, DerivedDatasourceConfig.DerivedInput> inputByAlias;
        final List<DerivedGraphSpec.GraphNode> nodes = new ArrayList<>();
        final List<DerivedGraphSpec.GraphEdge> edges = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        boolean lossless = true;
        int seq = 1;

        String nextId() {
            return "n" + seq++;
        }

        void connect(String from, String to, String toPort) {
            edges.add(new DerivedGraphSpec.GraphEdge(null, from, "out", to, toPort));
        }

        String build(DerivedSqlParser.QueryNode q, Map<String, String> cteOutputs) {
            if (q instanceof DerivedSqlParser.WithQuery w) {
                Map<String, String> scope = new HashMap<>(cteOutputs);
                for (DerivedSqlParser.CteDef cte : w.ctes()) {
                    String cteOut = build(cte.query(), scope);
                    scope.put(cte.name().toLowerCase(Locale.ROOT), cteOut);
                }
                return build(w.body(), scope);
            }
            if (q instanceof DerivedSqlParser.SetOpQuery(var left, var op1, var all, var right, var orderBy, var limit, var offset)) {
                String lId = build(left, cteOutputs);
                String rId = build(right, cteOutputs);
                if (lId == null || lId.isEmpty() || rId == null || rId.isEmpty()) {
                    lossless = false;
                    warnings.add("Set operation branch without FROM cannot be represented cleanly as a relational graph.");
                    return (lId != null && !lId.isEmpty()) ? lId : (rId != null && !rId.isEmpty() ? rId : null);
                }
                DerivedGraphSpec.NodeOp op = switch (op1) {
                    case UNION -> DerivedGraphSpec.NodeOp.UNION;
                    case INTERSECT -> DerivedGraphSpec.NodeOp.INTERSECT;
                    case EXCEPT -> DerivedGraphSpec.NodeOp.MINUS;
                };
                String opId = nextId();
                Map<String, Object> params = new LinkedHashMap<>();
                if (op == DerivedGraphSpec.NodeOp.UNION) {
                    params.put("distinct", !all);
                }
                nodes.add(new DerivedGraphSpec.GraphNode(opId, op, null, 0, 0, params));
                connect(lId, opId, "left");
                connect(rId, opId, "right");
                String cur = opId;
                if (!orderBy.isEmpty() || limit != null) {
                    cur = addOrderNode(cur, orderBy, limit, offset);
                }
                return cur;
            }
            if (q instanceof DerivedSqlParser.SelectQuery sel) {
                return buildSelect(sel, cteOutputs);
            }
            throw new IllegalArgumentException("Unsupported SQL AST node");
        }

        private String buildSelect(DerivedSqlParser.SelectQuery sel, Map<String, String> cteOutputs) {
            if (sel.from().isEmpty()) {
                lossless = false;
                warnings.add("SELECT without FROM cannot be represented cleanly as a relational graph.");
                return null;
            }
            String cur = buildTableRef(sel.from().getFirst(), cteOutputs);
            for (DerivedSqlParser.JoinRef j : sel.joins()) {
                String rightId = buildTableRef(j.table(), cteOutputs);
                String rightAlias = j.table().alias();
                String rightTable = j.table().tableName();
                String jId = nextId();
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("joinType", j.kind().name());
                List<Map<String, Object>> conds = new ArrayList<>();
                List<String> extraOn = new ArrayList<>();
                if (j.onSql() != null && !j.onSql().isBlank()) {
                    for (String part : DerivedSqlParser.splitTopLevelAnd(j.onSql())) {
                        Matcher eq = EQUI_JOIN_PRED.matcher(part);
                        if (eq.matches()) {
                            String q1 = DerivedSqlParser.unquoteIdent(eq.group(1));
                            String c1 = DerivedSqlParser.unquoteIdent(eq.group(2));
                            String q2 = DerivedSqlParser.unquoteIdent(eq.group(3));
                            String c2 = DerivedSqlParser.unquoteIdent(eq.group(4));
                            boolean q1IsRight = q1.equalsIgnoreCase(rightAlias) || q1.equalsIgnoreCase(rightTable);
                            boolean q2IsRight = q2.equalsIgnoreCase(rightAlias) || q2.equalsIgnoreCase(rightTable);
                            Map<String, Object> c = new LinkedHashMap<>();
                            if (q1IsRight && !q2IsRight) {
                                c.put("leftColumn", c2);
                                c.put("op", "=");
                                c.put("rightColumn", c1);
                            } else {
                                c.put("leftColumn", c1);
                                c.put("op", "=");
                                c.put("rightColumn", c2);
                            }
                            conds.add(c);
                        } else {
                            extraOn.add(part);
                        }
                    }
                } else if (!j.usingCols().isEmpty()) {
                    for (String uc : j.usingCols()) {
                        Map<String, Object> c = new LinkedHashMap<>();
                        c.put("leftColumn", uc);
                        c.put("op", "=");
                        c.put("rightColumn", uc);
                        conds.add(c);
                    }
                }
                if (!conds.isEmpty()) params.put("conditions", conds);
                if (!extraOn.isEmpty()) params.put("conditionExpr", String.join(" AND ", extraOn));
                nodes.add(new DerivedGraphSpec.GraphNode(jId, DerivedGraphSpec.NodeOp.JOIN, null, 0, 0, params));
                connect(cur, jId, "left");
                connect(rightId, jId, "right");
                cur = jId;
            }

            if (sel.whereSql() != null && !sel.whereSql().isBlank()) {
                String rId = nextId();
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("predicate", sel.whereSql().trim());
                nodes.add(new DerivedGraphSpec.GraphNode(rId, DerivedGraphSpec.NodeOp.RESTRICT, null, 0, 0, params));
                connect(cur, rId, "in");
                cur = rId;
            }

            boolean hasAgg = sel.items().stream().anyMatch(i -> isAggregateExpression(i.exprSql()));
            if (!sel.groupBy().isEmpty() || hasAgg) {
                List<String> groupCols = sel.groupBy().stream()
                        .map(DerivedDefinitionTranslator::stripTableQualifier)
                        .toList();
                List<Map<String, Object>> summaries = new ArrayList<>();
                for (DerivedSqlParser.SelectItem item : sel.items()) {
                    Matcher am = AGG_CALL.matcher(item.exprSql().trim());
                    if (am.matches()) {
                        String func = am.group(1).toUpperCase(Locale.ROOT);
                        boolean dist = am.group(2) != null;
                        String arg = stripTableQualifier(am.group(3).trim());
                        if ("COUNT".equals(func) && dist) func = "COUNT_DISTINCT";
                        String alias = item.alias() != null ? item.alias()
                                : (func.toLowerCase(Locale.ROOT) + ("*".equals(arg) ? "_all" : "_" + arg));
                        Map<String, Object> s = new LinkedHashMap<>();
                        s.put("alias", alias);
                        s.put("func", func);
                        s.put("column", arg);
                        summaries.add(s);
                    }
                }
                String sId = nextId();
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("groupBy", groupCols);
                params.put("summaries", summaries);
                if (sel.havingSql() != null && !sel.havingSql().isBlank()) {
                    params.put("having", sel.havingSql().trim());
                }
                nodes.add(new DerivedGraphSpec.GraphNode(sId, DerivedGraphSpec.NodeOp.SUMMARIZE, null, 0, 0, params));
                connect(cur, sId, "in");
                cur = sId;
            } else {
                // Separate extensions, renames, and projected columns
                boolean isAllWildcard = sel.items().size() == 1 && sel.items().getFirst().wildcard()
                        && sel.items().getFirst().wildcardQualifier() == null;
                if (!isAllWildcard) {
                    List<Map<String, Object>> renames = new ArrayList<>();
                    List<Map<String, Object>> extensions = new ArrayList<>();
                    List<String> projected = new ArrayList<>();
                    for (DerivedSqlParser.SelectItem item : sel.items()) {
                        if (item.wildcard()) {
                            lossless = false;
                            warnings.add("Wildcard projection alongside explicit expressions cannot be represented losslessly in the graph.");
                            continue;
                        }
                        String expr = item.exprSql().trim();
                        Matcher sm = SIMPLE_COL_REF.matcher(expr);
                        if (sm.matches()) {
                            String col = DerivedSqlParser.unquoteIdent(sm.group(2));
                            if (item.alias() != null && !item.alias().equalsIgnoreCase(col)) {
                                Map<String, Object> rm = new LinkedHashMap<>();
                                rm.put("from", col);
                                rm.put("to", item.alias());
                                renames.add(rm);
                                projected.add(item.alias());
                            } else {
                                projected.add(col);
                            }
                        } else {
                            String alias = item.alias() != null ? item.alias() : "expr_" + (extensions.size() + 1);
                            Map<String, Object> em = new LinkedHashMap<>();
                            em.put("alias", alias);
                            em.put("expression", expr);
                            extensions.add(em);
                            projected.add(alias);
                        }
                    }
                    if (!renames.isEmpty()) {
                        String rnId = nextId();
                        nodes.add(new DerivedGraphSpec.GraphNode(
                                rnId, DerivedGraphSpec.NodeOp.RENAME, null, 0, 0,
                                Map.of("renames", renames)));
                        connect(cur, rnId, "in");
                        cur = rnId;
                    }
                    if (!extensions.isEmpty()) {
                        String exId = nextId();
                        nodes.add(new DerivedGraphSpec.GraphNode(
                                exId, DerivedGraphSpec.NodeOp.EXTEND, null, 0, 0,
                                Map.of("extensions", extensions)));
                        connect(cur, exId, "in");
                        cur = exId;
                    }
                    if (!projected.isEmpty() || sel.distinct()) {
                        String pId = nextId();
                        Map<String, Object> params = new LinkedHashMap<>();
                        params.put("mode", "INCLUDE");
                        params.put("columns", projected);
                        params.put("distinct", sel.distinct());
                        nodes.add(new DerivedGraphSpec.GraphNode(pId, DerivedGraphSpec.NodeOp.PROJECT, null, 0, 0, params));
                        connect(cur, pId, "in");
                        cur = pId;
                    }
                } else if (sel.distinct()) {
                    String pId = nextId();
                    nodes.add(new DerivedGraphSpec.GraphNode(
                            pId, DerivedGraphSpec.NodeOp.PROJECT, null, 0, 0,
                            Map.of("mode", "INCLUDE", "columns", List.of(), "distinct", true)));
                    connect(cur, pId, "in");
                    cur = pId;
                }
            }

            if (!sel.orderBy().isEmpty() || sel.limit() != null) {
                cur = addOrderNode(cur, sel.orderBy(), sel.limit(), sel.offset());
            }
            return cur;
        }

        private String addOrderNode(
                String inId,
                List<DerivedSqlParser.OrderItem> orderBy,
                Integer limit,
                Integer offset) {
            List<Map<String, Object>> orders = new ArrayList<>();
            for (DerivedSqlParser.OrderItem o : orderBy) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("column", stripTableQualifier(o.exprSql()));
                m.put("direction", o.direction());
                orders.add(m);
            }
            Map<String, Object> params = new LinkedHashMap<>();
            if (!orders.isEmpty()) params.put("orderBy", orders);
            if (limit != null) params.put("limit", limit);
            if (offset != null) params.put("offset", offset);
            String oId = nextId();
            nodes.add(new DerivedGraphSpec.GraphNode(oId, DerivedGraphSpec.NodeOp.ORDER, null, 0, 0, params));
            connect(inId, oId, "in");
            return oId;
        }

        private String buildTableRef(DerivedSqlParser.TableRef ref, Map<String, String> cteOutputs) {
            if (ref.subquery() != null) {
                return build(ref.subquery(), cteOutputs);
            }
            String tName = ref.tableName();
            if (tName != null && cteOutputs.containsKey(tName.toLowerCase(Locale.ROOT))) {
                return cteOutputs.get(tName.toLowerCase(Locale.ROOT));
            }
            String dsId = sourceDatasourceId != null ? sourceDatasourceId : "";
            String actualTable = tName != null ? tName : "";
            String alias = ref.alias() != null ? ref.alias() : actualTable;
            if (tName != null && inputByAlias.containsKey(tName.toLowerCase(Locale.ROOT))) {
                DerivedDatasourceConfig.DerivedInput inp = inputByAlias.get(tName.toLowerCase(Locale.ROOT));
                dsId = inp.datasourceId();
                actualTable = inp.tableName();
                alias = inp.alias();
            } else if (ref.alias() != null && inputByAlias.containsKey(ref.alias().toLowerCase(Locale.ROOT))) {
                DerivedDatasourceConfig.DerivedInput inp = inputByAlias.get(ref.alias().toLowerCase(Locale.ROOT));
                dsId = inp.datasourceId();
                actualTable = inp.tableName();
                alias = inp.alias();
            }
            String nid = nextId();
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("datasourceId", dsId);
            params.put("tableName", actualTable);
            params.put("alias", alias);
            nodes.add(new DerivedGraphSpec.GraphNode(nid, DerivedGraphSpec.NodeOp.RELATION, null, 0, 0, params));
            return nid;
        }
    }

    private static List<DerivedGraphSpec.GraphNode> assignLayout(
            List<DerivedGraphSpec.GraphNode> nodes,
            List<DerivedGraphSpec.GraphEdge> edges,
            DerivedGraphSpec previousGraph) {
        if (nodes.isEmpty()) return List.of();
        Map<String, List<String>> inMap = new HashMap<>();
        for (DerivedGraphSpec.GraphNode n : nodes) inMap.put(n.id(), new ArrayList<>());
        for (DerivedGraphSpec.GraphEdge e : edges) {
            if (inMap.containsKey(e.toNodeId())) inMap.get(e.toNodeId()).add(e.fromNodeId());
        }
        Map<String, Integer> layer = new HashMap<>();
        for (DerivedGraphSpec.GraphNode n : nodes) {
            computeLayer(n.id(), inMap, layer);
        }
        Map<Integer, List<DerivedGraphSpec.GraphNode>> byLayer = new LinkedHashMap<>();
        for (DerivedGraphSpec.GraphNode n : nodes) {
            byLayer.computeIfAbsent(layer.getOrDefault(n.id(), 0), k -> new ArrayList<>()).add(n);
        }
        return positionLayeredNodes(byLayer, previousGraph, nodes.size());
    }

    private static List<DerivedGraphSpec.GraphNode> positionLayeredNodes(
            Map<Integer, List<DerivedGraphSpec.GraphNode>> byLayer,
            DerivedGraphSpec previousGraph,
            int expectedSize) {
        Map<String, DerivedGraphSpec.GraphNode> prevById = new HashMap<>();
        if (previousGraph != null) {
            for (DerivedGraphSpec.GraphNode pn : previousGraph.nodes()) {
                prevById.put(pn.id(), pn);
            }
        }
        List<DerivedGraphSpec.GraphNode> out = new ArrayList<>(expectedSize);
        for (Map.Entry<Integer, List<DerivedGraphSpec.GraphNode>> entry : byLayer.entrySet()) {
            int l = entry.getKey();
            List<DerivedGraphSpec.GraphNode> group = entry.getValue();
            for (int i = 0; i < group.size(); i++) {
                DerivedGraphSpec.GraphNode n = group.get(i);
                DerivedGraphSpec.GraphNode prev = prevById.get(n.id());
                boolean reusePos = prev != null && prev.op() == n.op() && (prev.x() > 0 || prev.y() > 0);
                double x = reusePos ? prev.x() : (36 + l * 220.0);
                double y = reusePos ? prev.y() : (36 + i * 116.0);
                out.add(new DerivedGraphSpec.GraphNode(n.id(), n.op(), n.label(), x, y, n.params()));
            }
        }
        return out;
    }

    private static int computeLayer(String nid, Map<String, List<String>> inMap, Map<String, Integer> memo) {
        Integer cached = memo.get(nid);
        if (cached != null) return cached;
        int maxParent = -1;
        for (String p : inMap.getOrDefault(nid, List.of())) {
            maxParent = Math.max(maxParent, computeLayer(p, inMap, memo));
        }
        int res = maxParent + 1;
        memo.put(nid, res);
        return res;
    }

    // ==================== SQL -> QBE ====================

    public record ConvertToQbeResult(DerivedQbeSpec qbe, boolean lossless, List<String> warnings) {}

    public static ConvertToQbeResult sqlToQbe(
            String sourceDatasourceId,
            List<DerivedDatasourceConfig.DerivedInput> inputs,
            String sql,
            SchemaResolver resolver) {
        if (sql == null || sql.isBlank()) {
            return new ConvertToQbeResult(new DerivedQbeSpec(List.of(), List.of(), List.of(), false, null), true, List.of());
        }
        DerivedSqlParser.QueryNode ast = DerivedSqlParser.parse(sql);
        List<String> warnings = new ArrayList<>();
        boolean lossless = true;

        // Unwrap simple single-CTE wrapper if present (e.g. WITH _n1 AS (...) SELECT * FROM _n1)
        if (ast instanceof DerivedSqlParser.WithQuery w) {
            if (w.ctes().size() == 1 && w.body() instanceof DerivedSqlParser.SelectQuery bodySel
                    && bodySel.from().size() == 1 && bodySel.joins().isEmpty()
                    && bodySel.whereSql() == null && bodySel.groupBy().isEmpty()) {
                ast = w.ctes().getFirst().query();
            } else {
                lossless = false;
                warnings.add("Complex WITH (CTE) clauses cannot be represented losslessly in QBE; converted best-effort.");
                ast = w.body();
            }
        }
        if (ast instanceof DerivedSqlParser.SetOpQuery setOp) {
            lossless = false;
            warnings.add("Set operations (" + setOp.op() + ") cannot be represented losslessly in a single QBE grid; showing left branch.");
            ast = setOp.left();
        }
        if (!(ast instanceof DerivedSqlParser.SelectQuery(
                boolean distinct,
                List<DerivedSqlParser.SelectItem> items,
                List<DerivedSqlParser.TableRef> from,
                List<DerivedSqlParser.JoinRef> joins,
                String whereSql,
                List<String> groupBy,
                String havingSql,
                List<DerivedSqlParser.OrderItem> orderBy,
                Integer limit,
                Integer offset))) {
            return new ConvertToQbeResult(new DerivedQbeSpec(List.of(), List.of(), List.of(), false, null), false, warnings);
        }

        Map<String, DerivedDatasourceConfig.DerivedInput> inputByAlias = new LinkedHashMap<>();
        if (inputs != null) {
            for (DerivedDatasourceConfig.DerivedInput inp : inputs) {
                inputByAlias.put(inp.alias().toLowerCase(Locale.ROOT), inp);
            }
        }

        record TableSlot(
                String id,
                String alias,
                String datasourceId,
                String tableName,
                boolean outerJoin,
                List<String> columns,
                Map<String, String> cellParts) {}

        List<TableSlot> slots = new ArrayList<>();
        Map<String, TableSlot> slotByAlias = new LinkedHashMap<>();

        List<DerivedSqlParser.TableRef> allTables = new ArrayList<>();
        List<Boolean> outerFlags = new ArrayList<>();
        if (!from.isEmpty()) {
            allTables.add(from.getFirst());
            outerFlags.add(false);
        }
        for (DerivedSqlParser.JoinRef j : joins) {
            allTables.add(j.table());
            outerFlags.add(j.kind() == DerivedSqlParser.JoinKind.LEFT);
        }

        for (int i = 0; i < allTables.size(); i++) {
            DerivedSqlParser.TableRef tr = allTables.get(i);
            if (tr.subquery() != null) {
                lossless = false;
                warnings.add("Subquery in FROM cannot be represented directly in QBE.");
                continue;
            }
            String tName = tr.tableName();
            String dsId = sourceDatasourceId != null ? sourceDatasourceId : "";
            String actualTable = tName != null ? tName : "";
            String alias = tr.alias() != null ? tr.alias() : actualTable;
            if (tName != null && inputByAlias.containsKey(tName.toLowerCase(Locale.ROOT))) {
                DerivedDatasourceConfig.DerivedInput inp = inputByAlias.get(tName.toLowerCase(Locale.ROOT));
                dsId = inp.datasourceId();
                actualTable = inp.tableName();
                alias = inp.alias();
            } else if (tr.alias() != null && inputByAlias.containsKey(tr.alias().toLowerCase(Locale.ROOT))) {
                DerivedDatasourceConfig.DerivedInput inp = inputByAlias.get(tr.alias().toLowerCase(Locale.ROOT));
                dsId = inp.datasourceId();
                actualTable = inp.tableName();
                alias = inp.alias();
            }
            List<String> cols = new ArrayList<>(resolver.columnsFor(dsId, actualTable));
            TableSlot slot = new TableSlot("t" + (i + 1), alias, dsId, actualTable, outerFlags.get(i), cols, new LinkedHashMap<>());
            slots.add(slot);
            slotByAlias.put(alias.toLowerCase(Locale.ROOT), slot);
            if (tName != null) slotByAlias.putIfAbsent(tName.toLowerCase(Locale.ROOT), slot);
        }

        // Helper to resolve a column reference to (TableSlot, colName)
        record ColTarget(TableSlot slot, String col) {}
        java.util.function.Function<String, ColTarget> resolveCol = rawRef -> {
            if (rawRef == null) return null;
            Matcher m = SIMPLE_COL_REF.matcher(rawRef.trim());
            if (!m.matches()) return null;
            String qual = m.group(1) != null ? DerivedSqlParser.unquoteIdent(m.group(1)) : null;
            String col = DerivedSqlParser.unquoteIdent(m.group(2));
            if (qual != null) {
                TableSlot s = slotByAlias.get(qual.toLowerCase(Locale.ROOT));
                if (s != null) {
                    String exact = findIgnoreCase(s.columns(), col);
                    if (exact == null) {
                        s.columns().add(col);
                        exact = col;
                    }
                    return new ColTarget(s, exact);
                }
                return null;
            }
            if (slots.size() == 1) {
                TableSlot s = slots.getFirst();
                String exact = findIgnoreCase(s.columns(), col);
                if (exact == null) {
                    s.columns().add(col);
                    exact = col;
                }
                return new ColTarget(s, exact);
            }
            for (TableSlot s : slots) {
                String exact = findIgnoreCase(s.columns(), col);
                if (exact != null) return new ColTarget(s, exact);
            }
            if (!slots.isEmpty()) {
                TableSlot s = slots.getFirst();
                s.columns().add(col);
                return new ColTarget(s, col);
            }
            return null;
        };

        // Per-cell structured builders
        Map<String, List<String>> cellPrefixes = new LinkedHashMap<>(); // key = slot.id + ":" + col
        Map<String, String> cellVar = new LinkedHashMap<>();
        Map<String, String> cellCond = new LinkedHashMap<>();
        Map<String, String> cellAlias = new LinkedHashMap<>();
        List<String> conditionBox = new ArrayList<>();
        List<DerivedQbeSpec.QbeComputedColumn> computedCols = new ArrayList<>();
        Set<String> usedVars = new HashSet<>();

        java.util.function.BiConsumer<ColTarget, String> addPrefix = (ct, pfx) -> {
            String k = ct.slot().id() + ":" + ct.col();
            List<String> list = cellPrefixes.computeIfAbsent(k, x -> new ArrayList<>());
            if (!list.contains(pfx)) list.add(pfx);
        };

        // Process JOIN ON / USING predicates
        int joinVarIdx = 1;
        for (int ji = 0; ji < joins.size(); ji++) {
            DerivedSqlParser.JoinRef j = joins.get(ji);
            if (j.onSql() != null && !j.onSql().isBlank()) {
                for (String part : DerivedSqlParser.splitTopLevelAnd(j.onSql())) {
                    Matcher eq = EQUI_JOIN_PRED.matcher(part.trim());
                    if (eq.matches()) {
                        ColTarget leftT = resolveCol.apply(eq.group(1) + "." + eq.group(2));
                        ColTarget rightT = resolveCol.apply(eq.group(3) + "." + eq.group(4));
                        if (leftT != null && rightT != null) {
                            String vBase = "_" + sanitizeAlias(leftT.col());
                            String vName = vBase;
                            while (!usedVars.add(vName.toLowerCase(Locale.ROOT))) {
                                vName = vBase + (++joinVarIdx);
                            }
                            cellVar.putIfAbsent(leftT.slot().id() + ":" + leftT.col(), vName);
                            cellVar.putIfAbsent(rightT.slot().id() + ":" + rightT.col(), vName);
                        } else {
                            conditionBox.add(part.trim());
                        }
                    } else {
                        conditionBox.add(part.trim());
                    }
                }
            } else if (!j.usingCols().isEmpty() && ji + 1 < slots.size()) {
                TableSlot rightSlot = slots.get(ji + 1);
                for (String uc : j.usingCols()) {
                    TableSlot leftSlot = slots.get(ji);
                    for (int si = 0; si <= ji; si++) {
                        if (findIgnoreCase(slots.get(si).columns(), uc) != null) {
                            leftSlot = slots.get(si);
                            break;
                        }
                    }
                    String vName = "_" + sanitizeAlias(uc);
                    while (!usedVars.add(vName.toLowerCase(Locale.ROOT))) {
                        vName = "_" + sanitizeAlias(uc) + (++joinVarIdx);
                    }
                    cellVar.putIfAbsent(leftSlot.id() + ":" + uc, vName);
                    cellVar.putIfAbsent(rightSlot.id() + ":" + uc, vName);
                }
            }
        }

        // Process WHERE predicates
        if (whereSql != null && !whereSql.isBlank()) {
            for (String part : DerivedSqlParser.splitTopLevelAnd(whereSql)) {
                String trimmed = part.trim();
                Matcher eq = EQUI_JOIN_PRED.matcher(trimmed);
                if (eq.matches()) {
                    ColTarget leftT = resolveCol.apply(eq.group(1) + "." + eq.group(2));
                    ColTarget rightT = resolveCol.apply(eq.group(3) + "." + eq.group(4));
                    if (leftT != null && rightT != null && !leftT.slot().id().equals(rightT.slot().id())) {
                        String vName = "_" + sanitizeAlias(leftT.col());
                        while (!usedVars.add(vName.toLowerCase(Locale.ROOT))) {
                            vName = "_" + sanitizeAlias(leftT.col()) + (++joinVarIdx);
                        }
                        cellVar.putIfAbsent(leftT.slot().id() + ":" + leftT.col(), vName);
                        cellVar.putIfAbsent(rightT.slot().id() + ":" + rightT.col(), vName);
                        continue;
                    }
                }
                Matcher cmp = SIMPLE_CMP.matcher(trimmed);
                if (cmp.matches()) {
                    String qual = cmp.group(1);
                    String col = cmp.group(2);
                    String op = cmp.group(3).trim().replaceAll("\\s+", " ");
                    String rhs = cmp.group(4).trim();
                    ColTarget ct = resolveCol.apply(qual != null ? qual + "." + col : col);
                    if (ct != null) {
                        String k = ct.slot().id() + ":" + ct.col();
                        String cond = rhs.isBlank() ? op : op + " " + rhs;
                        if (!cellCond.containsKey(k)) {
                            cellCond.put(k, cond);
                            continue;
                        }
                    }
                }
                conditionBox.add(trimmed);
            }
        }

        // Process GROUP BY
        for (String gb : groupBy) {
            ColTarget ct = resolveCol.apply(gb);
            if (ct != null) {
                addPrefix.accept(ct, "G.");
            }
        }

        // Process SELECT items
        Map<String, ColTarget> aliasTargets = new LinkedHashMap<>();
        for (DerivedSqlParser.SelectItem item : items) {
            if (item.wildcard()) {
                if (item.wildcardQualifier() != null) {
                    TableSlot s = slotByAlias.get(item.wildcardQualifier().toLowerCase(Locale.ROOT));
                    if (s != null) {
                        for (String c : s.columns()) {
                            addPrefix.accept(new ColTarget(s, c), "P.");
                        }
                    }
                } else {
                    for (TableSlot s : slots) {
                        for (String c : s.columns()) {
                            addPrefix.accept(new ColTarget(s, c), "P.");
                        }
                    }
                }
                continue;
            }
            String expr = item.exprSql().trim();
            Matcher sm = SIMPLE_COL_REF.matcher(expr);
            if (sm.matches()) {
                ColTarget ct = resolveCol.apply(expr);
                if (ct != null) {
                    addPrefix.accept(ct, "P.");
                    if (item.alias() != null && !item.alias().equalsIgnoreCase(ct.col())) {
                        cellAlias.put(ct.slot().id() + ":" + ct.col(), item.alias());
                        aliasTargets.put(item.alias().toLowerCase(Locale.ROOT), ct);
                    } else {
                        aliasTargets.put(ct.col().toLowerCase(Locale.ROOT), ct);
                    }
                    continue;
                }
            }
            Matcher am = AGG_CALL.matcher(expr);
            if (am.matches() && am.group(2) == null) {
                String func = am.group(1).toUpperCase(Locale.ROOT);
                String arg = am.group(3).trim();
                ColTarget ct = "*".equals(arg) ? null : resolveCol.apply(arg);
                if (ct != null) {
                    addPrefix.accept(ct, "P.");
                    addPrefix.accept(ct, func + ".");
                    if (item.alias() != null) {
                        cellAlias.put(ct.slot().id() + ":" + ct.col(), item.alias());
                        aliasTargets.put(item.alias().toLowerCase(Locale.ROOT), ct);
                    }
                    continue;
                }
            }
            computedCols.add(new DerivedQbeSpec.QbeComputedColumn(
                    item.alias() != null ? item.alias() : "",
                    expr, null, true));
        }

        // Process ORDER BY
        for (int oi = 0; oi < orderBy.size(); oi++) {
            DerivedSqlParser.OrderItem o = orderBy.get(oi);
            String sortCmd = ("DESC".equalsIgnoreCase(o.direction()) ? "DO" : "AO")
                    + (orderBy.size() > 1 ? "(" + (oi + 1) + ")" : "") + ".";
            String expr = o.exprSql().trim();
            String unquotedExpr = DerivedSqlParser.unquoteIdent(expr);
            ColTarget ct = resolveCol.apply(expr);
            if (ct == null) {
                ct = aliasTargets.get(unquotedExpr.toLowerCase(Locale.ROOT));
            }
            if (ct != null) {
                addPrefix.accept(ct, sortCmd);
            } else {
                // Check computed cols
                for (int ci = 0; ci < computedCols.size(); ci++) {
                    DerivedQbeSpec.QbeComputedColumn cc = computedCols.get(ci);
                    if (unquotedExpr.equalsIgnoreCase(cc.alias()) || expr.equalsIgnoreCase(cc.expression())) {
                        computedCols.set(ci, new DerivedQbeSpec.QbeComputedColumn(
                                cc.alias(), cc.expression(), o.direction(), cc.include()));
                        break;
                    }
                }
            }
        }

        // Assemble QbeTable rows
        List<DerivedQbeSpec.QbeTable> qbeTables = new ArrayList<>();
        for (TableSlot slot : slots) {
            Map<String, String> rowCells = new LinkedHashMap<>();
            for (String col : slot.columns()) {
                String k = slot.id() + ":" + col;
                List<String> pfxs = cellPrefixes.getOrDefault(k, List.of());
                String var = cellVar.get(k);
                String cond = cellCond.get(k);
                String alias = cellAlias.get(k);
                if (pfxs.isEmpty() && var == null && cond == null && alias == null) {
                    continue;
                }
                StringBuilder cell = new StringBuilder();
                // Put P. first, then G./agg, then AO/DO
                List<String> orderedPfxs = new ArrayList<>();
                if (pfxs.contains("P.")) orderedPfxs.add("P.");
                for (String p : pfxs) if (!p.equals("P.") && !p.startsWith("AO") && !p.startsWith("DO")) orderedPfxs.add(p);
                for (String p : pfxs) if (p.startsWith("AO") || p.startsWith("DO")) orderedPfxs.add(p);
                for (String p : orderedPfxs) cell.append(p);
                if (var != null) {
                    cell.append(var);
                }
                if (cond != null) {
                    if (!cell.isEmpty() && cell.charAt(cell.length() - 1) != '.') {
                        cell.append(' ');
                    } else if (!cell.isEmpty() && var == null) {
                        cell.append(' ');
                    }
                    cell.append(cond);
                }
                if (alias != null) {
                    if (!cell.isEmpty()) cell.append(' ');
                    cell.append("AS ").append(quoteIfNeeded(alias));
                }
                rowCells.put(col, cell.toString().trim());
            }
            qbeTables.add(new DerivedQbeSpec.QbeTable(
                    slot.id(), slot.alias(), slot.datasourceId(), slot.tableName(),
                    slot.columns(), slot.outerJoin(),
                    List.of(new DerivedQbeSpec.QbeRow(false, rowCells))));
        }

        if (havingSql != null && !havingSql.isBlank()) {
            lossless = false;
            warnings.add("HAVING clause cannot be represented losslessly in QBE.");
        }
        if (offset != null) {
            lossless = false;
            warnings.add("OFFSET clause cannot be represented in QBE.");
        }

        return new ConvertToQbeResult(
                new DerivedQbeSpec(qbeTables, computedCols, conditionBox, distinct, limit),
                lossless,
                warnings);
    }

    // ==================== Utilities ====================

    private static String sanitizeAlias(String raw) {
        if (raw == null || raw.isBlank()) return "src";
        String cleaned = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_");
        if (cleaned.isEmpty() || !Character.isLetter(cleaned.charAt(0)) && cleaned.charAt(0) != '_') {
            cleaned = "t_" + cleaned;
        }
        return cleaned;
    }

    private static String quoteIfNeeded(String ident) {
        if (ident == null) return "\"\"";
        if (SAFE_ID.matcher(ident).matches() && !isReservedWord(ident)) {
            return ident;
        }
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }

    private static final Set<String> RESERVED_WORDS = Set.of(
            "SELECT", "FROM", "WHERE", "GROUP", "ORDER", "BY", "JOIN", "ON", "AS",
            "TABLE", "INDEX", "VALUES", "DISTINCT", "ALL", "AND", "OR", "NOT", "NULL",
            "TRUE", "FALSE", "IS", "IN", "LIKE", "BETWEEN", "CASE", "WHEN", "THEN",
            "ELSE", "END", "LIMIT", "OFFSET", "HAVING", "UNION", "INTERSECT", "EXCEPT",
            "INNER", "LEFT", "RIGHT", "FULL", "CROSS", "NATURAL", "OUTER", "USING",
            "EXISTS", "CREATE", "ALTER", "DROP", "INSERT", "UPDATE", "DELETE", "INTO",
            "SET", "DEFAULT", "PRIMARY", "KEY", "FOREIGN", "REFERENCES", "CHECK",
            "UNIQUE", "CONSTRAINT", "ASC", "DESC", "WITH", "RECURSIVE", "USER", "VALUE");

    private static boolean isReservedWord(String ident) {
        return RESERVED_WORDS.contains(ident.toUpperCase(Locale.ROOT));
    }

    private static String stripTableQualifier(String expr) {
        if (expr == null) return "";
        String t = expr.trim();
        Matcher m = SIMPLE_COL_REF.matcher(t);
        if (m.matches()) {
            return DerivedSqlParser.unquoteIdent(m.group(2));
        }
        return t;
    }

    private static boolean isAggregateExpression(String expr) {
        if (expr == null) return false;
        String u = expr.toUpperCase(Locale.ROOT);
        return u.contains("COUNT(") || u.contains("SUM(") || u.contains("AVG(")
                || u.contains("MIN(") || u.contains("MAX(");
    }

    private static String findIgnoreCase(List<String> list, String target) {
        if (target == null) return null;
        for (String item : list) {
            if (item.equalsIgnoreCase(target)) return item;
        }
        return null;
    }

    private static String wrapParens(String s) {
        if (s == null || s.isBlank()) return "";
        if (!s.contains(" ")) return s;
        return "(" + s + ")";
    }

    private static String strParam(Map<String, Object> params, String key) {
        return strParam(params, key, "");
    }

    private static String strParam(Map<String, Object> params, String key, String def) {
        if (params == null) return def;
        Object v = params.get(key);
        return v == null ? def : String.valueOf(v).trim();
    }

    private static String strObj(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static boolean isDistinctParam(Map<String, Object> params, boolean def) {
        if (params == null || !params.containsKey("distinct") || params.get("distinct") == null) return def;
        Object v = params.get("distinct");
        if (v instanceof Boolean b) return b;
        return Boolean.parseBoolean(String.valueOf(v));
    }

    private static Integer intParam(Map<String, Object> params, String key) {
        if (params == null || params.get(key) == null) return null;
        Object v = params.get(key);
        if (v instanceof Number n) return n.intValue();
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Integer.parseInt(s);
    }

    private static List<String> strListParam(Map<String, Object> params, String key) {
        if (params == null || !(params.get(key) instanceof List<?> list)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            if (item != null) {
                String s = String.valueOf(item).trim();
                if (!s.isEmpty()) out.add(s);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> mapListParam(Map<String, Object> params, String key) {
        if (params == null || !(params.get(key) instanceof List<?> list)) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add((Map<String, Object>) m);
            }
        }
        return out;
    }

    private static Map<String, String> castStringMap(Map<?, ?> m) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                out.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
        }
        return out;
    }
}
