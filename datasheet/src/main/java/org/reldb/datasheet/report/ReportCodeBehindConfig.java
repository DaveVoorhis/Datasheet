package org.reldb.datasheet.report;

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
 * Binds a summary report to a polyglot {@code ReportCodeBehindPlugin} (JVM, Git commit, Python, or Node.js).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportCodeBehindConfig(
        @JsonProperty("enabled") Boolean enabled,
        @JsonProperty("pluginName") String pluginName,
        @JsonProperty("runtime") String runtime,
        @JsonProperty("gitRepo") String gitRepo,
        @JsonProperty("gitCommitHash") String gitCommitHash,
        @JsonProperty("sourcePath") String sourcePath,
        @JsonProperty("subscribedEvents") List<String> subscribedEvents,
        @JsonProperty("config") Map<String, Object> config) {

    @JsonCreator
    public ReportCodeBehindConfig {
        enabled = enabled == null ? Boolean.TRUE : enabled;
        pluginName = trim(pluginName);
        runtime = trim(runtime);
        gitRepo = trim(gitRepo);
        gitCommitHash = trim(gitCommitHash);
        sourcePath = trim(sourcePath);
        subscribedEvents = subscribedEvents == null ? List.of() : List.copyOf(subscribedEvents);
        config = (config == null || config.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(config));
    }

    @JsonIgnore
    public boolean isEnabled() {
        return Boolean.TRUE.equals(enabled);
    }

    @JsonIgnore
    public boolean isActive() {
        return Boolean.TRUE.equals(enabled) && pluginName != null;
    }

    @JsonIgnore
    public boolean isEventSubscribed(String eventType) {
        if (eventType == null || eventType.isBlank()) {
            return true;
        }
        if (subscribedEvents == null || subscribedEvents.isEmpty()) {
            return true;
        }
        for (String s : subscribedEvents) {
            if (s != null && s.equalsIgnoreCase(eventType.trim())) {
                return true;
            }
        }
        return false;
    }

    public ReportCodeBehindConfig withGitRepo(String newRepo) {
        return new ReportCodeBehindConfig(enabled, pluginName, runtime, newRepo, gitCommitHash, sourcePath,
                subscribedEvents, config);
    }

    public ReportCodeBehindConfig withSourcePath(String nextSourcePath) {
        return new ReportCodeBehindConfig(enabled, pluginName, runtime, gitRepo, gitCommitHash, nextSourcePath,
                subscribedEvents, config);
    }

    private static String trim(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
