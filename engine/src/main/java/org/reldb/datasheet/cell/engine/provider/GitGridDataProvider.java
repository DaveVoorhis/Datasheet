package org.reldb.datasheet.cell.engine.provider;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.git.GitGridSchemas;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.util.InMemoryGridQueryEngine;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} implementation exposing JGit repositories ({@code git:<repo>})
 * as virtual relational grids.
 */
@RequiredArgsConstructor
public class GitGridDataProvider implements GridDataProvider {

    private final GitRepositoryManager gitManager;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        if (datasourceId == null || !datasourceId.toLowerCase(Locale.ROOT).startsWith("git:")) {
            return false;
        }
        String requested = datasourceId.substring("git:".length());
        return gitManager.listRepositories().stream().anyMatch(r -> r.equalsIgnoreCase(requested));
    }

    @Override
    public String sourceKind() {
        return "GIT";
    }

    @Override
    public boolean isTableReadOnly(String datasourceId, String tableName) {
        return !GitGridSchemas.TABLE_SOURCE_FILES.equalsIgnoreCase(tableName);
    }

    @Override
    public String canonicalizeDatasourceId(String datasourceId) {
        String requested = datasourceId.substring("git:".length());
        String matched = gitManager.listRepositories().stream()
                .filter(r -> r.equalsIgnoreCase(requested))
                .findFirst()
                .orElse(requested);
        return "git:" + matched;
    }

    @Override
    public List<String> listTables(String datasourceId) {
        return GitGridSchemas.virtualTables();
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) {
        return GitGridSchemas.schemaFor(repoName(datasourceId), tableName);
    }

    @Override
    public QueryResult listRows(
            String datasourceId,
            String tableName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String sortBy,
            String sortDir) throws Exception {
        return listRows(datasourceId, tableName, queryParams, limit, offset, null, sortBy, sortDir, null, null, true);
    }

    @Override
    public QueryResult listRows(
            String datasourceId,
            String tableName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) throws Exception {
        String repo = repoName(datasourceId);
        QueryResult raw;
        if (GitGridSchemas.TABLE_COMMITS.equalsIgnoreCase(tableName)) {
            int fetchLimit = Math.max(Math.clamp(limit, 1, 500), 500);
            raw = gitManager.listCommits(repo, fetchLimit);
        } else if (GitGridSchemas.TABLE_BRANCHES.equalsIgnoreCase(tableName)) {
            raw = gitManager.listBranches(repo);
        } else if (GitGridSchemas.TABLE_SOURCE_FILES.equalsIgnoreCase(tableName)) {
            String ref = queryParams == null ? null : queryParams.get("ref");
            raw = gitManager.listFiles(repo, ref);
        } else {
            throw new IllegalArgumentException("Unknown Git virtual table: " + tableName);
        }
        return InMemoryGridQueryEngine.queryRows(
                raw.getColumns(), raw.getRows(),
                limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal).result();
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) throws Exception {
        QueryResult result = listRows(datasourceId, tableName, Map.of(), 500, 0, null, null);
        String pkCol = GitGridSchemas.schemaFor(repoName(datasourceId), tableName).primaryKeyColumns().getFirst();
        return result.getRows().stream()
                .filter(r -> primaryKey.equals(String.valueOf(r.get(pkCol))))
                .findFirst();
    }

    @Override
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) throws Exception {
        if (!GitGridSchemas.TABLE_SOURCE_FILES.equalsIgnoreCase(tableName)) {
            throw new IllegalArgumentException("Git table is read-only: " + tableName);
        }
        Object rawPath = values == null ? null : values.get("path");
        if (rawPath == null || String.valueOf(rawPath).isBlank()) {
            throw new IllegalArgumentException("Git Source_Files insert requires a non-blank 'path'");
        }
        String path = String.valueOf(rawPath).trim();
        String content = values.get("content") == null ? "" : String.valueOf(values.get("content"));
        String message = values.get("message") == null ? null : String.valueOf(values.get("message"));
        String commit = gitManager.upsertFileAndCommit(repoName(datasourceId), path, content, message, null, null);
        return Map.of("path", path, "commit_hash", commit, "content", content);
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) throws Exception {
        if (!GitGridSchemas.TABLE_SOURCE_FILES.equalsIgnoreCase(tableName)) {
            throw new IllegalArgumentException("Git table is read-only: " + tableName);
        }
        String content = updates.get("content") == null ? "" : String.valueOf(updates.get("content"));
        String message = updates.get("message") == null ? null : String.valueOf(updates.get("message"));
        gitManager.upsertFileAndCommit(repoName(datasourceId), primaryKey, content, message, null, null);
        return 1;
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) {
        throw new IllegalArgumentException("Delete is not supported on Git virtual table: " + tableName);
    }

    private static String repoName(String datasourceId) {
        return datasourceId.substring("git:".length());
    }
}
