package org.reldb.datasheet.code;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Describes a discovered plugin component living inside the active datasheet's {@code code/} directory.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CodeComponentDescriptor(
        String pluginName,
        String kind,
        String language,
        String runtime,
        String relativePath,
        String className,
        String description,
        List<String> handlers,
        List<String> supportedEvents,
        boolean liveWorkspace,
        String group) {

    public CodeComponentDescriptor(
            String pluginName,
            String kind,
            String language,
            String runtime,
            String relativePath,
            String className,
            String description,
            List<String> handlers,
            List<String> supportedEvents,
            boolean liveWorkspace) {
        this(pluginName, kind, language, runtime, relativePath, className, description, handlers, supportedEvents, liveWorkspace, null);
    }

    public CodeComponentDescriptor {
        handlers = handlers == null ? List.of() : List.copyOf(handlers);
        supportedEvents = supportedEvents == null ? List.of() : List.copyOf(supportedEvents);
    }

    public CodeComponentDescriptor withGroup(String nextGroup) {
        return new CodeComponentDescriptor(pluginName, kind, language, runtime, relativePath, className,
                description, handlers, supportedEvents, liveWorkspace, nextGroup);
    }
}
