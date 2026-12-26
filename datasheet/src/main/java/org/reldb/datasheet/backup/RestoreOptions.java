package org.reldb.datasheet.backup;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Options controlling how a {@code .dsbackup.zip} archive is restored into a Datasheet Site.
 */
@Builder(toBuilder = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record RestoreOptions(
        @JsonProperty("targetDatasheetId") String targetDatasheetId,
        @JsonProperty("customDataDir") String customDataDir,
        @JsonProperty("overwrite") boolean overwrite,
        @JsonProperty("activate") boolean activate,
        @JsonProperty("restoreDatabases") boolean restoreDatabases,
        @JsonProperty("externalDbStrategy") String externalDbStrategy,
        @JsonProperty("datasourceOverrides") Map<String, DatasourceTargetOverride> datasourceOverrides,
        @JsonProperty("preserveExistingSecrets") boolean preserveExistingSecrets,
        @JsonProperty("restoreUiState") boolean restoreUiState,
        @JsonProperty("rewriteSiteReferences") @JsonAlias("rewriteCellReferences") boolean rewriteSiteReferences,
        @JsonProperty("verifyChecksums") boolean verifyChecksums) {

    public static final String STRATEGY_CONVERT_TO_SQLITE = "CONVERT_TO_SQLITE";
    public static final String STRATEGY_RESTORE_TO_TARGET = "RESTORE_TO_TARGET";
    public static final String STRATEGY_SKIP_DATA = "SKIP_DATA";

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DatasourceTargetOverride(
            @JsonProperty("jdbcUrl") String jdbcUrl,
            @JsonProperty("username") String username,
            @JsonProperty("password") String password,
            @JsonProperty("driverClassName") String driverClassName,
            @JsonProperty("readOnly") Boolean readOnly) {

        @JsonCreator
        public DatasourceTargetOverride {
            jdbcUrl = trimToNull(jdbcUrl);
            username = trimToNull(username);
            driverClassName = trimToNull(driverClassName);
        }
    }

    @JsonCreator
    public RestoreOptions {
        targetDatasheetId = trimToNull(targetDatasheetId);
        customDataDir = trimToNull(customDataDir);
        externalDbStrategy = (externalDbStrategy == null || externalDbStrategy.isBlank())
                ? STRATEGY_CONVERT_TO_SQLITE
                : externalDbStrategy.trim().toUpperCase(Locale.ROOT);
        datasourceOverrides = (datasourceOverrides == null || datasourceOverrides.isEmpty())
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(datasourceOverrides));
    }

    public static RestoreOptions defaults() {
        return new RestoreOptions(
                null,
                null,
                false,
                false,
                true,
                STRATEGY_CONVERT_TO_SQLITE,
                Map.of(),
                true,
                true,
                true,
                true);
    }

    public String normalizedExternalDbStrategy() {
        String s = (externalDbStrategy == null || externalDbStrategy.isBlank())
                ? STRATEGY_CONVERT_TO_SQLITE
                : externalDbStrategy.trim().toUpperCase(Locale.ROOT);
        return switch (s) {
            case STRATEGY_CONVERT_TO_SQLITE, STRATEGY_RESTORE_TO_TARGET, STRATEGY_SKIP_DATA -> s;
            default -> throw new IllegalArgumentException(
                    "Unsupported externalDbStrategy '" + externalDbStrategy
                            + "' (expected CONVERT_TO_SQLITE, RESTORE_TO_TARGET, or SKIP_DATA)");
        };
    }

    public DatasourceTargetOverride findOverride(String datasourceId) {
        if (datasourceId == null || datasourceOverrides.isEmpty()) {
            return null;
        }
        DatasourceTargetOverride exact = datasourceOverrides.get(datasourceId);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, DatasourceTargetOverride> entry : datasourceOverrides.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(datasourceId)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
