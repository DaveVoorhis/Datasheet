package org.reldb.datasheet.app;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Metadata manifest written as {@code application.json} inside deployable {@code .dsapp.zip}
 * application bundles and standalone bundled-engine packages.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ApplicationBundleManifest(
        @JsonProperty("formatVersion") int formatVersion,
        @JsonProperty("bundledAt") String bundledAt,
        @JsonProperty("sourceSiteId") @JsonAlias("sourceCellId") String sourceSiteId,
        @JsonProperty("sourceDatasheetId") String sourceDatasheetId,
        @JsonProperty("sourceDatasheetName") String sourceDatasheetName,
        @JsonProperty("secretsRedacted") boolean secretsRedacted,
        @JsonProperty("includedFormIds") List<String> includedFormIds,
        @JsonProperty("includedReportIds") List<String> includedReportIds,
        @JsonProperty("application") ApplicationDefinition application) {

    public static final int CURRENT_FORMAT_VERSION = 1;

    @JsonCreator
    public ApplicationBundleManifest {
        if (formatVersion <= 0) {
            formatVersion = CURRENT_FORMAT_VERSION;
        }
        includedFormIds = includedFormIds == null ? List.of() : List.copyOf(includedFormIds);
        includedReportIds = includedReportIds == null ? List.of() : List.copyOf(includedReportIds);
        if (application == null) {
            throw new IllegalArgumentException("Application bundle manifest requires non-null application");
        }
    }

    public ApplicationBundleManifest(
            int formatVersion,
            String bundledAt,
            String sourceSiteId,
            String sourceDatasheetId,
            String sourceDatasheetName,
            boolean secretsRedacted,
            List<String> includedFormIds,
            ApplicationDefinition application) {
        this(formatVersion, bundledAt, sourceSiteId, sourceDatasheetId, sourceDatasheetName,
                secretsRedacted, includedFormIds, List.of(), application);
    }
}
