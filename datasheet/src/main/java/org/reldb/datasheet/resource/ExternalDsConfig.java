package org.reldb.datasheet.resource;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.sdk.SiteUri;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Configuration of an external {@code ds://} resource linked into a Datasheet
 * as a local virtual datasource ({@code ds:<id>}).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ExternalDsConfig(
        @JsonProperty("id") String id,
        @JsonProperty("resourceUri") String resourceUri,
        @JsonProperty("siteId") @JsonAlias("cellId") String siteId,
        @JsonProperty("remoteDatasheetId") String remoteDatasheetId,
        @JsonProperty("peerBaseUrl") String peerBaseUrl,
        @JsonProperty("targetKind") String targetKind,
        @JsonProperty("remoteResourceName") String remoteResourceName,
        @JsonProperty("scopedTableName") String scopedTableName,
        @JsonProperty("tables") List<String> tables,
        @JsonProperty("defaultQueryParams") Map<String, String> defaultQueryParams,
        @JsonProperty("readOnly") boolean readOnly,
        @JsonProperty("remoteReadOnly") boolean remoteReadOnly,
        @JsonProperty("allowQuery") boolean allowQuery,
        @JsonProperty("description") String description) {

    @JsonCreator
    public ExternalDsConfig {
        if ((remoteDatasheetId == null || remoteDatasheetId.isBlank()) && resourceUri != null && !resourceUri.isBlank()) {
            try {
                SiteUri parsed = SiteUri.parse(resourceUri);
                if (parsed.hasDatasheetScope()) {
                    remoteDatasheetId = parsed.getDatasheetId();
                }
            } catch (Exception ignored) {
            }
        }
        remoteDatasheetId = (remoteDatasheetId == null || remoteDatasheetId.isBlank()) ? "default" : remoteDatasheetId.trim();
        tables = tables == null
                ? List.of()
                : tables.stream()
                        .filter(Objects::nonNull)
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList();
        defaultQueryParams = defaultQueryParams == null || defaultQueryParams.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(defaultQueryParams));
    }

    /**
     * Backward-compatible 13-arg constructor inferring {@code remoteDatasheetId} from {@code resourceUri}.
     */
    public ExternalDsConfig(
            String id,
            String resourceUri,
            String siteId,
            String peerBaseUrl,
            String targetKind,
            String remoteResourceName,
            String scopedTableName,
            List<String> tables,
            Map<String, String> defaultQueryParams,
            boolean readOnly,
            boolean remoteReadOnly,
            boolean allowQuery,
            String description) {
        this(id, resourceUri, siteId, null, peerBaseUrl, targetKind, remoteResourceName,
                scopedTableName, tables, defaultQueryParams, readOnly, remoteReadOnly, allowQuery, description);
    }

    public String fullDatasourceId() {
        return "ds:" + id;
    }

    public boolean effectiveReadOnly() {
        return readOnly || remoteReadOnly;
    }
}
