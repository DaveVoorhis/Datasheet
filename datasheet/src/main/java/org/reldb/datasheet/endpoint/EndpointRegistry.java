package org.reldb.datasheet.endpoint;

import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry of hosted RESTful endpoints, projected as a first-class virtual
 * Datasheet table ({@code site:system / Endpoints}).
 */
public class EndpointRegistry {

    public record MatchedEndpoint(EndpointDefinition definition, Map<String, String> pathParams) {
    }

    public static final String SYSTEM_DATASOURCE_ID = "site:system";
    public static final String LEGACY_SYSTEM_DATASOURCE_ID = "cell:system";
    public static final String TABLE_ENDPOINTS = "Endpoints";

    private final Map<String, EndpointDefinition> endpoints = new ConcurrentHashMap<>();

    public EndpointDefinition register(EndpointDefinition definition) {
        String id = (definition.endpointId() == null || definition.endpointId().isBlank())
                ? "ep-" + UUID.randomUUID().toString().substring(0, 8)
                : definition.endpointId();
        EndpointDefinition normalized = new EndpointDefinition(
                id,
                definition.method(),
                definition.pathTemplate(),
                definition.handlerKind(),
                definition.pluginName(),
                definition.datasourceId(),
                definition.tableName(),
                definition.sqlTemplate(),
                definition.defaultParams(),
                definition.gitRepo(),
                definition.gitCommitHash(),
                definition.runtime() == null ? "jvm-inprocess" : definition.runtime(),
                definition.description(),
                definition.requestSchema(),
                definition.responseSchema(),
                definition.enabled(),
                definition.managedByGit());
        endpoints.put(id, normalized);
        return normalized;
    }

    public Optional<EndpointDefinition> findById(String endpointId) {
        return Optional.ofNullable(endpoints.get(endpointId));
    }

    public EndpointDefinition patch(String endpointId, Map<String, Object> updates) {
        EndpointDefinition existing = findById(endpointId)
                .orElseThrow(() -> new IllegalArgumentException("Endpoint not found: " + endpointId));
        String method = strOr(updates, "method", existing.method());
        String pathTemplate = strOr(updates, "pathTemplate", existing.pathTemplate());
        EndpointDefinition.HandlerKind kind = existing.handlerKind();
        if (updates.containsKey("handlerKind") && updates.get("handlerKind") != null) {
            kind = EndpointDefinition.HandlerKind.valueOf(
                    String.valueOf(updates.get("handlerKind")).trim().toUpperCase(java.util.Locale.ROOT));
        }
        String pluginName = strOr(updates, "pluginName", existing.pluginName());
        String datasourceId = strOr(updates, "datasourceId", existing.datasourceId());
        String tableName = strOr(updates, "tableName", existing.tableName());
        String sqlTemplate = strOr(updates, "sqlTemplate", existing.sqlTemplate());
        String description = strOr(updates, "description", existing.description());
        Boolean enabled = existing.enabled();
        if (updates.containsKey("enabled") && updates.get("enabled") != null) {
            Object raw = updates.get("enabled");
            enabled = (raw instanceof Boolean b) ? b : Boolean.parseBoolean(String.valueOf(raw));
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> defaultParams = updates.containsKey("defaultParams") && updates.get("defaultParams") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : existing.defaultParams();
        @SuppressWarnings("unchecked")
        Map<String, Object> requestSchema = updates.containsKey("requestSchema")
                ? (updates.get("requestSchema") instanceof Map<?, ?> m ? (Map<String, Object>) m : null)
                : existing.requestSchema();
        @SuppressWarnings("unchecked")
        Map<String, Object> responseSchema = updates.containsKey("responseSchema")
                ? (updates.get("responseSchema") instanceof Map<?, ?> m ? (Map<String, Object>) m : null)
                : existing.responseSchema();

        EndpointDefinition updated = new EndpointDefinition(
                existing.endpointId(),
                method,
                pathTemplate,
                kind,
                pluginName,
                datasourceId,
                tableName,
                sqlTemplate,
                defaultParams,
                existing.gitRepo(),
                existing.gitCommitHash(),
                existing.runtime(),
                description,
                requestSchema,
                responseSchema,
                enabled,
                existing.managedByGit());
        endpoints.put(endpointId, updated);
        return updated;
    }

    public boolean remove(String endpointId) {
        return endpoints.remove(endpointId) != null;
    }

    public void clear() {
        endpoints.clear();
    }

    public int renameDatasourceReferences(String oldDatasourceId, String newDatasourceId) {
        int count = 0;
        for (EndpointDefinition ep : List.copyOf(endpoints.values())) {
            if (ep.datasourceId() != null && ep.datasourceId().equalsIgnoreCase(oldDatasourceId)) {
                endpoints.put(ep.endpointId(), new EndpointDefinition(
                        ep.endpointId(), ep.method(), ep.pathTemplate(), ep.handlerKind(), ep.pluginName(),
                        newDatasourceId, ep.tableName(), ep.sqlTemplate(), ep.defaultParams(),
                        ep.gitRepo(), ep.gitCommitHash(), ep.runtime(), ep.description(),
                        ep.requestSchema(), ep.responseSchema(), ep.enabled(), ep.managedByGit()));
                count++;
            }
        }
        return count;
    }

    public int renameViewReferences(String oldViewName, String newViewName) {
        int count = 0;
        for (EndpointDefinition ep : List.copyOf(endpoints.values())) {
            if ("views".equalsIgnoreCase(ep.datasourceId())
                    && ep.tableName() != null && ep.tableName().equalsIgnoreCase(oldViewName)) {
                endpoints.put(ep.endpointId(), new EndpointDefinition(
                        ep.endpointId(), ep.method(), ep.pathTemplate(), ep.handlerKind(), ep.pluginName(),
                        ep.datasourceId(), newViewName, ep.sqlTemplate(), ep.defaultParams(),
                        ep.gitRepo(), ep.gitCommitHash(), ep.runtime(), ep.description(),
                        ep.requestSchema(), ep.responseSchema(), ep.enabled(), ep.managedByGit()));
                count++;
            }
        }
        return count;
    }

    public int renameGitRepoReferences(String oldRepoName, String newRepoName) {
        int count = 0;
        String oldDsId = "git:" + oldRepoName;
        String newDsId = "git:" + newRepoName;
        for (EndpointDefinition ep : List.copyOf(endpoints.values())) {
            boolean dsMatch = ep.datasourceId() != null && ep.datasourceId().equalsIgnoreCase(oldDsId);
            boolean repoMatch = ep.gitRepo() != null && ep.gitRepo().equalsIgnoreCase(oldRepoName);
            if (dsMatch || repoMatch) {
                endpoints.put(ep.endpointId(), new EndpointDefinition(
                        ep.endpointId(), ep.method(), ep.pathTemplate(), ep.handlerKind(), ep.pluginName(),
                        dsMatch ? newDsId : ep.datasourceId(),
                        ep.tableName(), ep.sqlTemplate(), ep.defaultParams(),
                        repoMatch ? newRepoName : ep.gitRepo(),
                        ep.gitCommitHash(), ep.runtime(), ep.description(),
                        ep.requestSchema(), ep.responseSchema(), ep.enabled(), ep.managedByGit()));
                count++;
            }
        }
        return count;
    }

    public int migrateTableReferences(
            String sourceDs,
            String targetDs,
            Map<String, String> migratedTableMapLower,
            boolean wholeDatabase) {
        int count = 0;
        for (EndpointDefinition ep : List.copyOf(endpoints.values())) {
            if (ep.datasourceId() == null || !ep.datasourceId().equalsIgnoreCase(sourceDs)) {
                continue;
            }
            String tblLower = ep.tableName() == null ? "" : ep.tableName().trim().toLowerCase(java.util.Locale.ROOT);
            String mapped = migratedTableMapLower.get(tblLower);
            if (wholeDatabase || mapped != null) {
                endpoints.put(ep.endpointId(), new EndpointDefinition(
                        ep.endpointId(), ep.method(), ep.pathTemplate(), ep.handlerKind(), ep.pluginName(),
                        targetDs,
                        mapped != null ? mapped : ep.tableName(),
                        ep.sqlTemplate(), ep.defaultParams(),
                        ep.gitRepo(), ep.gitCommitHash(), ep.runtime(), ep.description(),
                        ep.requestSchema(), ep.responseSchema(), ep.enabled(), ep.managedByGit()));
                count++;
            }
        }
        return count;
    }

    public List<EndpointDefinition> listNonGitManaged() {
        return listAll().stream()
                .filter(ep -> !ep.isManagedByGit())
                .toList();
    }

    public synchronized void replaceGitManagedForRepo(
            String repoName,
            String commitHash,
            List<EndpointDefinition> definitions,
            String defaultRuntime) {
        Map<String, EndpointDefinition> next = new LinkedHashMap<>();
        for (Map.Entry<String, EndpointDefinition> entry : endpoints.entrySet()) {
            EndpointDefinition ep = entry.getValue();
            if (!(ep.isManagedByGit() && repoName.equalsIgnoreCase(ep.gitRepo()))) {
                next.put(entry.getKey(), ep);
            }
        }
        for (EndpointDefinition def : definitions) {
            String id = (def.endpointId() == null || def.endpointId().isBlank())
                    ? "ep-" + UUID.randomUUID().toString().substring(0, 8)
                    : def.endpointId();
            EndpointDefinition pinned = new EndpointDefinition(
                    id,
                    def.method(),
                    def.pathTemplate(),
                    def.handlerKind(),
                    def.pluginName(),
                    def.datasourceId(),
                    def.tableName(),
                    def.sqlTemplate(),
                    def.defaultParams(),
                    repoName,
                    commitHash,
                    def.runtime() == null ? defaultRuntime : def.runtime(),
                    def.description(),
                    def.requestSchema(),
                    def.responseSchema(),
                    def.enabled(),
                    Boolean.TRUE);
            next.put(id, pinned);
        }
        endpoints.clear();
        endpoints.putAll(next);
    }

    public List<EndpointDefinition> listAll() {
        return endpoints.values().stream()
                .sorted(Comparator.comparing(EndpointDefinition::pathTemplate)
                        .thenComparing(EndpointDefinition::method))
                .toList();
    }

    public Optional<MatchedEndpoint> match(String method, String path) {
        String normalizedMethod = method == null ? "GET" : method.toUpperCase(java.util.Locale.ROOT);
        String normalizedPath = EndpointDefinition.normalizeTemplate(path);

        MatchedEndpoint best = null;
        int bestScore = -1;
        for (EndpointDefinition def : listAll()) {
            if (!def.isEnabled()) {
                continue;
            }
            if (!def.method().equalsIgnoreCase(normalizedMethod) && !"*".equals(def.method())) {
                continue;
            }
            Optional<PathTemplateMatcher.MatchResult> matched = PathTemplateMatcher.match(def.pathTemplate(), normalizedPath);
            if (matched.isPresent()) {
                int score = matched.get().literalScore();
                boolean better = score > bestScore
                        || (score == bestScore && best != null
                                && !"*".equals(def.method()) && "*".equals(best.definition().method()));
                if (better) {
                    bestScore = score;
                    best = new MatchedEndpoint(def, matched.get().pathParams());
                }
            }
        }
        return Optional.ofNullable(best);
    }

    public static TableMetadata gridSchema() {
        return new TableMetadata(
                SYSTEM_DATASOURCE_ID,
                TABLE_ENDPOINTS,
                "ENDPOINT_VIRTUAL",
                List.of("endpointId"),
                List.of(
                        new ColumnMetadata("endpointId", "STRING", DatasheetType.STRING, false, true, false, 64, null),
                        new ColumnMetadata("method", "HTTP_METHOD", DatasheetType.STRING, false, false, true, 10, "GET"),
                        new ColumnMetadata("pathTemplate", "URI_TEMPLATE", DatasheetType.STRING, false, false, true, 255, null),
                        new ColumnMetadata("handlerKind", "ENUM", DatasheetType.STRING, false, false, true, 32, "PLUGIN"),
                        new ColumnMetadata("pluginName", "STRING", DatasheetType.STRING, true, false, true, 128, null),
                        new ColumnMetadata("datasourceId", "STRING", DatasheetType.STRING, true, false, true, 128, null),
                        new ColumnMetadata("tableName", "STRING", DatasheetType.STRING, true, false, true, 128, null),
                        new ColumnMetadata("sqlTemplate", "TEXT", DatasheetType.TEXT, true, false, true, null, null),
                        new ColumnMetadata("defaultParams", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("requestSchema", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("description", "STRING", DatasheetType.STRING, true, false, true, 255, null),
                        new ColumnMetadata("gitRepo", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                        new ColumnMetadata("gitCommitHash", "GIT_OID", DatasheetType.STRING, true, false, false, 40, null),
                        new ColumnMetadata("enabled", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true")),
                List.of());
    }

    public QueryResult toGridRows() {
        List<String> columns = gridSchema().columns().stream().map(ColumnMetadata::name).toList();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (EndpointDefinition ep : listAll()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("endpointId", ep.endpointId());
            row.put("method", ep.method());
            row.put("pathTemplate", ep.pathTemplate());
            row.put("handlerKind", ep.handlerKind().name());
            row.put("pluginName", ep.pluginName());
            row.put("datasourceId", ep.datasourceId());
            row.put("tableName", ep.tableName());
            row.put("sqlTemplate", ep.sqlTemplate());
            row.put("defaultParams", ep.defaultParams().isEmpty() ? null : ep.defaultParams());
            row.put("requestSchema", ep.requestSchema());
            row.put("description", ep.description());
            row.put("gitRepo", ep.gitRepo());
            row.put("gitCommitHash", ep.gitCommitHash());
            row.put("enabled", ep.isEnabled());
            rows.add(row);
        }
        return new QueryResult(columns, rows);
    }

    private static String strOr(Map<String, Object> updates, String key, String fallback) {
        if (!updates.containsKey(key)) {
            return fallback;
        }
        Object val = updates.get(key);
        return val == null ? null : String.valueOf(val);
    }
}
