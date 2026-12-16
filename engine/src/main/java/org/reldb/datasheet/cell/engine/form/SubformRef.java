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
 * Reference to a predefined {@link FormDefinition} embedded as a subform inside a {@link FormCell}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record SubformRef(
        @JsonProperty("formId") String formId,
        @JsonProperty("title") String title,
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("fieldMappings") Map<String, String> fieldMappings,
        @JsonProperty("readOnly") Boolean readOnly,
        @JsonProperty("scrollable") Boolean scrollable,
        @JsonProperty("displayMode") String displayMode) {

    @JsonCreator
    public SubformRef {
        if (formId == null || formId.isBlank()) {
            throw new IllegalArgumentException("Subform formId must not be blank");
        }
        formId = FormDefinition.normalizeId(formId);
        title = (title == null || title.isBlank()) ? null : title.trim();
        datasourceId = (datasourceId == null || datasourceId.isBlank()) ? null : datasourceId.trim();
        tableName = (tableName == null || tableName.isBlank()) ? null : tableName.trim();
        fieldMappings = (fieldMappings == null || fieldMappings.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(fieldMappings));
        scrollable = scrollable == null ? Boolean.TRUE : scrollable;
        displayMode = (displayMode == null || displayMode.isBlank())
                ? "SINGLE"
                : displayMode.trim().toUpperCase();
        if (!"SINGLE".equals(displayMode) && !"TABULAR".equals(displayMode)) {
            throw new IllegalArgumentException(
                    "Invalid subform displayMode '" + displayMode + "' (expected SINGLE or TABULAR)");
        }
    }

    public static SubformRef of(String formId) {
        return new SubformRef(formId, null, null, null, Map.of(), null, Boolean.TRUE, "SINGLE");
    }

    public static SubformRef of(String formId, Map<String, String> fieldMappings) {
        return new SubformRef(formId, null, null, null, fieldMappings, null, Boolean.TRUE, "SINGLE");
    }

    public static SubformRef tabular(String formId, Map<String, String> fieldMappings) {
        return new SubformRef(formId, null, null, null, fieldMappings, null, Boolean.TRUE, "TABULAR");
    }

    @JsonIgnore
    public boolean isScrollable() {
        return !Boolean.FALSE.equals(scrollable);
    }

    @JsonIgnore
    public boolean isTabular() {
        return "TABULAR".equalsIgnoreCase(displayMode);
    }
}
