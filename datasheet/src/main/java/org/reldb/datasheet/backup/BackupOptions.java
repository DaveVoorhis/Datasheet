package org.reldb.datasheet.backup;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;

/**
 * Options controlling what is captured inside a {@code .dsbackup.zip} datasheet archive.
 */
@Builder(toBuilder = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record BackupOptions(
        @JsonProperty("includeDatabases") boolean includeDatabases,
        @JsonProperty("includeExternalDatabases") boolean includeExternalDatabases,
        @JsonProperty("includeExternalFiles") boolean includeExternalFiles,
        @JsonProperty("includeDerived") boolean includeDerived,
        @JsonProperty("includeMigrations") boolean includeMigrations,
        @JsonProperty("includeUiState") boolean includeUiState,
        @JsonProperty("includeSecrets") boolean includeSecrets,
        @JsonProperty("includeCodeBuildCache") boolean includeCodeBuildCache,
        @JsonProperty("failOnDatabaseError") boolean failOnDatabaseError) {

    @JsonCreator
    public BackupOptions {
    }

    public static BackupOptions defaults() {
        return new BackupOptions(
                true,   // includeDatabases
                true,   // includeExternalDatabases
                true,   // includeExternalFiles
                true,   // includeDerived
                true,   // includeMigrations
                false,  // includeUiState
                false,  // includeSecrets
                true,   // includeCodeBuildCache
                true    // failOnDatabaseError
        );
    }
}
