package org.reldb.datasheet.cell.engine.code;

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
        boolean liveWorkspace) {

    public CodeComponentDescriptor {
        handlers = handlers == null ? List.of() : List.copyOf(handlers);
        supportedEvents = supportedEvents == null ? List.of() : List.copyOf(supportedEvents);
    }
}
