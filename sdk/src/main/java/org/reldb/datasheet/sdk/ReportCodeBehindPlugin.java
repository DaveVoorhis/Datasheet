package org.reldb.datasheet.sdk;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Capability interface for a {@link SitePlugin} providing polyglot code-behind logic
 * for Datasheet summary reports.
 *
 * <p>Implementations may override the strongly-typed lifecycle hooks ({@link #onBeforeExecute},
 * {@link #onTransformRows}, {@link #onAfterEvaluate}, {@link #onCustomAction}) and/or declare
 * VBA-style named methods taking {@link ReportEventRequest} and returning {@link ReportEventResponse}
 * (for example {@code report_BeforeExecute}, {@code report_Open}, {@code report_TransformRows},
 * {@code report_AfterEvaluate}, or {@code report_Render}).</p>
 */
public interface ReportCodeBehindPlugin extends SitePlugin {

    /**
     * Human-readable description shown when inspecting this code-behind plugin in the Report Designer.
     */
    default String getDescription() {
        return "";
    }

    @SuppressWarnings("unused")
    default ReportEventResponse onBeforeExecute(ReportEventRequest request) {
        return ReportEventResponse.ok();
    }

    @SuppressWarnings("unused")
    default ReportEventResponse onTransformRows(ReportEventRequest request) {
        return ReportEventResponse.ok();
    }

    @SuppressWarnings("unused")
    default ReportEventResponse onAfterEvaluate(ReportEventRequest request) {
        return ReportEventResponse.ok();
    }

    @SuppressWarnings("unused")
    default ReportEventResponse onCustomAction(ReportEventRequest request) {
        return ReportEventResponse.ok();
    }

    /**
     * Dispatches an incoming {@link ReportEventRequest} to a matching VBA-style named method
     * or typed lifecycle hook, or returns {@link ReportEventResponse#describe} for
     * {@link ReportEventRequest.EventType#DESCRIBE}.
     */
    default ReportEventResponse handleReportEvent(ReportEventRequest request) {
        ReportEventRequest effective = request == null
                ? ReportEventRequest.builder().eventType(ReportEventRequest.EventType.DESCRIBE).build()
                : request;
        ReportEventRequest.EventType type = effective.getEventType();
        return switch (type) {
            case BEFORE_EXECUTE -> {
                ReportEventResponse resp = invokeFirstMatchingHandler(effective,
                        "report_BeforeExecute", "report_Open");
                yield resp != null ? resp : onBeforeExecute(effective);
            }
            case TRANSFORM_ROWS -> {
                ReportEventResponse resp = invokeFirstMatchingHandler(effective,
                        "report_TransformRows");
                yield resp != null ? resp : onTransformRows(effective);
            }
            case AFTER_EVALUATE -> {
                ReportEventResponse resp = invokeFirstMatchingHandler(effective,
                        "report_AfterEvaluate", "report_Render");
                yield resp != null ? resp : onAfterEvaluate(effective);
            }
            case CUSTOM -> onCustomAction(effective);
            case DESCRIBE -> describePlugin();
        };
    }

    @Override
    default ActionResponse handleTrigger(TriggerEvent event) {
        return ActionResponse.approve();
    }

    private ReportEventResponse describePlugin() {
        Set<String> events = new LinkedHashSet<>();
        Set<String> handlers = new LinkedHashSet<>();
        Map<String, String> typedMethodToEvent = Map.of(
                "onBeforeExecute", ReportEventRequest.EventType.BEFORE_EXECUTE.name(),
                "onTransformRows", ReportEventRequest.EventType.TRANSFORM_ROWS.name(),
                "onAfterEvaluate", ReportEventRequest.EventType.AFTER_EVALUATE.name(),
                "onCustomAction", ReportEventRequest.EventType.CUSTOM.name()
        );

        for (Method m : getClass().getMethods()) {
            if (m.isSynthetic() || m.isBridge() || Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            if (m.getParameterCount() != 1
                    || !ReportEventRequest.class.isAssignableFrom(m.getParameterTypes()[0])
                    || !ReportEventResponse.class.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            String name = m.getName();
            if ("handleReportEvent".equals(name)) {
                continue;
            }
            if (typedMethodToEvent.containsKey(name)) {
                if (m.getDeclaringClass() != ReportCodeBehindPlugin.class) {
                    events.add(typedMethodToEvent.get(name));
                }
                continue;
            }
            handlers.add(name);
            String lower = name.toLowerCase(Locale.ROOT);
            switch (lower) {
                case "report_beforeexecute", "report_open" ->
                        events.add(ReportEventRequest.EventType.BEFORE_EXECUTE.name());
                case "report_transformrows" ->
                        events.add(ReportEventRequest.EventType.TRANSFORM_ROWS.name());
                case "report_afterevaluate", "report_render" ->
                        events.add(ReportEventRequest.EventType.AFTER_EVALUATE.name());
                default -> {
                }
            }
        }
        return ReportEventResponse.describe(
                getDescription(),
                new ArrayList<>(events),
                handlers.stream().sorted(String.CASE_INSENSITIVE_ORDER).toList());
    }

    private ReportEventResponse invokeFirstMatchingHandler(ReportEventRequest request, String... candidateNames) {
        if (candidateNames == null) {
            return null;
        }
        for (String candidate : candidateNames) {
            if (candidate == null || candidate.isBlank()) {
                continue;
            }
            Method match = ReportCodeBehindHandlerCache.find(getClass(), candidate);
            if (match != null) {
                try {
                    if (!match.canAccess(this)) {
                        match.trySetAccessible();
                    }
                    Object result = match.invoke(this, request);
                    return result instanceof ReportEventResponse resp ? resp : ReportEventResponse.ok();
                } catch (InvocationTargetException ite) {
                    Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
                    if (cause instanceof RuntimeException re) {
                        throw re;
                    }
                    throw new RuntimeException("Report code-behind handler '" + match.getName()
                            + "' failed: " + cause.getMessage(), cause);
                } catch (IllegalAccessException iae) {
                    throw new RuntimeException("Cannot invoke report code-behind handler '"
                            + match.getName() + "': " + iae.getMessage(), iae);
                }
            }
        }
        return null;
    }
}
