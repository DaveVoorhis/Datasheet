package org.reldb.datasheet.cell.engine.programmatic;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persisted configuration for a programmatic datasource backed by a {@link org.reldb.datasheet.cell.sdk.DatasourcePlugin}
 * running in-process or in a polyglot worker ({@code jvm-container}, {@code python}, {@code js}),
 * optionally pinned to a Git repository commit.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProgrammaticDatasourceConfig(
        @JsonProperty("id") String id,
        @JsonProperty("pluginName") String pluginName,
        @JsonProperty("runtime") String runtime,
        @JsonProperty("gitRepo") String gitRepo,
        @JsonProperty("gitCommitHash") String gitCommitHash,
        @JsonProperty("readOnly") boolean readOnly,
        @JsonProperty("supportsQuery") Boolean supportsQuery,
        @JsonProperty("description") String description,
        @JsonProperty("config") Map<String, Object> config) {

    @JsonCreator
    public ProgrammaticDatasourceConfig {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Programmatic datasource id must not be blank");
        }
        id = ProgrammaticDatasourceCatalog.normalizeId(id);
        if (id.isBlank()) {
            throw new IllegalArgumentException("Programmatic datasource id must not be blank");
        }
        if (pluginName == null || pluginName.isBlank()) {
            throw new IllegalArgumentException("Programmatic datasource pluginName must not be blank");
        }
        pluginName = pluginName.trim();
        runtime = (runtime == null || runtime.isBlank()) ? "jvm-inprocess" : runtime.trim();
        gitRepo = (gitRepo == null || gitRepo.isBlank()) ? null : gitRepo.trim();
        gitCommitHash = (gitCommitHash == null || gitCommitHash.isBlank()) ? null : gitCommitHash.trim();
        description = (description == null || description.isBlank()) ? null : description.trim();
        config = config == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(config));
    }

    public ProgrammaticDatasourceConfig(
            String id,
            String pluginName,
            String runtime,
            boolean readOnly,
            String description) {
        this(id, pluginName, runtime, null, null, readOnly, null, description, Collections.emptyMap());
    }

    @JsonIgnore
    public String fullDatasourceId() {
        return "prog:" + id;
    }
}
