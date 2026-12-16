package org.reldb.datasheet.cell.engine.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A mutable datasource table that receives writes when a form bound to a (possibly read-only,
 * possibly parametric) View is saved or deleted. {@code fieldMappings} maps form/View field names
 * to target table columns.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FormWriteTarget(
        @JsonProperty("id") String id,
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("primaryKeyField") String primaryKeyField,
        @JsonProperty("primaryKeyColumn") String primaryKeyColumn,
        @JsonProperty("fieldMappings") Map<String, String> fieldMappings,
        @JsonProperty("allowInsert") Boolean allowInsert,
        @JsonProperty("allowUpdate") Boolean allowUpdate,
        @JsonProperty("allowDelete") Boolean allowDelete,
        @JsonProperty("enabled") Boolean enabled) {

    @JsonCreator
    public FormWriteTarget {
        if (datasourceId == null || datasourceId.isBlank()) {
            throw new IllegalArgumentException("Form write target datasourceId must not be blank");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Form write target tableName must not be blank");
        }
        datasourceId = datasourceId.trim();
        tableName = tableName.trim();
        id = (id == null || id.isBlank()) ? datasourceId + "." + tableName : id.trim();
        primaryKeyField = (primaryKeyField == null || primaryKeyField.isBlank()) ? null : primaryKeyField.trim();
        primaryKeyColumn = (primaryKeyColumn == null || primaryKeyColumn.isBlank()) ? null : primaryKeyColumn.trim();
        fieldMappings = (fieldMappings == null || fieldMappings.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(fieldMappings));
        allowInsert = allowInsert == null ? Boolean.TRUE : allowInsert;
        allowUpdate = allowUpdate == null ? Boolean.TRUE : allowUpdate;
        allowDelete = allowDelete == null ? Boolean.FALSE : allowDelete;
        enabled = enabled == null ? Boolean.TRUE : enabled;
    }

    @JsonIgnore
    public boolean isEnabled() {
        return Boolean.TRUE.equals(enabled);
    }

    @JsonIgnore
    public boolean isInsertAllowed() {
        return isEnabled() && Boolean.TRUE.equals(allowInsert);
    }

    @JsonIgnore
    public boolean isUpdateAllowed() {
        return isEnabled() && Boolean.TRUE.equals(allowUpdate);
    }

    @JsonIgnore
    public boolean isDeleteAllowed() {
        return isEnabled() && Boolean.TRUE.equals(allowDelete);
    }

    public FormWriteTarget withTarget(String newDs, String newTbl) {
        return new FormWriteTarget(id, newDs, newTbl, primaryKeyField, primaryKeyColumn, fieldMappings,
                allowInsert, allowUpdate, allowDelete, enabled);
    }
}
