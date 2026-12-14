package org.reldb.datasheet.cell.engine.datasheet;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.Locale;

/**
 * Persisted record of a datasource (or View) rename within a {@link DatasheetManifest}
 * so external references using the old name can be advised to update to the new name.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record DatasourceRenameRecord(
        @JsonProperty("kind") String kind,
        @JsonProperty("oldId") String oldId,
        @JsonProperty("newId") String newId,
        @JsonProperty("renamedAt") String renamedAt) {

    @JsonCreator
    public DatasourceRenameRecord {
        if (kind == null || kind.isBlank()) {
            throw new IllegalArgumentException("Rename kind must not be blank");
        }
        if (oldId == null || oldId.isBlank()) {
            throw new IllegalArgumentException("oldId must not be blank");
        }
        if (newId == null || newId.isBlank()) {
            throw new IllegalArgumentException("newId must not be blank");
        }
        kind = kind.trim().toUpperCase(Locale.ROOT);
        oldId = oldId.trim();
        newId = newId.trim();
        renamedAt = (renamedAt == null || renamedAt.isBlank()) ? Instant.now().toString() : renamedAt;
    }

    public String adviceMessage() {
        return "Datasource '" + oldId + "' (" + kind + ") was renamed to '" + newId
                + "' at " + renamedAt + ". Please update your reference from '" + oldId + "' to '" + newId + "'.";
    }
}
