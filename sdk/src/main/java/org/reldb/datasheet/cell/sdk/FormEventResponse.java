package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Getter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Response returned by a {@link FormCodeBehindPlugin#handleFormEvent(FormEventRequest)} invocation.
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class FormEventResponse {

    /**
     * Declarative runtime patch applied to a widget identified by {@code widgetId} or {@code fieldName}.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WidgetStatePatch(
            @JsonProperty("visible") Boolean visible,
            @JsonProperty("readOnly") Boolean readOnly,
            @JsonProperty("disabled") Boolean disabled,
            @JsonProperty("required") Boolean required,
            @JsonProperty("label") String label,
            @JsonProperty("placeholder") String placeholder,
            @JsonProperty("tooltip") String tooltip,
            @JsonProperty("options") List<Map<String, Object>> options,
            @JsonProperty("style") Map<String, String> style) {

        @JsonCreator
        public WidgetStatePatch {
            options = options == null
                    ? null
                    : Collections.unmodifiableList(options.stream()
                            .map(o -> o == null ? Collections.<String, Object>emptyMap()
                                    : Collections.unmodifiableMap(new LinkedHashMap<>(o)))
                            .toList());
            style = style == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(style));
        }

        public static WidgetStatePatch ofStyle(String label, Map<String, String> style) {
            return new WidgetStatePatch(null, null, null, null, label, null, null, null, style);
        }
    }

    /**
     * Imperative command executed by the form UI after processing an event response.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FormCommand(
            @JsonProperty("type") String type,
            @JsonProperty("args") Map<String, Object> args) {

        @JsonCreator
        public FormCommand {
            type = type == null ? "" : type.trim().toUpperCase();
            args = args == null || args.isEmpty()
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(args));
        }

        public static FormCommand of(String type) {
            return new FormCommand(type, Collections.emptyMap());
        }

        public static FormCommand of(String type, Map<String, Object> args) {
            return new FormCommand(type, args);
        }
    }

    private final int statusCode;
    private final boolean cancel;
    private final boolean handled;
    private final String error;
    private final String message;
    private final String messageLevel;
    private final Map<String, Object> setValues;
    private final Map<String, Object> setViewParams;
    private final Map<String, String> fieldErrors;
    private final List<String> clearFieldErrors;
    private final Map<String, WidgetStatePatch> widgetStates;
    private final String focusTarget;
    private final List<FormCommand> commands;
    private final Object output;
    private final String description;
    private final List<String> supportedEvents;
    private final List<String> handlers;

    @Builder(toBuilder = true)
    @JsonCreator
    public FormEventResponse(
            @JsonProperty("statusCode") int statusCode,
            @JsonProperty("cancel") boolean cancel,
            @JsonProperty("handled") boolean handled,
            @JsonProperty("error") String error,
            @JsonProperty("message") String message,
            @JsonProperty("messageLevel") String messageLevel,
            @JsonProperty("setValues") Map<String, Object> setValues,
            @JsonProperty("setViewParams") Map<String, Object> setViewParams,
            @JsonProperty("fieldErrors") Map<String, String> fieldErrors,
            @JsonProperty("clearFieldErrors") List<String> clearFieldErrors,
            @JsonProperty("widgetStates") Map<String, WidgetStatePatch> widgetStates,
            @JsonProperty("focusTarget") String focusTarget,
            @JsonProperty("commands") List<FormCommand> commands,
            @JsonProperty("output") Object output,
            @JsonProperty("description") String description,
            @JsonProperty("supportedEvents") List<String> supportedEvents,
            @JsonProperty("handlers") List<String> handlers) {
        this.statusCode = statusCode <= 0 ? 200 : statusCode;
        this.cancel = cancel;
        this.handled = handled;
        this.error = error;
        this.message = message;
        this.messageLevel = messageLevel;
        this.setValues = nullSafeUnmodifiableMap(setValues);
        this.setViewParams = nullSafeUnmodifiableMap(setViewParams);
        this.fieldErrors = fieldErrors == null || fieldErrors.isEmpty()
                ? null
                : Collections.unmodifiableMap(new LinkedHashMap<>(fieldErrors));
        this.clearFieldErrors = clearFieldErrors == null ? null : Collections.unmodifiableList(new ArrayList<>(clearFieldErrors));
        this.widgetStates = widgetStates == null || widgetStates.isEmpty()
                ? null
                : Collections.unmodifiableMap(new LinkedHashMap<>(widgetStates));
        this.focusTarget = focusTarget;
        this.commands = commands == null ? null : Collections.unmodifiableList(new ArrayList<>(commands));
        this.output = output;
        this.description = description;
        this.supportedEvents = supportedEvents == null ? null : Collections.unmodifiableList(new ArrayList<>(supportedEvents));
        this.handlers = handlers == null ? null : Collections.unmodifiableList(new ArrayList<>(handlers));
    }

    public static FormEventResponse ok() {
        return FormEventResponse.builder().statusCode(200).build();
    }

    public static FormEventResponse message(String msg) {
        return message(msg, "info");
    }

    public static FormEventResponse message(String msg, String level) {
        return FormEventResponse.builder()
                .statusCode(200)
                .message(msg)
                .messageLevel(level == null || level.isBlank() ? "info" : level)
                .build();
    }

    public static FormEventResponse cancel(String reason) {
        return FormEventResponse.builder()
                .statusCode(200)
                .cancel(true)
                .error(reason)
                .message(reason)
                .messageLevel("error")
                .build();
    }

    public static FormEventResponse cancelWithFieldErrors(String reason, Map<String, String> fieldErrors) {
        return FormEventResponse.builder()
                .statusCode(200)
                .cancel(true)
                .error(reason)
                .message(reason)
                .messageLevel("error")
                .fieldErrors(fieldErrors)
                .build();
    }

    public static FormEventResponse handled(String message) {
        return FormEventResponse.builder()
                .statusCode(200)
                .handled(true)
                .message(message)
                .messageLevel("ok")
                .build();
    }

    public static FormEventResponse error(int statusCode, String message) {
        return FormEventResponse.builder()
                .statusCode(statusCode <= 0 ? 500 : statusCode)
                .cancel(true)
                .error(message == null ? "" : message)
                .message(message == null ? "" : message)
                .messageLevel("error")
                .build();
    }

    public static FormEventResponse describe(
            String description,
            List<String> supportedEvents,
            List<String> handlers) {
        return FormEventResponse.builder()
                .statusCode(200)
                .description(description)
                .supportedEvents(supportedEvents == null ? List.of() : supportedEvents)
                .handlers(handlers == null ? List.of() : handlers)
                .build();
    }

    @JsonIgnore
    public boolean isSuccess() {
        return statusCode >= 200 && statusCode < 300;
    }

    private static Map<String, Object> nullSafeUnmodifiableMap(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return null;
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }
}
