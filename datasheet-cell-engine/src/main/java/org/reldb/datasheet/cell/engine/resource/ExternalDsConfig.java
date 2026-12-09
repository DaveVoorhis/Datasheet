package org.reldb.datasheet.cell.engine.resource;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Configuration of an external {@code ds://} resource linked into this Cell
 * as a local virtual datasource ({@code ds:<id>}).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ExternalDsConfig(
        @JsonProperty("id") String id,
        @JsonProperty("resourceUri") String resourceUri,
        @JsonProperty("cellId") String cellId,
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

    public String fullDatasourceId() {
        return "ds:" + id;
    }

    public boolean effectiveReadOnly() {
        return readOnly || remoteReadOnly;
    }
}
