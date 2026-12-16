package org.reldb.datasheet.cell.sdk;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Capability interface for a {@link CellPlugin} providing VBA/VB-style polyglot code-behind
 * logic for grid-based Datasheet forms.
 *
 * <p>Implementations may override the strongly-typed lifecycle methods ({@link #onOpen},
 * {@link #onCurrent}, {@link #onFieldChange}, {@link #onWidgetClick}, {@link #onBeforeSave}, etc.)
 * and/or declare VBA-style named methods taking {@link FormEventRequest} and returning
 * {@link FormEventResponse} (for example {@code price_Change}, {@code btnApplyDiscount_Click},
 * {@code form_Current}, {@code form_BeforeUpdate}, or {@code form_BeforeInsert}).</p>
 */
public interface FormCodeBehindPlugin extends CellPlugin {

    /**
     * Human-readable description shown when inspecting this code-behind plugin in the Form Designer.
     */
    default String getDescription() {
        return "";
    }

    default FormEventResponse onOpen(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onLoad(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onCurrent(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onNewRecord(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onFieldChange(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onFieldBlur(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onWidgetClick(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onBeforeSave(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onAfterSave(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onBeforeDelete(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onAfterDelete(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onParamsChanged(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    default FormEventResponse onCustomAction(FormEventRequest request) {
        return FormEventResponse.ok();
    }

    /**
     * Dispatches an incoming {@link FormEventRequest} to either a matching VBA-style named method
     * or the corresponding typed lifecycle hook, or returns {@link FormEventResponse#describe} for
     * {@link FormEventRequest.EventType#DESCRIBE}.
     */
    default FormEventResponse handleFormEvent(FormEventRequest request) {
        FormEventRequest effective = request == null
                ? FormEventRequest.builder().eventType(FormEventRequest.EventType.DESCRIBE).build()
                : request;
        FormEventRequest.EventType type = effective.getEventType();
        if (type == FormEventRequest.EventType.DESCRIBE) {
            return describePlugin();
        }

        String handlerName = trimToNull(effective.getHandlerName());
        if (handlerName != null) {
            FormEventResponse named = invokeFirstMatchingHandler(effective, handlerName,
                    type == FormEventRequest.EventType.WIDGET_CLICK ? handlerName + "_Click" : null);
            if (named != null) {
                return named;
            }
        }

        String widgetId = trimToNull(effective.getWidgetId());
        String fieldName = trimToNull(effective.getFieldName());

        return switch (type) {
            case WIDGET_CLICK -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective,
                        widgetId != null ? widgetId + "_Click" : null,
                        fieldName != null ? fieldName + "_Click" : null);
                yield resp != null ? resp : onWidgetClick(effective);
            }
            case FIELD_CHANGE -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective,
                        widgetId != null ? widgetId + "_Change" : null,
                        widgetId != null ? widgetId + "_AfterUpdate" : null,
                        fieldName != null ? fieldName + "_Change" : null,
                        fieldName != null ? fieldName + "_AfterUpdate" : null);
                yield resp != null ? resp : onFieldChange(effective);
            }
            case FIELD_BLUR -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective,
                        widgetId != null ? widgetId + "_Exit" : null,
                        widgetId != null ? widgetId + "_Blur" : null,
                        fieldName != null ? fieldName + "_Exit" : null,
                        fieldName != null ? fieldName + "_Blur" : null);
                yield resp != null ? resp : onFieldBlur(effective);
            }
            case FORM_OPEN -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective, "form_Open");
                yield resp != null ? resp : onOpen(effective);
            }
            case FORM_LOAD -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective, "form_Load");
                yield resp != null ? resp : onLoad(effective);
            }
            case RECORD_CURRENT -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective, "form_Current");
                yield resp != null ? resp : onCurrent(effective);
            }
            case RECORD_NEW -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective, "form_NewRecord");
                yield resp != null ? resp : onNewRecord(effective);
            }
            case BEFORE_SAVE -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective,
                        effective.isNewRecord() ? "form_BeforeInsert" : null,
                        "form_BeforeUpdate");
                yield resp != null ? resp : onBeforeSave(effective);
            }
            case AFTER_SAVE -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective,
                        effective.isNewRecord() ? "form_AfterInsert" : null,
                        "form_AfterUpdate");
                yield resp != null ? resp : onAfterSave(effective);
            }
            case BEFORE_DELETE -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective, "form_BeforeDelete");
                yield resp != null ? resp : onBeforeDelete(effective);
            }
            case AFTER_DELETE -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective, "form_AfterDelete");
                yield resp != null ? resp : onAfterDelete(effective);
            }
            case PARAMS_CHANGED -> {
                FormEventResponse resp = invokeFirstMatchingHandler(effective, "form_ParamsChanged");
                yield resp != null ? resp : onParamsChanged(effective);
            }
            case CUSTOM -> onCustomAction(effective);
            case DESCRIBE -> describePlugin();
        };
    }

    @Override
    default ActionResponse handleTrigger(TriggerEvent event) {
        return ActionResponse.approve();
    }

    private FormEventResponse describePlugin() {
        Set<String> events = new LinkedHashSet<>();
        Set<String> handlers = new LinkedHashSet<>();
        Map<String, String> typedMethodToEvent = Map.ofEntries(
                Map.entry("onOpen", FormEventRequest.EventType.FORM_OPEN.name()),
                Map.entry("onLoad", FormEventRequest.EventType.FORM_LOAD.name()),
                Map.entry("onCurrent", FormEventRequest.EventType.RECORD_CURRENT.name()),
                Map.entry("onNewRecord", FormEventRequest.EventType.RECORD_NEW.name()),
                Map.entry("onFieldChange", FormEventRequest.EventType.FIELD_CHANGE.name()),
                Map.entry("onFieldBlur", FormEventRequest.EventType.FIELD_BLUR.name()),
                Map.entry("onWidgetClick", FormEventRequest.EventType.WIDGET_CLICK.name()),
                Map.entry("onBeforeSave", FormEventRequest.EventType.BEFORE_SAVE.name()),
                Map.entry("onAfterSave", FormEventRequest.EventType.AFTER_SAVE.name()),
                Map.entry("onBeforeDelete", FormEventRequest.EventType.BEFORE_DELETE.name()),
                Map.entry("onAfterDelete", FormEventRequest.EventType.AFTER_DELETE.name()),
                Map.entry("onParamsChanged", FormEventRequest.EventType.PARAMS_CHANGED.name()),
                Map.entry("onCustomAction", FormEventRequest.EventType.CUSTOM.name())
        );

        for (Method m : getClass().getMethods()) {
            if (m.isSynthetic() || m.isBridge() || Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            if (m.getParameterCount() != 1
                    || !FormEventRequest.class.isAssignableFrom(m.getParameterTypes()[0])
                    || !FormEventResponse.class.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            String name = m.getName();
            if ("handleFormEvent".equals(name)) {
                continue;
            }
            if (typedMethodToEvent.containsKey(name)) {
                if (m.getDeclaringClass() != FormCodeBehindPlugin.class) {
                    events.add(typedMethodToEvent.get(name));
                }
                continue;
            }
            handlers.add(name);
            String lower = name.toLowerCase(Locale.ROOT);
            if ("form_open".equals(lower)) events.add(FormEventRequest.EventType.FORM_OPEN.name());
            else if ("form_load".equals(lower)) events.add(FormEventRequest.EventType.FORM_LOAD.name());
            else if ("form_current".equals(lower)) events.add(FormEventRequest.EventType.RECORD_CURRENT.name());
            else if ("form_newrecord".equals(lower)) events.add(FormEventRequest.EventType.RECORD_NEW.name());
            else if ("form_beforeupdate".equals(lower) || "form_beforeinsert".equals(lower)) {
                events.add(FormEventRequest.EventType.BEFORE_SAVE.name());
            } else if ("form_afterupdate".equals(lower) || "form_afterinsert".equals(lower)) {
                events.add(FormEventRequest.EventType.AFTER_SAVE.name());
            } else if ("form_beforedelete".equals(lower)) events.add(FormEventRequest.EventType.BEFORE_DELETE.name());
            else if ("form_afterdelete".equals(lower)) events.add(FormEventRequest.EventType.AFTER_DELETE.name());
            else if ("form_paramschanged".equals(lower)) events.add(FormEventRequest.EventType.PARAMS_CHANGED.name());
            else if (lower.endsWith("_click")) events.add(FormEventRequest.EventType.WIDGET_CLICK.name());
            else if (lower.endsWith("_change") || lower.endsWith("_afterupdate")) {
                events.add(FormEventRequest.EventType.FIELD_CHANGE.name());
            } else if (lower.endsWith("_exit") || lower.endsWith("_blur")) {
                events.add(FormEventRequest.EventType.FIELD_BLUR.name());
            }
        }
        return FormEventResponse.describe(
                getDescription(),
                new ArrayList<>(events),
                handlers.stream().sorted(String.CASE_INSENSITIVE_ORDER).toList());
    }

    private FormEventResponse invokeFirstMatchingHandler(FormEventRequest request, String... candidateNames) {
        if (candidateNames == null) {
            return null;
        }
        for (String candidate : candidateNames) {
            if (candidate == null || candidate.isBlank()) {
                continue;
            }
            Method match = findHandlerMethod(candidate);
            if (match != null) {
                try {
                    if (!match.canAccess(this)) {
                        match.trySetAccessible();
                    }
                    Object result = match.invoke(this, request);
                    return result instanceof FormEventResponse resp ? resp : FormEventResponse.ok();
                } catch (InvocationTargetException ite) {
                    Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
                    if (cause instanceof RuntimeException re) {
                        throw re;
                    }
                    throw new RuntimeException("Form code-behind handler '" + match.getName()
                            + "' failed: " + cause.getMessage(), cause);
                } catch (IllegalAccessException iae) {
                    throw new RuntimeException("Cannot invoke form code-behind handler '"
                            + match.getName() + "': " + iae.getMessage(), iae);
                }
            }
        }
        return null;
    }

    private Method findHandlerMethod(String candidateName) {
        for (Method m : getClass().getMethods()) {
            if (m.isSynthetic() || m.isBridge() || Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            if (m.getDeclaringClass() == FormCodeBehindPlugin.class) {
                continue;
            }
            if (m.getParameterCount() != 1
                    || !FormEventRequest.class.isAssignableFrom(m.getParameterTypes()[0])
                    || !FormEventResponse.class.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            if (m.getName().equalsIgnoreCase(candidateName)) {
                return m;
            }
        }
        return null;
    }

    private static String trimToNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
