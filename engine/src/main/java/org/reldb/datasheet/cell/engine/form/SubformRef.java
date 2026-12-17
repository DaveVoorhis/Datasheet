package org.reldb.datasheet.cell.engine.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reference to a predefined {@link FormDefinition} embedded as a subform inside a {@link FormCell},
 * with optional master-detail record restriction via foreign key relationship, attribute value mapping,
 * or restricting predicate expression.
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
        @JsonProperty("displayMode") String displayMode,
        @JsonProperty("linkMode") String linkMode,
        @JsonProperty("foreignKeyName") String foreignKeyName,
        @JsonProperty("predicate") String predicate) {

    private static final Set<String> VALID_LINK_MODES = Set.of("NONE", "FOREIGN_KEY", "FIELD_MAPPING", "PREDICATE");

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
                : displayMode.trim().toUpperCase(Locale.ROOT);
        if (!"SINGLE".equals(displayMode) && !"TABULAR".equals(displayMode)) {
            throw new IllegalArgumentException(
                    "Invalid subform displayMode '" + displayMode + "' (expected SINGLE or TABULAR)");
        }
        foreignKeyName = (foreignKeyName == null || foreignKeyName.isBlank()) ? null : foreignKeyName.trim();
        predicate = (predicate == null || predicate.isBlank()) ? null : predicate.trim();
        if (predicate != null) {
            FormPredicateEvaluator.validate(predicate);
        }
        if (linkMode == null || linkMode.isBlank()) {
            if (foreignKeyName != null) {
                linkMode = "FOREIGN_KEY";
            } else if (predicate != null && fieldMappings.isEmpty()) {
                linkMode = "PREDICATE";
            } else if (!fieldMappings.isEmpty()) {
                linkMode = "FIELD_MAPPING";
            } else {
                linkMode = "NONE";
            }
        } else {
            linkMode = linkMode.trim().toUpperCase(Locale.ROOT);
        }
        if (!VALID_LINK_MODES.contains(linkMode)) {
            throw new IllegalArgumentException(
                    "Invalid subform linkMode '" + linkMode
                            + "' (expected NONE, FOREIGN_KEY, FIELD_MAPPING, or PREDICATE)");
        }
    }

    public SubformRef(
            String formId,
            String title,
            String datasourceId,
            String tableName,
            Map<String, String> fieldMappings,
            Boolean readOnly,
            Boolean scrollable,
            String displayMode) {
        this(formId, title, datasourceId, tableName, fieldMappings, readOnly, scrollable, displayMode,
                null, null, null);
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

    public static SubformRef foreignKey(
            String formId,
            String foreignKeyName,
            Map<String, String> fieldMappings,
            String displayMode) {
        return new SubformRef(formId, null, null, null, fieldMappings, null, Boolean.TRUE,
                displayMode, "FOREIGN_KEY", foreignKeyName, null);
    }

    public static SubformRef predicate(String formId, String predicate, String displayMode) {
        return new SubformRef(formId, null, null, null, Map.of(), null, Boolean.TRUE,
                displayMode, "PREDICATE", null, predicate);
    }

    public SubformRef withFormId(String updatedFormId) {
        return new SubformRef(updatedFormId, title, datasourceId, tableName, fieldMappings,
                readOnly, scrollable, displayMode, linkMode, foreignKeyName, predicate);
    }

    public SubformRef withTarget(String updatedDatasourceId, String updatedTableName) {
        return new SubformRef(formId, title, updatedDatasourceId, updatedTableName, fieldMappings,
                readOnly, scrollable, displayMode, linkMode, foreignKeyName, predicate);
    }

    @JsonIgnore
    public boolean isScrollable() {
        return !Boolean.FALSE.equals(scrollable);
    }

    @JsonIgnore
    public boolean isTabular() {
        return "TABULAR".equalsIgnoreCase(displayMode);
    }

    @JsonIgnore
    public boolean isForeignKeyLinked() {
        return "FOREIGN_KEY".equalsIgnoreCase(linkMode);
    }

    @JsonIgnore
    public boolean isFieldMappingLinked() {
        return "FIELD_MAPPING".equalsIgnoreCase(linkMode);
    }

    @JsonIgnore
    public boolean isPredicateLinked() {
        return "PREDICATE".equalsIgnoreCase(linkMode);
    }

    @JsonIgnore
    public boolean hasRestriction() {
        return !"NONE".equalsIgnoreCase(linkMode);
    }
}
