package org.reldb.datasheet.cell.engine.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Declarative input validation constraints attached to a {@link FormWidget}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FormWidgetValidation(
        @JsonProperty("minLength") Integer minLength,
        @JsonProperty("maxLength") Integer maxLength,
        @JsonProperty("min") Double min,
        @JsonProperty("max") Double max,
        @JsonProperty("step") Double step,
        @JsonProperty("pattern") String pattern,
        @JsonProperty("customType") String customType,
        @JsonProperty("message") String message) {

    @JsonCreator
    public FormWidgetValidation {
        if (minLength != null && minLength < 0) {
            throw new IllegalArgumentException("Validation minLength must be >= 0, got: " + minLength);
        }
        if (maxLength != null && maxLength < 0) {
            throw new IllegalArgumentException("Validation maxLength must be >= 0, got: " + maxLength);
        }
        if (minLength != null && maxLength != null && maxLength < minLength) {
            throw new IllegalArgumentException("Validation maxLength (" + maxLength + ") must be >= minLength (" + minLength + ")");
        }
        if (min != null && !Double.isFinite(min)) {
            throw new IllegalArgumentException("Validation min must be finite");
        }
        if (max != null && !Double.isFinite(max)) {
            throw new IllegalArgumentException("Validation max must be finite");
        }
        if (min != null && max != null && max < min) {
            throw new IllegalArgumentException("Validation max (" + max + ") must be >= min (" + min + ")");
        }
        if (step != null && (!Double.isFinite(step) || step <= 0.0)) {
            throw new IllegalArgumentException("Validation step must be a finite positive number, got: " + step);
        }
        pattern = (pattern == null || pattern.isEmpty()) ? null : pattern;
        if (pattern != null) {
            try {
                Pattern.compile(pattern);
            } catch (PatternSyntaxException e) {
                throw new IllegalArgumentException("Invalid validation regex pattern '" + pattern + "': " + e.getDescription(), e);
            }
        }
        customType = (customType == null || customType.isBlank()) ? null : customType.trim().toUpperCase();
        message = (message == null || message.isBlank()) ? null : message.trim();
    }
}
