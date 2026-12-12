package org.reldb.datasheet.cell.engine.rest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;

import java.util.List;

/**
 * Maps an external RESTful resource collection (or parameterized endpoint) into a virtual Datasheet table.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record RestResourceMapping(
        @JsonProperty("name") String name,
        @JsonProperty("listPath") String listPath,
        @JsonProperty("itemPath") String itemPath,
        @JsonProperty("primaryKeyField") String primaryKeyField,
        @JsonProperty("itemsPointer") String itemsPointer,
        @JsonProperty("itemPointer") String itemPointer,
        @JsonProperty("createMethod") String createMethod,
        @JsonProperty("updateMethod") String updateMethod,
        @JsonProperty("deleteMethod") String deleteMethod,
        @JsonProperty("queryParams") List<RestQueryParamSpec> queryParams,
        @JsonProperty("columns") List<ColumnMetadata> columns,
        @JsonProperty("actions") List<RestActionMapping> actions,
        @JsonProperty("readOnly") boolean readOnly) {

    @JsonCreator
    public RestResourceMapping {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("REST resource mapping name must not be blank");
        }
        listPath = normalizePath(listPath == null || listPath.isBlank() ? "/" + name : listPath);
        primaryKeyField = (primaryKeyField == null || primaryKeyField.isBlank()) ? "id" : primaryKeyField;
        itemPath = (itemPath == null || itemPath.isBlank())
                ? (listPath.endsWith("/") ? listPath + "{id}" : listPath + "/{id}")
                : normalizePath(itemPath);
        createMethod = (createMethod == null || createMethod.isBlank()) ? "POST" : createMethod.toUpperCase();
        updateMethod = (updateMethod == null || updateMethod.isBlank()) ? "PATCH" : updateMethod.toUpperCase();
        deleteMethod = (deleteMethod == null || deleteMethod.isBlank()) ? "DELETE" : deleteMethod.toUpperCase();
        queryParams = queryParams == null ? List.of() : List.copyOf(queryParams);
        columns = columns == null ? List.of() : List.copyOf(columns);
        actions = actions == null ? List.of() : List.copyOf(actions);
    }

    private static String normalizePath(String path) {
        String trimmed = path.trim();
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }
}
