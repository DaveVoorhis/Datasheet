package org.reldb.datasheet.backup;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Metadata and integrity manifest written as {@code backup.json} at the end of a {@code .dsbackup.zip} archive.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record BackupManifest(
        @JsonProperty("formatVersion") int formatVersion,
        @JsonProperty("createdAt") String createdAt,
        @JsonProperty("engineVersion") String engineVersion,
        @JsonProperty("sdkVersion") String sdkVersion,
        @JsonProperty("sourceSiteId") @JsonAlias("sourceCellId") String sourceSiteId,
        @JsonProperty("datasheetId") String datasheetId,
        @JsonProperty("datasheetName") String datasheetName,
        @JsonProperty("datasheetDescription") String datasheetDescription,
        @JsonProperty("originalCodeDir") String originalCodeDir,
        @JsonProperty("secretsRedacted") boolean secretsRedacted,
        @JsonProperty("options") BackupOptions options,
        @JsonProperty("assetCounts") Map<String, Integer> assetCounts,
        @JsonProperty("databases") List<DatabaseEntry> databases,
        @JsonProperty("externalFiles") List<ExternalFileEntry> externalFiles,
        @JsonProperty("warnings") List<String> warnings,
        @JsonProperty("checksums") Map<String, String> checksums,
        @JsonProperty("entrySizes") Map<String, Long> entrySizes) {

    public static final int CURRENT_FORMAT_VERSION = 1;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DatabaseEntry(
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("kind") String kind,
            @JsonProperty("dialect") String dialect,
            @JsonProperty("archivePath") String archivePath,
            @JsonProperty("tableCount") int tableCount,
            @JsonProperty("rowCount") long rowCount,
            @JsonProperty("status") String status,
            @JsonProperty("note") String note) {

        @JsonCreator
        public DatabaseEntry {
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExternalFileEntry(
            @JsonProperty("fileId") String fileId,
            @JsonProperty("originalPath") String originalPath,
            @JsonProperty("archivePath") String archivePath,
            @JsonProperty("sizeBytes") long sizeBytes) {

        @JsonCreator
        public ExternalFileEntry {
        }
    }

    @JsonCreator
    public BackupManifest {
        assetCounts = assetCounts == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(assetCounts));
        databases = databases == null ? List.of() : List.copyOf(databases);
        externalFiles = externalFiles == null ? List.of() : List.copyOf(externalFiles);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        checksums = checksums == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(checksums));
        entrySizes = entrySizes == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(entrySizes));
    }
}
