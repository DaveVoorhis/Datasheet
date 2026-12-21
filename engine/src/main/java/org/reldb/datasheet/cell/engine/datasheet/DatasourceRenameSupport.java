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
import org.reldb.datasheet.cell.engine.update.UpdateCatalog;
import org.reldb.datasheet.cell.engine.update.UpdateConfig;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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

    public static int updateUpdateReferences(
            UpdateCatalog updateCatalog,
            String kind,
            String oldDsId,
            String newDsId,
            String oldViewName,
            String newViewName) {
        if (updateCatalog == null || "UPDATE".equalsIgnoreCase(kind)) {
            return 0;
        }
        int updatedCount = 0;
        boolean isViewRename = "VIEW".equalsIgnoreCase(kind);

        for (UpdateConfig cfg : updateCatalog.listConfigs()) {
            boolean changed = false;

            String nextSourceDs = cfg.sourceDatasourceId();
            String nextSourceTable = cfg.sourceTableName();
            if (isViewRename) {
                if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(nextSourceDs)
                        && nextSourceTable.equalsIgnoreCase(oldViewName)) {
                    nextSourceTable = newViewName;
                    changed = true;
                }
            } else if (nextSourceDs.equalsIgnoreCase(oldDsId)) {
                nextSourceDs = newDsId;
                changed = true;
            }

            String nextTargetDs = cfg.targetDatasourceId();
            String nextTargetTable = cfg.targetTableName();
            if (isViewRename) {
                if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(nextTargetDs)
                        && nextTargetTable.equalsIgnoreCase(oldViewName)) {
                    nextTargetTable = newViewName;
                    changed = true;
                }
            } else if (nextTargetDs.equalsIgnoreCase(oldDsId)) {
                nextTargetDs = newDsId;
                changed = true;
            }

            if (changed) {
                updateCatalog.register(new UpdateConfig(
                        cfg.id(),
                        cfg.operation(),
                        nextSourceDs,
                        nextSourceTable,
                        cfg.sourceParams(),
                        nextTargetDs,
                        nextTargetTable,
                        cfg.columnMappings(),
                        cfg.keyColumns(),
                        cfg.continueOnError(),
                        cfg.description()));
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

    public static int migrateDerivedTableReferences(
            DerivedDatasourceCatalog derivedCatalog,
            String sourceDs,
            String targetDs,
            Map<String, String> migratedTableMapLower,
            boolean wholeDatabase) {
        if (derivedCatalog == null) {
            return 0;
        }
        int updatedCount = 0;
        for (DerivedDatasourceConfig cfg : derivedCatalog.listConfigs()) {
            boolean changed = false;
            boolean usesSourceDs = cfg.sourceDatasourceId() != null
                    && cfg.sourceDatasourceId().equalsIgnoreCase(sourceDs);

            boolean allInputsMigratedOrMatch = false;
            int matchedInputCount = 0;
            List<DerivedDatasourceConfig.DerivedInput> nextInputs = new ArrayList<>(cfg.inputs().size());
            Map<String, String> renamedTables = new LinkedHashMap<>();
            for (DerivedDatasourceConfig.DerivedInput inp : cfg.inputs()) {
                if (inp.datasourceId().equalsIgnoreCase(sourceDs)) {
                    String mapped = inp.tableName() == null ? null
                            : migratedTableMapLower.get(inp.tableName().trim().toLowerCase(java.util.Locale.ROOT));
                    if (wholeDatabase || mapped != null) {
                        matchedInputCount++;
                        String nextTable = mapped != null ? mapped : inp.tableName();
                        if (mapped != null && !mapped.equals(inp.tableName())) {
                            renamedTables.put(inp.tableName(), mapped);
                        }
                        nextInputs.add(new DerivedDatasourceConfig.DerivedInput(
                                inp.alias(), targetDs, nextTable, inp.queryParams()));
                        changed = true;
                        continue;
                    }
                }
                nextInputs.add(inp);
            }
            if (wholeDatabase && usesSourceDs) {
                allInputsMigratedOrMatch = true;
            } else if (usesSourceDs && matchedInputCount == cfg.inputs().stream()
                    .filter(i -> i.datasourceId().equalsIgnoreCase(sourceDs)).count() && matchedInputCount > 0) {
                allInputsMigratedOrMatch = true;
            }

            String nextSourceDs = cfg.sourceDatasourceId();
            if (allInputsMigratedOrMatch && usesSourceDs) {
                nextSourceDs = targetDs;
                changed = true;
            }

            String nextSql = cfg.sql();
            if (nextSql != null && !renamedTables.isEmpty() && allInputsMigratedOrMatch) {
                for (Map.Entry<String, String> ren : renamedTables.entrySet()) {
                    String replaced = replaceIdentifierOutsideQuotes(nextSql, ren.getKey(), ren.getValue());
                    if (!replaced.equals(nextSql)) {
                        nextSql = replaced;
                        changed = true;
                    }
                }
            }

            DerivedGraphSpec nextGraph = cfg.graph();
            if (nextGraph != null) {
                boolean gChanged = false;
                List<DerivedGraphSpec.GraphNode> nextNodes = new ArrayList<>(nextGraph.nodes().size());
                for (DerivedGraphSpec.GraphNode node : nextGraph.nodes()) {
                    if (node.op() == DerivedGraphSpec.NodeOp.RELATION && node.params() != null && !node.params().isEmpty()) {
                        Map<String, Object> nextParams = new LinkedHashMap<>(node.params());
                        String dsVal = nextParams.get("datasourceId") == null ? null : String.valueOf(nextParams.get("datasourceId"));
                        String tblVal = nextParams.get("tableName") == null ? null : String.valueOf(nextParams.get("tableName"));
                        if (dsVal != null && dsVal.equalsIgnoreCase(sourceDs)) {
                            String mapped = tblVal == null ? null
                                    : migratedTableMapLower.get(tblVal.trim().toLowerCase(java.util.Locale.ROOT));
                            if (wholeDatabase || mapped != null) {
                                nextParams.put("datasourceId", targetDs);
                                if (mapped != null) {
                                    nextParams.put("tableName", mapped);
                                }
                                gChanged = true;
                                nextNodes.add(new DerivedGraphSpec.GraphNode(
                                        node.id(), node.op(), node.label(), node.x(), node.y(), nextParams));
                                continue;
                            }
                        }
                    }
                    nextNodes.add(node);
                }
                if (gChanged) {
                    nextGraph = new DerivedGraphSpec(nextNodes, nextGraph.edges(), nextGraph.outputNodeId());
                    changed = true;
                }
            }

            DerivedQbeSpec nextQbe = cfg.qbe();
            if (nextQbe != null) {
                boolean qChanged = false;
                List<DerivedQbeSpec.QbeTable> nextTables = new ArrayList<>(nextQbe.tables().size());
                for (DerivedQbeSpec.QbeTable t : nextQbe.tables()) {
                    if (t.datasourceId().equalsIgnoreCase(sourceDs)) {
                        String mapped = t.tableName() == null ? null
                                : migratedTableMapLower.get(t.tableName().trim().toLowerCase(java.util.Locale.ROOT));
                        if (wholeDatabase || mapped != null) {
                            qChanged = true;
                            nextTables.add(new DerivedQbeSpec.QbeTable(
                                    t.id(), t.alias(), targetDs,
                                    mapped != null ? mapped : t.tableName(),
                                    t.columns(), t.outerJoin(), t.rows()));
                            continue;
                        }
                    }
                    nextTables.add(t);
                }
                if (qChanged) {
                    nextQbe = new DerivedQbeSpec(
                            nextTables, nextQbe.computedColumns(), nextQbe.conditionBox(), nextQbe.distinct(), nextQbe.limit());
                    changed = true;
                }
            }

            if (changed) {
                derivedCatalog.register(new DerivedDatasourceConfig(
                        cfg.id(), cfg.kind(), nextSourceDs, nextInputs, nextSql,
                        cfg.primaryKeyColumn(), cfg.materialized(), cfg.editable(), cfg.readOnly(),
                        cfg.description(), cfg.definitionMode(), nextGraph, nextQbe, cfg.parameters()));
                updatedCount++;
            }
        }
        return updatedCount;
    }

    public static int migrateUpdateTableReferences(
            UpdateCatalog updateCatalog,
            String sourceDs,
            String targetDs,
            Map<String, String> migratedTableMapLower,
            boolean wholeDatabase) {
        if (updateCatalog == null) {
            return 0;
        }
        int updatedCount = 0;
        for (UpdateConfig cfg : updateCatalog.listConfigs()) {
            boolean changed = false;

            String nextSourceDs = cfg.sourceDatasourceId();
            String nextSourceTable = cfg.sourceTableName();
            if (nextSourceDs.equalsIgnoreCase(sourceDs)) {
                String mapped = nextSourceTable == null ? null
                        : migratedTableMapLower.get(nextSourceTable.trim().toLowerCase(java.util.Locale.ROOT));
                if (wholeDatabase || mapped != null) {
                    nextSourceDs = targetDs;
                    if (mapped != null) {
                        nextSourceTable = mapped;
                    }
                    changed = true;
                }
            }

            String nextTargetDs = cfg.targetDatasourceId();
            String nextTargetTable = cfg.targetTableName();
            if (nextTargetDs.equalsIgnoreCase(sourceDs)) {
                String mapped = nextTargetTable == null ? null
                        : migratedTableMapLower.get(nextTargetTable.trim().toLowerCase(java.util.Locale.ROOT));
                if (wholeDatabase || mapped != null) {
                    nextTargetDs = targetDs;
                    if (mapped != null) {
                        nextTargetTable = mapped;
                    }
                    changed = true;
                }
            }

            if (changed) {
                updateCatalog.register(new UpdateConfig(
                        cfg.id(),
                        cfg.operation(),
                        nextSourceDs,
                        nextSourceTable,
                        cfg.sourceParams(),
                        nextTargetDs,
                        nextTargetTable,
                        cfg.columnMappings(),
                        cfg.keyColumns(),
                        cfg.continueOnError(),
                        cfg.description()));
                updatedCount++;
            }
        }
        return updatedCount;
    }

    public static int migrateGitEndpointTableReferences(
            GitRepositoryManager gitManager,
            GitEndpointManifestLoader manifestLoader,
            String sourceDs,
            String targetDs,
            Map<String, String> migratedTableMapLower,
            boolean wholeDatabase) {
        if (gitManager == null) {
            return 0;
        }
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
                    if (!epDsId.equalsIgnoreCase(sourceDs)) {
                        continue;
                    }
                    String epTbl = obj.path("tableName").asText("");
                    String mapped = epTbl.isBlank() ? null
                            : migratedTableMapLower.get(epTbl.trim().toLowerCase(java.util.Locale.ROOT));
                    if (wholeDatabase || mapped != null) {
                        obj.put("datasourceId", targetDs);
                        if (mapped != null) {
                            obj.put("tableName", mapped);
                        }
                        repoChanged = true;
                    }
                }

                if (repoChanged) {
                    String nextJson = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
                    gitManager.upsertFileAndCommit(
                            repo,
                            GitEndpointManifestLoader.DEFAULT_MANIFEST_PATH,
                            nextJson,
                            "Migrate datasource references '" + sourceDs + "' -> '" + targetDs + "' in endpoints.json",
                            "Datasheet System",
                            "system@datasheet.local");
                    if (manifestLoader != null) {
                        manifestLoader.reloadRepo(repo);
                    }
                    updatedRepos++;
                }
            } catch (Exception e) {
                log.warn("Failed updating endpoints.json in repo '{}' after migration: {}", repo, e.getMessage());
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
        String escapedReplacement = newIdent.matches("[A-Za-z_][A-Za-z0-9_]*")
                ? newIdent
                : "\"" + newIdent.replace("\"", "\"\"") + "\"";
        String quotedReplacement = "\"" + newIdent.replace("\"", "\"\"") + "\"";
        int len = sql.length();
        StringBuilder sb = new StringBuilder(len + 16);
        int i = 0;
        while (i < len) {
            char c = sql.charAt(i);
            // Single-line SQL comment: -- ... \n
            if (c == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                int start = i;
                i += 2;
                while (i < len && sql.charAt(i) != '\n') {
                    i++;
                }
                sb.append(sql, start, i);
                continue;
            }
            // Block SQL comment: /* ... */
            if (c == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                int start = i;
                i += 2;
                while (i + 1 < len && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i = (i + 1 < len) ? i + 2 : len;
                sb.append(sql, start, i);
                continue;
            }
            // Single-quoted string literal: '...' with '' escape
            if (c == '\'') {
                int start = i;
                i++;
                while (i < len) {
                    if (sql.charAt(i) == '\'') {
                        i++;
                        if (i < len && sql.charAt(i) == '\'') {
                            i++;
                        } else {
                            break;
                        }
                    } else {
                        i++;
                    }
                }
                sb.append(sql, start, i);
                continue;
            }
            // Double-quoted identifier: "..." with "" escape
            if (c == '"') {
                int start = i;
                i++;
                StringBuilder inner = new StringBuilder();
                while (i < len) {
                    char ch = sql.charAt(i);
                    if (ch == '"') {
                        i++;
                        if (i < len && sql.charAt(i) == '"') {
                            inner.append('"');
                            i++;
                        } else {
                            break;
                        }
                    } else {
                        inner.append(ch);
                        i++;
                    }
                }
                if (inner.toString().equalsIgnoreCase(oldIdent)) {
                    sb.append(quotedReplacement);
                } else {
                    sb.append(sql, start, i);
                }
                continue;
            }
            // Unquoted identifier or word token
            if (isWordChar(c)) {
                int start = i;
                while (i < len && isWordChar(sql.charAt(i))) {
                    i++;
                }
                String token = sql.substring(start, i);
                if (token.equalsIgnoreCase(oldIdent)) {
                    sb.append(escapedReplacement);
                } else {
                    sb.append(token);
                }
                continue;
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_';
    }
}
