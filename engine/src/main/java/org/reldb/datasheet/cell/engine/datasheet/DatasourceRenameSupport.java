package org.reldb.datasheet.cell.engine.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.cell.engine.derived.DerivedGraphSpec;
import org.reldb.datasheet.cell.engine.derived.DerivedQbeSpec;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Helper utilities for rewriting internal View and Git {@code endpoints.json} references
 * when a datasource or View is renamed.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DatasourceRenameSupport {

    public static int updateDerivedReferences(
            DerivedDatasourceCatalog derivedCatalog,
            String kind,
            String oldDsId,
            String newDsId,
            String oldViewName,
            String newViewName) {
        int updatedCount = 0;
        boolean isViewRename = "VIEW".equalsIgnoreCase(kind);

        for (DerivedDatasourceConfig cfg : derivedCatalog.listConfigs()) {
            boolean changed = false;

            String nextSourceDs = cfg.sourceDatasourceId();
            if (!isViewRename && nextSourceDs != null && nextSourceDs.equalsIgnoreCase(oldDsId)) {
                nextSourceDs = newDsId;
                changed = true;
            }

            List<DerivedDatasourceConfig.DerivedInput> nextInputs = new ArrayList<>(cfg.inputs().size());
            for (DerivedDatasourceConfig.DerivedInput inp : cfg.inputs()) {
                if (isViewRename) {
                    if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(inp.datasourceId())
                            && inp.tableName().equalsIgnoreCase(oldViewName)) {
                        nextInputs.add(new DerivedDatasourceConfig.DerivedInput(
                                inp.alias(), inp.datasourceId(), newViewName, inp.queryParams()));
                        changed = true;
                    } else {
                        nextInputs.add(inp);
                    }
                } else {
                    if (inp.datasourceId().equalsIgnoreCase(oldDsId)) {
                        nextInputs.add(new DerivedDatasourceConfig.DerivedInput(
                                inp.alias(), newDsId, inp.tableName(), inp.queryParams()));
                        changed = true;
                    } else {
                        nextInputs.add(inp);
                    }
                }
            }

            String nextSql = cfg.sql();
            if (isViewRename
                    && cfg.kind() == DerivedDatasourceConfig.DerivationKind.SQL_QUERY
                    && DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(cfg.sourceDatasourceId())
                    && nextSql != null) {
                String replacedSql = replaceIdentifierOutsideQuotes(nextSql, oldViewName, newViewName);
                if (!replacedSql.equals(nextSql)) {
                    nextSql = replacedSql;
                    changed = true;
                }
            }

            DerivedGraphSpec nextGraph = cfg.graph();
            if (nextGraph != null) {
                DerivedGraphSpec updatedGraph = updateGraphSpec(
                        nextGraph, isViewRename, oldDsId, newDsId, oldViewName, newViewName);
                if (!updatedGraph.equals(nextGraph)) {
                    nextGraph = updatedGraph;
                    changed = true;
                }
            }

            DerivedQbeSpec nextQbe = cfg.qbe();
            if (nextQbe != null) {
                DerivedQbeSpec updatedQbe = updateQbeSpec(
                        nextQbe, isViewRename, oldDsId, newDsId, oldViewName, newViewName);
                if (!updatedQbe.equals(nextQbe)) {
                    nextQbe = updatedQbe;
                    changed = true;
                }
            }

            if (changed) {
                DerivedDatasourceConfig updatedCfg = new DerivedDatasourceConfig(
                        cfg.id(),
                        cfg.kind(),
                        nextSourceDs,
                        nextInputs,
                        nextSql,
                        cfg.primaryKeyColumn(),
                        cfg.materialized(),
                        cfg.editable(),
                        cfg.readOnly(),
                        cfg.description(),
                        cfg.definitionMode(),
                        nextGraph,
                        nextQbe,
                        cfg.parameters());
                derivedCatalog.register(updatedCfg);
                updatedCount++;
            }
        }
        return updatedCount;
    }

    public static int updateGitEndpointManifests(
            GitRepositoryManager gitManager,
            GitEndpointManifestLoader manifestLoader,
            String kind,
            String oldDsId,
            String newDsId,
            String oldViewName,
            String newViewName) {
        if (gitManager == null) {
            return 0;
        }
        boolean isViewRename = "VIEW".equalsIgnoreCase(kind);
        int updatedRepos = 0;

        for (String repo : gitManager.listRepositories()) {
            try {
                Optional<String> rawOpt = gitManager.readFile(repo, GitEndpointManifestLoader.DEFAULT_MANIFEST_PATH);
                if (rawOpt.isEmpty()) {
                    continue;
                }
                JsonNode root = JsonSupport.MAPPER.readTree(rawOpt.get());
                if (root == null || root.isNull()) {
                    continue;
                }
                ArrayNode endpointsArr;
                if (root.isArray()) {
                    endpointsArr = (ArrayNode) root;
                } else if (root.isObject() && root.has("endpoints") && root.get("endpoints").isArray()) {
                    endpointsArr = (ArrayNode) root.get("endpoints");
                } else {
                    continue;
                }

                boolean repoChanged = false;
                for (JsonNode item : endpointsArr) {
                    if (!item.isObject()) {
                        continue;
                    }
                    ObjectNode obj = (ObjectNode) item;
                    String epDsId = obj.path("datasourceId").asText("");
                    if (isViewRename) {
                        if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(epDsId)
                                && obj.path("tableName").asText("").equalsIgnoreCase(oldViewName)) {
                            obj.put("tableName", newViewName);
                            repoChanged = true;
                        }
                    } else {
                        if (epDsId.equalsIgnoreCase(oldDsId)) {
                            obj.put("datasourceId", newDsId);
                            repoChanged = true;
                        }
                    }
                }

                if (repoChanged) {
                    String nextJson = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
                    String fromLabel = isViewRename ? ("views/" + oldViewName) : oldDsId;
                    String toLabel = isViewRename ? ("views/" + newViewName) : newDsId;
                    gitManager.upsertFileAndCommit(
                            repo,
                            GitEndpointManifestLoader.DEFAULT_MANIFEST_PATH,
                            nextJson,
                            "Update datasource reference '" + fromLabel + "' -> '" + toLabel + "' in endpoints.json",
                            "Datasheet System",
                            "system@datasheet.local");
                    if (manifestLoader != null) {
                        manifestLoader.reloadRepo(repo);
                    }
                    updatedRepos++;
                }
            } catch (Exception e) {
                log.warn("Failed updating endpoints.json in repo '{}' after datasource rename: {}", repo, e.getMessage());
            }
        }
        return updatedRepos;
    }

    private static DerivedGraphSpec updateGraphSpec(
            DerivedGraphSpec spec,
            boolean isViewRename,
            String oldDsId,
            String newDsId,
            String oldViewName,
            String newViewName) {
        boolean changed = false;
        List<DerivedGraphSpec.GraphNode> nextNodes = new ArrayList<>(spec.nodes().size());
        for (DerivedGraphSpec.GraphNode node : spec.nodes()) {
            if (node.op() == DerivedGraphSpec.NodeOp.RELATION && node.params() != null && !node.params().isEmpty()) {
                Map<String, Object> nextParams = new LinkedHashMap<>(node.params());
                Object rawDs = nextParams.get("datasourceId");
                Object rawTbl = nextParams.get("tableName");
                String dsVal = rawDs == null ? null : String.valueOf(rawDs);
                String tblVal = rawTbl == null ? null : String.valueOf(rawTbl);
                boolean nodeChanged = false;
                if (isViewRename) {
                    if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(dsVal)
                            && tblVal != null && tblVal.equalsIgnoreCase(oldViewName)) {
                        nextParams.put("tableName", newViewName);
                        nodeChanged = true;
                    }
                } else if (dsVal != null && dsVal.equalsIgnoreCase(oldDsId)) {
                    nextParams.put("datasourceId", newDsId);
                    nodeChanged = true;
                }
                if (nodeChanged) {
                    changed = true;
                    nextNodes.add(new DerivedGraphSpec.GraphNode(
                            node.id(), node.op(), node.label(), node.x(), node.y(), nextParams));
                    continue;
                }
            }
            nextNodes.add(node);
        }
        return changed ? new DerivedGraphSpec(nextNodes, spec.edges(), spec.outputNodeId()) : spec;
    }

    private static DerivedQbeSpec updateQbeSpec(
            DerivedQbeSpec spec,
            boolean isViewRename,
            String oldDsId,
            String newDsId,
            String oldViewName,
            String newViewName) {
        boolean changed = false;
        List<DerivedQbeSpec.QbeTable> nextTables = new ArrayList<>(spec.tables().size());
        for (DerivedQbeSpec.QbeTable t : spec.tables()) {
            if (isViewRename) {
                if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(t.datasourceId())
                        && t.tableName().equalsIgnoreCase(oldViewName)) {
                    changed = true;
                    nextTables.add(new DerivedQbeSpec.QbeTable(
                            t.id(), t.alias(), t.datasourceId(), newViewName, t.columns(), t.outerJoin(), t.rows()));
                    continue;
                }
            } else if (t.datasourceId().equalsIgnoreCase(oldDsId)) {
                changed = true;
                nextTables.add(new DerivedQbeSpec.QbeTable(
                        t.id(), t.alias(), newDsId, t.tableName(), t.columns(), t.outerJoin(), t.rows()));
                continue;
            }
            nextTables.add(t);
        }
        return changed
                ? new DerivedQbeSpec(nextTables, spec.computedColumns(), spec.conditionBox(), spec.distinct(), spec.limit())
                : spec;
    }

    static String replaceIdentifierOutsideQuotes(String sql, String oldIdent, String newIdent) {
        if (sql == null || oldIdent == null || oldIdent.isBlank()) {
            return sql;
        }
        Pattern tokenPattern = Pattern.compile(
                "'([^']|'')*'|\"([^\"]|\"\")*\"|\\b" + Pattern.quote(oldIdent) + "\\b",
                Pattern.CASE_INSENSITIVE);
        Matcher m = tokenPattern.matcher(sql);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String tok = m.group();
            if (tok.startsWith("'")) {
                m.appendReplacement(sb, Matcher.quoteReplacement(tok));
            } else if (tok.startsWith("\"")) {
                String inner = tok.substring(1, tok.length() - 1).replace("\"\"", "\"");
                if (inner.equalsIgnoreCase(oldIdent)) {
                    m.appendReplacement(sb, Matcher.quoteReplacement("\"" + newIdent.replace("\"", "\"\"") + "\""));
                } else {
                    m.appendReplacement(sb, Matcher.quoteReplacement(tok));
                }
            } else {
                String replacement = newIdent.matches("[A-Za-z_][A-Za-z0-9_]*")
                        ? newIdent
                        : "\"" + newIdent.replace("\"", "\"\"") + "\"";
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
