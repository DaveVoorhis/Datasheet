package org.reldb.datasheet.cell.engine.datasheet;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.lookup.ColumnLookupConfig;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.cell.engine.resource.ExposedDatasourceResource;
import org.reldb.datasheet.cell.engine.resource.ExternalDsConfig;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceConfig;
import org.reldb.datasheet.cell.engine.type.ColumnTypeBinding;
import org.reldb.datasheet.cell.engine.type.CustomDatasheetTypeConfig;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * First-class persisted Datasheet manifest representing a workspace of datasources,
 * derived datasources, editing hooks, column lookups, hosted endpoints, Git logic repositories, and peer links.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record DatasheetManifest(
        @JsonProperty("id") String id,
        @JsonProperty("name") String name,
        @JsonProperty("description") String description,
        @JsonProperty("createdAt") String createdAt,
        @JsonProperty("updatedAt") String updatedAt,
        @JsonProperty("sqlDatasources") List<DatasourceConfig> sqlDatasources,
        @JsonProperty("restDatasources") List<RestDatasourceConfig> restDatasources,
        @JsonProperty("dsDatasources") List<ExternalDsConfig> dsDatasources,
        @JsonProperty("derivedDatasources") List<DerivedDatasourceConfig> derivedDatasources,
        @JsonProperty("gitRepos") List<GitRepoSpec> gitRepos,
        @JsonProperty("exposedResources") List<ExposedDatasourceResource> exposedResources,
        @JsonProperty("hooks") List<PluginHook> hooks,
        @JsonProperty("endpoints") List<EndpointDefinition> endpoints,
        @JsonProperty("peers") List<CellRegistry.PeerCell> peers,
        @JsonProperty("lookups") List<ColumnLookupConfig> lookups,
        @JsonProperty("datasourceRenames") List<DatasourceRenameRecord> datasourceRenames,
        @JsonProperty("programmaticDatasources") List<ProgrammaticDatasourceConfig> programmaticDatasources,
        @JsonProperty("defaultDatasourceId") String defaultDatasourceId,
        @JsonProperty("customTypes") List<CustomDatasheetTypeConfig> customTypes,
        @JsonProperty("columnTypes") List<ColumnTypeBinding> columnTypes) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GitRepoSpec(
            @JsonProperty("name") String name,
            @JsonProperty("relativePath") String relativePath) {
        @JsonCreator
        public GitRepoSpec {
        }
    }

    @JsonCreator
    public DatasheetManifest {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Datasheet id must not be blank");
        }
        id = id.trim();
        name = (name == null || name.isBlank()) ? id : name.trim();
        description = (description == null || description.isBlank()) ? null : description.trim();
        String now = Instant.now().toString();
        createdAt = (createdAt == null || createdAt.isBlank()) ? now : createdAt;
        updatedAt = (updatedAt == null || updatedAt.isBlank()) ? now : updatedAt;
        sqlDatasources = sqlDatasources == null ? List.of() : List.copyOf(sqlDatasources);
        restDatasources = restDatasources == null ? List.of() : List.copyOf(restDatasources);
        dsDatasources = dsDatasources == null ? List.of() : List.copyOf(dsDatasources);
        derivedDatasources = derivedDatasources == null ? List.of() : List.copyOf(derivedDatasources);
        gitRepos = gitRepos == null ? List.of() : List.copyOf(gitRepos);
        exposedResources = exposedResources == null ? List.of() : List.copyOf(exposedResources);
        hooks = hooks == null ? List.of() : List.copyOf(hooks);
        endpoints = endpoints == null ? List.of() : List.copyOf(endpoints);
        peers = peers == null ? List.of() : List.copyOf(peers);
        lookups = lookups == null ? List.of() : List.copyOf(lookups);
        datasourceRenames = datasourceRenames == null ? List.of() : List.copyOf(datasourceRenames);
        programmaticDatasources = programmaticDatasources == null ? List.of() : List.copyOf(programmaticDatasources);
        defaultDatasourceId = (defaultDatasourceId == null || defaultDatasourceId.isBlank()) ? null : defaultDatasourceId.trim();
        customTypes = customTypes == null ? List.of() : List.copyOf(customTypes);
        columnTypes = columnTypes == null ? List.of() : List.copyOf(columnTypes);
    }

    public DatasheetManifest(
            String id,
            String name,
            String description,
            String createdAt,
            String updatedAt,
            List<DatasourceConfig> sqlDatasources,
            List<RestDatasourceConfig> restDatasources,
            List<ExternalDsConfig> dsDatasources,
            List<DerivedDatasourceConfig> derivedDatasources,
            List<GitRepoSpec> gitRepos,
            List<ExposedDatasourceResource> exposedResources,
            List<PluginHook> hooks,
            List<EndpointDefinition> endpoints,
            List<CellRegistry.PeerCell> peers,
            List<ColumnLookupConfig> lookups,
            List<DatasourceRenameRecord> datasourceRenames,
            List<ProgrammaticDatasourceConfig> programmaticDatasources,
            String defaultDatasourceId) {
        this(id, name, description, createdAt, updatedAt,
                sqlDatasources, restDatasources, dsDatasources, derivedDatasources,
                gitRepos, exposedResources, hooks, endpoints, peers, lookups,
                datasourceRenames, programmaticDatasources, defaultDatasourceId, List.of(), List.of());
    }

    public DatasheetManifest(
            String id,
            String name,
            String description,
            String createdAt,
            String updatedAt,
            List<DatasourceConfig> sqlDatasources,
            List<RestDatasourceConfig> restDatasources,
            List<ExternalDsConfig> dsDatasources,
            List<DerivedDatasourceConfig> derivedDatasources,
            List<GitRepoSpec> gitRepos,
            List<ExposedDatasourceResource> exposedResources,
            List<PluginHook> hooks,
            List<EndpointDefinition> endpoints,
            List<CellRegistry.PeerCell> peers,
            List<ColumnLookupConfig> lookups,
            List<DatasourceRenameRecord> datasourceRenames,
            List<ProgrammaticDatasourceConfig> programmaticDatasources) {
        this(id, name, description, createdAt, updatedAt,
                sqlDatasources, restDatasources, dsDatasources, derivedDatasources,
                gitRepos, exposedResources, hooks, endpoints, peers, lookups,
                datasourceRenames, programmaticDatasources, null);
    }

    public DatasheetManifest(
            String id,
            String name,
            String description,
            String createdAt,
            String updatedAt,
            List<DatasourceConfig> sqlDatasources,
            List<RestDatasourceConfig> restDatasources,
            List<ExternalDsConfig> dsDatasources,
            List<DerivedDatasourceConfig> derivedDatasources,
            List<GitRepoSpec> gitRepos,
            List<ExposedDatasourceResource> exposedResources,
            List<PluginHook> hooks,
            List<EndpointDefinition> endpoints,
            List<CellRegistry.PeerCell> peers,
            List<ColumnLookupConfig> lookups,
            List<DatasourceRenameRecord> datasourceRenames) {
        this(id, name, description, createdAt, updatedAt,
                sqlDatasources, restDatasources, dsDatasources, derivedDatasources,
                gitRepos, exposedResources, hooks, endpoints, peers, lookups, datasourceRenames, List.of());
    }

    public DatasheetManifest(
            String id,
            String name,
            String description,
            String createdAt,
            String updatedAt,
            List<DatasourceConfig> sqlDatasources,
            List<RestDatasourceConfig> restDatasources,
            List<ExternalDsConfig> dsDatasources,
            List<DerivedDatasourceConfig> derivedDatasources,
            List<GitRepoSpec> gitRepos,
            List<ExposedDatasourceResource> exposedResources,
            List<PluginHook> hooks,
            List<EndpointDefinition> endpoints,
            List<CellRegistry.PeerCell> peers,
            List<ColumnLookupConfig> lookups) {
        this(id, name, description, createdAt, updatedAt,
                sqlDatasources, restDatasources, dsDatasources, derivedDatasources,
                gitRepos, exposedResources, hooks, endpoints, peers, lookups, List.of());
    }

    public DatasheetManifest(
            String id,
            String name,
            String description,
            String createdAt,
            String updatedAt,
            List<DatasourceConfig> sqlDatasources,
            List<RestDatasourceConfig> restDatasources,
            List<ExternalDsConfig> dsDatasources,
            List<DerivedDatasourceConfig> derivedDatasources,
            List<GitRepoSpec> gitRepos,
            List<ExposedDatasourceResource> exposedResources,
            List<PluginHook> hooks,
            List<EndpointDefinition> endpoints,
            List<CellRegistry.PeerCell> peers) {
        this(id, name, description, createdAt, updatedAt,
                sqlDatasources, restDatasources, dsDatasources, derivedDatasources,
                gitRepos, exposedResources, hooks, endpoints, peers, List.of());
    }

    public static DatasheetManifest empty(String id, String name, String description) {
        String now = Instant.now().toString();
        return new DatasheetManifest(
                id, name, description, now, now,
                List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null,
                List.of(), List.of());
    }

    /**
     * Returns a copy with SQL passwords and REST auth tokens/Authorization headers redacted for safe export/UI display.
     */
    public DatasheetManifest redactedCopy() {
        List<DatasourceConfig> safeSql = sqlDatasources.stream()
                .map(s -> new DatasourceConfig(
                        s.id(),
                        s.jdbcUrl(),
                        s.username(),
                        s.password() != null && !s.password().isBlank() ? "***" : null,
                        s.driverClassName(),
                        s.readOnly(),
                        s.maxPoolSize(),
                        s.xaDataSourceClassName(),
                        s.xaProperties(),
                        s.autoIncludeTables(),
                        s.includedTables()))
                .toList();

        List<RestDatasourceConfig> safeRest = restDatasources.stream()
                .map(r -> {
                    Map<String, String> safeHeaders = new LinkedHashMap<>(r.defaultHeaders());
                    safeHeaders.replaceAll((k, v) -> isSensitiveHeader(k) ? "***" : v);
                    return new RestDatasourceConfig(
                            r.id(),
                            r.baseUrl(),
                            r.authType(),
                            r.authToken() != null && !r.authToken().isBlank() ? "***" : null,
                            r.authHeader(),
                            safeHeaders,
                            r.resources(),
                            r.operations(),
                            r.readOnly());
                })
                .toList();

        return new DatasheetManifest(
                id, name, description, createdAt, updatedAt,
                safeSql, safeRest, dsDatasources, derivedDatasources,
                gitRepos, exposedResources, hooks, endpoints, peers, lookups, datasourceRenames,
                programmaticDatasources, defaultDatasourceId, customTypes, columnTypes);
    }

    private static boolean isSensitiveHeader(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase();
        return lower.contains("authorization") || lower.contains("api-key") || lower.contains("token") || lower.contains("secret");
    }
}
