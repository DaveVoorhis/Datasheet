package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Structured SemVer 2.0.0 metadata descriptor for a Datasheet component (e.g. engine or SDK).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record VersionInfo(
        @JsonProperty("component") String component,
        @JsonProperty("version") String version,
        @JsonProperty("major") int major,
        @JsonProperty("minor") int minor,
        @JsonProperty("patch") int patch,
        @JsonProperty("preRelease") String preRelease,
        @JsonProperty("buildMetadata") String buildMetadata) {

    @JsonCreator
    public VersionInfo {
        component = (component == null || component.isBlank()) ? "unknown" : component.trim();
        SemanticVersion parsed = SemanticVersion.tryParse(version).orElse(null);
        if (parsed == null) {
            parsed = SemanticVersion.of(
                    Math.max(0, major),
                    Math.max(0, minor),
                    Math.max(0, patch),
                    preRelease,
                    buildMetadata);
        }
        version = parsed.toString();
        major = parsed.major();
        minor = parsed.minor();
        patch = parsed.patch();
        preRelease = parsed.preRelease();
        buildMetadata = parsed.buildMetadata();
    }

    public static VersionInfo of(String component, SemanticVersion semver) {
        SemanticVersion resolved = semver == null ? SemanticVersion.of(0, 0, 0) : semver;
        return new VersionInfo(
                component,
                resolved.toString(),
                resolved.major(),
                resolved.minor(),
                resolved.patch(),
                resolved.preRelease(),
                resolved.buildMetadata());
    }

    public SemanticVersion toSemanticVersion() {
        return SemanticVersion.of(major, minor, patch, preRelease, buildMetadata);
    }
}
