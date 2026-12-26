package org.reldb.datasheet.resource;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.sdk.SiteUri;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Definition of a datasource exposed by this Datasheet Site as a named {@code ds://} URI resource
 * ({@code ds://<siteId>/resources/<resourceName>}).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ExposedDatasourceResource(
        @JsonProperty("resourceName") String resourceName,
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("sourceKind") String sourceKind,
        @JsonProperty("description") String description,
        @JsonProperty("includedTables") List<String> includedTables,
        @JsonProperty("readOnly") boolean readOnly,
        @JsonProperty("allowQuery") boolean allowQuery,
        @JsonProperty("enabled") boolean enabled,
        @JsonProperty("createdAt") Instant createdAt) {

    @JsonCreator
    public ExposedDatasourceResource {
        includedTables = includedTables == null
                ? List.of()
                : includedTables.stream()
                        .filter(Objects::nonNull)
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList();
        createdAt = createdAt == null ? Instant.now() : createdAt;
    }

    public String uriForSite(String siteId, String datasheetId) {
        return SiteUri.forResource(siteId, datasheetId, resourceName).toString();
    }

    public boolean isTableIncluded(String tableName) {
        if (tableName == null || tableName.isBlank()) {
            return false;
        }
        if (includedTables.isEmpty()) {
            return true;
        }
        return includedTables.stream().anyMatch(t -> t.equalsIgnoreCase(tableName));
    }
}
