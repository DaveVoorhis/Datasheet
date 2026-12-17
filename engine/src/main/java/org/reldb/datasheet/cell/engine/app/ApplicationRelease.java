package org.reldb.datasheet.cell.engine.app;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.Locale;

/**
 * Immutable audit record for a single published application release.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ApplicationRelease(
        @JsonProperty("version") String version,
        @JsonProperty("releasedAt") String releasedAt,
        @JsonProperty("notes") String notes,
        @JsonProperty("channel") String channel,
        @JsonProperty("target") String target) {

    @JsonCreator
    public ApplicationRelease {
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("Release version must not be blank");
        }
        version = version.trim();
        releasedAt = (releasedAt == null || releasedAt.isBlank())
                ? Instant.now().toString()
                : releasedAt.trim();
        notes = (notes == null || notes.isBlank()) ? null : notes.trim();
        channel = (channel == null || channel.isBlank())
                ? "release"
                : channel.trim().toLowerCase(Locale.ROOT);
        target = (target == null || target.isBlank()) ? null : target.trim();
    }
}
