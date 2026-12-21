package org.reldb.datasheet.cell.engine.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Widget placed inside a grid cell of a {@link FormDefinition}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FormWidget(
        @JsonProperty("type") FormWidgetType type,
        @JsonProperty("widgetId") String widgetId,
        @JsonProperty("label") String label,
        @JsonProperty("fieldName") String fieldName,
        @JsonProperty("placeholder") String placeholder,
        @JsonProperty("defaultValue") Object defaultValue,
        @JsonProperty("required") Boolean required,
        @JsonProperty("readOnly") Boolean readOnly,
        @JsonProperty("disabled") Boolean disabled,
        @JsonProperty("visible") Boolean visible,
        @JsonProperty("tooltip") String tooltip,
        @JsonProperty("options") List<FormWidgetOption> options,
        @JsonProperty("validation") FormWidgetValidation validation,
        @JsonProperty("alignment") FormAlignment alignment,
        @JsonProperty("properties") Map<String, Object> properties,
        @JsonProperty("lookup") FormFieldLookup lookup) {

    @JsonCreator
    public FormWidget {
        if (type == null) {
            throw new IllegalArgumentException("Form widget type must not be null");
        }
        widgetId = trimToNull(widgetId);
        label = trimToNull(label);
        fieldName = trimToNull(fieldName);
        placeholder = (placeholder == null || placeholder.isEmpty()) ? null : placeholder;
        required = required == null ? Boolean.FALSE : required;
        readOnly = readOnly == null ? Boolean.FALSE : readOnly;
        disabled = disabled == null ? Boolean.FALSE : disabled;
        visible = visible == null ? Boolean.TRUE : visible;
        tooltip = trimToNull(tooltip);
        options = options == null ? List.of() : List.copyOf(options);
        properties = (properties == null || properties.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(properties));

        if (type == FormWidgetType.CUSTOM) {
            Object customType = properties.get("customWidgetType");
            if (customType == null || String.valueOf(customType).isBlank()) {
                throw new IllegalArgumentException(
                        "CUSTOM form widget requires non-blank properties.customWidgetType");
            }
        }
    }

    public FormWidget(
            FormWidgetType type,
            String widgetId,
            String label,
            String fieldName,
            String placeholder,
            Object defaultValue,
            Boolean required,
            Boolean readOnly,
            Boolean disabled,
            Boolean visible,
            String tooltip,
            List<FormWidgetOption> options,
            FormWidgetValidation validation,
            FormAlignment alignment,
            Map<String, Object> properties) {
        this(type, widgetId, label, fieldName, placeholder, defaultValue, required, readOnly, disabled,
                visible, tooltip, options, validation, alignment, properties, null);
    }

    public FormWidget withLookup(FormFieldLookup updatedLookup) {
        return new FormWidget(type, widgetId, label, fieldName, placeholder, defaultValue, required,
                readOnly, disabled, visible, tooltip, options, validation, alignment, properties, updatedLookup);
    }

    public FormWidget withPropertiesAndLookup(Map<String, Object> updatedProperties, FormFieldLookup updatedLookup) {
        return new FormWidget(type, widgetId, label, fieldName, placeholder, defaultValue, required,
                readOnly, disabled, visible, tooltip, options, validation, alignment, updatedProperties, updatedLookup);
    }

    @JsonIgnore
    public boolean isRequired() {
        return Boolean.TRUE.equals(required);
    }

    @JsonIgnore
    public boolean isReadOnly() {
        return Boolean.TRUE.equals(readOnly);
    }

    @JsonIgnore
    public boolean isDisabled() {
        return Boolean.TRUE.equals(disabled);
    }

    @JsonIgnore
    public boolean isVisible() {
        return !Boolean.FALSE.equals(visible);
    }

    public static FormWidget label(String text) {
        Map<String, Object> props = text == null ? Map.of() : Map.of("text", text);
        return new FormWidget(FormWidgetType.LABEL, null, text, null, null, null,
                false, false, false, true, null, List.of(), null, null, props);
    }

    public static FormWidget textInput(String fieldName, String label) {
        return input(FormWidgetType.TEXT_INPUT, fieldName, label, Map.of());
    }

    public static FormWidget textArea(String fieldName, String label, int rows) {
        Map<String, Object> props = rows > 0 ? Map.of("rows", rows) : Map.of();
        return input(FormWidgetType.TEXT_AREA, fieldName, label, props);
    }

    public static FormWidget numberInput(String fieldName, String label) {
        return input(FormWidgetType.NUMBER_INPUT, fieldName, label, Map.of());
    }

    public static FormWidget checkbox(String fieldName, String label) {
        return input(FormWidgetType.CHECKBOX, fieldName, label, Map.of());
    }

    public static FormWidget toggle(String fieldName, String label) {
        return input(FormWidgetType.TOGGLE, fieldName, label, Map.of());
    }

    public static FormWidget select(String fieldName, String label, List<FormWidgetOption> options) {
        return new FormWidget(FormWidgetType.SELECT, null, label, fieldName, null, null,
                false, false, false, true, null, options, null, null, Map.of());
    }

    public static FormWidget radioGroup(String fieldName, String label, List<FormWidgetOption> options) {
        return new FormWidget(FormWidgetType.RADIO_GROUP, null, label, fieldName, null, null,
                false, false, false, true, null, options, null, null, Map.of());
    }

    public static FormWidget datePicker(String fieldName, String label) {
        return input(FormWidgetType.DATE_PICKER, fieldName, label, Map.of());
    }

    public static FormWidget dateTimePicker(String fieldName, String label) {
        return input(FormWidgetType.DATETIME_PICKER, fieldName, label, Map.of());
    }

    public static FormWidget uuidInput(String fieldName, String label, boolean autoGenerate) {
        return input(FormWidgetType.UUID_INPUT, fieldName, label, Map.of("autoGenerate", autoGenerate));
    }

    public static FormWidget jsonEditor(String fieldName, String label) {
        return input(FormWidgetType.JSON_EDITOR, fieldName, label, Map.of());
    }

    public static FormWidget fileInput(String fieldName, String label, String accept) {
        Map<String, Object> props = (accept == null || accept.isBlank()) ? Map.of() : Map.of("accept", accept.trim());
        return input(FormWidgetType.FILE_INPUT, fieldName, label, props);
    }

    public static FormWidget button(String label, String action) {
        Map<String, Object> props = (action == null || action.isBlank()) ? Map.of() : Map.of("action", action.trim());
        return new FormWidget(FormWidgetType.BUTTON, null, label, null, null, null,
                false, false, false, true, null, List.of(), null, null, props);
    }

    public static FormWidget runUpdateButton(String label, String updateId) {
        return runUpdateButton(label, updateId, Map.of(), false, false);
    }

    public static FormWidget runUpdateButton(
            String label,
            String updateId,
            Map<String, Object> paramMappings,
            boolean dryRun,
            boolean confirm) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("action", "RUN_UPDATE");
        String normalizedId = normalizeUpdateIdRef(updateId);
        if (normalizedId != null) {
            props.put("updateId", normalizedId);
        }
        if (paramMappings != null && !paramMappings.isEmpty()) {
            props.put("paramMappings", new LinkedHashMap<>(paramMappings));
        }
        if (dryRun) {
            props.put("dryRun", true);
        }
        if (confirm) {
            props.put("confirm", true);
        }
        return new FormWidget(FormWidgetType.BUTTON, null, label, null, null, null,
                false, false, false, true, null, List.of(), null, null, props);
    }

    private static String normalizeUpdateIdRef(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 8 && trimmed.regionMatches(true, 0, "updates/", 0, 8)) {
            trimmed = trimmed.substring(8).trim();
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static FormWidget image(String src, String alt) {
        Map<String, Object> props = new LinkedHashMap<>();
        if (src != null && !src.isBlank()) {
            props.put("src", src.trim());
        }
        if (alt != null && !alt.isBlank()) {
            props.put("alt", alt.trim());
        }
        return new FormWidget(FormWidgetType.IMAGE, null, alt, null, null, null,
                false, false, false, true, null, List.of(), null, null, props);
    }

    public static FormWidget divider() {
        return new FormWidget(FormWidgetType.DIVIDER, null, null, null, null, null,
                false, false, false, true, null, List.of(), null, null, Map.of());
    }

    public static FormWidget custom(String customWidgetType, Map<String, Object> properties) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (properties != null) {
            merged.putAll(properties);
        }
        merged.put("customWidgetType", customWidgetType);
        return new FormWidget(FormWidgetType.CUSTOM, null, null, null, null, null,
                false, false, false, true, null, List.of(), null, null, merged);
    }

    public static FormWidget computed(String label, String formula) {
        Map<String, Object> props = (formula == null || formula.isBlank())
                ? Map.of()
                : Map.of("formula", formula.trim());
        return new FormWidget(FormWidgetType.COMPUTED, null, label, null, null, null,
                false, true, false, true, null, List.of(), null, null, props);
    }

    public static FormWidget lookup(
            String fieldName,
            String label,
            String lookupDatasourceId,
            String lookupTableName,
            String valueColumn,
            String labelColumn) {
        Map<String, Object> props = new LinkedHashMap<>();
        if (lookupDatasourceId != null && !lookupDatasourceId.isBlank()) {
            props.put("lookupDatasourceId", lookupDatasourceId.trim());
        }
        if (lookupTableName != null && !lookupTableName.isBlank()) {
            props.put("lookupTableName", lookupTableName.trim());
        }
        if (valueColumn != null && !valueColumn.isBlank()) {
            props.put("lookupValueColumn", valueColumn.trim());
        }
        if (labelColumn != null && !labelColumn.isBlank()) {
            props.put("lookupLabelColumn", labelColumn.trim());
        }
        return new FormWidget(FormWidgetType.LOOKUP, null, label, fieldName, null, null,
                false, false, false, true, null, List.of(), null, null, props);
    }

    public static FormWidget slider(String fieldName, String label, double min, double max, double step) {
        FormWidgetValidation validation = new FormWidgetValidation(
                null, null, min, max, step > 0 ? step : null, null, null, null);
        return new FormWidget(FormWidgetType.SLIDER, null, label, fieldName, null, null,
                false, false, false, true, null, List.of(), validation, null, Map.of());
    }

    public static FormWidget rating(String fieldName, String label, int maxStars) {
        int stars = maxStars > 0 ? maxStars : 5;
        return input(FormWidgetType.RATING, fieldName, label, Map.of("maxStars", stars));
    }

    public static FormWidget badge(String fieldName, String label) {
        return new FormWidget(FormWidgetType.BADGE, null, label, fieldName, null, null,
                false, true, false, true, null, List.of(), null, null, Map.of());
    }

    public static FormWidget progress(String fieldName, String label, double max) {
        double effectiveMax = max > 0 ? max : 100.0;
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("min", 0.0);
        props.put("max", effectiveMax);
        return new FormWidget(FormWidgetType.PROGRESS, null, label, fieldName, null, null,
                false, true, false, true, null, List.of(), null, null, props);
    }

    private static FormWidget input(
            FormWidgetType type,
            String fieldName,
            String label,
            Map<String, Object> properties) {
        return new FormWidget(type, null, label, fieldName, null, null,
                false, false, false, true, null, List.of(), null, null, properties);
    }

    private static String trimToNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
