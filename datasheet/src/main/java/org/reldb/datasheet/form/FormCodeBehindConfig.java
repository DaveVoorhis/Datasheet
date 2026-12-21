package org.reldb.datasheet.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Binds a form to a polyglot {@code FormCodeBehindPlugin} (JVM, Git commit, Python, or Node.js).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FormCodeBehindConfig(
        @JsonProperty("enabled") Boolean enabled,
        @JsonProperty("pluginName") String pluginName,
        @JsonProperty("runtime") String runtime,
        @JsonProperty("gitRepo") String gitRepo,
        @JsonProperty("gitCommitHash") String gitCommitHash,
        @JsonProperty("sourcePath") String sourcePath,
        @JsonProperty("subscribedEvents") List<String> subscribedEvents,
        @JsonProperty("fieldChangeFields") List<String> fieldChangeFields,
        @JsonProperty("config") Map<String, Object> config) {

    @JsonCreator
    public FormCodeBehindConfig {
        enabled = enabled == null ? Boolean.TRUE : enabled;
        pluginName = trim(pluginName);
        runtime = trim(runtime);
        gitRepo = trim(gitRepo);
        gitCommitHash = trim(gitCommitHash);
        sourcePath = trim(sourcePath);
        subscribedEvents = subscribedEvents == null ? List.of() : List.copyOf(subscribedEvents);
        fieldChangeFields = fieldChangeFields == null ? List.of() : List.copyOf(fieldChangeFields);
        config = (config == null || config.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(config));
    }

    @JsonIgnore
    public boolean isActive() {
        return Boolean.TRUE.equals(enabled) && pluginName != null;
    }

    public FormCodeBehindConfig withGitRepo(String newRepo) {
        return new FormCodeBehindConfig(enabled, pluginName, runtime, newRepo, gitCommitHash, sourcePath,
                subscribedEvents, fieldChangeFields, config);
    }

    public FormCodeBehindConfig withSourcePath(String nextSourcePath) {
        return new FormCodeBehindConfig(enabled, pluginName, runtime, gitRepo, gitCommitHash, nextSourcePath,
                subscribedEvents, fieldChangeFields, config);
    }

    private static String trim(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
